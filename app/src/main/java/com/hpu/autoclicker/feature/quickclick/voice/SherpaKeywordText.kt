package com.hpu.autoclicker.feature.quickclick.voice

/**
 * sherpa-onnx 中文 KWS 关键词文本（拼音 token → 展示词）。
 *
 * 该模型（sherpa-onnx-kws-zipformer-wenetspeech-3.3M）的建模单元是「声母 + 韵母」，
 * 因此每个关键词必须写成 tokens.txt 里的拼音 token 序列，再加 `@展示词`，例如：
 * `q uè r èn @确认`。这不是自定义训练，而是开放词汇唤醒词的固定输入格式。
 *
 * 映射与 [VoiceKeywordPool] 的「基础词 + 编号变体」严格对应：
 * - 基础词：确认 / 返回 / 跳过 / 下一步 / 上一步 / 关闭 / 继续 / 暂停 / 上滑 / 下滑
 * - 变体后缀：一 → `y ī`、二 → `èr`、三 → `s ān`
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
     * 模型关键词（如「确认二」）→ keywords 行（如 `q uè r èn èr @确认二`）。
     * 单字词只生成本身，不生成编号变体；单字词与「点击」追加 `#阈值` 覆盖全局阈值。
     */
    private val entries: Map<String, String> = LinkedHashMap<String, String>().apply {
        for ((word, tokens) in baseTokens) {
            val threshold = VoiceKeywordPool.thresholdOverride(word)
                ?.let { " #$it" }
                .orEmpty()
            put(word, "$tokens @$word$threshold")
            if (word in VoiceKeywordPool.SINGLE_CHAR_WORDS) continue
            for ((suffix, suffixToken) in suffixTokens) {
                put("$word$suffix", "$tokens $suffixToken @$word$suffix$threshold")
            }
        }
    }

    /** 全部模型关键词（10 基础词 × 4 变体 + 「点击」× 4 变体 + 3 个单字词，共 47 个） */
    val allKeywords: Set<String> get() = entries.keys

    /**
     * 把激活关键词列表拼成 sherpa-onnx 的 keywords 字符串。
     * sherpa 要求多条关键词用 `/` 分隔（等价于 keywords.txt 的多行）。
     */
    fun buildKeywordsText(keywords: Collection<String>): String =
        keywords.mapNotNull { entries[it] }.distinct().joinToString("/")
}
