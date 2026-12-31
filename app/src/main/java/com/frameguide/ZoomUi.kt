package com.frameguide

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.*

private val glass = Color(0xd917171a)

/** 拨盘拖动状态：长按展开与拨盘上的直接拖动共用同一份位置记忆，两个入口的手势无缝衔接。 */
private class DialGesture(private val zoom: CameraZoom, private val bounds: ZoomRange) {
    private var position = bounds.fraction(zoom.ratio)
    private var snapped: Float? = zoom.ratio

    fun begin() {
        position = bounds.fraction(zoom.ratio)
        snapped = zoom.ratio
    }

    fun drag(deltaPx: Float, widthPx: Float, haptic: HapticFeedback) {
        if (widthPx <= 0f) return
        position = (position - deltaPx / widthPx).coerceIn(0f,1f)
        val stop = when (position) {
            0f -> bounds.min
            1f -> bounds.max
            else -> bounds.presets.firstOrNull { abs(bounds.fraction(it)-position) < .012f }
        }
        if (stop != null && stop != snapped) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        snapped = stop
        zoom.set(stop ?: bounds.at(position))
    }
}

@OptIn(ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable internal fun ZoomBar(zoom: CameraZoom, modifier: Modifier = Modifier) {
    val bounds = zoom.range ?: return
    if (!zoom.available) return
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var expanded by remember(zoom,bounds) { mutableStateOf(false) }
    val value = zoom.ratio
    val mm = zoom.baseMm?.let { "约 ${(it*value).roundToInt()} mm" }
    val reading = "${value.zoomLabel()}×"
    val gesture = remember(zoom,bounds) { DialGesture(zoom,bounds) }
    val open = rememberUpdatedState(expanded)
    BackHandler(expanded) { expanded = false }
    Box(modifier.pointerInput(gesture) {
        // 长按缩放条展开拨盘后手指不抬起：同一个手势里继续横向拖动，倍率即时跟手。
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (open.value) return@awaitEachGesture
            val slop = viewConfiguration.touchSlop.let { it*it }
            // 手指静止不会有 move 事件，用超时判定长按；期间抬起或超过触控位移则放弃。
            val armed = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id }
                        ?: return@withTimeoutOrNull false
                    if (!change.pressed) return@withTimeoutOrNull false
                    val dx = change.position.x - down.position.x
                    val dy = change.position.y - down.position.y
                    if (dx*dx + dy*dy > slop) return@withTimeoutOrNull false
                }
                @Suppress("UNREACHABLE_CODE") false
            } ?: true
            if (!armed) return@awaitEachGesture
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            expanded = true
            gesture.begin()
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                change.consume()
                if (!change.pressed) break
                gesture.drag(change.position.x - change.previousPosition.x, size.width.toFloat(), haptic)
            }
        }
    }.semantics {
        onLongClick("展开变焦拨盘") {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            expanded = true
            true
        }
    }) {
    AnimatedContent(targetState = expanded,transitionSpec = {
        (fadeIn(tween(150)) + scaleIn(initialScale = .95f)) togetherWith
            (fadeOut(tween(90)) + scaleOut(targetScale = .95f))
    },contentAlignment = Alignment.TopCenter,label = "zoom expand") { open ->
        if (open) {
        Column(Modifier.widthIn(max = 354.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .background(glass),horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp,end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                // 读数与收起分列，大字号和高倍率只滚动读数，不挤占触区或改变拨盘高度。
                Text(listOfNotNull(reading,mm).joinToString(" · "),
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),color = gold,
                    fontWeight = FontWeight.SemiBold,fontSize = 16.sp,maxLines = 1)
                TextButton({ expanded = false },Modifier.sizeIn(minWidth = 48.dp,minHeight = 48.dp)) {
                    Text("收起",color = Color.White)
                }
            }
            ZoomDial(zoom,bounds,gesture)
        }
    } else {
        // FinderArea 根据工具栏高度缩放画面。给中间倍率的双行读数预留固定空间。
        val density = LocalDensity.current
        val height = with(density) { maxOf(48.dp,36.sp.toDp()) }
        val readoutWidth = with(density) { maxOf(82.dp,68.sp.toDp() + 12.dp) }
        Row(Modifier.height(height).clip(CircleShape).background(glass)
            .semantics { testTagsAsResourceId = true }.horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically) {
            for (stop in bounds.presets) {
                val active = abs(stop-value) < .005f
                val label = remember(stop) { stop.zoomLabel() }
                val width = with(density) { maxOf(48.dp,((label.length+1)*10).sp.toDp()+10.dp) }
                val tag = "fg_zoom_" + label.replace('.','_') + if (active) "_on" else ""
                // 长按由 ZoomBar 的包裹层统一处理（长按后不抬指即可拖动拨盘）。
                val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                val pressed by source.collectIsPressedAsState()
                Box(Modifier.size(width,height).testTag(tag)
                    .combinedClickable(interactionSource = source,indication = null,role = Role.Button,onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        zoom.switchTo(scope,stop)
                    }).semantics { contentDescription = "切换到 $label 倍"; selected = active },
                    contentAlignment = Alignment.Center) {
                    // 按压只点亮可见的胶囊，不再在 48dp 触控盒里露出方形/椭圆形按压块。
                    val tint = when {
                        active -> Color.White.copy(.16f)
                        pressed -> Color.White.copy(.10f)
                        else -> Color.Transparent
                    }
                    // 高亮底色保持正圆：单个数字是圆形，"1×" 这类宽标签才是胶囊。
                    Box(Modifier.clip(CircleShape).background(tint)
                        .sizeIn(minWidth = 33.dp,minHeight = 33.dp).padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center) {
                        Text(if (active) "$label×" else label,
                            color = if (active) gold else Color.White,fontSize = 14.sp,lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,maxLines = 1)
                    }
                }
            }
            val between = bounds.presets.none { abs(it-value) < .005f }
            Box(Modifier.width(1.dp).height(17.dp).background(Color.White.copy(.3f)))
            val readSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            Column(Modifier.size(readoutWidth,height)
                .clickable(readSource,null,role = Role.Button) { expanded = true }
                .semantics { contentDescription = "展开变焦拨盘"; stateDescription = listOfNotNull(reading,mm).joinToString() }
                .padding(horizontal = 4.dp),horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Text(if (between) reading else mm ?: "刻度",color = gold,fontSize = 13.sp,lineHeight = 17.sp,maxLines = 1)
                if (between && mm != null) Text(mm,color = Color.White,fontSize = 11.sp,lineHeight = 15.sp,maxLines = 1)
            }
        }
    }
}
}
}

