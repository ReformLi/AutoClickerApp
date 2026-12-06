package com.hpu.autoclicker.feature.quickclick.voice

/**
 * 语音基础词池（10 个多音节词 + 3 个单字词 + 「点击」）。
 *
 * 普通词最多绑定 [MAX_VOICE_BUTTONS_PER_WORD] 个语音按钮，编号 1/2/3 由系统自动分配，
 * 用户不手填后缀。编号与模型关键词的对应关系（见 [modelKeywords]）：
 * - 编号 1 注册 `X` 与 `X一`
 * - 编号 2 注册 `X二`
 * - 编号 3 注册 `X三`
 *
 * 单字词（[SINGLE_CHAR_WORDS]）是日常高频字，为避免误触发：只允许 1 个按钮、编号固定 1、
 * 不生成 `X一/X二/X三` 变体，并在关键词上使用更高阈值。
 *
 * 另外，同一基础词中编号最小的按钮（见 [baseWordOwners]）额外拥有不带后缀的基础词，
 * 避免出现「①② 删掉①，剩下②再说『X』永远不触发」的情况。
 *
 * 词池顺序同时是候选列表「命中次数相同」时的兜底排序。
 */
object VoiceKeywordPool {

    /** 全部基础词（顺序即候选列表的默认展示顺序） */
    val words: List<String> = listOf(
        "确认", "返回", "跳过", "下一步", "上一步",
        "关闭", "继续", "暂停", "上滑", "下滑",
        "上", "下", "点", "点击",
    )

    /** 单字词：只允许 1 个按钮使用，不参与编号分配，不生成编号变体 */
    val SINGLE_CHAR_WORDS: Set<String> = setOf("上", "下", "点")

    /** 单字词的关键词阈值（高于全局 0.25，避免日常用语误触发，同时保证清晰说出时可触发） */
    const val SINGLE_CHAR_THRESHOLD = 0.45f

    /** 「点击」的关键词阈值（高于全局 0.25，但低于单字词的误触发风险） */
    const val CLICK_WORD_THRESHOLD = 0.35f

    /** 「点击」是唯一带特殊阈值的普通词 */
    private const val CLICK_WORD = "点击"

    /** 普通基础词最多支持的语音按钮数 */
    const val MAX_VOICE_BUTTONS_PER_WORD = 3

    /** 是否为单字词（上/下/点） */
    fun isSingleChar(word: String): Boolean = word in SINGLE_CHAR_WORDS

    /** 该基础词最多支持的语音按钮数：单字词 1，其余 3 */
    fun maxButtons(word: String): Int =
        if (isSingleChar(word)) 1 else MAX_VOICE_BUTTONS_PER_WORD

    /** 编号角标：①②③ */
    private val badges = arrayOf("①", "②", "③")

    fun isWord(word: String): Boolean = word in words

    /** 编号 → 角标字符（非法编号返回空串） */
    fun badge(index: Int): String = badges.getOrElse(index - 1) { "" }

    /** 编号 → 中文数字后缀（用于拼模型关键词） */
    private fun suffix(index: Int): String = when (index) {
        1 -> "一"
        2 -> "二"
        3 -> "三"
        else -> ""
    }

    /** 某编号实际注册到模型的全部关键词（单字词只有编号 1，且无变体） */
    fun modelKeywords(word: String, index: Int): List<String> = when {
        word in SINGLE_CHAR_WORDS -> if (index == 1) listOf(word) else emptyList()
        index == 1 -> listOf(word, word + suffix(1))
        index == 2 -> listOf(word + suffix(2))
        index == 3 -> listOf(word + suffix(3))
        else -> emptyList()
    }

    /** 该基础词的关键词阈值覆盖；null 表示走引擎的全局默认阈值 */
    fun thresholdOverride(word: String): Float? = when (word) {
        in SINGLE_CHAR_WORDS -> SINGLE_CHAR_THRESHOLD
        CLICK_WORD -> CLICK_WORD_THRESHOLD
        else -> null
    }

    /**
     * 每个基础词的「基础词拥有者」编号：同词中编号最小的按钮。
     * 只有拥有者额外注册不带后缀的基础词，保证同词只有一个按钮时（哪怕编号是②/③），
     * 直接说基础词也能触发；多个按钮时基础词仍只归编号最小的那个，不会撞词。
     */
    fun baseWordOwners(entries: Collection<Pair<String, Int>>): Map<String, Int> {
        val owners = HashMap<String, Int>()
        for ((word, index) in entries) {
            if (index !in 1..MAX_VOICE_BUTTONS_PER_WORD) continue
            val current = owners[word]
            if (current == null || index < current) owners[word] = index
        }
        return owners
    }

    /**
     * 某按钮实际注册到模型、需要响应的关键词。
     * @param baseOwnerIndex 该基础词的拥有者编号（见 [baseWordOwners]）
     */
    fun registeredKeywords(word: String, index: Int, baseOwnerIndex: Int?): List<String> {
        val keywords = modelKeywords(word, index)
        return if (index == baseOwnerIndex) (keywords + word).distinct() else keywords
    }

    /** 模型判定「完整支持某基础词」需要具备的全部关键词（单字词只有本身） */
    fun allModelKeywords(word: String): List<String> =
        if (word in SINGLE_CHAR_WORDS) {
            listOf(word)
        } else {
            (1..MAX_VOICE_BUTTONS_PER_WORD).flatMap { modelKeywords(word, it) }.distinct()
        }

    /**
     * 自动分配编号：同基础词已用编号的最大号 + 1。
     * 删除中间编号留下空档（如 {1,3}）时，最大号 + 1 会超出 3，此时回落到最小空闲编号；
     * 即删除后旧号可复用，保证「还有空位就能新建」。
     *
     * @param usedByOthers 其他按钮在该基础词上已占用的编号
     */
    fun nextIndex(usedByOthers: Collection<Int>): Int {
        val valid = usedByOthers.filter { it in 1..MAX_VOICE_BUTTONS_PER_WORD }.toSet()
        val maxPlusOne = (valid.maxOrNull() ?: 0) + 1
        if (maxPlusOne <= MAX_VOICE_BUTTONS_PER_WORD) return maxPlusOne
        return (1..MAX_VOICE_BUTTONS_PER_WORD).first { it !in valid }
    }

    /** 按基础词分配编号：单字词固定 1，普通词走 [nextIndex] */
    fun nextIndex(word: String, usedByOthers: Collection<Int>): Int =
        if (word in SINGLE_CHAR_WORDS) 1 else nextIndex(usedByOthers)
}
