package com.frameguide

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.roundToInt

internal val gold = Color(0xffffd454)
internal val mint = Color(0xff75f5be)
internal val ink = Color(0xff08090b)
internal val card = Color(0xff252629)
internal val secondaryText = Color(0xffc1c2c8)
internal val recordingRed = Color(0xffff453a)
internal val panelShape = RoundedCornerShape(16.dp)
internal val cameraType = Typography().let { base ->
    Typography(
        bodySmall = base.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
        bodyLarge = base.bodyLarge.copy(fontSize = 16.sp, lineHeight = 23.sp),
        labelLarge = base.labelLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
    )
}

/** 动效时长与曲线统一来源。关闭系统动画时不播放过渡。 */
internal object Motion {
    const val quick = 150
    const val base = 210
    const val slow = 320
    val color = tween<Color>(quick)
    val press = spring<Float>(.78f,680f)
    val settle = spring<Float>(.86f,520f)
    val pop = spring<Float>(.62f,480f)
    val size = spring<Dp>(.82f,590f)
}

internal val LocalMotionEnabled = staticCompositionLocalOf { true }

/** 保留控件原有的角色、选中/禁用状态与子文字，读屏时用完整标题标识操作。 */
internal fun Modifier.namedAction(label: String) = semantics(mergeDescendants = true) {
    contentDescription = label
}

internal fun motionEnabled(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(context.contentResolver,Settings.Global.ANIMATOR_DURATION_SCALE,1f) > 0f
}.getOrDefault(true)

/** 快门瞬间的取景闪白。 */
@Composable internal fun CaptureFlash(event: Long, active: Boolean) {
    val enabled = LocalMotionEnabled.current && active
    val alpha = remember { Animatable(0f) }
    var consumed by remember { mutableLongStateOf(event) }
    LaunchedEffect(event, enabled) {
        val fresh = consumed != event
        consumed = event
        alpha.snapTo(0f)
        if (enabled && fresh) {
            alpha.snapTo(.42f)
            alpha.animateTo(0f, tween(140))
        }
    }
    if (enabled && alpha.value > 0f) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha.value)))
}
internal val cameraColors = darkColorScheme(
    primary = gold, onPrimary = Color.Black, primaryContainer = gold, onPrimaryContainer = Color.Black,
    secondary = gold, secondaryContainer = Color(0xff44454a), onSecondaryContainer = Color.White,
    surface = Color(0xff16171a), background = ink, onBackground = Color.White,
    surfaceVariant = card, onSurfaceVariant = secondaryText, onSurface = Color.White,
    surfaceContainer = card, surfaceContainerHigh = Color(0xff28292d), surfaceContainerHighest = card,
    outline = Color(0xff57585e), outlineVariant = Color(0xff3b3c42),
    surfaceTint = Color.Transparent, error = Color(0xffff8278)
)

