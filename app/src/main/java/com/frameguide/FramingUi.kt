package com.frameguide

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import kotlin.math.roundToInt

/** 令手势和 Canvas 的局部坐标与成片框相同。 */
internal fun Modifier.insideFrame(geometry: FrameGeometry) = layout { measurable, constraints ->
    val w = constraints.maxWidth
    val h = constraints.maxHeight
    if (w == 0 || h == 0) return@layout layout(w, h) {}
    val b = geometry.box(w, h)
    val child = measurable.measure(Constraints.fixed(b.width, b.height))
    layout(w, h) { child.place(b.x, b.y) }
}

/**
 * 遮罩与成片框。这块 Canvas 尺寸恒定，Compose 换掉绘制内容后不会自行重画，
 * 因此在绘制里读取状态，画幅或遮罩变化时才会重画。
 */
@Composable internal fun FrameShade(geometry: FrameGeometry, mask: FrameMask) {
    val current by rememberUpdatedState(geometry to mask)
    Canvas(Modifier.fillMaxSize()) {
        val (shape, style) = current
        if (size.minDimension < 1f) return@Canvas
        val b = shape.box(size.width.roundToInt(), size.height.roundToInt())
        if (b.width == size.width.toInt() && b.height == size.height.toInt()) return@Canvas
        val x = b.x.toFloat()
        val y = b.y.toFloat()
        val w = b.width.toFloat()
        val h = b.height.toFloat()
        val shade = Color.Black.copy(alpha = style.opacity)
        drawRect(shade, size = Size(size.width, y))
        drawRect(shade, Offset(0f,y+h), Size(size.width, size.height-y-h))
        drawRect(shade, Offset(0f,y), Size(x,h))
        drawRect(shade, Offset(x+w,y), Size(size.width-x-w,h))
        drawRect(Color.White, Offset(x,y), Size(w,h), style = Stroke(1.dp.toPx()))
    }
}

@Composable internal fun FrameTray(
    settings: FrameSettings, change: (FrameSettings) -> Unit, details: (Boolean) -> Unit, done: () -> Unit
) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.SpaceEvenly) {
        for (ratio in listOf(PhotoRatio.STANDARD,PhotoRatio.WIDE,PhotoRatio.SQUARE,PhotoRatio.FULL,PhotoRatio.SOCIAL)) {
            Segment(ratio.label,ratio == settings.ratio) { change(settings.select(ratio)) }
        }
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceEvenly) {
        TextButton({ details(false) }) { Text("全部比例") }
        TextButton({ details(true) }) { Text("自定义") }
        TextButton(done) { Text("完成") }
    }
}

