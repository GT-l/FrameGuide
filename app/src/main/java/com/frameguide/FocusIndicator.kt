package com.frameguide

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlin.math.*

internal fun evDrag(initial: Int, distance: Float, track: Float, range: IntRange): Int =
    (initial-distance/track.coerceAtLeast(1f)*(range.last-range.first)).roundToInt().coerceIn(range)

@Composable internal fun FocusIndicator(rig: CameraRig, studio: Studio? = null) {
    if (!rig.canTouch) return
    val mark = rig.focusMark
    val area = studio?.crop
    val viewport = studio?.viewport
    fun center(hold: Boolean): Boolean {
        val x = if (area == null || viewport == null) .5f else (area.x+area.width*.5f)/viewport.width.coerceAtLeast(1)
        val y = if (area == null || viewport == null) .5f else (area.y+area.height*.5f)/viewport.height.coerceAtLeast(1)
        rig.focus(x,y,hold)
        return true
    }
    val af = rig.limits.canFocus && rig.pro.values.focus == null
    val label = when {
        rig.locks.any -> rig.locks.label
        rig.holding -> "正在锁定…"
        mark?.hold == true -> "锁定未确认"
        rig.focusing -> if (af) "对焦中…" else "测光中…"
        mark?.success == true && af -> "已对焦"
        mark?.success == true -> "已测光"
        mark?.success == false && af -> "未确认对焦"
        else -> "曝光补偿"
    }
    var dragging by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize().semantics {
        contentDescription = "取景画面"
        onClick("中央对焦并测光") { center(false) }
        onLongClick("锁定对焦和曝光") { center(true) }
        if (mark != null) stateDescription = label
    }) {
        if (mark == null) return@BoxWithConstraints
        LaunchedEffect(mark,rig.ev,dragging) {
            if (!dragging && !rig.holding && !rig.focusing) {
                kotlinx.coroutines.delay(3500)
                rig.dismissFocus(mark)
            }
        }
        val cx = maxWidth*mark.x
        val cy = maxHeight*mark.y
        val tint = if (mark.success == false && af) recordingRed else gold
        val track = minOf(112.dp,(maxHeight-64.dp).coerceAtLeast(36.dp))
        val top = (cy-track/2-16.dp).coerceIn(0.dp,(maxHeight-track-32.dp).coerceAtLeast(0.dp))
        val left = (if (cx+80.dp < maxWidth) cx+26.dp else cx-74.dp).coerceIn(0.dp,(maxWidth-48.dp).coerceAtLeast(0.dp))
        Canvas(Modifier.fillMaxSize()) {
            val side = 48.dp.toPx()
            val origin = Offset(mark.x*size.width-side/2,mark.y*size.height-side/2)
            drawRect(Color.Black.copy(.45f),origin,Size(side,side),style=Stroke(3.dp.toPx()))
            drawRect(tint,origin,Size(side,side),style=Stroke(1.5.dp.toPx()))
        }
        if (rig.canAdjust) {
            val range = rig.limits.evRange
            val f = (range.last-rig.ev).toFloat()/(range.last-range.first)
            Canvas(Modifier.offset(left,top).size(48.dp,track+32.dp).semantics {
                contentDescription = "拖动调节曝光"
                stateDescription = rig.evLabel
                setProgress { rig.adjustEv(it.roundToInt()); true }
                progressBarRangeInfo = ProgressBarRangeInfo(rig.ev.toFloat(),range.first.toFloat()..range.last.toFloat(),range.last-range.first-1)
                onClick("曝光归零") { rig.adjustEv(0); true }
            }.pointerInput(rig,range,track) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val initial = rig.ev
                    var moved = false
                    dragging = true
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.singleOrNull() ?: break
                            val dy = change.position.y-down.position.y
                            if (abs(dy) > viewConfiguration.touchSlop) moved = true
                            if (moved) rig.adjustEv(evDrag(initial,dy,track.toPx(),range))
                            change.consume()
                            if (!change.pressed) {
                                if (!moved) rig.adjustEv(0)
                                break
                            }
                        }
                    } finally { dragging = false }
                }
            }) {
                val x = size.width/2
                val y = 16.dp.toPx()+track.toPx()*f
                val sun = Offset(x,y)
                drawLine(Color.Black.copy(.45f),Offset(x,16.dp.toPx()),Offset(x,size.height-16.dp.toPx()),3.dp.toPx())
                drawLine(gold,Offset(x,16.dp.toPx()),Offset(x,size.height-16.dp.toPx()),1.dp.toPx())
                drawCircle(ink.copy(.7f),14.dp.toPx(),sun)
                drawCircle(gold,5.dp.toPx(),sun)
                repeat(8) {
                    val a = it*PI/4
                    val ray = Offset(cos(a).toFloat(),sin(a).toFloat())
                    drawLine(gold,sun+ray*7.dp.toPx(),sun+ray*10.dp.toPx(),1.5.dp.toPx())
                }
            }
        }
        val y = if (top > (if (studio == null) 106.dp else 52.dp)) top-48.dp else (top+track+32.dp).coerceAtMost((maxHeight-44.dp).coerceAtLeast(0.dp))
        val compact = maxWidth.value / androidx.compose.ui.platform.LocalDensity.current.fontScale < 250f
        val locked = rig.holding
        val action = if (locked) "解锁" else if (rig.ev != 0 && rig.canAdjust) "归零" else "关闭"
        Box(Modifier.fillMaxWidth().offset(y=y),contentAlignment=androidx.compose.ui.Alignment.Center) {
            Row(Modifier.background(ink.copy(.9f),CircleShape).clickable {
                if (!locked && rig.canAdjust) rig.adjustEv(0)
                rig.unlock()
            }.semantics { contentDescription = action }.padding(horizontal=10.dp,vertical=8.dp),
                verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                val summary = when {
                    !compact -> label + if (rig.canAdjust) "  "+rig.evLabel else ""
                    rig.locks.af && rig.locks.ae -> "AE/AF 锁定"
                    rig.canAdjust && !locked -> rig.evLabel
                    else -> label
                }
                Text(summary,Modifier.weight(1f,fill=false),color=gold,fontSize=12.sp,maxLines=1,
                    overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text("  ·  "+action,color=Color.White,fontSize=12.sp,maxLines=1)
            }
        }
    }
}
