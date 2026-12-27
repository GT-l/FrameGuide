package com.frameguide

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlin.math.*

internal val lime = Color(0xffd7ff65)

internal fun Modifier.editGesture(s: Studio): Modifier = pointerInput(s.mode, s.photo) {
    if (s.mode != Mode.POSE) return@pointerInput
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var started = false
        do {
            val event = awaitPointerEvent()
            val pan = event.calculatePan()
            val scale = event.calculateZoom()
            if (pan.getDistance() > .2f || scale != 1f) {
                if (!started) s.checkpoint()
                started = true
                s.edit { it.move(pan.x/size.width, pan.y/size.height, scale) }
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}

@Composable internal fun BoxScope.Overlay(s: Studio, lens: LensFrame?) {
    val poseMode = s.mode == Mode.POSE
    val frameMode = s.mode == Mode.FRAME && !s.free
    val place = s.template?.place ?: Placement()
    if (poseMode && s.layer == Layer.PHOTO) s.photo?.let {
        Image(it.asImageBitmap(), "参考图", Modifier.fillMaxSize().graphicsLayer {
            translationX = place.dx*size.width
            translationY = place.dy*size.height
            scaleX = if (place.mirror) -place.zoom else place.zoom
            scaleY = place.zoom
            alpha = place.opacity
        })
    }
    if (s.mode == Mode.SCENE) s.scene?.ghost?.let {
        Image(it.asImageBitmap(), "锁定的背景", Modifier.fillMaxSize().graphicsLayer {
            scaleX = if (s.front) -1f else 1f
            alpha = if (s.scene?.corners.isNullOrEmpty()) .45f else .22f
        }, contentScale = ContentScale.Crop)
    }
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val dash = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(),5.dp.toPx()))
        fun point(p: Joint) = Offset(p.x*w, p.y*h)
        fun polygon(points: List<Joint>, color: Color, dashed: Boolean) {
            if (points.size < 3) return
            val path = Path()
            points.forEachIndexed { i, p ->
                if (i == 0) path.moveTo(p.x*w, p.y*h) else path.lineTo(p.x*w, p.y*h)
            }
            path.close()
            drawPath(path, color, style = Stroke(2.dp.toPx(), pathEffect = if (dashed) dash else null))
        }
        if (frameMode) {
            val positions = if (s.framing == Framing.CENTER) listOf(.5f) else listOf(1f/3,2f/3)
            for (x in positions) {
                drawLine(Color.White.copy(.55f), Offset(x*w,0f), Offset(x*w,h), 1.dp.toPx())
                drawLine(Color.White.copy(.55f), Offset(0f,x*h), Offset(w,x*h), 1.dp.toPx())
            }
        }
        if (poseMode) {
            val target = s.mapped?.first.orEmpty()
            if (s.layer == Layer.OUTLINE) polygon(s.mapped?.second.orEmpty(), lime.copy(place.opacity), false)
            if (s.layer == Layer.BONES && target.size == 33) for ((a,b) in links) {
                if (min(target[a].confidence,target[b].confidence) < .55f) continue
                drawLine(lime.copy(place.opacity), point(target[a]), point(target[b]), 3.dp.toPx())
                for (j in listOf(a,b)) drawCircle(Color.White.copy(place.opacity), 4.dp.toPx(), point(target[j]))
            }
        }
        if (frameMode || poseMode) {
            for (i in listOf(0,15,16,27,28)) s.current.getOrNull(i)?.let {
                if (it.confidence >= .6f && (!frameMode || i == 0))
                    drawCircle(Color.Cyan, 4.dp.toPx(), point(it), style = Stroke(2.dp.toPx()))
            }
            s.tip.arrow?.let { (a,b) ->
                val start = point(a)
                val end = point(b)
                drawLine(lime, start, end, 3.dp.toPx(), pathEffect = dash)
                val angle = atan2(start.y-end.y, start.x-end.x)
                for (k in listOf(-.55f,.55f)) drawLine(lime, end,
                    end + Offset(cos(angle+k),sin(angle+k))*12.dp.toPx(), 3.dp.toPx())
            }
        }
        if (s.mode == Mode.SCENE) polygon(s.scene?.corners.orEmpty(), lime, true)
        if (s.mode == Mode.LENS && lens?.covered == true) {
            val box = Size(w*lens.width.toFloat(),h*lens.height.toFloat())
            val x = (w-box.width)/2
            val y = (h-box.height)/2
            val shade = Color.Black.copy(.48f)
            drawRect(shade, size = Size(w,y))
            drawRect(shade, Offset(0f,h-y), Size(w,y))
            drawRect(shade, Offset(0f,y), Size(x,box.height))
            drawRect(shade, Offset(w-x,y), Size(x,box.height))
            drawRect(lime, Offset(x,y), box, style = Stroke(2.dp.toPx()))
        }
        if (s.showLevel && !s.free) s.level?.let {
            val y = h*.78f
            val delta = tan(Math.toRadians(it.coerceIn(-35f,35f).toDouble())).toFloat()*w*.12f
            drawLine(Color.White, Offset(w*.34f,y), Offset(w*.66f,y), 1.dp.toPx(), pathEffect = dash)
            drawLine(lime, Offset(w*.38f,y-delta), Offset(w*.62f,y+delta), 2.dp.toPx())
        }
    }
}

