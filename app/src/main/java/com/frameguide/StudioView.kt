package com.frameguide

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlin.math.*

internal val lime = gold

/** 跟拍只在「微调」或没有相机时缩放参考图。双指松开后不能误拖模板。 */
internal fun Modifier.finderGesture(
    zoom: CameraZoom, studio: Studio? = null, rig: CameraRig? = null
): Modifier {
    val pose = studio?.mode == Mode.POSE && studio.referenceVisible
    val camera = zoom.available && studio?.menu != Menu.EDIT && studio?.ready != false
    val area = studio?.crop
    val viewWidth = studio?.viewport?.width ?: 0
    val viewHeight = studio?.viewport?.height ?: 0
    val focus = rig != null && rig.limits.canFocus && studio?.ready == true && studio.menu == null &&
        area != null && viewWidth > 0 && viewHeight > 0
    val depthTap = studio?.professional == true && studio.depth != null
    if (!camera && !pose && !focus && !depthTap) return this
    return pointerInput(zoom,pose,camera,depthTap,studio?.photo,focus,area,viewWidth,viewHeight) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var started = false
            var pinching = false
            var moved = false
            do {
                val event = awaitPointerEvent()
                val scale = event.calculateZoom()
                if (camera && event.changes.size >= 2) pinching = true
                if ((event.changes.first().position-down.position).getDistance() > viewConfiguration.touchSlop)
                    moved = true
                if (pinching) {
                    if (scale != 1f) zoom.set(zoom.ratio * scale)
                    event.changes.forEach { it.consume() }
                } else if (pose && studio != null) {
                    val pan = event.calculatePan()
                    if (started || moved || scale != 1f) {
                        if (!started) studio.checkpoint()
                        started = true
                        studio.edit { it.move(pan.x/size.width, pan.y/size.height,scale) }
                        event.changes.forEach { it.consume() }
                    }
                }
            } while (event.changes.any { it.pressed })
            // 单指轻点且未拖动：按成片框换算到预览坐标后对焦并测光。
            if (depthTap && !started && !pinching && !moved && studio != null) {
                studio.depth = studio.depth?.copy(x=(down.position.x/size.width).coerceIn(0f,1f),
                    y=(down.position.y/size.height).coerceIn(0f,1f))
            }
            if (focus && !started && !pinching && !moved && area != null) {
                rig?.focus((area.x+down.position.x)/viewWidth,(area.y+down.position.y)/viewHeight)
            }
        }
    }
}

