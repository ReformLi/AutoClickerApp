package com.hpu.autoclicker.feature.quickclick.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import com.hpu.autoclicker.core.util.DebugLog

/**
 * 麦克风采集：AudioRecord + 无锁环形缓冲 + RMS 统计。
 *
 * 采集线程只往环形缓冲写 PCM；推理线程按自己的节奏从写入位置
 * 往回取「最近 N 个样本」，两边解耦，互不阻塞。
 *
 * 使用 VOICE_COMMUNICATION 音源 + MODE_IN_COMMUNICATION + AEC，用于外放场景抗回声。
 * AEC 的参考信号来自系统音频栈，不依赖 App 主动打开扬声器（强制外放会破坏耳机/蓝牙路由）。
 * 顺序不能调整：模式未切换时 AEC 会静默失效。
 */
class VoiceAudioCapture(private val context: Context) {

    interface Listener {
        /** 麦克风异常（初始化失败 / 被其他应用占用） */
        fun onMicError(message: String)
    }

    companion object {
        const val SAMPLE_RATE = 16000
        /** 10ms 帧长（160 样本），用于填充 AudioRecord 读缓冲尺寸 */
        private const val HOP_SAMPLES = SAMPLE_RATE / 100
        private const val TAG = "VoiceCapture"
        /** 环形缓冲长度：约 3 秒 16bit 单声道音频 */
        private const val RING_SIZE = SAMPLE_RATE * 3
        /** 连续空读次数超过该值判定麦克风被占用 */
        private const val ZERO_READ_LIMIT = 10
        /** 开录 3 秒仍无任何声音活动（RMS<50）判定麦克风被占用（部分机型静默失败） */
        private const val SILENT_TIMEOUT_MS = 3000L
        private const val SILENT_RMS_THRESHOLD = 50f
    }

    private val ringBuffer = ShortArray(RING_SIZE)

    @Volatile
    private var ringPos = 0

    private var recorder: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var captureThread: Thread? = null

    private val audioManager: AudioManager? =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /** 切换前的音频模式，用于停止时恢复；MODE_INVALID 表示当前没有接管 */
    private var originalAudioMode = AudioManager.MODE_INVALID

    @Volatile
    private var running = false

    @Volatile
    private var alive = false

    var listener: Listener? = null

    /** 环形缓冲当前写入位置（推理线程据此增量取样本） */
    val position: Int get() = ringPos

    /** 环形缓冲容量（样本数） */
    val ringCapacity: Int get() = RING_SIZE

    /**
     * 从 [startPos] 起按写入顺序读取 [count] 个样本（count 自动收敛到缓冲容量）。
     * 供流式识别按「上次读到的位置」增量消费，避免重复或丢帧。
     */
    fun readFrom(startPos: Int, count: Int): ShortArray {
        val n = count.coerceIn(0, RING_SIZE)
        val chunk = ShortArray(n)
        for (i in 0 until n) chunk[i] = ringBuffer[(startPos + i) % RING_SIZE]
        return chunk
    }

    /** 采集线程存活且正在录音 */
    val isAlive: Boolean get() = alive

    fun start() {
        running = true
        ringPos = 0
        captureThread = Thread(this::captureLoop, "VoiceCapture").apply { start() }
    }

    fun stop() {
        running = false
        captureThread?.let {
            it.interrupt()
            try {
                it.join(1000)
            } catch (_: InterruptedException) {
            }
        }
        captureThread = null
        releaseRecorder()
    }

    private fun releaseRecorder() {
        echoCanceler?.let {
            try {
                it.enabled = false
            } catch (_: Exception) {
            }
            try {
                it.release()
            } catch (_: Exception) {
            }
            echoCanceler = null
        }
        noiseSuppressor?.let {
            try {
                it.enabled = false
            } catch (_: Exception) {
            }
            try {
                it.release()
            } catch (_: Exception) {
            }
            noiseSuppressor = null
        }
        recorder?.let {
            try {
                it.stop()
            } catch (_: Exception) {
            }
            try {
                it.release()
            } catch (_: Exception) {
            }
            recorder = null
        }
        restoreAudioRouting()
    }

    /**
     * 切换到通话采集模式：AEC 依赖该模式提供回声参考信号。
     * 只接管音频模式，不动扬声器开关，避免强制外放破坏耳机/蓝牙路由。
     */
    private fun applyAudioRouting() {
        val am = audioManager ?: return
        try {
            originalAudioMode = am.mode
            am.mode = AudioManager.MODE_IN_COMMUNICATION
        } catch (e: Exception) {
            DebugLog.d(TAG, "切换通话音频模式失败：${e.message}")
        }
    }

    /** 恢复接管前的音频模式；未接管过则直接返回 */
    private fun restoreAudioRouting() {
        val am = audioManager ?: return
        if (originalAudioMode == AudioManager.MODE_INVALID) return
        val mode = originalAudioMode
        originalAudioMode = AudioManager.MODE_INVALID
        try {
            am.mode = mode
        } catch (e: Exception) {
            DebugLog.d(TAG, "恢复音频模式失败：${e.message}")
        }
    }

