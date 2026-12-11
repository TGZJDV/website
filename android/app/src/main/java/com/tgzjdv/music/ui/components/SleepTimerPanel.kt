package com.tgzjdv.music.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.tgzjdv.music.playback.SleepTimerStore
import com.tgzjdv.music.ui.theme.AppAccent
import com.tgzjdv.music.ui.theme.AppMuted
import com.tgzjdv.music.ui.theme.AppPrimary
import com.tgzjdv.music.ui.theme.AppSurface
import com.tgzjdv.music.ui.theme.AppSurface3
import com.tgzjdv.music.ui.theme.AppText
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import com.tgzjdv.music.ui.theme.appCardShape

/** 预设时长（分钟），最后一段是「自定义」 */
private val PRESET_MINUTES = listOf(15, 30, 45, 60, 90)
private const val CUSTOM_INDEX = 5
private const val SEGMENT_COUNT = 6
private val SEGMENT_LABELS = listOf("15", "30", "45", "60", "90", "自定义")

private const val CUSTOM_STEP = 5
private const val MIN_CUSTOM_MINUTES = 1
private const val MAX_CUSTOM_MINUTES = 300
private const val DEFAULT_CUSTOM_MINUTES = 30

/**
 * 睡眠定时器面板（内联在播放页顶栏下方，替代原来的底部弹窗）。
 *
 * 交互照着用户的要求做成「像底栏一样的横向分段滑块」：
 *   拖动跟手 + 松手吸附最近段 + 直接点某段也能选中；
 *   滑到「自定义」后，自定义分钟数区域用 [AnimatedVisibility] 从下方展开（不是弹窗）。
 *
 * 拖动/吸附的实现与 [LiquidGlassNavBar] 的「水滴」一致：位置用 Animatable 的段索引表示，
 * 拖动时 snapTo、松手后 animateTo —— 这样跟手和吸附都由同一套快照动画保证。
 *
 * @param onClose 选好并生效（或取消）后收起面板
 */
