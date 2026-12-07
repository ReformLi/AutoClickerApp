package com.hpu.autoclicker.feature.quickclick

import android.content.Context
import android.text.InputFilter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import com.hpu.autoclicker.core.components.AppBadge
import com.hpu.autoclicker.core.components.AppBadgeTone
import com.hpu.autoclicker.core.components.AppButton
import com.hpu.autoclicker.core.components.AppButtonVariant
import com.hpu.autoclicker.core.components.AppCard
import com.hpu.autoclicker.core.components.AppCheckboxRow
import com.hpu.autoclicker.core.components.AppCaption
import com.hpu.autoclicker.core.components.AppFieldLabel
import com.hpu.autoclicker.core.components.AppScriptList
import com.hpu.autoclicker.core.components.AppSectionTitle
import com.hpu.autoclicker.core.components.AppSegmentedControl
import com.hpu.autoclicker.core.components.AppTextField
import com.hpu.autoclicker.core.theme.Dimens
import com.hpu.autoclicker.feature.quickclick.voice.VoiceCalibrationSession
import com.hpu.autoclicker.feature.quickclick.voice.VoiceCalibrationStore
import com.hpu.autoclicker.feature.quickclick.voice.VoiceKeywordPool
import java.util.Locale

/**
 * 代点器（快捷点击）的两个服务内弹框（原 dialog_quick_click_config.xml / dialog_script_manager.xml）。
 * 经 AlertDialog.setView(ComposeView) 挂载，取值改为读写状态对象。
 *
 * UI 美化（阶段三）：全部走通用组件 + token；输入框用 AppTextField
 * （保留原生 EditText 内核，保证 overlay 内软键盘可弹）。
 */

// ==================== 新建快捷按钮（dialog_quick_click_config.xml） ====================

/** 新建快捷按钮表单状态（替代原来对 EditText / CheckBox 的 findViewById 取值） */
@Stable
class QuickConfigFormState {
    var name by mutableStateOf("")
    var targetText by mutableStateOf("")

    // ===== 坐标点击相关 =====
    /** 当前识别方式：TYPE_TEXT / TYPE_IMAGE / TYPE_COORD */
    var type by mutableStateOf(QuickClickConfig.TYPE_TEXT)
    var coordXText by mutableStateOf("")            // 坐标点击 X（屏幕像素）
    var coordYText by mutableStateOf("")            // 坐标点击 Y（屏幕像素）

    // ===== 图像识别相关 =====
    var imageFileName by mutableStateOf("")          // 已选/已截模板图文件名
    var imageRegionRect by mutableStateOf("")        // 截图捕获时的框选区域 "l,t,r,b"（屏幕像素）
    var thresholdText by mutableStateOf("0.80")     // 相似度阈值
    var scaleText by mutableStateOf("2")            // 降采样倍率
    var regionFull by mutableStateOf(true)          // true=全屏匹配，false=仅上次框选区域
    var grayMode by mutableStateOf(true)            // 灰度匹配
    var retryText by mutableStateOf("1")            // 重试次数
    var retryDelayText by mutableStateOf("300")     // 重试间隔 ms
    var showAdvanced by mutableStateOf(false)       // 高级设置展开

    // ===== 动作相关（识别坐标之后怎么执行）=====
    var actionType by mutableStateOf(QuickClickConfig.ACTION_CLICK)
    var doubleClickIntervalText by mutableStateOf("150")   // 双击间隔 ms
    var longPressDurationText by mutableStateOf("800")     // 长按时长 ms
    var swipeDirection by mutableStateOf(QuickClickConfig.SWIPE_UP)
    var swipeDistanceText by mutableStateOf("300")         // 滑动距离 px
    var swipeDurationText by mutableStateOf("300")         // 滑动时长 ms
    var randomOffsetEnabled by mutableStateOf(true)        // 随机坐标偏移
    var randomOffsetRadiusText by mutableStateOf("5")      // 偏移半径 px

    // ===== 语音唤醒（可选）=====
    /** 单按钮语音开关：开启后用语音命令词作为按钮名称 */
    var voiceSwitchOn by mutableStateOf(false)
    var voiceWord by mutableStateOf("")                    // 已选基础词（10 词池之一，空 = 未配置）
    var voiceIndex by mutableStateOf(0)                    // 编号 1~3（自动分配），0 = 未配置
    var showVoiceCandidates by mutableStateOf(false)       // 候选列表是否展开

    /** 表单图像参数是否合法（供保存前校验） */
    fun thresholdOrDefault(): Float = thresholdText.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.80f
    fun scaleOrDefault(): Int = scaleText.toIntOrNull()?.coerceIn(1, 4) ?: 2
    fun retryOrDefault(): Int = retryText.toIntOrNull()?.coerceAtLeast(0) ?: 1
    fun retryDelayOrDefault(): Long = retryDelayText.toLongOrNull()?.coerceAtLeast(0) ?: 300L

