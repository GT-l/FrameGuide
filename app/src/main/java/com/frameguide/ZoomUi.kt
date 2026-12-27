package com.frameguide

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*

private val glass = Color(0xd917171a)

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun ZoomBar(zoom: CameraZoom, modifier: Modifier = Modifier) {
    val bounds = zoom.range ?: return
    if (!zoom.available) return
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var expanded by remember(zoom,bounds) { mutableStateOf(false) }
    val value = zoom.ratio
    val mm = zoom.baseMm?.let { "约 ${(it*value).roundToInt()} mm" }
    val reading = "${value.zoomLabel()}×"
    BackHandler(expanded) { expanded = false }
    if (expanded) {
        Column(modifier.widthIn(max = 354.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .background(glass),horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth(),contentAlignment = Alignment.Center) {
                Text(listOfNotNull(reading,mm).joinToString("  ·  "),color = gold,
                    fontWeight = FontWeight.SemiBold,fontSize = 16.sp)
                TextButton({ expanded = false },Modifier.align(Alignment.CenterEnd)) { Text("收起",color = Color.White) }
            }
            ZoomDial(zoom,bounds)
        }
    } else {
        Row(modifier.clip(CircleShape).background(glass).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically) {
            for (stop in bounds.presets) {
                val active = abs(stop-value) < .005f
                val label = stop.zoomLabel()
                Box(Modifier.sizeIn(minWidth = 48.dp,minHeight = 48.dp).clip(CircleShape)
                    .combinedClickable(role = Role.Button,onLongClickLabel = "展开变焦拨盘",
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            expanded = true
                        },onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            zoom.switchTo(scope,stop)
                        }).semantics { contentDescription = "切换到 $label 倍"; selected = active },
                    contentAlignment = Alignment.Center) {
                    Text(if (active) "$label×" else label,
                        Modifier.background(if (active) Color.White.copy(.16f) else Color.Transparent,CircleShape)
                            .padding(horizontal = 8.dp,vertical = 7.dp),
                        color = if (active) gold else Color.White,fontSize = 14.sp,fontWeight = FontWeight.SemiBold)
                }
            }
            val between = bounds.presets.none { abs(it-value) < .005f }
            Box(Modifier.width(1.dp).height(17.dp).background(Color.White.copy(.3f)))
            Column(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { expanded = true }
                .semantics { contentDescription = "展开变焦拨盘"; stateDescription = listOfNotNull(reading,mm).joinToString() }
                .padding(horizontal = 12.dp),horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Text(if (between) reading else mm ?: "刻度",color = gold,fontSize = 13.sp,maxLines = 1)
                if (between && mm != null) Text(mm,color = Color.White,fontSize = 11.sp,maxLines = 1)
            }
        }
    }
}

@Composable private fun ZoomDial(zoom: CameraZoom, bounds: ZoomRange) {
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
        .pointerInput(zoom,bounds) {
            var position = 0f
            var snapped: Float? = null
            detectHorizontalDragGestures(onDragStart = {
                position = bounds.fraction(zoom.ratio)
                snapped = zoom.ratio
            }) { change, delta ->
                change.consume()
                position = (position+delta/size.width).coerceIn(0f,1f)
                val stop = when (position) {
                    0f -> bounds.min
                    1f -> bounds.max
                    else -> bounds.presets.firstOrNull { abs(bounds.fraction(it)-position) < .012f }
                }
                if (stop != null && stop != snapped) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                snapped = stop
                zoom.set(stop ?: bounds.at(position))
            }
        }) {
        val position = bounds.fraction(value)
        val radius = size.width*.88f
        val pivot = Offset(center.x,radius+12.dp.toPx())
        fun tick(p: Float, length: Dp, color: Color, width: Dp) {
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
