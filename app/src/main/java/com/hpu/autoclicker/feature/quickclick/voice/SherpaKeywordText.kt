package com.hpu.autoclicker.feature.quickclick.voice

import java.util.Locale

/**
 * sherpa-onnx 中文 KWS 关键词文本（拼音 token → 展示词）。
 *
 * 该模型（sherpa-onnx-kws-zipformer-wenetspeech-3.3M）的建模单元是「声母 + 韵母」，
 * 因此每个关键词必须写成 tokens.txt 里的拼音 token 序列，再加 `@展示词`，例如：
 * `q uè r èn @确认`。这不是自定义训练，而是开放词汇唤醒词的固定输入格式。
 *
 * 阈值优先级：校准值（[calibratedThresholds]）> 词池内置阈值（[VoiceKeywordPool.thresholdOverride]）> 全局默认。
 * 生成结果形如 `q uè r èn @确认 #0.18`。
 */
object SherpaKeywordText {

    /** 基础词 → 拼音 token 串（顺序与 VoiceKeywordPool.words 一致） */
    private val baseTokens = linkedMapOf(
        "确认" to "q uè r èn",
        "返回" to "f ǎn h uí",
        "跳过" to "t iào g uò",
        "下一步" to "x ià y ī b ù",
        "上一步" to "sh àng y ī b ù",
        "关闭" to "g uān b ì",
        "继续" to "j ì x ù",
        "暂停" to "z àn t íng",
        "上滑" to "sh àng h uá",
        "下滑" to "x ià h uá",
        "上" to "sh àng",
        "下" to "x ià",
        "点" to "d iǎn",
        "点击" to "d iǎn j ī",
    )

    /** 编号变体后缀 → 拼音 token */
    private val suffixTokens = linkedMapOf(
        "一" to "y ī",
        "二" to "èr",
        "三" to "s ān",
    )

    /**
     * 模型关键词（如「确认二」）→ `tokens @展示词`（不含阈值）。
     * 阈值在生成时按「校准 > 词池 > 全局」动态追加，避免写死。
     */
    private val rawLines: Map<String, String> = LinkedHashMap<String, String>().apply {
        for ((word, tokens) in baseTokens) {
            put(word, "$tokens @$word")
            if (word in VoiceKeywordPool.SINGLE_CHAR_WORDS) continue
            for ((suffix, suffixToken) in suffixTokens) {
                put("$word$suffix", "$tokens $suffixToken @$word$suffix")
            }
        }
    }

    /**
     * 录音校准得到的逐词阈值（基础词 → 阈值）。
     *
     * sherpa 的 JNI 不暴露逐词匹配分数，只能用命中率搜索反推，结果由
     * [VoiceCalibrationStore] 持久化；语音服务在建立关键词流之前同步到此处。
     */
    @Volatile
    var calibratedThresholds: Map<String, Float> = emptyMap()

    /** 全部模型关键词（10 基础词 × 4 变体 + 「点击」× 4 变体 + 3 个单字词，共 47 个） */
    val allKeywords: Set<String> get() = rawLines.keys

    /** 关键词 → 基础词（去掉编号后缀）；未知返回 null */
    private fun baseWordOf(keyword: String): String? {
        if (baseTokens.containsKey(keyword)) return keyword
        val last = keyword.lastOrNull()?.toString() ?: return null
        if (!suffixTokens.containsKey(last)) return null
        val base = keyword.dropLast(1)
        return if (baseTokens.containsKey(base)) base else null
    }

    private fun formatThreshold(value: Float): String = String.format(Locale.US, "%.2f", value)

    private fun lineFor(keyword: String): String? {
        val raw = rawLines[keyword] ?: return null
        val base = baseWordOf(keyword) ?: return raw
        val threshold = calibratedThresholds[base] ?: VoiceKeywordPool.thresholdOverride(base)
        return if (threshold != null) "$raw #${formatThreshold(threshold)}" else raw
    }

    /**
     * 把激活关键词列表拼成 sherpa-onnx 的 keywords 字符串。
     * sherpa 要求多条关键词用 `/` 分隔（等价于 keywords.txt 的多行）。
     */
    fun buildKeywordsText(keywords: Collection<String>): String =
        keywords.mapNotNull { lineFor(it) }.distinct().joinToString("/")

    /**
     * 校准专用：单个模型关键词 + 指定阈值的 keywords 行。
     * 只用于「换阈值统计命中率」，不影响正常关键词生成。
     */
    fun buildCalibrationLine(keyword: String, threshold: Float): String? =
        rawLines[keyword]?.let { "$it #${formatThreshold(threshold)}" }
}
