package com.hpu.autoclicker.feature.quickclick.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.hpu.autoclicker.MainActivity
import com.hpu.autoclicker.core.util.DebugLog
import com.hpu.autoclicker.feature.quickclick.QuickClickService
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiserConfig

/**
 * 语音唤醒前台服务（代点器可选功能，默认关闭）。
 *
 * 引擎层：sherpa-onnx 开放词汇 KWS（[SherpaKwsEngine]），10 基础词 × 4 变体共 40 个关键词
 * 无需训练直接可用；关键词命中/阈值判定在引擎内部完成，服务层只做业务级冷却与爆发封锁。
 *
 * 生命周期：由用户在主页打开「语音唤醒」开关时启动（Android 14+ 要求
 * microphone 类型前台服务必须在应用可见时由用户操作拉起）；
 * 关闭开关 / 通知栏「停止」/ 命令词清空 / 代点器悬浮窗关闭 时停止，
 * 停止即释放 AudioRecord 与 KWS 引擎，再次开启重新加载。
 *
 * 命中链路：sherpa-onnx 命中 → 业务冷却/爆发封锁 → 主线程回调
 * [QuickClickService.onVoiceKeywordHit] → 复用非编辑态点击子按钮的完整执行链路。
 */
class VoiceWakeService : Service() {

