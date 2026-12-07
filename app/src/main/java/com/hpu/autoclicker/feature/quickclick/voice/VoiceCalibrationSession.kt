package com.hpu.autoclicker.feature.quickclick.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * 录音校准会话：用自己的发音反推某个命令词的触发阈值。
 *
 * sherpa-onnx KWS 不对外暴露逐词匹配分数，阈值在建流时固定，因此只能用
 * 「命中率搜索」：每个候选阈值让用户说 [TRIES] 次，命中率 ≥ 80% 视为通过；
 * 通过则继续下探、失败则上调，最多 [MAX_ROUNDS] 轮，取通过过的最低阈值。
 *
 * 校准使用独立的 [SherpaKwsEngine] 与 [VoiceAudioCapture]，要求语音唤醒服务已停止
 * （编辑态默认停止），避免两个 AudioRecord 抢占麦克风。
 */
class VoiceCalibrationSession(
    context: Context,
    private val word: String,
    private val listener: Listener,
) {

    interface Listener {
        /** 新一轮开始：提示当前候选阈值 */
        fun onRoundStart(round: Int, threshold: Float)

        /** 第 [index] 次尝试开始（共 [total] 次），提示用户说话 */
        fun onTry(round: Int, index: Int, total: Int)

        /** 本次尝试结果；[hits] 为本轮累计命中数 */
        fun onTryResult(round: Int, hit: Boolean, hits: Int)

        /** 校准成功（[threshold] 为建议阈值） */
        fun onFinished(threshold: Float)

        /** 校准失败/环境不满足 */
        fun onFailed(message: String)
    }

    companion object {
        /** 每个候选阈值的尝试次数 */
        const val TRIES = 5
        /** 最多搜索轮数 */
        const val MAX_ROUNDS = 3
        /** 通过线：命中率 ≥ 80% */
        private const val TARGET_RATE = 0.8f
        /** 单次尝试的监听窗口（命中即提前结束） */
        private const val TRY_WINDOW_MS = 4000L
        /** 两次尝试之间的间隔，给用户喘口气 */
        private const val GAP_MS = 600L
        /** 起始阈值（全局默认），优于从 0.5 直接二分 */
        private const val START_THRESHOLD = 0.25f
        /** 下探步长 / 上调步长 */
        private const val DOWN_STEP = 0.15f
        private const val UP_STEP = 0.20f
        /** 阈值下限：再低误触发会失控 */
        private const val MIN_THRESHOLD = 0.10f
        private const val MAX_THRESHOLD = 0.95f
        /** 最小推理块：50ms */
        private const val MIN_CHUNK_SAMPLES = 800
        private const val IDLE_POLL_MS = 20L

        private val mainHandler = Handler(Looper.getMainLooper())
    }

    private val appContext = context.applicationContext

    @Volatile
    private var running = false

    private var thread: Thread? = null

    fun start() {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            mainHandler.post { listener.onFailed("未授权麦克风，无法校准") }
            return
        }
        if (running) return
        running = true
        thread = Thread(::runSession, "VoiceCalibration").apply { start() }
    }

    /** 取消校准；引擎与麦克风由工作线程在 finally 中释放 */
    fun cancel() {
        running = false
        thread?.interrupt()
        thread = null
    }

    private fun runSession() {
        val engine = SherpaKwsEngine(appContext)
        if (!engine.loaded) {
            post { listener.onFailed("语音模型加载失败：${engine.errorMessage}") }
            return
        }
        val capture = VoiceAudioCapture(appContext).apply {
            listener = object : VoiceAudioCapture.Listener {
                override fun onMicError(message: String) {
                    post { this@VoiceCalibrationSession.listener.onFailed(message) }
                    running = false
                }
            }
        }
        capture.start()
        try {
            var threshold = START_THRESHOLD
            var best: Float? = null
            var round = 0
            while (running && round < MAX_ROUNDS) {
                round++
                val current = round
                post { listener.onRoundStart(current, threshold) }
                var hits = 0
                for (index in 1..TRIES) {
                    if (!running) return
                    // 每次尝试都重建一条干净的单关键词流，避免上一句尾音干扰
                    if (!engine.startCalibration(word, threshold)) {
                        post { listener.onFailed("创建校准关键词流失败") }
                        return
                    }
                    post { listener.onTry(current, index, TRIES) }
                    val hit = listenOnce(engine, capture)
                    if (!running) return
                    if (hit) hits++
                    post { listener.onTryResult(current, hit, hits) }
                    if (index < TRIES) Thread.sleep(GAP_MS)
                }

                val passed = hits >= (TRIES * TARGET_RATE)
                if (passed) {
                    best = threshold
                    val next = quantize(threshold - DOWN_STEP)
                    // 已到下探下限：当前即最优
                    if (next >= threshold || next < MIN_THRESHOLD) break
                    threshold = next
                } else {
                    // 下调失败说明当前阈值已高于用户发音区间，继续上调没有意义
                    if (best != null) break
                    val next = quantize(threshold + UP_STEP)
                    if (next > MAX_THRESHOLD) break
                    threshold = next
                }
            }

            if (!running) return
            val result = best
            if (result != null) {
                post { listener.onFinished(result) }
            } else {
                post { listener.onFailed("3 轮内未能稳定识别，请靠近麦克风、放慢语速后重试") }
            }
        } catch (_: InterruptedException) {
            // 取消：不回调，界面已关闭
        } catch (e: Exception) {
            post { listener.onFailed("校准异常：${e.message}") }
        } finally {
            capture.stop()
            engine.release()
        }
    }

    /** 监听一次：命中即返回 true，否则等满 [TRY_WINDOW_MS] 返回 false */
    private fun listenOnce(engine: SherpaKwsEngine, capture: VoiceAudioCapture): Boolean {
        val ring = capture.ringCapacity
        var lastPos = capture.position
        val deadline = System.currentTimeMillis() + TRY_WINDOW_MS
        while (running && System.currentTimeMillis() < deadline) {
            val cur = capture.position
            val count = (cur - lastPos + ring) % ring
            if (count < MIN_CHUNK_SAMPLES) {
                Thread.sleep(IDLE_POLL_MS)
                continue
            }
            val shorts = capture.readFrom(lastPos, count)
            lastPos = cur
            val samples = FloatArray(shorts.size) { shorts[it] / 32768.0f }
            if (!engine.accept(samples).isNullOrBlank()) return true
        }
        return false
    }

    private fun quantize(value: Float): Float =
        Math.round(value / 0.05f) * 0.05f

    private fun post(block: () -> Unit) {
        mainHandler.post(block)
    }
}