// 24 dp 线性图标。独立绘制，所有交互目标另提供中文名称。
internal enum class Mark(val path: String) {
    FLASH("M14 2L4 14H11L10 22L20 9H13L14 2Z"),
    LIVE("M12 2A10 10 0 1 1 11.99 2 M12 6A6 6 0 1 1 11.99 6 M12 10A2 2 0 1 1 11.99 10"),
    TIMER("M9 2H15 M12 2V5 M18 6L20 4 M12 9V13L15 15 M12 5A8 8 0 1 1 11.99 5"),
    FRAME("M3 9V6Q3 4 5 4H9 M15 4H19Q21 4 21 6V9 M21 15V18Q21 20 19 20H15 M9 20H5Q3 20 3 18V15"),
    SETTINGS("M3 6H6 M10 6H21 M3 12H14 M18 12H21 M3 18H7 M11 18H21 M6 6A2 2 0 1 1 10 6A2 2 0 1 1 6 6 M14 12A2 2 0 1 1 18 12A2 2 0 1 1 14 12 M7 18A2 2 0 1 1 11 18A2 2 0 1 1 7 18"),
    PALETTE("M12 2.5A5.5 5.5 0 1 1 11.99 2.5 M7.6 10A5.5 5.5 0 1 1 7.59 10 M16.4 10A5.5 5.5 0 1 1 16.39 10"),
    STACK("M2 7L12 2L22 7L12 12Z M2 12L12 17L22 12 M2 17L12 22L22 17"),
    PHOTO("M5 3H19Q21 3 21 5V19Q21 21 19 21H5Q3 21 3 19V5Q3 3 5 3Z M3 17L8 12L12 16L16 11L21 16 M8.5 6.5A1.6 1.6 0 1 1 8.49 6.5"),
    FLIP("M3 10C4 3 14 0 20 8L20 3 M20 8H15 M21 14C20 21 10 24 4 16L4 21 M4 16H9 M12 9A3 3 0 1 1 11.99 9"),
    CLOSE("M6 6L18 18 M6 18L18 6"), CHECK("M4 12L10 18L20 6"),
    RIGHT("M9 5L16 12L9 19"), BACK("M15 5L8 12L15 19"),
    LOCK("M7 10V7A5 5 0 0 1 17 7V10 M6 10H18Q20 10 20 12V19Q20 21 18 21H6Q4 21 4 19V12Q4 10 6 10Z M12 14V17"),
    UNLOCK("M7 10V7A5 5 0 0 1 17 7 M6 10H18Q20 10 20 12V19Q20 21 18 21H6Q4 21 4 19V12Q4 10 6 10Z M12 14V17"),
    LENS("M12 2A10 10 0 1 1 11.99 2 M12 6A6 6 0 1 1 11.99 6 M9 12Q9 9 12 9"),
    POSE("M12 2A2.2 2.2 0 1 1 11.99 2 M4 8L12 9L20 8 M12 9V14 M8 22L12 14L16 22"),
    MIRROR("M12 2V22 M8.5 5L2 18H8.5Z M15.5 5L22 18H15.5Z"),
    UNDO("M3 10H14Q21 10 21 17V19 M9 4L3 10L9 16"),
    SAVE("M6 3H18V21L12 17L6 21Z"),
    PLUS("M12 4V20 M4 12H20"),
    CAMERA("M3 7H7L9 4H15L17 7H21Q22 7 22 9V18Q22 20 20 20H4Q2 20 2 18V9Q2 7 3 7Z M12 9A4 4 0 1 1 11.99 9"),
    HEART("M12 21L4 13C-2 6 6 0 12 7C18 0 26 6 20 13Z"),
    TRASH("M3 6H21 M9 6V3H15V6 M6 6L7 21H17L18 6 M10 10V17 M14 10V17"),
    PULSE("M2 12H7L10 4L14 20L17 12H22"),
    INFO("M12 2A10 10 0 1 1 11.99 2 M12 11V17 M12 7V7.4"),
    MIC("M9 5A3 3 0 0 1 15 5V11A3 3 0 0 1 9 11Z M5 10V11A7 7 0 0 0 19 11V10 M12 18V22 M8 22H16"),
    SOUND_OFF("M3 9H7L12 5V19L7 15H3Z M16 10L21 15 M16 15L21 10"),
    GRID("M8 3V21 M16 3V21 M3 8H21 M3 16H21"),
    EYE("M2 12Q12 -2 22 12Q12 26 2 12Z M12 9A3 3 0 1 1 11.99 9")
}

@Composable internal fun Glyph(mark: Mark, tint: Color = LocalContentColor.current, size: Dp = 23.dp,
                                  modifier: Modifier = Modifier) {
    val path = remember(mark) { PathParser().parsePathString(mark.path).toPath() }
    // 图标尺寸不变，颜色变化不会触发重画，绘制里读状态才会跟着变色。
    val currentTint by rememberUpdatedState(tint)
    Canvas(modifier.size(size)) {
        scale(this.size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            drawPath(path,currentTint,style = Stroke(1.75f,cap = StrokeCap.Round,join = StrokeJoin.Round))
        }
    }
}

/** 圆形按钮只认圆形触区：落在方形外框四角的点按被吞掉，不会触发控件。 */
private fun Modifier.circleTouch(enabled: Boolean): Modifier = pointerInput(enabled) {
    if (!enabled) return@pointerInput
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val reach = minOf(size.width,size.height) / 2f
        val center = Offset(size.width / 2f,size.height / 2f)
        if ((down.position - center).getDistance() > reach) down.consume()
    }
}

@Composable internal fun Press(
    label: String, modifier: Modifier = Modifier, enabled: Boolean = true, selected: Boolean? = null,
    round: Boolean = true, action: () -> Unit, body: @Composable BoxScope.() -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val motion = LocalMotionEnabled.current
    val zoom by animateFloatAsState(if (motion && pressed) .94f else 1f,
        if (motion) Motion.press else snap(),label = "press")
    Box(modifier.sizeIn(minWidth = 48.dp,minHeight = 48.dp)
        .then(if (round) Modifier.circleTouch(enabled) else Modifier)
        .semantics { contentDescription = label; if (selected != null) this.selected = selected }
        .clickable(source,null,enabled,role = Role.Button,onClick = action)
        .graphicsLayer { scaleX = zoom; scaleY = zoom; alpha = if (enabled) 1f else .42f },
        contentAlignment = Alignment.Center,content = body)
}