    /** 动作参数统一夹到合法区间，空值/非法值回落到默认值（供保存前校验） */
    fun doubleClickIntervalOrDefault(): Long = doubleClickIntervalText.toLongOrNull()
        ?.coerceIn(QuickClickConfig.MIN_DOUBLE_INTERVAL, QuickClickConfig.MAX_DOUBLE_INTERVAL)
        ?: 150L

    fun longPressDurationOrDefault(): Long = longPressDurationText.toLongOrNull()
        ?.coerceIn(QuickClickConfig.MIN_LONG_PRESS, QuickClickConfig.MAX_LONG_PRESS)
        ?: 800L

    fun swipeDistanceOrDefault(maxDistance: Int): Int = swipeDistanceText.toIntOrNull()
        ?.coerceIn(QuickClickConfig.MIN_SWIPE_DISTANCE, maxDistance)
        ?: 300.coerceIn(QuickClickConfig.MIN_SWIPE_DISTANCE, maxDistance)

    fun swipeDurationOrDefault(): Long = swipeDurationText.toLongOrNull()
        ?.coerceIn(QuickClickConfig.MIN_SWIPE_DURATION, QuickClickConfig.MAX_SWIPE_DURATION)
        ?: 300L

    fun randomOffsetRadiusOrDefault(): Int = randomOffsetRadiusText.toIntOrNull()
        ?.coerceIn(0, QuickClickConfig.MAX_RANDOM_RADIUS)
        ?: 5

    /** 输入超过上限（保存时会截断，需提示用户） */
    fun longPressExceedsLimit(): Boolean =
        (longPressDurationText.toLongOrNull() ?: 0L) > QuickClickConfig.MAX_LONG_PRESS

    fun swipeDistanceExceedsLimit(maxDistance: Int): Boolean =
        (swipeDistanceText.toIntOrNull() ?: 0) > maxDistance
}

/** 候选词快照：基础词 + 其他按钮已占用的语音按钮数 + 模型是否支持 + 历史创建次数（仅排序用） */
data class VoiceCandidateUi(
    val word: String,
    val usedCount: Int,
    val supported: Boolean,
    val createCount: Int,
)

/**
 * 新建快捷按钮弹框的正文 —— 外框（标题 / 分隔线 / 底部按钮）由
 * [com.hpu.autoclicker.core.components.AppDialogPanel] 统一提供，这里只放表单内容。
 */
@Composable
fun QuickConfigDialogContent(
    state: QuickConfigFormState,
    nameFilter: (String) -> String = { it },
    onCaptureScreenshot: () -> Unit = {},
    onPickFromGallery: () -> Unit = {},
    onPickCoordinate: () -> Unit = {},
    screenshotSupported: Boolean = true,
    screenWidth: Int = 0,
    screenHeight: Int = 0,
    /** 语音唤醒总开关是否开启：关闭时不展示语音命令词区块 */
    voiceEnabled: Boolean = true,
    voiceCandidates: List<VoiceCandidateUi> = emptyList(),
    onPickVoice: (String) -> Unit = {},
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        // 按钮名称可选；右侧语音开关开启后用语音命令词作为按钮名称
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppFieldLabel(
                // 选中语音命令词后，名称由命令词充当
                text = if (state.voiceWord.isNotEmpty()) "按钮名称（语音）" else "按钮名称",
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = state.voiceSwitchOn,
                onCheckedChange = { on ->
                    state.voiceSwitchOn = on
                    state.showVoiceCandidates = false
                    if (!on) {
                        state.voiceWord = ""
                        state.voiceIndex = 0
                    }
                },
                // 语音唤醒总开关关闭时置灰不可点击
                enabled = voiceEnabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                    uncheckedThumbColor = MaterialTheme.colorScheme.outline,
                    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                    uncheckedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                ),
            )
        }
        if (state.voiceSwitchOn) {
            // 名称输入框替换为语音命令词选择区；选中词即作为按钮名称
            VoiceKeywordSection(
                state = state,
                candidates = voiceCandidates,
                onPickVoice = onPickVoice,
            )
        } else {
            AppTextField(
                value = state.name,
                onValueChange = { state.name = nameFilter(it) },
                modifier = Modifier.padding(top = Dimens.fieldGap),
                hint = "默认为“按钮N”",
                inputFilter = QuickNameInputFilter,
            )
        }

        // 识别方式：分段单选，与主页「连点器 / 代点器」同款控件
        AppFieldLabel(text = "识别方式", modifier = Modifier.padding(top = Dimens.space16))
        AppSegmentedControl(
            options = listOf("文本", "图像", "坐标"),
            selectedIndex = actionTypeIndex(state.type),
            onSelect = { state.type = actionTypeByIndex(it) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Dimens.fieldGap),
        )
        AppCaption(
            text = actionTypeHint(state.type),
            modifier = Modifier.padding(top = Dimens.space4),
        )

        // 类型相关配置：装进带描边的卡片，与主页「分区 + 卡片」的层次一致
        when (state.type) {
            QuickClickConfig.TYPE_IMAGE -> ImageRecognitionSection(
                state = state,
                onCaptureScreenshot = onCaptureScreenshot,
                onPickFromGallery = onPickFromGallery,
                screenshotSupported = screenshotSupported,
            )
            QuickClickConfig.TYPE_COORD -> CoordinateSection(
                state = state,
                onPickCoordinate = onPickCoordinate,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
            )
            else -> TextMatchSection(state)
        }

        // 动作类型：拿到识别坐标之后执行哪种手势
        AppFieldLabel(text = "动作类型", modifier = Modifier.padding(top = Dimens.space16))
        AppSegmentedControl(
            options = ACTION_LABELS,
            selectedIndex = actionIndex(state.actionType),
            onSelect = { state.actionType = ACTION_TYPES[it] },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Dimens.fieldGap),
        )
        ActionSection(
            state = state,
            maxSwipeDistance = QuickClickConfig.maxSwipeDistance(screenWidth, screenHeight),
        )

    }
}