@Composable internal fun BoxScope.Overlay(s: Studio, lens: LensFrame?) {
    val poseMode = s.mode == Mode.POSE && s.referenceVisible
    val frameMode = s.mode == Mode.FRAME && s.framing != Framing.FREE
    val place = s.template?.place ?: Placement()
    // 绘制内容只在尺寸或状态变化时重画，镜头框与模板透明度要在绘制里读取。
    val currentLens by rememberUpdatedState(lens)
    val currentPlace by rememberUpdatedState(place)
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
            val positions = s.framing.lines
            for (x in positions) {
                drawLine(Color.White.copy(.55f), Offset(x*w,0f), Offset(x*w,h), 1.dp.toPx())
                drawLine(Color.White.copy(.55f), Offset(0f,x*h), Offset(w,x*h), 1.dp.toPx())
            }
        }
        if (poseMode) {
            val target = s.mapped?.first.orEmpty()
            if (s.layer == Layer.OUTLINE) polygon(s.mapped?.second.orEmpty(), lime.copy(currentPlace.opacity), false)
            if (s.layer == Layer.BONES && target.size == 33) for ((a,b) in links) {
                if (min(target[a].confidence,target[b].confidence) < .55f) continue
                drawLine(lime.copy(currentPlace.opacity), point(target[a]), point(target[b]), 3.dp.toPx())
                for (j in listOf(a,b)) drawCircle(Color.White.copy(currentPlace.opacity), 4.dp.toPx(), point(target[j]))
            }
            // In both silhouette and skeleton modes, show the reference photo's measured fingers and facial features.
            // No realtime scoring or speculative features; invisible / offscreen points are skipped.
            if (s.layer != Layer.PHOTO && s.showReferenceDetails) s.mappedDetails?.let { details ->
                fun features(paths: List<List<Joint>>, color: Color, width: Float) {
                    for (path in paths) {
                        for (i in 1 until path.size) {
                            val a = path[i-1]
                            val b = path[i]
                            if (min(a.confidence, b.confidence) >= .55f)
                                drawLine(color, point(a), point(b), width.dp.toPx(), cap = StrokeCap.Round)
                        }
                    }
                }
                features(details.hands, lime.copy(currentPlace.opacity), 1.7f)
                features(details.face, lime.copy(currentPlace.opacity), 1.35f)
            }
        }
        if ((frameMode && !s.free && s.portrait) || poseMode) {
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
        val lensFrame = currentLens
        if (s.mode == Mode.LENS && lensFrame?.covered == true) {
            val box = Size(w*lensFrame.width.toFloat(),h*lensFrame.height.toFloat())
            val x = (w-box.width)/2
            val y = (h-box.height)/2
            val shade = Color.Black.copy(.48f)
            drawRect(shade, size = Size(w,y))
            drawRect(shade, Offset(0f,h-y), Size(w,y))
            drawRect(shade, Offset(0f,y), Size(x,box.height))
            drawRect(shade, Offset(w-x,y), Size(x,box.height))
            drawRect(lime, Offset(x,y), box, style = Stroke(2.dp.toPx()))
        }
        if (s.showLevel && !s.free) s.horizon?.let { horizon ->
            // 使用实际裁切框。只转水平仪，网格、镜像和成片均不参与这个坐标变换。
            val sideways = horizon.quarter % 2 != 0
            val span = if (sideways) h else w
            val height = if (sideways) w else h
            val anchor = center + Offset(0f, height * .28f)
            val baseline = Offset(span * .16f, 0f)
            val arm = Offset(min(span * .12f, height * .21f), 0f)
            rotate(horizon.quarter * 90f, center) {
                drawLine(Color.White, anchor - baseline, anchor + baseline, 1.dp.toPx(), pathEffect = dash)
                rotate(horizon.tilt, anchor) {
                    drawLine(lime, anchor - arm, anchor + arm, 2.dp.toPx())
                }
            }
        }
    }
}

