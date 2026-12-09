package com.hpu.autoclicker.feature.quickclick.voice

import android.content.Context
import com.hpu.autoclicker.core.util.DebugLog
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/**
 * sherpa-onnx 开放词汇关键词唤醒（KWS）封装。
 *
 * 替换原 onnx-wakeword 封装：模型与推理运行时全部由 sherpa-onnx 提供
 * （`com.k2fsa.sherpa.onnx` + `libsherpa-onnx-jni.so` + 自带 ONNX Runtime），
 * 14 基础词（10 个多音节词 + 「点击」 + 3 个单字词）共 47 个关键词**无需训练**即可直接使用。
 *
 * 关键词热更新：sherpa 的关键词在「创建流」时确定，因此 [updateKeywords] 会用
 * 新的关键词字符串重建 [OnlineStream]，引擎本体（模型会话）不重建，与业务层的
 * volatile 激活集刷新配合即可。
 *
 * 采样要求：16kHz / 单声道 / PCM 16bit；每次喂入 [FloatArray]（[-1, 1]），
 * 由 [accept] 完成 acceptWaveform → decode → 读取结果 → 命中后 reset 的循环。
 */
class SherpaKwsEngine(private val context: Context) {

    companion object {
        private const val TAG = "SherpaKws"

        /** 资源目录（app/src/main/assets/） */
        private const val MODEL_DIR = "sherpa_kws"
        private const val ENCODER = "$MODEL_DIR/encoder.int8.onnx"
        private const val DECODER = "$MODEL_DIR/decoder.int8.onnx"
        private const val JOINER = "$MODEL_DIR/joiner.int8.onnx"
        private const val TOKENS = "$MODEL_DIR/tokens.txt"
        private const val KEYWORDS_FILE = "$MODEL_DIR/keywords.txt"

        const val SAMPLE_RATE = 16000

        /** 关键词命中阈值：越低越灵敏、误触发越多（与官方示例默认值一致） */
        private const val KEYWORDS_THRESHOLD = 0.25f
        private const val KEYWORDS_SCORE = 1.5f
        private const val NUM_TRAILING_BLANKS = 2
    }

    private var spotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null
    private var currentKeywordsText: String = ""

    var loaded = false
        private set

    var errorMessage: String? = null
        private set

    init {
        try {
            val config = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = ENCODER,
                        decoder = DECODER,
                        joiner = JOINER,
                    ),
                    tokens = TOKENS,
                    numThreads = 1,
                    provider = "cpu",
                    modelType = "zipformer2",
                ),
                keywordsFile = KEYWORDS_FILE,
                keywordsScore = KEYWORDS_SCORE,
                keywordsThreshold = KEYWORDS_THRESHOLD,
                numTrailingBlanks = NUM_TRAILING_BLANKS,
            )
            spotter = KeywordSpotter(assetManager = context.assets, config = config)
            loaded = true
            DebugLog.i(TAG, "sherpa-onnx KWS 引擎加载成功")
        } catch (e: Throwable) {
            // 模型缺失 / ABI 不匹配 / JNI 加载失败都在这里暴露
            android.util.Log.e(TAG, "sherpa-onnx KWS 引擎加载失败", e)
            errorMessage = e.message ?: e.javaClass.simpleName
            loaded = false
            release()
        }
    }

    /**
     * 设置当前激活关键词并（按需）重建流。
     * @param keywords 模型关键词集合，如「确认」「确认二」
     * @return 是否已成功建立可用的流
     */
    @Synchronized
    fun updateKeywords(keywords: Collection<String>): Boolean {
        val s = spotter ?: return false
        val text = SherpaKeywordText.buildKeywordsText(keywords)
        if (text.isEmpty()) {
            stream?.let { runCatching { it.release() } }
            stream = null
            currentKeywordsText = ""
            return false
        }
        if (text == currentKeywordsText && stream != null) return true

        stream?.let { runCatching { it.release() } }
        stream = null
        return try {
            val newStream = s.createStream(text)
            stream = newStream
            currentKeywordsText = text
            DebugLog.i(TAG, "关键词流已更新（${keywords.size} 个）")
            true
        } catch (e: Throwable) {
            android.util.Log.e(TAG, "创建关键词流失败", e)
            currentKeywordsText = ""
            false
        }
    }

    /**
     * 喂入一段 16kHz 单声道 PCM（[-1,1]），返回本次命中的模型关键词（未命中为 null）。
     * 命中后会立即 reset 流，避免同一次发声被重复识别。
     */
    @Synchronized
    fun accept(samples: FloatArray): String? {
        val s = spotter ?: return null
        val st = stream ?: return null
        if (samples.isEmpty()) return null

        st.acceptWaveform(samples, sampleRate = SAMPLE_RATE)
        var hit: String? = null
        while (s.isReady(st)) {
            s.decode(st)
            val keyword = s.getResult(st).keyword
            if (keyword.isNotBlank()) {
                hit = keyword
                resetAfterHit(s, st)
                break
            }
        }
        return hit
    }

    /**
     * 校准专用入口：只用单个关键词重建流，并指定触发阈值。
     *
     * sherpa 不暴露逐词匹配分数，校准只能「换阈值 → 统计命中率」反推，
     * 每一轮/每一次尝试都从这里拿到一条干净的流。
     */
    @Synchronized
    fun startCalibration(keyword: String, threshold: Float): Boolean {
        val s = spotter ?: return false
        val line = SherpaKeywordText.buildCalibrationLine(keyword, threshold) ?: return false
        stream?.let { runCatching { it.release() } }
        stream = null
        return try {
            stream = s.createStream(line)
            currentKeywordsText = line
            true
        } catch (e: Throwable) {
            android.util.Log.e(TAG, "创建校准关键词流失败", e)
            currentKeywordsText = ""
            false
        }
    }

    /**
     * 命中后重置流。静态 keywords.txt 已清空，引擎认识的词全部来自运行时关键词串，
     * 若只 reset，部分运行时会丢掉运行时词集（曾出现「每个词只能触发一次」），
     * 因此优先按当前关键词文本重建；重建失败才退回官方 reset。
     */
    private fun resetAfterHit(s: KeywordSpotter, st: OnlineStream) {
        val text = currentKeywordsText
        val fresh = if (text.isEmpty()) null else runCatching { s.createStream(text) }.getOrNull()
        if (fresh != null) {
            runCatching { st.release() }
            stream = fresh
        } else {
            s.reset(st)
        }
    }

    @Synchronized
    fun release() {
        stream?.let { runCatching { it.release() } }
        stream = null
        spotter?.let { runCatching { it.release() } }
        spotter = null
        currentKeywordsText = ""
        loaded = false
    }
}