// ==================== 语音命令词 ====================

/**
 * 语音命令词区块：从固定 10 词池选择基础词，编号由系统自动分配；
 * 模型不支持的基础词置灰，高频日常用语给出易误触发警告（非阻断）。
 */
@Composable
private fun VoiceKeywordSection(
    state: QuickConfigFormState,
    candidates: List<VoiceCandidateUi>,
    onPickVoice: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val selected = state.voiceWord

    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Dimens.blockGap),
        border = BorderStroke(Dimens.strokeThin, scheme.outlineVariant),
    ) {
        // 单选下拉：未选显示占位文案，已选显示命令词；点击展开候选菜单
        val expanded = state.showVoiceCandidates
        val missing = selected.isEmpty()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 与输入框同高，避免误点「创建」时没注意到未选
                .heightIn(min = Dimens.fieldHeight)
                .clip(MaterialTheme.shapes.small)
                .border(
                    Dimens.strokeThin,
                    when {
                        missing -> scheme.error
                        expanded -> scheme.primary
                        else -> scheme.outlineVariant
                    },
                    MaterialTheme.shapes.small,
                )
                .clickable { state.showVoiceCandidates = !expanded }
                .padding(horizontal = Dimens.space12, vertical = Dimens.space8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (missing) "点击选择语音命令词" else selected,
                style = MaterialTheme.typography.bodyMedium,
                color = if (missing) scheme.error else scheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (expanded) "▴" else "▾",
                style = MaterialTheme.typography.labelMedium,
                color = if (missing) scheme.error else scheme.onSurfaceVariant,
            )
        }
        if (expanded) {
            // 按历史创建次数降序；次数相同按 10 词池原顺序（不做搜索框，不显示次数）
            val sorted = candidates.sortedWith(
                compareByDescending<VoiceCandidateUi> { it.createCount }
                    .thenBy { VoiceKeywordPool.words.indexOf(it.word) }
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Dimens.space4)
                    .clip(MaterialTheme.shapes.small)
                    .border(Dimens.strokeThin, scheme.outlineVariant, MaterialTheme.shapes.small),
            ) {
                sorted.forEach { item ->
                    VoiceCandidateRow(
                        item = item,
                        selected = item.word == selected,
                        selectedIndex = if (item.word == selected) state.voiceIndex else 0,
                        onClick = {
                            onPickVoice(item.word)
                            state.showVoiceCandidates = false
                        },
                    )
                }
            }
        }
        AppCaption(
            text = "普通词最多 ${VoiceKeywordPool.MAX_VOICE_BUTTONS_PER_WORD} 个语音按钮，单字词（上/下/点）仅支持 1 个；编号由系统自动分配，关闭上方语音开关可取消",
            modifier = Modifier.padding(top = Dimens.fieldGap),
        )
        // 选中命令词后展示其当前生效的触发阈值；校准入口统一在「脚本管理 → 录音校准」
        if (selected.isNotEmpty()) {
            AppCaption(
                text = thresholdSummary(LocalContext.current, selected),
                modifier = Modifier.padding(top = Dimens.fieldGap),
            )
        }
    }
}

/** 当前生效阈值：校准值 > 词池内置 > 全局默认（0.25） */
private fun thresholdSummary(context: Context, word: String): String {
    val calibrated = VoiceCalibrationStore.get(context, word)
    val pool = VoiceKeywordPool.thresholdOverride(word)
    return when {
        calibrated != null -> "触发阈值 ${thresholdText(calibrated)}（已校准）"
        pool != null -> "触发阈值 ${thresholdText(pool)}（词池默认）"
        else -> "触发阈值 0.25（全局默认）"
    }
}

/**
 * 录音校准弹框正文：按「选择语音命令词」的候选顺序列出全部命令词，
 * 每个词显示当前阈值，可单独校准 / 恢复默认。
 *
 * sherpa KWS 不暴露逐词匹配分数，只能用命中率搜索反推阈值，
 * 结果写入 [VoiceCalibrationStore]，关键词生成时优先使用。
 */