@Composable
fun SleepTimerPanel(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sleepTimer by SleepTimerStore.state.collectAsState()

    var selectedIndex by remember { mutableIntStateOf(initialSegmentOf(sleepTimer.minutes)) }
    var customMinutes by remember { mutableIntStateOf(initialCustomMinutes(sleepTimer.minutes)) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .glassPanel(appCardShape(22.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "睡眠定时器",
                color = AppText,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text("到点暂停，不清队列", color = AppMuted, style = MaterialTheme.typography.labelSmall)
        }
        Spacer(Modifier.height(8.dp))

        // ① 横向分段滑块：15/30/45/60/90/自定义
        SegmentedSleepSlider(
            selectedIndex = selectedIndex,
            onSelect = { index ->
                selectedIndex = index
                // 预设段：松手即开始（等价于原来弹窗里点一下时长）；自定义段只展开输入区
                val minutes = PRESET_MINUTES.getOrNull(index)
                if (minutes != null) {
                    SleepTimerStore.start(minutes)
                    onClose()
                }
            },
        )

        // ② 滑到「自定义」→ 输入区自动浮现（不用弹窗）
        AnimatedVisibility(
            visible = selectedIndex == CUSTOM_INDEX,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            CustomMinutesRow(
                minutes = customMinutes,
                onMinus = {
                    customMinutes = (customMinutes - CUSTOM_STEP).coerceAtLeast(MIN_CUSTOM_MINUTES)
                },
                onPlus = {
                    customMinutes = (customMinutes + CUSTOM_STEP).coerceAtMost(MAX_CUSTOM_MINUTES)
                },
                onStart = {
                    SleepTimerStore.start(customMinutes)
                    onClose()
                },
            )
        }

        // ③ 播完当前曲目停止：单独一行（保留原有能力）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable {
                    SleepTimerStore.startStopAfterCurrent()
                    onClose()
                }
                .padding(horizontal = 6.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "播完当前曲目停止",
                color = if (sleepTimer.stopAfterCurrent) AppPrimary else AppText,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (sleepTimer.stopAfterCurrent) FontWeight.Medium else FontWeight.Normal,
                modifier = Modifier.weight(1f),
            )
            if (sleepTimer.stopAfterCurrent) {
                Text("✓", color = AppPrimary, style = MaterialTheme.typography.bodySmall)
            }
        }

        // ④ 生效中允许直接取消（倒计时 chip 上也能取消，这里再给一个入口）
        if (sleepTimer.active) {
            TextButton(
                onClick = {
                    SleepTimerStore.cancel()
                    onClose()
                },
                modifier = Modifier.align(Alignment.End),
            ) {
                Text("取消定时", color = AppAccent, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/**
 * 横向分段滑块：整体胶囊容器 + 一个跟手的高亮滑块，松手吸附到最近段。
 *
 * 拖动只改高亮位置（段索引），真正生效在松手时通过 [onSelect] 通知外层。
 */
@Composable
private fun SegmentedSleepSlider(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var containerWidthPx by remember { mutableIntStateOf(0) }
    val segmentWidthPx = if (containerWidthPx > 0) containerWidthPx.toFloat() / SEGMENT_COUNT else 0f

    // 高亮位置以「段」为单位：0f..5f
    val thumb = remember { Animatable(selectedIndex.toFloat()) }

    // 外部选中变化（点击/吸附完成/打开面板时同步）→ 弹簧动画到该段
    LaunchedEffect(selectedIndex, segmentWidthPx) {
        if (segmentWidthPx > 0f) {
            thumb.animateTo(
                selectedIndex.toFloat(),
                spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .onSizeChanged { containerWidthPx = it.width }
            .clip(RoundedCornerShape(50))
            .background(AppSurface.copy(alpha = 0.55f))
            .pointerInput(segmentWidthPx) {
                if (segmentWidthPx <= 0f) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // 落在哪一段就用向下取整（和底栏命中判定一致，避免右半边永远判到下一段）
                    val pressedIndex = ((down.position.x / segmentWidthPx).toInt())
                        .coerceIn(0, SEGMENT_COUNT - 1)
                    var dragging = false
                    var totalDx = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val dx = change.position.x - change.previousPosition.x
                        if (dx != 0f) {
                            totalDx += dx
                            if (abs(totalDx) > viewConfiguration.touchSlop) dragging = true
                            if (dragging) {
                                scope.launch {
                                    thumb.snapTo(
                                        (thumb.value + dx / segmentWidthPx)
                                            .coerceIn(0f, (SEGMENT_COUNT - 1).toFloat()),
                                    )
                                }
                                change.consume()
                            }
                        }
                    }
                    // 没拖动 = 点击；拖动了 = 吸附到最近段
                    val target = if (dragging) {
                        thumb.value.roundToInt().coerceIn(0, SEGMENT_COUNT - 1)
                    } else {
                        pressedIndex
                    }
                    scope.launch {
                        thumb.animateTo(
                            target.toFloat(),
                            spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
                        )
                    }
                    onSelect(target)
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        // 高亮滑块：玻璃材质（经典样式下退回实心主色胶囊）
        if (segmentWidthPx > 0f) {
            val pillWidthDp = with(density) { segmentWidthPx.toDp() }
            Box(
                modifier = Modifier
                    .offset { IntOffset((segmentWidthPx * thumb.value).roundToInt(), 0) }
                    .width(pillWidthDp)
                    .fillMaxHeight()
                    .padding(3.dp)
                    .glassPanel(
                        shape = RoundedCornerShape(50),
                        fallback = AppPrimary,
                        tint = AppPrimary.copy(alpha = 0.85f),
                        blurRadius = 8.dp,
                    ),
            )
        }
        Row(modifier = Modifier.fillMaxSize()) {
            SEGMENT_LABELS.forEachIndexed { index, label ->
                Box(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (index == selectedIndex) Color.White else AppMuted,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (index == selectedIndex) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

/** 自定义分钟数：−5 / XX 分钟 / +5 / 开始 */
@Composable
private fun CustomMinutesRow(
    minutes: Int,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onStart: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepButton(text = "−", enabled = minutes > MIN_CUSTOM_MINUTES, onClick = onMinus)
        Text(
            text = "$minutes 分钟",
            color = AppText,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        StepButton(text = "+", enabled = minutes < MAX_CUSTOM_MINUTES, onClick = onPlus)
        Spacer(Modifier.width(10.dp))
        Button(
            onClick = onStart,
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(containerColor = AppPrimary),
        ) {
            Text("开始", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun StepButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(if (enabled) AppSurface3 else AppSurface3.copy(alpha = 0.4f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (enabled) AppText else AppMuted.copy(alpha = 0.6f),
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

/** 打开面板时定位到哪一段：生效中的是预设就定位到它，其余（含自定义/未设置）定位到自定义段或首段 */
private fun initialSegmentOf(minutes: Int?): Int {
    if (minutes == null) return 0
    val presetIndex = PRESET_MINUTES.indexOf(minutes)
    return if (presetIndex >= 0) presetIndex else CUSTOM_INDEX
}

private fun initialCustomMinutes(minutes: Int?): Int = when {
    minutes == null -> DEFAULT_CUSTOM_MINUTES
    minutes in PRESET_MINUTES -> DEFAULT_CUSTOM_MINUTES
    else -> minutes.coerceIn(MIN_CUSTOM_MINUTES, MAX_CUSTOM_MINUTES)
}