@Composable internal fun SymbolButton(mark: Mark, label: String, active: Boolean = false,
                                    enabled: Boolean = true, action: () -> Unit) {
    val tint by animateColorAsState(if (active) gold else Color.White,
        if (LocalMotionEnabled.current) Motion.color else snap(),label = "tool")
    Press(label,enabled = enabled,selected = active,action = action) {
        Box(Modifier.size(38.dp).background(if (active) gold.copy(.18f) else Color.White.copy(.07f),CircleShape),
            contentAlignment = Alignment.Center) { Glyph(mark,tint,if (mark == Mark.CLOSE) 18.dp else 22.dp) }
    }
}

@Composable internal fun Segment(label: String, chosen: Boolean, modifier: Modifier = Modifier,
                                 enabled: Boolean = true, action: () -> Unit) {
    val motion = LocalMotionEnabled.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val bg by animateColorAsState(when {
        !enabled -> card
        chosen -> gold
        pressed -> Color.White.copy(.12f)
        else -> Color.Transparent
    },if (motion) Motion.color else snap(),label = "selection")
    val fg by animateColorAsState(if (!enabled) secondaryText.copy(alpha = .65f) else if (chosen) Color.Black else Color.White,if (motion) Motion.color else snap(),label = "type")
    // 关掉默认方形波纹，按压只点亮可见胶囊；触控盒仍保留 48dp 供布局与读屏使用。
    Box(modifier.sizeIn(minWidth = 48.dp,minHeight = 48.dp).namedAction(label)
        .selectable(selected = chosen, interactionSource = source, indication = null,
            enabled = enabled, role = Role.RadioButton, onClick = action),
        contentAlignment = Alignment.Center) {
        Text(label,Modifier.sizeIn(minWidth = 32.dp).background(bg,CircleShape)
            .padding(horizontal = 11.dp, vertical = 6.dp),
            color = fg, fontSize = 14.sp,fontWeight = if(chosen) FontWeight.SemiBold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable internal fun SectionLabel(text: String) {
    Text(text,color = secondaryText,fontSize = 13.sp,fontWeight = FontWeight.Medium,
        modifier = Modifier.semantics { heading() }.padding(start = 4.dp,top = 8.dp))
}

@Composable internal fun Note(text: String) {
    Text(text,color = secondaryText,style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 4.dp))
}

@Composable internal fun Group(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(panelShape).background(card).padding(horizontal = 14.dp, vertical = 4.dp),
        content = content)
}

@Composable internal fun LinkRow(mark: Mark, title: String, value: String = "", enabled: Boolean = true,
                                 action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).namedAction(title)
        .semantics { if (value.isNotBlank()) stateDescription = value }
        .clickable(enabled = enabled,role = Role.Button,onClick = action),
        verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Glyph(mark,if (enabled) gold else secondaryText,21.dp)
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(title,color = if (enabled) Color.White else secondaryText)
            if (value.isNotBlank()) Text(value,style = MaterialTheme.typography.bodySmall,color = secondaryText)
        }
        Glyph(Mark.RIGHT,secondaryText,16.dp)
    }
}

/**
 * 自绘圆形滑块：轨道连续贯穿拇指中心，填充段一直画到拇指正下方，不再有断开的黑缝。
 * 按压时拇指放大变金，拖动按档位给轻触反馈；点按轨道任意位置直接跳到该值。
 */