@Composable
fun VoiceCalibrationDialogContent(words: List<String>) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme

    var version by remember { mutableStateOf(0) }
    var activeWord by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var round by remember { mutableStateOf(0) }
    var threshold by remember { mutableStateOf(0f) }
    var tryIndex by remember { mutableStateOf(0) }
    var hits by remember { mutableStateOf(0) }
    var lastHit by remember { mutableStateOf<Boolean?>(null) }
    var result by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf<VoiceCalibrationSession?>(null) }

    val thresholds = remember(version) { VoiceCalibrationStore.thresholds(context) }

    fun stop() {
        session?.cancel()
        session = null
        running = false
        activeWord = null
    }

    fun start(word: String) {
        stop()
        activeWord = word
        error = null
        result = null
        lastHit = null
        hits = 0
        tryIndex = 0
        round = 0
        running = true
        @Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
        val s = VoiceCalibrationSession(context, word, object : VoiceCalibrationSession.Listener {
            override fun onRoundStart(roundIdx: Int, candidate: Float) {
                round = roundIdx
                threshold = candidate
                hits = 0
                lastHit = null
            }

            override fun onTry(roundIdx: Int, index: Int, total: Int) {
                tryIndex = index
            }

            override fun onTryResult(roundIdx: Int, hit: Boolean, hitCount: Int) {
                lastHit = hit
                hits = hitCount
            }

            override fun onFinished(candidate: Float) {
                running = false
                result = candidate
            }

            override fun onFailed(message: String) {
                running = false
                error = message
            }
        })
        session = s
        s.start()
    }

    DisposableEffect(Unit) {
        onDispose { session?.cancel() }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        AppCaption("用你自己的发音确定阈值：每个词说 5 次，命中 ≥ 80% 通过，最多 3 轮")
        HorizontalDivider(
            modifier = Modifier.padding(top = Dimens.space8),
            thickness = Dimens.divider,
            color = scheme.outlineVariant,
        )

        words.forEach { word ->
            val stored = thresholds[word]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Dimens.space4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = word,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stored?.let { "阈值 ${thresholdText(it)}" } ?: "默认",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (stored != null) scheme.primary else scheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = Dimens.space4),
                )
                CalibrationActionText(
                    label = "校准",
                    enabled = !running,
                    onClick = { start(word) },
                )
                if (stored != null) {
                    CalibrationActionText(
                        label = "恢复默认",
                        enabled = !running,
                        onClick = {
                            VoiceCalibrationStore.remove(context, word)
                            version++
                        },
                    )
                }
            }

            // 当前词的校准进度 / 结果面板
            if (activeWord == word) {
                val current = result
                val failure = error
                when {
                    running -> {
                        AppCaption(
                            text = "第 $round/${VoiceCalibrationSession.MAX_ROUNDS} 轮 · 候选阈值 ${thresholdText(threshold)}",
                            modifier = Modifier.padding(top = Dimens.space4),
                        )
                        AppCaption(
                            text = "请说「$word」（$tryIndex/${VoiceCalibrationSession.TRIES}）" +
                                when (lastHit) {
                                    true -> " · 命中"
                                    false -> " · 未命中"
                                    null -> ""
                                },
                        )
                        AppCaption(text = "本轮命中 $hits/${VoiceCalibrationSession.TRIES}")
                        CalibrationActionText(
                            label = "取消校准",
                            enabled = true,
                            onClick = { stop() },
                        )
                    }

                    current != null -> {
                        AppCaption(
                            text = "建议阈值 ${thresholdText(current)}（命中率 ≥ 80%）",
                            modifier = Modifier.padding(top = Dimens.space4),
                        )
                        Row(
                            modifier = Modifier.padding(top = Dimens.space4),
                            horizontalArrangement = Arrangement.spacedBy(Dimens.space8),
                        ) {
                            AppButton(
                                text = "采用",
                                onClick = {
                                    VoiceCalibrationStore.set(context, word, current)
                                    version++
                                    result = null
                                    activeWord = null
                                },
                            )
                            AppButton(
                                text = "重测",
                                onClick = { start(word) },
                                variant = AppButtonVariant.Outlined,
                            )
                        }
                    }

                    failure != null -> {
                        AppCaption(
                            text = failure,
                            modifier = Modifier.padding(top = Dimens.space4),
                            color = scheme.error,
                        )
                        AppButton(
                            text = "重试",
                            onClick = { start(word) },
                            variant = AppButtonVariant.Outlined,
                            modifier = Modifier.padding(top = Dimens.space4),
                        )
                    }
                }
            }
        }
    }
}

/** 小号文字操作（列表行内使用，避免按钮过宽挤出屏幕） */
@Composable
private fun CalibrationActionText(label: String, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = if (enabled) scheme.primary else scheme.outline,
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = Dimens.space8, vertical = Dimens.space4),
    )
}