    private fun captureLoop() {
        try {
            alive = false
            var bufferSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            bufferSize = maxOf(bufferSize, HOP_SAMPLES * 16)

            // AEC 依赖通话模式提供回声参考信号，必须在创建 AudioRecord 前切换
            applyAudioRouting()

            var rec = createRecorder(MediaRecorder.AudioSource.VOICE_COMMUNICATION, bufferSize)
            recorder = rec

            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                // 部分机型不支持 VOICE_COMMUNICATION：记录日志并降级为普通识别音源，保证仍能监听。
                // 降级后没有系统级 AEC，外放场景的识别效果会明显变差。
                // 这是排查「外放时语音不灵」的关键线索，按项目约定警告不受 DebugLog 门控，release 也输出。
                android.util.Log.w(
                    TAG,
                    "VOICE_COMMUNICATION unavailable, fallback to VOICE_RECOGNITION; " +
                        "no system AEC, speaker playback may interfere",
                )
                try {
                    rec.release()
                } catch (_: Exception) {
                }
                recorder = null
                restoreAudioRouting()
                rec = createRecorder(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufferSize)
                recorder = rec
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    listener?.onMicError("麦克风初始化失败")
                    running = false
                    return
                }
                enableAudioEffects(rec, withAec = false)
            } else {
                enableAudioEffects(rec, withAec = true)
            }

            rec.startRecording()
            alive = true

            val readChunk = ShortArray(HOP_SAMPLES * 8)
            var zeroReadCount = 0
            val recordStartMs = System.currentTimeMillis()
            var maxRmsSinceStart = 0f
            var lastLogMs = 0L

            while (running && !Thread.interrupted()) {
                val read = rec.read(readChunk, 0, readChunk.size)
                // 空读 = 麦克风被其他应用持有（如语音助手），只记日志不弹窗
                if (read <= 0) {
                    zeroReadCount++
                    if (zeroReadCount > ZERO_READ_LIMIT) {
                        listener?.onMicError("麦克风被占用，请关闭其他使用麦克风的应用")
                    }
                    continue
                }
                zeroReadCount = 0

                for (i in 0 until read) {
                    ringBuffer[ringPos] = readChunk[i]
                    ringPos = (ringPos + 1) % RING_SIZE
                }

                val rms = rmsOf(readChunk, read)
                if (rms > maxRmsSinceStart) maxRmsSinceStart = rms

                // 开录一段时间仍是近静音：部分机型的静默占用表现，同样只记日志
                if (System.currentTimeMillis() - recordStartMs > SILENT_TIMEOUT_MS &&
                    maxRmsSinceStart < SILENT_RMS_THRESHOLD
                ) {
                    listener?.onMicError("麦克风被占用，请关闭其他使用麦克风的应用")
                    maxRmsSinceStart = SILENT_RMS_THRESHOLD * 10   // 同一会话只报一次
                }

                val now = System.currentTimeMillis()
                if (now - lastLogMs > 5000) {
                    lastLogMs = now
                    DebugLog.d(TAG, "采集存活 rms=$rms")
                }
            }

            releaseRecorder()
            alive = false
        } catch (e: Exception) {
            android.util.Log.e(TAG, "采集线程异常退出", e)
            alive = false
            releaseRecorder()
        }
    }

    private fun createRecorder(source: Int, bufferSize: Int): AudioRecord = AudioRecord(
        source,
        SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        bufferSize,
    )

    /** 按顺序启用 AEC（仅 VOICE_COMMUNICATION 路径）与 NS，并把实际生效状态写入日志 */
    private fun enableAudioEffects(rec: AudioRecord, withAec: Boolean) {
        if (withAec) {
            if (AcousticEchoCanceler.isAvailable()) {
                try {
                    echoCanceler = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
                } catch (e: Exception) {
                    DebugLog.d(TAG, "回声消除初始化不可用：${e.message}")
                }
            } else {
                DebugLog.d(TAG, "回声消除不可用（设备不支持）")
            }
        }
        if (NoiseSuppressor.isAvailable()) {
            try {
                noiseSuppressor = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
            } catch (e: Exception) {
                DebugLog.d(TAG, "降噪初始化不可用：${e.message}")
            }
        }
        val aecOn = runCatching { echoCanceler?.enabled == true }.getOrDefault(false)
        val nsOn = runCatching { noiseSuppressor?.enabled == true }.getOrDefault(false)
        DebugLog.d(TAG, "音频效果 AEC=$aecOn NS=$nsOn")
    }

    private fun rmsOf(buf: ShortArray, len: Int): Float {
        var sum = 0.0
        for (i in 0 until len) sum += buf[i].toDouble() * buf[i]
        return Math.sqrt(sum / len).toFloat()
    }
}
