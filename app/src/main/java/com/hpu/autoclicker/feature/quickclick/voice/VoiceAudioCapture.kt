package com.hpu.autoclicker.feature.quickclick.voice

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import com.hpu.autoclicker.core.util.DebugLog

/**
 * 麦克风采集：AudioRecord + 无锁环形缓冲 + RMS 统计。
 *
 * 采集线程只往环形缓冲写 PCM；推理线程按自己的节奏从写入位置
 * 往回取「最近 N 个样本」，两边解耦，互不阻塞。
 * 移植自 onnx-wakeword 官方 Android 示例（Apache 2.0），行为保持一致。
 */
class VoiceAudioCapture {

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
    private var captureThread: Thread? = null

    @Volatile
    private var running = false

    @Volatile
    private var alive = false

    @Volatile
    private var latestRms = 0f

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

    /** 最近一小段音频的 RMS（推理线程做静音门限用） */
    val rms: Float get() = latestRms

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

    /**
     * 从环形缓冲读取「写入位置之前 samplesNeeded 个样本」（最新的音频）。
     * 倒着定位、正向拷贝，无需加锁。
     */
    fun readLatest(pos: Int, samplesNeeded: Int): ShortArray {
        val chunk = ShortArray(samplesNeeded)
        for (i in 0 until samplesNeeded) {
            val idx = (pos - samplesNeeded + i + RING_SIZE) % RING_SIZE
            chunk[i] = ringBuffer[idx]
        }
        return chunk
    }

    private fun releaseRecorder() {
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
    }

    private fun captureLoop() {
        try {
            alive = false
            var bufferSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            bufferSize = maxOf(bufferSize, HOP_SAMPLES * 16)

            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
            recorder = rec

            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                listener?.onMicError("麦克风初始化失败")
                running = false
                return
            }

            if (NoiseSuppressor.isAvailable()) {
                try {
                    noiseSuppressor = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
                } catch (e: Exception) {
                    DebugLog.d(TAG, "降噪初始化不可用：${e.message}")
                }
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
                latestRms = rms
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

    private fun rmsOf(buf: ShortArray, len: Int): Float {
        var sum = 0.0
        for (i in 0 until len) sum += buf[i].toDouble() * buf[i]
        return Math.sqrt(sum / len).toFloat()
    }
}