private fun thresholdText(value: Float): String =
    String.format(Locale.US, "%.2f", value)

/** 候选词单行：基础词 + 占用 / 模型支持提示；不可用时置灰不可点 */
@Composable
private fun VoiceCandidateRow(
    item: VoiceCandidateUi,
    selected: Boolean,
    selectedIndex: Int,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val single = VoiceKeywordPool.isSingleChar(item.word)
    val maxCount = VoiceKeywordPool.maxButtons(item.word)
    val full = item.usedCount >= maxCount && !selected
    val enabled = item.supported && !full
    val status = when {
        !item.supported -> "待模型支持"
        full && single -> "仅支持一个按钮"
        full -> "该词最多支持 $maxCount 个"
        item.usedCount > 0 -> "已用 ${item.usedCount} 个"
        else -> ""
    }
    val background = if (selected) scheme.primaryContainer else Color.Transparent
    val foreground = when {
        !enabled -> scheme.outline
        selected -> scheme.onPrimaryContainer
        else -> scheme.onSurface
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(background)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = Dimens.space12, vertical = Dimens.space8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = item.word, style = MaterialTheme.typography.bodyMedium, color = foreground)
        if (selected) {
            Text(
                text = VoiceKeywordPool.badge(selectedIndex),
                style = MaterialTheme.typography.labelMedium,
                color = foreground,
                modifier = Modifier.padding(start = Dimens.space4),
            )
        }
        Spacer(Modifier.weight(1f))
        if (status.isNotEmpty()) {
            Text(text = status, style = MaterialTheme.typography.labelSmall, color = foreground)
        }
    }
}

// ==================== 动作类型选择与参数 ====================

private val ACTION_TYPES = listOf(
    QuickClickConfig.ACTION_CLICK,
    QuickClickConfig.ACTION_DOUBLE_CLICK,
    QuickClickConfig.ACTION_LONG_PRESS,
    QuickClickConfig.ACTION_SWIPE,
)
private val ACTION_LABELS = listOf("点击", "双击", "长按", "滑动")
private val SWIPE_DIRECTIONS = listOf(
    QuickClickConfig.SWIPE_UP,
    QuickClickConfig.SWIPE_DOWN,
    QuickClickConfig.SWIPE_LEFT,
    QuickClickConfig.SWIPE_RIGHT,
)
private val SWIPE_LABELS = listOf("上", "下", "左", "右")

private fun actionIndex(action: String): Int = ACTION_TYPES.indexOf(action).coerceAtLeast(0)
private fun swipeIndex(direction: String): Int = SWIPE_DIRECTIONS.indexOf(direction).coerceAtLeast(0)

/**
 * 动作参数区：只渲染当前动作用到的字段；
 * 随机偏移是四种动作共用的，统一放在卡片底部。
 */
@Composable
private fun ActionSection(state: QuickConfigFormState, maxSwipeDistance: Int) {
    val scheme = MaterialTheme.colorScheme
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Dimens.blockGap),
        border = BorderStroke(Dimens.strokeThin, scheme.outlineVariant),
    ) {
        when (state.actionType) {
            QuickClickConfig.ACTION_DOUBLE_CLICK -> {
                AppFieldLabel(text = "双击间隔（100~300ms，默认 150）")
                AppTextField(
                    value = state.doubleClickIntervalText,
                    onValueChange = { state.doubleClickIntervalText = it.filter(Char::isDigit) },
                    modifier = Modifier.padding(top = Dimens.fieldGap),
                    hint = "150",
                    keyboardType = KeyboardType.Number,
                )
            }
            QuickClickConfig.ACTION_LONG_PRESS -> {
                AppFieldLabel(text = "长按时长（200~10000ms，默认 800）")
                AppTextField(
                    value = state.longPressDurationText,
                    onValueChange = { state.longPressDurationText = it.filter(Char::isDigit) },
                    modifier = Modifier.padding(top = Dimens.fieldGap),
                    hint = "800",
                    keyboardType = KeyboardType.Number,
                )
            }
            QuickClickConfig.ACTION_SWIPE -> {
                AppFieldLabel(text = "滑动方向")
                AppSegmentedControl(
                    options = SWIPE_LABELS,
                    selectedIndex = swipeIndex(state.swipeDirection),
                    onSelect = { state.swipeDirection = SWIPE_DIRECTIONS[it] },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = Dimens.fieldGap),
                )
                AppFieldLabel(
                    text = "滑动距离（50~${maxSwipeDistance}px，默认 300）",
                    modifier = Modifier.padding(top = Dimens.space12),
                )
                AppTextField(
                    value = state.swipeDistanceText,
                    onValueChange = { state.swipeDistanceText = it.filter(Char::isDigit) },
                    modifier = Modifier.padding(top = Dimens.fieldGap),
                    hint = "300",
                    keyboardType = KeyboardType.Number,
                )
                AppFieldLabel(
                    text = "滑动时长（100~2000ms，默认 300）",
                    modifier = Modifier.padding(top = Dimens.space12),
                )
                AppTextField(
                    value = state.swipeDurationText,
                    onValueChange = { state.swipeDurationText = it.filter(Char::isDigit) },
                    modifier = Modifier.padding(top = Dimens.fieldGap),
                    hint = "300",
                    keyboardType = KeyboardType.Number,
                )
            }
            else -> AppCaption(text = "单击：在识别到的位置点击一次")
        }

        HorizontalDivider(
            thickness = Dimens.divider,
            color = scheme.outlineVariant,
            modifier = Modifier.padding(top = Dimens.space12),
        )
        AppCheckboxRow(
            text = "随机坐标偏移",
            checked = state.randomOffsetEnabled,
            onCheckedChange = { state.randomOffsetEnabled = it },
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.randomOffsetEnabled) {
            AppFieldLabel(
                text = "偏移半径（0~50px，0 为关闭，默认 5）",
                modifier = Modifier.padding(top = Dimens.space8),
            )
            AppTextField(
                value = state.randomOffsetRadiusText,
                onValueChange = { state.randomOffsetRadiusText = it.filter(Char::isDigit) },
                modifier = Modifier.padding(top = Dimens.fieldGap),
                hint = "5",
                keyboardType = KeyboardType.Number,
            )
            AppCaption(
                text = "每次动作前在识别坐标上随机偏移一次；双击两次共用同一位置，滑动只偏移起点",
                modifier = Modifier.padding(top = Dimens.fieldGap),
            )
        }
    }
}

