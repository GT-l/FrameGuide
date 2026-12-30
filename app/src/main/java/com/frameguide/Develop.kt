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

// Both renderers execute this same function after the original LUT sample.
internal const val GRADE_GLSL = """
uniform vec4 light;
uniform vec3 chroma;
vec3 finishGrade(vec3 c) {
    float y = dot(c, vec3(0.2126,0.7152,0.0722));
    float delta = light.x*0.25 + (light.w*(1.0-y)*(1.0-y) + light.z*y*y)*0.3;
    vec3 sat = y + (c-y)*(1.0+chroma.x);
    return clamp((sat-0.5)*(1.0+light.y*0.7)+0.5+delta+
        vec3(chroma.y,-chroma.z,-chroma.y)*0.12,0.0,1.0);
}
"""

internal fun Develop.upload(light: Int, chroma: Int) {
    android.opengl.GLES30.glUniform4f(light,brightness,contrast,highlights,shadows)
    android.opengl.GLES30.glUniform3f(chroma,saturation,warmth,tint)
}

internal fun Develop.color(pixel: Int): Int {
    val red = (pixel ushr 16 and 255)/255f
    val green = (pixel ushr 8 and 255)/255f
    val blue = (pixel and 255)/255f
    val y = .2126f*red + .7152f*green + .0722f*blue
    val delta = brightness*.25f + (shadows*(1-y)*(1-y) + highlights*y*y)*.3f
    fun adjust(c: Float, bias: Float) = (((y + (c-y)*(1+saturation)-.5f)*
        (1+contrast*.7f)+.5f+delta+bias*.12f).coerceIn(0f,1f)*255).roundToInt()
    return (pixel and 0xff000000.toInt()) or (adjust(red,warmth) shl 16) or
        (adjust(green,-tint) shl 8) or adjust(blue,-warmth)
}

internal val neutralTone = Develop()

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
}
