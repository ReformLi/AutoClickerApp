package com.hpu.autoclicker.feature.clicker

import android.graphics.Rect
import android.view.MotionEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.hpu.autoclicker.R
import com.hpu.autoclicker.core.theme.AppTheme
import com.hpu.autoclicker.core.ui.FloatingSquareButton
import com.hpu.autoclicker.core.ui.rememberRawTapDetector

/**
 * 连点器悬浮窗（旧功能）的 Compose 内容（由 activity_floating_window_service.xml 迁移）
 *
 * 与旧实现差异说明：
 * - 原来通过 ImageView + visibility + findViewById().isEnabled/setImageResource 手工刷新，
 *   现改为「状态驱动」：按钮的可用性、图标（启动/停止）、运行态下只保留停止按钮，
 *   全部由 [FloatingServiceUiState] 派生，Compose 自动重组。
 * - 触摸事件仍沿用 MotionEvent 原始坐标（pointerInteropFilter 直接拿到 rawX/rawY），
 *   主按钮的单击展开/折叠、拖动、边缘吸附逻辑与原来完全一致。
 * - 按钮在窗口内的位置通过 onGloballyPositioned 上报给 Service，
 *   用于运行期判断「触摸是否落在允许的按钮上」（替代原 findViewById + getLocationOnScreen）。
 */
@Stable
class FloatingServiceUiState {
    /** 操作栏是否展开 */
    var isExpanded by mutableStateOf(false)

    /** 是否正在连点（运行中：启动按钮变停止图标，展开栏只剩停止按钮） */
    var isRunning by mutableStateOf(false)

    /** 主按钮按下态（等价原 bg_floating_button 的 pressed 态） */
    var mainPressed by mutableStateOf(false)

    /**
     * 展开栏方向：false = 主按钮下方竖排，true = 主按钮右侧横排。
     * 竖排在当前屏幕高度放不下时由 Service 切到横排（横屏 / 小窗口场景）。
     */
    var horizontal by mutableStateOf(false)

    /** 添加 / 滑动 / 减少 / 设置 / 透明度 / 退出：运行中不显示 */
    val editEnabled: Boolean get() = !isRunning
}

@Composable
fun FloatingServiceContent(
    state: FloatingServiceUiState,
    /** 主按钮原始触摸事件（单击展开/折叠、拖动、边缘吸附状态机在 Service 内维护） */
    onMainTouch: (MotionEvent) -> Boolean,
    onStart: () -> Unit,
    onAdd: () -> Unit,
    onSlide: () -> Unit,
    onReduce: () -> Unit,
    onSettings: () -> Unit,
    onOpacity: () -> Unit,
    onExit: () -> Unit,
    /** 上报主按钮在窗口内的位置（屏幕坐标由 Service 用窗口偏移换算） */
    onMainBounds: (Rect) -> Unit,
    /** 上报停止按钮在窗口内的位置（运行期只有它与主按钮可点） */
    onStopBounds: (Rect) -> Unit,
) {
    if (state.horizontal) {
        Row(
            modifier = Modifier
                .background(Color.Transparent)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MainButton(
                state = state,
                onMainTouch = onMainTouch,
                onMainBounds = onMainBounds,
            )
            if (state.isExpanded) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ActionButtons(
                        state = state,
                        onStart = onStart,
                        onAdd = onAdd,
                        onSlide = onSlide,
                        onReduce = onReduce,
                        onSettings = onSettings,
                        onOpacity = onOpacity,
                        onExit = onExit,
                        onStopBounds = onStopBounds,
                        horizontal = true,
                    )
                }
            }
        }
    } else {
        Column(
            // 宽度随内容自适应：按钮统一收窄到 40dp 后，窗口宽度 ≈ 40dp + 左右各 8dp 内边距，
            // 吸附屏幕边缘时按钮紧贴边缘。
            modifier = Modifier
                .background(Color.Transparent)
                .padding(8.dp),
        ) {
            // 主悬浮按钮（40dp 品牌底圆角方块 + 白色图标，与代点器悬浮窗同一套样式）
            MainButton(
                state = state,
                onMainTouch = onMainTouch,
                onMainBounds = onMainBounds,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )

            // 展开的操作栏：启动 / 添加 / 滑动 / 减少 / 设置 / 透明度 / 退出。
            // 运行中只保留「停止」一个按钮，其余全部隐藏（主按钮仍可展开或折叠）。
            if (state.isExpanded) {
                Column(
                    // 注意：这里不能加 fillMaxWidth()。悬浮窗是 WRAP_CONTENT，fillMaxWidth 会解析为
                    // 父约束的最大宽度（≈屏幕宽度），把整个窗口撑成全屏宽，按钮看起来就「只能居中」、
                    // 且 lp.x 被压成 0 无法贴边。去掉后窗口宽度 = 40dp 内容 + 左右各 8dp 内边距 = 56dp。
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ActionButtons(
                        state = state,
                        onStart = onStart,
                        onAdd = onAdd,
                        onSlide = onSlide,
                        onReduce = onReduce,
                        onSettings = onSettings,
                        onOpacity = onOpacity,
                        onExit = onExit,
                        onStopBounds = onStopBounds,
                        horizontal = false,
                    )
                }
            }
        }
    }
}