/** 动作类型 → 分段控件下标 */
private fun actionTypeIndex(type: String): Int = when (type) {
    QuickClickConfig.TYPE_IMAGE -> 1
    QuickClickConfig.TYPE_COORD -> 2
    else -> 0
}

/** 分段控件下标 → 动作类型 */
private fun actionTypeByIndex(index: Int): String = when (index) {
    1 -> QuickClickConfig.TYPE_IMAGE
    2 -> QuickClickConfig.TYPE_COORD
    else -> QuickClickConfig.TYPE_TEXT
}

/** 当前识别方式的一句话说明 */
private fun actionTypeHint(type: String): String = when (type) {
    QuickClickConfig.TYPE_IMAGE -> "图像识别：匹配模板图，取匹配位置执行所选动作"
    QuickClickConfig.TYPE_COORD -> "坐标定位：按屏幕像素坐标执行所选动作"
    else -> "文本匹配：查找目标文字，取文字位置执行所选动作"
}

/** 按钮名称限长：含中文 ≤3 字，纯英文/数字 ≤6 字符（悬浮按钮上会按宽度自动缩字号） */
internal fun quickNameMaxLength(text: CharSequence): Int =
    if (text.any { it.code > 0x2E80 }) 3 else 6

/**
 * 名称输入的硬限制：超长部分直接由输入框丢弃。
 * 不走「状态回灌 + setText」截断，避免快速输入时重组滞后导致漏截。
 */
internal val QuickNameInputFilter = InputFilter { source, start, end, dest, dstart, dend ->
    val result = buildString {
        append(dest, 0, dstart)
        append(source, start, end)
        append(dest, dend, dest.length)
    }
    val max = quickNameMaxLength(result)
    if (result.length <= max) {
        null
    } else {
        val keep = max - (dest.length - (dend - dstart))
        if (keep <= 0) "" else source.subSequence(start, start + keep)
    }
}

/** 文本匹配配置区：目标文字 */
@Composable
private fun TextMatchSection(state: QuickConfigFormState) {
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Dimens.blockGap),
        border = BorderStroke(Dimens.strokeThin, MaterialTheme.colorScheme.outlineVariant),
    ) {
        AppFieldLabel(text = "目标文字")
        AppTextField(
            value = state.targetText,
            onValueChange = { state.targetText = it },
            modifier = Modifier.padding(top = Dimens.fieldGap),
            hint = "输入要匹配的目标文字",
        )
    }
}