@Composable internal fun BoxScope.Guidance(s: Studio, label: String) {
    if (s.free && s.ready && s.error.isEmpty() && !s.loading && !s.saving) return
    val poseMode = s.mode == Mode.POSE
    val text = when {
        s.saving -> s.session?.burst?.status ?: when {
            s.captures.exposing -> "正在拍摄…"
            s.captures.waiting > 1 -> "正在保存 ${s.captures.waiting} 张…"
            else -> "正在保存照片…"
        }
        s.countdown != null -> "即将自动拍摄"
        s.ready && s.error.isEmpty() && s.selfieHint != null -> s.selfieHint.orEmpty()
        s.canShootNow -> "可以拍了 · 点快门"
        s.phase != CapturePhase.ADJUST && s.ready && s.error.isEmpty() -> when {
            s.seconds != 0 -> "保持不动 · 稳定后倒数"
            else -> "保持不动"
        }
        else -> label
    }
    val ready = s.canShootNow && !s.loading
    val motion = LocalMotionEnabled.current
    if (s.seconds > 0) {
        SelfieGuidance(s,text)
        return
    }
    if (text.isBlank()) return
    val edge by animateColorAsState(if (ready) mint else Color.Transparent,
        if (motion) tween(140) else snap(), label = "ready")
    val progress by animateFloatAsState(if (s.phase == CapturePhase.HOLD) s.progress else 0f,
        if (motion) tween(90) else snap(),label = "hold")
    val badge = Modifier.background(Color.Black.copy(.72f),RoundedCornerShape(18.dp)).padding(13.dp,7.dp)
    Column(Modifier.align(Alignment.TopCenter).padding(9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.background(Color(0xf51e1e22), RoundedCornerShape(22.dp))
            .border(1.dp, edge, RoundedCornerShape(22.dp)).padding(15.dp,9.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (ready) Glyph(Mark.CHECK,mint,18.dp)
            else if (s.phase == CapturePhase.HOLD && s.seconds == 0)
                CircularProgressIndicator(progress = { progress },modifier = Modifier.size(18.dp),
                    color = gold,trackColor = Color.White.copy(.25f),strokeWidth = 2.dp)
            Text(text,color = Color.White,fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,textAlign = TextAlign.Center)
        }
        if (poseMode && s.showScore && s.tip.score != null && s.error.isEmpty()) {
            Text("${s.tip.score} 分 · ${s.tip.details}", badge, color = gold, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** 先测量取消键，倒数和提示只使用上方剩余空间，避免三层文字在小窗内相互覆盖。 */
@Composable private fun SelfieGuidance(s: Studio, hint: String) {
    val count = s.countdown
    val motion = LocalMotionEnabled.current
    BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment = Alignment.Center) {
        val tiny = maxHeight < 104.dp
        val compact = maxHeight < 260.dp
        val showHint = count == null || maxHeight >= 80.dp + 60.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale
        val status = if (count == null) hint else "倒计时 $count 秒"
        val badge = Modifier.background(ink,panelShape).padding(10.dp,4.dp)
        Column(Modifier.fillMaxSize(),horizontalAlignment = Alignment.CenterHorizontally) {
            if (!tiny) Column(Modifier.weight(1f).fillMaxWidth(),horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceEvenly) {
                if (showHint) Text(hint,Modifier
                    .padding(3.dp).then(badge).semantics { liveRegion = LiveRegionMode.Polite }
                    .horizontalScroll(rememberScrollState()),color = Color.White,fontSize = 14.sp,maxLines = 1)
                if (count != null) {
                    val pulse = remember(count,motion) { Animatable(if (motion && !compact) 1.12f else 1f) }
                    LaunchedEffect(count,motion) { if (motion && !compact) pulse.animateTo(1f,tween(220)) }
                    Text(if (compact) status else "$count",Modifier.graphicsLayer { scaleX=pulse.value;scaleY=pulse.value }
                        .then(badge).semantics {
                            contentDescription = status
                            liveRegion = LiveRegionMode.Assertive
                        },color = gold,fontWeight = FontWeight.Bold,fontSize = if (compact) 17.sp else 40.sp)
                }
            } else Spacer(Modifier.weight(1f))
            Button({ s.cancel() },Modifier.heightIn(min = 48.dp).semantics {
                if (tiny) {
                    stateDescription = status
                    liveRegion = LiveRegionMode.Assertive
                }
            },contentPadding = PaddingValues(horizontal = 12.dp,vertical = 4.dp)) {
                val action = if (tiny && count != null) "$count 秒 · 取消" else "取消自动拍摄"
                Text(action,maxLines = 1)
            }
        }
    }
}

@Composable internal fun EditBar(s: Studio, open: (Menu) -> Unit) {
    val t = s.template ?: return
    val layers = Layer.entries.filter { when (it) {
        Layer.PHOTO -> s.photo != null
        Layer.OUTLINE -> t.outline.isNotEmpty()
        Layer.BONES -> t.joints.isNotEmpty() || t.details.hasGeometry
    } }
    Row(Modifier.widthIn(max = 460.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically) {
        SymbolButton(Mark.POSE,"模板") { open(Menu.LIBRARY) }
        SymbolButton(Mark.EYE,if (s.referenceVisible) "隐藏参考" else "显示参考",!s.referenceVisible) {
            s.toggleReference()
        }
        if (!s.referenceVisible) {
            Text("参考已隐藏",color = secondaryText,fontSize = 13.sp)
            return@Row
        }
        if (layers.size > 1) TextButton({
            s.layer = layers[(layers.indexOf(s.layer)+1)%layers.size]
        }) { Text(s.layer.label); Glyph(Mark.STACK,gold,16.dp) }
        SymbolButton(Mark.MIRROR,"镜像",t.place.mirror) {
            s.checkpoint(); s.edit { it.copy(mirror = !it.mirror) }
        }
        SymbolButton(Mark.UNDO,"撤销",enabled = s.canUndo) { s.undo() }
        TextButton({ open(Menu.EDIT) }) { Text("微调") }
        SymbolButton(Mark.SAVE,"保存模板",enabled = !s.saving && (s.photo != null || t.joints.isNotEmpty() || t.outline.isNotEmpty() || t.details.hasGeometry)) {
            open(Menu.SAVE)
        }
    }
}

@Composable internal fun PoseAdjustments(s: Studio, close: () -> Unit) {
    val t = s.template ?: return
    var dragging by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(),horizontalAlignment = Alignment.CenterHorizontally) {
        if (t.details.hasGeometry) Text(t.details.summary() + " · 仅作姿势参考",
            color = secondaryText, fontSize = 12.sp, textAlign = TextAlign.Center)
        if (t.details.hasGeometry) Choice("显示手部与面部细节",s.showReferenceDetails) {
            s.showReferenceDetails = it
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("透明度",fontSize = 14.sp)
            RoundSlider(t.place.opacity,{ value ->
                if (!dragging) s.checkpoint()
                dragging = true
                s.edit { it.copy(opacity = value) }
            },Modifier.weight(1f).semantics { contentDescription = "参考透明度" },
                valueRange = .1f..1f,onValueChangeFinished = { dragging = false })
            TextButton(close) { Text("完成") }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceEvenly) {
            for ((label,delta) in listOf("左移" to (-.02f to 0f),"右移" to (.02f to 0f),
                "上移" to (0f to -.02f),"下移" to (0f to .02f),"缩小" to (0f to 0f),"放大" to (0f to 0f))) {
                Press(label,action = {
                    s.checkpoint()
                    s.edit { it.move(delta.first,delta.second,when(label) { "缩小" -> .95f; "放大" -> 1.05f; else -> 1f }) }
                }) {
                    Text(when(label) { "左移"->"←";"右移"->"→";"上移"->"↑";"下移"->"↓";"缩小"->"−";else->"+" },
                        color = Color.White,fontSize = 22.sp)
                }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton({ s.undo() },enabled = s.canUndo) { Text("撤销") }
            TextButton({ s.checkpoint(); s.edit { Placement() } }) { Text("复位") }
            TextButton({ s.load(null,null) }) { Text("移除参考",color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable internal fun FocusIndicator(rig: CameraRig, studio: Studio) {
    if (!rig.limits.canFocus) return
    val mark = rig.focusMark
    val label = when (mark?.success) {
        true -> "已对焦"
        false -> "未能确认对焦，请重试"
        null -> null
    }
    val area = studio.crop
    val viewport = studio.viewport
    Box(Modifier.fillMaxSize().semantics {
        contentDescription = "取景画面"
        onClick("中央对焦并测光") {
            rig.focus((area.x + area.width * .5f) / viewport.width.coerceAtLeast(1),
                (area.y + area.height * .5f) / viewport.height.coerceAtLeast(1))
            true
        }
        if (label != null) {
            liveRegion = LiveRegionMode.Polite
            stateDescription = label
        }
    }) {
        if (mark != null) {
            val color = when (mark.success) { true -> mint; false -> recordingRed; null -> gold }
            Canvas(Modifier.fillMaxSize()) {
                val side = 44.dp.toPx()
                val offset = Offset(mark.x * size.width - side/2, mark.y * size.height - side/2)
                drawRect(Color.Black, offset, Size(side,side),style = Stroke(4.dp.toPx()))
                drawRect(color, offset, Size(side,side),style = Stroke(2.dp.toPx()))
            }
            if (label != null) {
                Text(label, Modifier.align(Alignment.BottomCenter).padding(6.dp)
                    .background(ink, panelShape).padding(8.dp,4.dp).clearAndSetSemantics {},
                    color = Color.White, fontSize = 13.sp)
                LaunchedEffect(mark) {
                    kotlinx.coroutines.delay(1400)
                    rig.dismissFocus(mark)
                }
            }
        }
    }
}