@Composable internal fun FrameOptions(settings: FrameSettings, viewport: IntSize,
                                     horizontal: Boolean, openCustom: Boolean, live: Boolean,
                                     companion: Boolean, spec: PhotoSpec, change: (FrameSettings) -> Unit) {
    var custom by rememberSaveable { mutableStateOf(openCustom || settings.ratio == PhotoRatio.CUSTOM) }
    var w by rememberSaveable { mutableStateOf(settings.width.toString()) }
    var h by rememberSaveable { mutableStateOf(settings.height.toString()) }
    if (custom) {
        val width = w.toFloatOrNull() ?: 0f
        val height = h.toFloatOrNull() ?: 0f
        val valid = FrameSettings.validDimensions(width,height)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val keys = KeyboardOptions(keyboardType = KeyboardType.Decimal)
            OutlinedTextField(w,{ w = it.take(12) },Modifier.weight(1f),label = { Text("宽") },
                keyboardOptions = keys,singleLine = true,shape = panelShape)
            OutlinedTextField(h,{ h = it.take(12) },Modifier.weight(1f),label = { Text("高") },
                keyboardOptions = keys,singleLine = true,shape = panelShape)
        }
        if (!valid) Text("宽高各填 0.01 至 10000，比例限 1:4 到 4:1",color = MaterialTheme.colorScheme.error)
        Button({
            change(settings.copy(width = width,height = height).select(PhotoRatio.CUSTOM))
            custom = false
        },Modifier.fillMaxWidth(),enabled = valid) { Text("应用自定义比例") }
    }
    SectionLabel("照片比例")
    val screen = LocalConfiguration.current
    val columns = ((screen.screenWidthDp.coerceAtMost(580)-36)/(27 + 46*screen.fontScale)).toInt().coerceIn(2,4)
    Column(Modifier.background(card,androidx.compose.foundation.shape.RoundedCornerShape(18.dp))) {
        for (group in PhotoRatio.entries.chunked(columns)) Row(Modifier.fillMaxWidth()) {
            for (ratio in group) Segment(ratio.label,
                if (custom) ratio == PhotoRatio.CUSTOM else settings.ratio == ratio,Modifier.weight(1f)) {
                custom = ratio == PhotoRatio.CUSTOM
                if (!custom) change(settings.select(ratio))
            }
            repeat(columns-group.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    if (settings.ratio != PhotoRatio.FILL && settings.ratio != PhotoRatio.SQUARE) {
        SectionLabel("方向")
        Group { Strip {
            for (d in FrameDirection.entries) Segment(d.label,d == settings.direction) {
                change(settings.copy(direction = d,offset = .5f))
            }
        } }
    }
    if (viewport.width > 0 && viewport.height > 0) {
        val b = settings.geometry(horizontal).box(viewport.width,viewport.height)
        if (b.size != viewport) {
            SectionLabel("框外显示")
            Group {
                Strip {
                    for (m in FrameMask.entries) Segment(m.label,m == settings.mask) { change(settings.copy(mask = m)) }
                }
                val axis = if (b.width < viewport.width) "左 → 右" else "上 → 下"
                Text("裁切位置 · $axis",style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    RoundSlider(settings.offset,{ change(settings.copy(offset = it)) },
                        Modifier.weight(1f).semantics { contentDescription = "裁切位置" })
                    TextButton({ change(settings.copy(offset = .5f)) }) { Text("居中") }
                }
            }
        }
    }
    SectionLabel("保存到相册")
    Group {
        for (o in PhotoOutput.entries) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .selectable(settings.output == o,role = androidx.compose.ui.semantics.Role.RadioButton) {
                    change(settings.copy(output = o))
                },verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(o.label,Modifier.weight(1f))
                if (settings.output == o) Glyph(Mark.CHECK,gold,20.dp)
            }
        }
    }
    when {
        live -> Note("实况原图以 MP.jpg 结尾，包含框外内容。另存的裁切或调色成片是静态照片。" +
            if (companion) "另存的短片需要单独删除。" else "未开启独立短片。")
        spec.hdr -> Note("HDR 开启时保留包含框外内容的 HDR 原图。")
        settings.output != PhotoOutput.CROP -> Note("原图包含框外内容。无裁切且未调色时只保存一张。")
        else -> Note("处理失败时不会自动将原图写入相册。")
    }
    if (spec.raw) Note("另存的 RAW 文件保留完整取景范围。")
    TextButton({ custom = false; w = "3.0"; h = "2.0"; change(FrameSettings()) }) { Text("恢复默认画幅") }
}

/** 裁切框仅在一条轴上有移动余量。拖动期间不要重启 pointerInput。 */
@Composable internal fun PositionHandle(geometry: FrameGeometry, change: (Float) -> Unit) {
    val latest by rememberUpdatedState(geometry)
    val applyOffset by rememberUpdatedState(change)
    Box(Modifier.fillMaxSize().pointerInput(geometry.aspect) {
        var offset = 0f
        detectDragGestures(onDragStart = { offset = latest.offset }) { event, delta ->
            val b = latest.box(size.width, size.height)
            val step = when {
                b.width < size.width -> delta.x / (size.width - b.width)
                b.height < size.height -> delta.y / (size.height - b.height)
                else -> return@detectDragGestures
            }
            event.consume()
            offset = (offset + step).coerceIn(0f, 1f)
            applyOffset(offset)
        }
    })
}
