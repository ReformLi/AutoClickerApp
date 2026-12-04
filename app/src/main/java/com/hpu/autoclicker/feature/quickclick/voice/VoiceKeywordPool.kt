package com.hpu.autoclicker.feature.quickclick.voice

/**
 * 语音基础词池（固定 10 个）。
 *
 * 每个基础词最多绑定 [MAX_VOICE_BUTTONS_PER_WORD] 个语音按钮，编号 1/2/3 由系统自动分配，
 * 用户不手填后缀。编号与模型关键词的对应关系（见 [modelKeywords]）：
 * - 编号 1 注册 `X` 与 `X一`
 * - 编号 2 注册 `X二`
 * - 编号 3 注册 `X三`
 *
 * 另外，同一基础词中编号最小的按钮（见 [baseWordOwners]）额外拥有不带后缀的基础词，
 * 避免出现「①② 删掉①，剩下②再说『X』永远不触发」的情况。
 *
 * 词池顺序同时是候选列表「命中次数相同」时的兜底排序。
 */
object VoiceKeywordPool {

    /** 10 个基础词（顺序即候选列表的默认展示顺序） */
    val words: List<String> = listOf(
        "确认", "返回", "跳过", "下一步", "上一步",
        "关闭", "继续", "暂停", "上滑", "下滑",
    )

    /** 单个基础词最多支持的语音按钮数 */
    const val MAX_VOICE_BUTTONS_PER_WORD = 3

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

    /** 某编号实际注册到模型的全部关键词 */
    fun modelKeywords(word: String, index: Int): List<String> = when (index) {
        1 -> listOf(word, word + suffix(1))
        2 -> listOf(word + suffix(2))
        3 -> listOf(word + suffix(3))
        else -> emptyList()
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

    /** 模型判定「完整支持某基础词」需要具备的全部关键词（1~3 号变体） */
    fun allModelKeywords(word: String): List<String> =
        (1..MAX_VOICE_BUTTONS_PER_WORD).flatMap { modelKeywords(word, it) }.distinct()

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
}