/** 图像识别配置区：模板图选择/缩略图 + 可展开的高级参数（整块装进卡片） */
@Composable
private fun ImageRecognitionSection(
    state: QuickConfigFormState,
    onCaptureScreenshot: () -> Unit,
    onPickFromGallery: () -> Unit,
    screenshotSupported: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Dimens.blockGap),
        border = BorderStroke(Dimens.strokeThin, scheme.outlineVariant),
    ) {
        AppFieldLabel(text = "模板图片")
        TemplateThumbnail(
            fileName = state.imageFileName,
            onClick = onPickFromGallery,
            modifier = Modifier.padding(top = Dimens.fieldGap),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Dimens.space12),
            horizontalArrangement = Arrangement.spacedBy(Dimens.space8),
        ) {
            AppButton(
                text = "屏幕截图",
                onClick = onCaptureScreenshot,
                modifier = Modifier.weight(1f),
                variant = AppButtonVariant.Outlined,
                enabled = screenshotSupported,
            )
            AppButton(
                text = "从相册选",
                onClick = onPickFromGallery,
                modifier = Modifier.weight(1f),
                variant = AppButtonVariant.Outlined,
            )
        }
        if (!screenshotSupported) {
            AppCaption(
                text = "屏幕截图需 Android 11 及以上；低版本请用相册选图",
                color = scheme.error,
                modifier = Modifier.padding(top = Dimens.fieldGap),
            )
        }

        // 高级参数与模板图区用分隔线切开，展开时仍保持卡片内的分组感
        HorizontalDivider(
            thickness = Dimens.divider,
            color = scheme.outlineVariant,
            modifier = Modifier.padding(top = Dimens.space12),
        )
        AppCheckboxRow(
            text = "高级匹配参数",
            checked = state.showAdvanced,
            onCheckedChange = { state.showAdvanced = it },
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.showAdvanced) {
            AppFieldLabel(text = "相似度阈值（0~1，默认 0.80）", modifier = Modifier.padding(top = Dimens.space8))
            AppTextField(
                value = state.thresholdText,
                onValueChange = { state.thresholdText = it },
                modifier = Modifier.padding(top = Dimens.fieldGap),
                hint = "0.80",
                keyboardType = KeyboardType.Number,
            )
            AppFieldLabel(text = "降采样倍率（1~4，默认 2，越大越快越粗）", modifier = Modifier.padding(top = Dimens.space8))
            AppTextField(
                value = state.scaleText,
                onValueChange = { state.scaleText = it },
                modifier = Modifier.padding(top = Dimens.fieldGap),
                hint = "2",
                keyboardType = KeyboardType.Number,
            )
            AppFieldLabel(text = "未找到重试次数 / 间隔(ms)", modifier = Modifier.padding(top = Dimens.space8))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Dimens.fieldGap),
                horizontalArrangement = Arrangement.spacedBy(Dimens.space8),
            ) {
                AppTextField(
                    value = state.retryText,
                    onValueChange = { state.retryText = it },
                    modifier = Modifier.weight(1f),
                    hint = "1",
                    keyboardType = KeyboardType.Number,
                )
                AppTextField(
                    value = state.retryDelayText,
                    onValueChange = { state.retryDelayText = it },
                    modifier = Modifier.weight(1f),
                    hint = "300",
                    keyboardType = KeyboardType.Number,
                )
            }
            AppCheckboxRow(
                text = "全屏搜索（关闭则仅在上次框选区域附近搜索）",
                checked = state.regionFull,
                onCheckedChange = { state.regionFull = it },
                modifier = Modifier.fillMaxWidth().padding(top = Dimens.space8),
            )
            AppCheckboxRow(
                text = "灰度匹配（抗色偏，推荐开启）",
                checked = state.grayMode,
                onCheckedChange = { state.grayMode = it },
                modifier = Modifier.fillMaxWidth().padding(top = Dimens.space4),
            )
        }
    }
}

/**
 * 模板缩略图 —— 已选图时显示图片（点击可重选），未选图时显示占位框，
 * 两种状态都有描边，避免弹框里出现一块无来由的空白。
 */
@Composable
private fun TemplateThumbnail(
    fileName: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val ctx = LocalContext.current
    val bitmap = remember(fileName) {
        if (fileName.isEmpty()) null else ImageStore.loadImage(ctx, fileName)
    }
    Column(modifier = modifier) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "模板缩略图",
                modifier = Modifier
                    .size(Dimens.iconLg * 3)
                    .clip(shape)
                    .border(Dimens.strokeThin, scheme.outlineVariant, shape)
                    .clickable { onClick() },
            )
        } else {
            Box(
                modifier = Modifier
                    .size(Dimens.iconLg * 3)
                    .clip(shape)
                    .background(scheme.surfaceContainer)
                    .border(Dimens.strokeThin, scheme.outlineVariant, shape),
                contentAlignment = Alignment.Center,
            ) {
                AppCaption(text = "未选择模板图", color = scheme.outline)
            }
        }
        AppCaption(
            text = if (bitmap != null) "点击缩略图可重新选择" else "可从下方截图或相册选择",
            modifier = Modifier.padding(top = Dimens.space4),
        )
    }
}

