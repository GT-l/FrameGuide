package com.frameguide

import androidx.compose.foundation.Canvas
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

@Composable internal fun FrameShade(geometry: FrameGeometry, mask: FrameMask) {
    Canvas(Modifier.fillMaxSize()) {
        if (size.minDimension < 1f) return@Canvas
        val b = geometry.box(size.width.roundToInt(), size.height.roundToInt())
        if (b.width == size.width.toInt() && b.height == size.height.toInt()) return@Canvas
        val x = b.x.toFloat()
        val y = b.y.toFloat()
        val w = b.width.toFloat()
        val h = b.height.toFloat()
        val shade = Color.Black.copy(alpha = mask.opacity)
        drawRect(shade, size = Size(size.width, y))
        drawRect(shade, Offset(0f,y+h), Size(size.width, size.height-y-h))
        drawRect(shade, Offset(0f,y), Size(x,h))
        drawRect(shade, Offset(x+w,y), Size(size.width-x-w,h))
        drawRect(Color.White, Offset(x,y), Size(w,h), style = Stroke(1.dp.toPx()))
    }
}

@Composable internal fun RatioBar(settings: FrameSettings, change: (FrameSettings) -> Unit,
                                 custom: () -> Unit) {
    Strip {
        PhotoRatio.entries.forEach { option ->
            FilterChip(settings.ratio == option, {
                if (option == PhotoRatio.CUSTOM) custom() else change(settings.select(option))
            }, { Text(option.label) })
        }
    }
}

@Composable internal fun FrameOptions(settings: FrameSettings, viewport: IntSize,
                                     horizontal: Boolean, openCustom: Boolean, change: (FrameSettings) -> Unit) {
    var custom by rememberSaveable { mutableStateOf(openCustom || settings.ratio == PhotoRatio.CUSTOM) }
    Text("照片比例 · 左右滑动查看更多")
    RatioBar(settings, { custom = false; change(it) }, { custom = true })
    if (custom) {
        var w by rememberSaveable { mutableStateOf(settings.width.toString()) }
        var h by rememberSaveable { mutableStateOf(settings.height.toString()) }
        val width = w.toFloatOrNull() ?: 0f
        val height = h.toFloatOrNull() ?: 0f
        val valid = FrameSettings.validDimensions(width, height)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val keys = KeyboardOptions(keyboardType = KeyboardType.Decimal)
            OutlinedTextField(w, { w = it }, Modifier.weight(1f), label = { Text("宽") },
                keyboardOptions = keys, singleLine = true)
            OutlinedTextField(h, { h = it }, Modifier.weight(1f), label = { Text("高") },
                keyboardOptions = keys, singleLine = true)
        }
        if (!valid) Text("宽高各填 0.01 至 10000，比例限 1:4 到 4:1", color = MaterialTheme.colorScheme.error)
        Button({ change(settings.copy(width = width, height = height).select(PhotoRatio.CUSTOM)) },
            enabled = valid) { Text("应用自定义比例") }
    }
    if (settings.ratio != PhotoRatio.FILL && settings.ratio != PhotoRatio.SQUARE) {
        Strip {
            for (d in FrameDirection.entries) {
                FilterChip(d == settings.direction, { change(settings.copy(direction = d, offset = .5f)) }, { Text(d.label) })
            }
        }
    }
    if (viewport.width > 0 && viewport.height > 0) {
        val b = settings.geometry(horizontal).box(viewport.width, viewport.height)
        if (b.size != viewport) {
            Text("框外显示")
            Strip {
                for (m in FrameMask.entries) {
                    FilterChip(m == settings.mask, { change(settings.copy(mask = m)) }, { Text(m.label) })
                }
            }
            val axis = if (b.width < viewport.width) "左 → 右" else "上 → 下"
            Text("裁切位置 · $axis")
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Slider(settings.offset, { change(settings.copy(offset = it)) },
                    Modifier.weight(1f).semantics { contentDescription = "裁切位置" })
                TextButton({ change(settings.copy(offset = .5f)) }) { Text("居中") }
            }
        }
    }
    Text("保存到相册")
    Strip {
        for (o in PhotoOutput.entries) {
            FilterChip(o == settings.output, { change(settings.copy(output = o)) }, { Text(o.label) })
        }
    }
    if (settings.output != PhotoOutput.CROP) Text("原图包含框外内容。没有裁切时仅保存一张。")
    TextButton({ custom = false; change(FrameSettings()) }) { Text("恢复默认画幅") }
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