@Composable internal fun RoundSlider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f, steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null
) {
    val haptic = LocalHapticFeedback.current
    val motion = LocalMotionEnabled.current
    var pressed by remember { mutableStateOf(false) }
    val grow by animateFloatAsState(if (pressed) 1.24f else 1f,
        if (motion) Motion.press else snap(),label = "slider thumb")
    var lastTick by remember(valueRange,steps) { mutableFloatStateOf(Float.NaN) }
    val span = valueRange.endInclusive - valueRange.start
    val fraction = if (span > 0f && !span.isNaN()) ((value - valueRange.start)/span).coerceIn(0f,1f) else 0f
    val set by rememberUpdatedState(onValueChange)
    val done by rememberUpdatedState(onValueChangeFinished)
    Box(modifier.height(48.dp)
        .semantics(mergeDescendants = true) {
            progressBarRangeInfo = ProgressBarRangeInfo(value,valueRange,steps)
            setProgress {
                val snapped = if (steps > 0)
                    (it.coerceIn(0f,1f)*(steps+1)).roundToInt()*(span/(steps+1))
                else it.coerceIn(0f,1f)*span
                set(valueRange.start + snapped)
                true
            }
        }
        .pointerInput(valueRange,steps) {
            awaitEachGesture {
                val down = awaitFirstDown()
                pressed = true
                down.consume()
                fun apply(x: Float) {
                    if (span <= 0f || span.isNaN()) return
                    val inset = 11.dp.toPx()
                    val reach = size.width - 2*inset
                    val f = if (reach > 0f) ((x - inset)/reach).coerceIn(0f,1f) else 0f
                    val mark = if (steps > 0) (f*(steps+1)).roundToInt().toFloat()
                        else (f*10).roundToInt().toFloat()
                    if (mark != lastTick) {
                        lastTick = mark
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    val snapped = if (steps > 0) (f*(steps+1)).roundToInt()*(span/(steps+1)) else f*span
                    set(valueRange.start + snapped)
                }
                apply(down.position.x)
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (!change.pressed) break
                        change.consume()
                        apply(change.position.x)
                    }
                } finally {
                    pressed = false
                    done?.invoke()
                }
            }
        }) {
        Canvas(Modifier.fillMaxSize()) {
            val y = size.height/2f
            val inset = 11.dp.toPx()
            val x0 = inset
            val x1 = (size.width - inset).coerceAtLeast(x0)
            drawLine(Color.White.copy(.22f),Offset(x0,y),Offset(x1,y),4.dp.toPx(),StrokeCap.Round)
            if (x1 > x0 && fraction > 0f)
                drawLine(gold,Offset(x0,y),Offset(x0 + (x1-x0)*fraction,y),4.dp.toPx(),StrokeCap.Round)
            if (steps > 0) for (i in 1..steps)
                drawCircle(Color.White.copy(.4f),2.dp.toPx(),Offset(x0 + (x1-x0)*i/(steps+1f),y))
        }
        Canvas(Modifier.fillMaxSize()) {
            val y = size.height/2f
            val inset = 11.dp.toPx()
            val x0 = inset
            val x1 = (size.width - inset).coerceAtLeast(x0)
            val cx = if (x1 > x0) x0 + (x1-x0)*fraction else x0
            drawCircle(if (pressed) gold else Color.White,11.dp.toPx()*grow,Offset(cx,y))
            drawCircle(Color.Black.copy(.22f),11.dp.toPx()*grow,Offset(cx,y),style = Stroke(1.dp.toPx()))
        }
    }
}

@Composable internal fun CaptureButton(
    enabled: Boolean, label: String, ready: Boolean = false, saving: Boolean = false,
    video: Boolean = false, recording: Boolean = false, pulse: Int = 0, hold: (() -> (() -> Unit))? = null, action: (Long) -> Unit
) {
    val motion = LocalMotionEnabled.current
    val tint by animateColorAsState(when {video -> recordingRed; ready -> mint; else -> Color.White},
        if (motion) Motion.color else snap(),label = "shutter")
    val size by animateDpAsState(if (recording) 29.dp else 60.dp,
        if (motion) Motion.size else snap(),label = "record")
    val radius by animateDpAsState(if (recording) 8.dp else 32.dp,
        if (motion) tween(Motion.base) else snap(),label = "stop")
    // 录制中每秒脉动一次；用有限动画，避免持续重绘。
    val ring = remember { Animatable(1f) }
    LaunchedEffect(pulse,recording,motion) {
        if (recording && motion) { ring.snapTo(1.06f); ring.animateTo(1f,tween(Motion.slow)) }
        else ring.snapTo(1f)
    }
    val check = remember { Animatable(1f) }
    LaunchedEffect(ready,motion) {
        if (ready && motion) { check.snapTo(.55f); check.animateTo(1f,Motion.pop) }
        else check.snapTo(1f)
    }
    val haptic = LocalHapticFeedback.current
    Press(label,Modifier.size(80.dp).holdShutter(enabled,hold),enabled,action = {
        val click = android.os.SystemClock.elapsedRealtime()
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        action(click)
    }) {
        Box(Modifier.size(74.dp).graphicsLayer { scaleX = ring.value; scaleY = ring.value }
            .border(3.dp,if (video) Color.White else tint,CircleShape))
        Box(Modifier.size(size).background(tint,RoundedCornerShape(radius)),contentAlignment = Alignment.Center) {
            if (saving) CircularProgressIndicator(Modifier.size(27.dp),color = Color.Black,strokeWidth = 3.dp)
            else if (ready) Glyph(Mark.CHECK,Color.Black,29.dp,
                Modifier.graphicsLayer { scaleX = check.value; scaleY = check.value })
        }
    }
}

internal data class ToolAction(val icon: Mark, val label: String, val detail: String,
                               val enabled: Boolean, val action: () -> Unit)

/** Large type falls back to full width. The surrounding sheet owns the vertical scroll. */
@Composable internal fun ToolGrid(vararg items: ToolAction) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 288.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (line in items.toList().chunked(columns)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (item in line) {
                        Press(item.label, Modifier.weight(1f).heightIn(min = 76.dp),item.enabled,action = item.action) {
                            Row(Modifier.fillMaxWidth().background(card,panelShape).padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                Glyph(item.icon,gold,21.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(item.label,color = Color.White,fontSize = 15.sp,fontWeight = FontWeight.SemiBold)
                                    Text(item.detail,style = MaterialTheme.typography.bodySmall,color = secondaryText,
                                        maxLines = 1,overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