/** 坐标点击配置区：X/Y 手动输入 + 「屏幕取点」（整块装进卡片） */
@Composable
private fun CoordinateSection(
    state: QuickConfigFormState,
    onPickCoordinate: () -> Unit,
    screenWidth: Int,
    screenHeight: Int,
) {
    val scheme = MaterialTheme.colorScheme
    val rangeHint = if (screenWidth > 0 && screenHeight > 0) "（屏幕 ${screenWidth}×${screenHeight}）" else ""
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Dimens.blockGap),
        border = BorderStroke(Dimens.strokeThin, scheme.outlineVariant),
    ) {
        AppFieldLabel(text = "点击坐标 $rangeHint")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Dimens.fieldGap),
            horizontalArrangement = Arrangement.spacedBy(Dimens.space8),
        ) {
            AppTextField(
                value = state.coordXText,
                onValueChange = { state.coordXText = it.filter(Char::isDigit) },
                modifier = Modifier.weight(1f),
                hint = "X",
                keyboardType = KeyboardType.Number,
            )
            AppTextField(
                value = state.coordYText,
                onValueChange = { state.coordYText = it.filter(Char::isDigit) },
                modifier = Modifier.weight(1f),
                hint = "Y",
                keyboardType = KeyboardType.Number,
            )
        }
        AppButton(
            text = "屏幕取点",
            onClick = onPickCoordinate,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Dimens.space12),
        )
        AppCaption(
            text = "屏幕会置灰并覆盖网格，点选任意位置即可回填坐标，按返回键退出",
            modifier = Modifier.padding(top = Dimens.fieldGap),
        )
    }
}

// ==================== 单行输入（保存脚本 / 重命名脚本） ====================

/** 单行输入弹框状态 */
@Stable
class InputDialogState {
    var value by mutableStateOf("")
}

// ==================== 悬浮窗透明度 ====================
// 正文与状态已抽到 core.components（[com.hpu.autoclicker.core.components.AppOpacityDialogContent]），
// 与连点器共用同一页面；透明度各自持久化，互不干扰。

// ==================== 脚本管理（dialog_script_manager.xml） ====================

/** 脚本管理状态：脚本列表（空列表时展示空态提示） */
@Stable
class ScriptManagerState {
    var scripts by mutableStateOf<List<QuickScript>>(emptyList())
    /** 语音唤醒总开关 */
    var voiceEnabled by mutableStateOf(false)
    /** 当前按钮列表是否包含语音按钮（包含时总开关不可关闭） */
    var hasVoiceButtons by mutableStateOf(false)
    /** 录音权限是否已授权 */
    var micGranted by mutableStateOf(false)
}

/** 脚本管理弹框正文（外框由 AppDialogPanel 提供） */
@Composable
fun ScriptManagerDialogContent(
    state: ScriptManagerState,
    onSaveCurrent: () -> Unit,
    onLoadScript: (QuickScript) -> Unit,
    onRenameScript: (QuickScript) -> Unit,
    onDeleteScript: (QuickScript) -> Unit,
    onToggleVoice: (Boolean) -> Unit = {},
    onOpenCalibration: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth()) {
        // 语音唤醒总开关：开启后新建按钮才出现「语音命令词」
        AppCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Dimens.blockGap),
            border = BorderStroke(Dimens.strokeThin, scheme.outlineVariant),
        ) {
            // 标题与滑动开关同一行；描述小字位于两者下方，整行宽度
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppSectionTitle(
                    text = "语音唤醒总开关",
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = state.voiceEnabled,
                    onCheckedChange = onToggleVoice,
                    modifier = Modifier.padding(start = Dimens.space12),
                    // 当前脚本含语音按钮时禁止关闭（开启态置灰）
                    enabled = !(state.voiceEnabled && state.hasVoiceButtons),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = scheme.onPrimary,
                        checkedTrackColor = scheme.primary,
                        uncheckedThumbColor = scheme.outline,
                        uncheckedTrackColor = scheme.surfaceVariant,
                        uncheckedBorderColor = scheme.outlineVariant,
                    ),
                )
            }
            AppCaption(
                text = when {
                    state.voiceEnabled && state.hasVoiceButtons ->
                        "当前脚本包含语音命令按钮，语音唤醒无法关闭"
                    !state.micGranted ->
                        "尚未授权麦克风权限，开启时会提示前往主页授权"
                    state.voiceEnabled ->
                        "已开启：新建按钮时可配置语音命令词"
                    else ->
                        "开启后新建按钮时可配置语音命令词"
                },
                modifier = Modifier.padding(top = Dimens.space4),
            )
            // 语音唤醒开启时才提供校准入口（校准结果作用于所有同词按钮）
            if (state.voiceEnabled) {
                AppButton(
                    text = "录音校准",
                    onClick = onOpenCalibration,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = Dimens.space8),
                    variant = AppButtonVariant.Outlined,
                )
            }
        }

        // 保存当前按钮
        AppButton(
            text = "保存当前按钮",
            onClick = onSaveCurrent,
            modifier = Modifier.fillMaxWidth(),
        )

        // 脚本列表（与连点器「悬浮窗设置」共用同一套列表行样式）
        AppScriptList(
            scripts = state.scripts,
            nameOf = { it.name },
            onLoad = onLoadScript,
            onRename = onRenameScript,
            onDelete = onDeleteScript,
            emptyTitle = "暂无已保存脚本",
            emptyDescription = "先在悬浮窗上添加按钮，再回到这里保存",
        )
    }
}