/** 主按钮：横排 / 竖排两种布局共用 */
@Composable
private fun MainButton(
    state: FloatingServiceUiState,
    onMainTouch: (MotionEvent) -> Boolean,
    onMainBounds: (Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val sem = AppTheme.colors
    // 运行态主按钮持续显示「运行色」（停止图标 + success 绿），停止后自动恢复品牌色
    val runningColor by animateColorAsState(
        targetValue = if (state.isRunning) sem.success else scheme.primary,
        label = "mainRunningColor",
    )
    FloatingSquareButton(
        modifier = modifier
            .onGloballyPositioned { onMainBounds(it.boundsInWindow().toRect()) }
            .pointerInteropFilter { onMainTouch(it) },
        pressed = state.mainPressed,
        background = runningColor,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_main),
            contentDescription = "主按钮",
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            // 图标 drawable 是白色填充；深色模式下主按钮底为浅青，着 onPrimary 保证对比度
            colorFilter = ColorFilter.tint(scheme.onPrimary),
        )
    }
}

/**
 * 展开栏按钮。调用方决定外层是 Column 还是 Row：
 * 直接往当前布局里依次发出各个按钮，因此横排 / 竖排共用同一份按钮定义。
 */
@Composable
private fun ActionButtons(
    state: FloatingServiceUiState,
    onStart: () -> Unit,
    onAdd: () -> Unit,
    onSlide: () -> Unit,
    onReduce: () -> Unit,
    onSettings: () -> Unit,
    onOpacity: () -> Unit,
    onExit: () -> Unit,
    onStopBounds: (Rect) -> Unit,
    horizontal: Boolean,
) {
    FloatingIconRow(
        iconRes = if (state.isRunning) R.drawable.ic_stop else R.drawable.ic_play,
        desc = if (state.isRunning) "停止" else "启动",
        enabled = true,
        onClick = onStart,
        onBounds = if (state.isRunning) onStopBounds else null,
        horizontal = horizontal,
    )
    if (!state.isRunning) {
        FloatingIconRow(
            iconRes = R.drawable.ic_add,
            desc = "添加",
            enabled = state.editEnabled,
            onClick = onAdd,
            horizontal = horizontal,
        )
        FloatingIconRow(
            iconRes = R.drawable.ic_slide,
            desc = "滑动",
            enabled = state.editEnabled,
            onClick = onSlide,
            horizontal = horizontal,
        )
        FloatingIconRow(
            iconRes = R.drawable.ic_remove,
            desc = "减少",
            enabled = state.editEnabled,
            onClick = onReduce,
            horizontal = horizontal,
        )
        FloatingIconRow(
            iconRes = R.drawable.ic_settings,
            desc = "设置",
            enabled = state.editEnabled,
            onClick = onSettings,
            horizontal = horizontal,
        )
        FloatingIconRow(
            iconRes = R.drawable.ic_opacity,
            desc = "透明度",
            enabled = state.editEnabled,
            onClick = onOpacity,
            horizontal = horizontal,
        )
        FloatingIconRow(
            iconRes = R.drawable.ic_exit,
            desc = "退出",
            enabled = state.editEnabled,
            onClick = onExit,
            horizontal = horizontal,
        )
    }
}

/** 操作栏图标行：40dp 见方、12dp 圆角；竖排 4dp 上间距 / 横排 4dp 左间距 */
@Composable
private fun FloatingIconRow(
    iconRes: Int,
    desc: String,
    enabled: Boolean,
    onClick: () -> Unit,
    onBounds: ((Rect) -> Unit)? = null,
    horizontal: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    // 与主按钮同一条原始触摸链路（不使用 clickable，避免两条事件链路互相吞事件）
    val tap = rememberRawTapDetector()
    FloatingSquareButton(
        modifier = Modifier
            .padding(start = if (horizontal) 4.dp else 0.dp, top = if (horizontal) 0.dp else 4.dp)
            .then(
                if (onBounds != null) {
                    Modifier.onGloballyPositioned { onBounds(it.boundsInWindow().toRect()) }
                } else {
                    Modifier
                }
            )
            .pointerInteropFilter { event -> tap.onEvent(event, enabled = enabled, onTap = onClick) },
        pressed = enabled && tap.isPressed,
        // 禁用态置灰（对应原 btn.alpha = 0.4f）
        enabled = enabled,
    ) {
        Image(
            painter = painterResource(iconRes),
            contentDescription = desc,
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp),
            colorFilter = ColorFilter.tint(scheme.onPrimary),
        )
    }
}

/** Compose 的 Rect（androidx.compose.ui.geometry.Rect）转成 android.graphics.Rect */
private fun androidx.compose.ui.geometry.Rect.toRect(): Rect =
    Rect(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())