@Composable internal fun BoxScope.Guidance(s: Studio, label: String) {
    if (s.free && s.ready && s.error.isEmpty() && !s.loading) return
    val poseMode = s.mode == Mode.POSE
    val text = when {
        s.saving -> "正在保存照片…"
        s.countdown != null -> "即将自动拍摄"
        s.canShootNow -> "✓ 可以拍了 · 点下方快门"
        s.phase != CapturePhase.ADJUST && s.ready && s.error.isEmpty() -> when {
            s.seconds != 0 && listOf(0,11,12,23,24).any { (s.current.getOrNull(it)?.confidence ?: 0f) < .6f } ->
                "自拍请露出脸、双肩和髋部"
            s.seconds != 0 -> "保持不动 · 即将开始倒数"
            else -> "保持不动"
        }
        else -> label
    }
    val badge = Modifier.background(if (s.canShootNow) lime else Color.Black.copy(.82f),
        RoundedCornerShape(16.dp)).padding(12.dp,7.dp)
    Column(Modifier.align(Alignment.TopCenter).padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, badge.semantics { liveRegion = LiveRegionMode.Polite },
            color = if (s.canShootNow) Color.Black else Color.White)
        if (s.phase == CapturePhase.HOLD && s.seconds == 0) {
            LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.width(120.dp))
        }
        if (poseMode && s.showScore && s.tip.score != null && s.error.isEmpty()) {
            Text("${s.tip.score} 分 · ${s.tip.details}", badge, color = if (s.canShootNow) Color.Black else lime, style = MaterialTheme.typography.labelMedium)
        }
    }
    s.countdown?.let { Text("$it", Modifier.align(Alignment.Center).then(badge).semantics {
        liveRegion = LiveRegionMode.Assertive
        contentDescription = "倒计时 $it 秒"
    }, color = lime,
        style = MaterialTheme.typography.displayLarge) }
}

@Composable internal fun EditBar(s: Studio) {
    val t = s.template ?: return
    var dragging by remember { mutableStateOf(false) }
    Strip {
        Layer.entries.forEach { layer ->
            val enabled = when (layer) {
                Layer.PHOTO -> s.photo != null
                Layer.OUTLINE -> t.outline.isNotEmpty()
                Layer.BONES -> t.joints.isNotEmpty()
            }
            if (enabled) FilterChip(s.layer == layer, { s.layer = layer }, { Text(layer.label) })
        }
        TextButton({ s.checkpoint(); s.edit { it.copy(mirror = !it.mirror) } }) { Text("镜像") }
        TextButton({ s.undo() }, enabled = s.canUndo) { Text("撤销") }
        TextButton({ s.checkpoint(); s.edit { Placement() } }) { Text("复位") }
        Slider(t.place.opacity, { value ->
            if (!dragging) s.checkpoint()
            dragging = true
            s.edit { it.copy(opacity = value) }
        }, Modifier.width(140.dp).semantics { contentDescription = "参考透明度" },
            valueRange = .1f..1f, onValueChangeFinished = { dragging = false })
        TextButton({ s.cancel(); s.menu = Menu.SAVE }, enabled = t.joints.isNotEmpty()) { Text("保存模板") }
        TextButton({ s.load(null, null) }) { Text("移除") }
    }
}