    companion object {
        private const val TAG = "VoiceWake"
        const val ACTION_STOP = "com.hpu.autoclicker.STOP_VOICE_WAKE"
        /** 服务自行停止时广播，主页据此刷新开关状态 */
        const val ACTION_VOICE_STOPPED = "com.hpu.autoclicker.VOICE_STOPPED"
        private const val CHANNEL_ID = "voice_wake"
        private const val NOTIFICATION_ID = 3

        /** 业务层冷却：同一关键词 2 秒内重复命中直接丢弃 */
        private const val KEYWORD_COOLDOWN_MS = 2000L
        /** 爆发封锁：同一关键词 3 秒内命中 3 次则封锁 5 秒 */
        private const val BURST_WINDOW_MS = 3000L
        private const val BURST_LIMIT = 3
        private const val BURST_BLOCK_MS = 5000L

        /** 最小推理块：50ms（不足则稍等，避免过碎的前向调用） */
        private const val MIN_CHUNK_SAMPLES = 800
        /** 无新音频时的轮询间隔 */
        private const val IDLE_POLL_MS = 20L

        /** 是否启用 sherpa-onnx 流式降噪（GTCRN）：采集 → 降噪 → KWS */
        private const val DENOISE_ENABLED = true
        /** 降噪模型路径（assets 下）；加载失败自动降级为原始音频 */
        private const val DENOISE_MODEL = "sherpa_kws/gtcrn_simple.onnx"

        /** 服务运行实例（与 AutoClickerAccessibilityService.instance 同款模式），
         *  代点器借此刷新激活关键词、同步悬浮窗角标 */
        @Volatile
        var instance: VoiceWakeService? = null
            private set
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private var engine: SherpaKwsEngine? = null
    private var capture: VoiceAudioCapture? = null
    private var inferThread: Thread? = null
    /** 流式降噪；为 null 时直接把原始音频送 KWS */
    private var denoiser: OnlineSpeechDenoiser? = null

    @Volatile
    private var running = false

    /** 当前代点器按钮列表激活的模型关键词（如「确认二」） */
    @Volatile
    private var activeKeywords: Set<String> = emptySet()

    // 以下状态只在推理线程访问，无需加锁
    private val keywordLastHitAt = HashMap<String, Long>()
    private val burstTimes = HashMap<String, ArrayDeque<Long>>()
    private val blockedUntil = HashMap<String, Long>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DebugLog.syncFrom(this)
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!startForegroundWithType()) {
            // Android 14+ 在后台启动 microphone 前台服务会被系统拒绝，不弹崩溃：
            // 回主页（可见时由主页 onResume 补齐启动），符合系统约束
            DebugLog.i(TAG, "麦克风前台服务启动被拒（需在应用可见时开启）")
            try {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            } catch (_: Exception) {
            }
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            startListening()
        }
        // 麦克风服务被系统杀死后不自动重启（重启也必须在应用可见时由用户操作）
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        instance = null
        stopListening()
        // 主页刷新「语音唤醒」开关为关闭态
        sendBroadcast(Intent(ACTION_VOICE_STOPPED).setPackage(packageName))
        super.onDestroy()
    }

    // ==================== 启停 ====================

    private fun startListening() {
        if (!hasMicPermission()) {
            Toast.makeText(this, "未授权麦克风，语音唤醒无法开启", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        val eng = SherpaKwsEngine(this)
        if (!eng.loaded) {
            Toast.makeText(this, "语音模型加载失败：${eng.errorMessage}", Toast.LENGTH_LONG).show()
            eng.release()
            stopSelf()
            return
        }
        engine = eng

        // 降噪是增强项：模型缺失/初始化失败时降级为原始音频，不影响语音唤醒
        denoiser = if (DENOISE_ENABLED) loadDenoiser() else null

        val cap = VoiceAudioCapture(this).apply {
            listener = object : VoiceAudioCapture.Listener {
                // 音频焦点冲突（其他应用占用麦克风）只记日志，不弹窗打扰
                override fun onMicError(message: String) {
                    DebugLog.i(TAG, "麦克风异常：$message")
                }
            }
        }
        cap.start()
        capture = cap

        // 启动即收集一次关键词（打开开关前已保证非空，这里再校验兜底）
        collectActiveKeywords()
        if (activeKeywords.isEmpty()) {
            DebugLog.i(TAG, "启动时关键词为空，停止语音唤醒")
            Toast.makeText(this, "请先为代点器按钮配置语音命令词", Toast.LENGTH_SHORT).show()
            stopSelf()
            return
        }
        syncCalibratedThresholds()
        if (!eng.updateKeywords(activeKeywords)) {
            Toast.makeText(this, "语音关键词初始化失败", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }

        keywordLastHitAt.clear()
        burstTimes.clear()
        blockedUntil.clear()
        running = true
        inferThread = Thread(this::inferenceLoop, "VoiceInference").apply { start() }
        QuickClickService.instance?.setVoiceActive(true)
        DebugLog.i(TAG, "语音唤醒开始监听（关键词 ${activeKeywords.size} 个）")
    }

    private fun stopListening() {
        running = false
        inferThread?.let {
            it.interrupt()
            try {
                it.join(1000)
            } catch (_: InterruptedException) {
            }
        }
        inferThread = null
        capture?.stop()
        capture = null
        denoiser?.release()
        denoiser = null
        engine?.release()
        engine = null
        // 悬浮窗「语音已开」角标熄灭
        QuickClickService.instance?.setVoiceActive(false)
        DebugLog.i(TAG, "语音唤醒已停止并释放麦克风")
    }

    // ==================== 关键词刷新（主线程） ====================

    /**
     * 代点器按钮增删改 / 脚本加载后由 [QuickClickService] 调用：
     * 重新收集激活关键词并重建 sherpa 关键词流（模型会话不重建）。
     * 关键词被清空时自动停止语音服务。
     */
    fun refreshKeywords() {
        if (!running) return
        collectActiveKeywords()
        if (activeKeywords.isEmpty()) {
            DebugLog.i(TAG, "关键词已全部移除，停止语音唤醒")
            Toast.makeText(this, "语音命令词已全部移除，语音唤醒关闭", Toast.LENGTH_SHORT).show()
            stopSelf()
            return
        }
        syncCalibratedThresholds()
        engine?.updateKeywords(activeKeywords)
    }

    /** 校准阈值优先于词池内置阈值，建立关键词流前同步一次 */
    private fun syncCalibratedThresholds() {
        SherpaKeywordText.calibratedThresholds = VoiceCalibrationStore.thresholds(this)
    }

    private fun collectActiveKeywords() {
        val words = QuickClickService.instance?.currentVoiceKeywords()?.toSet() ?: emptySet()
        activeKeywords = words
    }

    // ==================== 推理循环（后台线程） ====================

    private fun inferenceLoop() {
        val eng = engine ?: return
        val cap = capture ?: return
        val ring = cap.ringCapacity

        // 从当前写入位置开始增量消费，保证不重复、不丢帧
        var lastPos = cap.position

        while (running && !Thread.interrupted()) {
            try {
                val cur = cap.position
                var count = (cur - lastPos + ring) % ring
                if (count < MIN_CHUNK_SAMPLES) {
                    Thread.sleep(IDLE_POLL_MS)
                    continue
                }
                // 推理落后过多（>1.5s）时丢弃旧音频，只保留最近一段，避免延迟越滚越大
                if (count > ring / 2) {
                    lastPos = (cur - ring / 2 + ring) % ring
                    count = ring / 2
                }
                val shorts = cap.readFrom(lastPos, count)
                lastPos = cur
                if (shorts.isEmpty()) {
                    Thread.sleep(IDLE_POLL_MS)
                    continue
                }

                val samples = FloatArray(shorts.size) { shorts[it] / 32768.0f }
                // 采集 → 降噪 → KWS；首个分块可能因流式延迟为空，此时跳过本次推理
                val input = denoise(samples)
                if (input.isEmpty()) continue
                val hit = eng.accept(input)
                if (!hit.isNullOrBlank()) {
                    val now = System.currentTimeMillis()
                    if (passBusinessGuard(hit, now)) {
                        // 命令词内容只在 debug 构建输出
                        DebugLog.i(TAG, "命中命令词：$hit")
                        mainHandler.post { dispatchKeyword(hit) }
                    }
                }
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                android.util.Log.e(TAG, "推理循环异常", e)
            }
        }
    }

    /** 加载 GTCRN 流式降噪；失败返回 null，语音唤醒自动使用原始音频 */
    private fun loadDenoiser(): OnlineSpeechDenoiser? {
        return try {
            val config = OnlineSpeechDenoiserConfig(
                model = OfflineSpeechDenoiserModelConfig(
                    gtcrn = OfflineSpeechDenoiserGtcrnModelConfig(model = DENOISE_MODEL),
                ),
            )
            OnlineSpeechDenoiser(assets, config).also {
                DebugLog.i(TAG, "降噪已启用：采样率=${it.sampleRate} 帧移=${it.frameShiftInSamples}")
            }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "降噪引擎初始化失败，使用原始音频：${e.message}")
            null
        }
    }

    /**
     * 流式降噪：输入最近一段 PCM，输出可送 KWS 的样本。
     * 降噪异常时释放引擎并永久降级为原始音频，避免每帧重复报错。
     */
    private fun denoise(samples: FloatArray): FloatArray {
        val d = denoiser ?: return samples
        return try {
            d.run(samples, VoiceAudioCapture.SAMPLE_RATE).samples
        } catch (e: Exception) {
            android.util.Log.w(TAG, "降噪处理失败，改用原始音频：${e.message}")
            runCatching { d.release() }
            denoiser = null
            samples
        }
    }

    /**
     * 业务级过滤（引擎内部已有声学阈值/连续帧判定，这里只管防抖）：
     * 1) 同一关键词 2 秒冷却；2) 同一关键词 3 秒内 3 次 → 封锁 5 秒。
     * 只在推理线程调用。
     */
    private fun passBusinessGuard(word: String, now: Long): Boolean {
        if (now < (blockedUntil[word] ?: 0L)) return false

        // 爆发封锁：按引擎实际命中频率统计（含被冷却拦截的重复命中），
        // 3 秒内同一词命中 3 次即封锁 5 秒，用于压住引擎侧短时高频误报。
        val times = burstTimes.getOrPut(word) { ArrayDeque() }
        while (times.isNotEmpty() && now - times.first() > BURST_WINDOW_MS) times.removeFirst()
        times.addLast(now)
        if (times.size >= BURST_LIMIT) {
            blockedUntil[word] = now + BURST_BLOCK_MS
            times.clear()
            DebugLog.i(TAG, "同一命令词短时命中过多，封锁 ${BURST_BLOCK_MS / 1000}s")
            return false
        }

        // 业务冷却：同一词 2 秒内不重复触发
        if (now - (keywordLastHitAt[word] ?: 0L) < KEYWORD_COOLDOWN_MS) return false
        keywordLastHitAt[word] = now
        return true
    }

    /** 分发到代点器现有执行链路（主线程） */
    private fun dispatchKeyword(word: String) {
        if (!running) return
        val quick = QuickClickService.instance
        if (quick == null) {
            DebugLog.i(TAG, "代点器悬浮窗未运行，语音命中被忽略")
            return
        }
        quick.onVoiceKeywordHit(word)
    }

    // ==================== 前台服务通知 ====================

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /** @return false 表示系统拒绝启动 microphone 类型前台服务（后台受限） */
    private fun startForegroundWithType(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "语音唤醒", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, VoiceWakeService::class.java).apply { action = ACTION_STOP }
        val pendingStop = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("语音唤醒监听中")
                .setContentText("说出命令词即可触发代点器按钮")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止语音唤醒", pendingStop)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("语音唤醒监听中")
                .setContentText("说出命令词即可触发代点器按钮")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止语音唤醒", pendingStop)
                .build()
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            android.util.Log.e(TAG, "startForeground(microphone) 失败", e)
            false
        }
    }
}
