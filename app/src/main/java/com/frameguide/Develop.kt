package com.frameguide

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

@Serializable
internal data class Develop(val brightness: Float = 0f, val contrast: Float = 0f,
    val highlights: Float = 0f, val shadows: Float = 0f, val saturation: Float = 0f,
    val warmth: Float = 0f, val tint: Float = 0f) {
    init { require(values().all { it in -1f..1f }) }
    fun values() = listOf(brightness,contrast,highlights,shadows,saturation,warmth,tint)
    fun set(index: Int, value: Float) = when (index) {
        0 -> copy(brightness = value)
        1 -> copy(contrast = value)
        2 -> copy(highlights = value)
        3 -> copy(shadows = value)
        4 -> copy(saturation = value)
        5 -> copy(warmth = value)
        else -> copy(tint = value)
    }
}

internal data class DevelopInput(val source: Grade?, val tone: Develop) {
    fun render(): Grade? {
        if (tone == Develop()) return source
        val cube = CubeLut.generate { r,g,b ->
            val argb = source?.let {
                val pixel = (r*255).roundToInt().shl(16) or (g*255).roundToInt().shl(8) or (b*255).roundToInt()
                it.lut.color(pixel,it.strength)
            }
            val red = if (argb == null) r else (argb ushr 16 and 255)/255f
            val green = if (argb == null) g else (argb ushr 8 and 255)/255f
            val blue = if (argb == null) b else (argb and 255)/255f
            val y = .2126f*red + .7152f*green + .0722f*blue
            val delta = tone.brightness*.25f + tone.shadows*(1-y)*(1-y)*.3f + tone.highlights*y*y*.3f
            fun adjust(c: Float, bias: Float) = ((y + (c-y)*(1+tone.saturation)-.5f)*
                (1+tone.contrast*.7f)+.5f+delta+bias*.12f).coerceIn(0f,1f)
            floatArrayOf(adjust(red,tone.warmth),adjust(green,-tone.tint),adjust(blue,-tone.warmth))
        }
        return Grade(cube,1f)
    }
}

@Composable internal fun DevelopBar(state: ColorState) {
    var index by remember { mutableIntStateOf(-1) }
    val labels = listOf("亮度","对比","高光","阴影","饱和","暖调","色调")
    Strip {
        for ((i,label) in labels.withIndex()) Segment(label,index == i) { index = if (index == i) -1 else i }
        TextButton({ state.tone = Develop() }) { Text("重置后期") }
    }
    if (index >= 0) {
        val value = state.tone.values()[index]
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("后期 ${labels[index]} ${(100*value).roundToInt()}")
            RoundSlider(value,{ state.tone = state.tone.set(index,it) },Modifier.weight(1f),-1f..1f)
            TextButton({ state.tone = state.tone.set(index,0f) }) { Text("复位") }
        }
    }
    if (state.developing) LinearProgressIndicator(Modifier.fillMaxWidth())
}