@Composable private fun ZoomDial(zoom: CameraZoom, bounds: ZoomRange, gesture: DialGesture) {
    val haptic = LocalHapticFeedback.current
    val value = zoom.ratio
    val ticks = remember(bounds) { bounds.presets.map(bounds::fraction) }
    Canvas(Modifier.fillMaxWidth().height(64.dp)
        .semantics {
            contentDescription = "变焦倍率"
            stateDescription = "${value.zoomLabel()} 倍"
            progressBarRangeInfo = ProgressBarRangeInfo(value,bounds.min..bounds.max)
            setProgress { zoom.set(it); true }
        }
        .pointerInput(gesture) {
            detectHorizontalDragGestures(onDragStart = { gesture.begin() }) { change, delta ->
                change.consume()
                // 刻度盘像尺子一样跟手：向左拖把右侧的高倍刻度拉进中心（放大），向右拖把左侧低倍刻度拉回中心（缩小）。
                gesture.drag(delta, size.width.toFloat(), haptic)
            }
        }) {
        // 拨盘尺寸固定，倍率要在绘制里读取才会跟着移动。
        val position = bounds.fraction(zoom.ratio)
        val radius = size.width*.88f
        val pivot = Offset(center.x,radius+12.dp.toPx())
        fun tick(p: Float, length: Dp, color: Color, width: Dp) {
            // 左小右大；刻度随手指同向滑动，中心金线下的刻度就是当前倍率。
            val angle = (p-position)*2.4f
            if (abs(angle) > .64f) return
            val direction = Offset(sin(angle),-cos(angle))
            drawLine(color,pivot+direction*radius,pivot+direction*(radius-length.toPx()),width.toPx(),StrokeCap.Round)
        }
        for (i in 0..100) tick(i/100f,if (i%5 == 0) 15.dp else 7.dp,Color.White.copy(.62f),1.dp)
        ticks.forEach { tick(it,21.dp,Color.White,2.dp) }
        tick(position,32.dp,gold,3.dp)
    }
}
