package com.frameguide

import android.content.Context
import android.hardware.*
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.view.Surface
import android.view.View
import androidx.compose.runtime.*
import kotlin.math.*

// 重力传感器沿设备自然坐标系给值。quarter 表示基准线在画布上顺时针旋转的直角数。
// 正偏角表示屏幕右边更高，故水平线在向下为正的 Canvas 上向右下倾斜。
internal data class Horizon(val quarter: Int, val tilt: Float) {
    fun forDisplay(rotation: Int): Horizon {
        val turns = when (rotation) {
            Surface.ROTATION_90 -> 1
            Surface.ROTATION_180 -> 2
            Surface.ROTATION_270 -> 3
            else -> 0
        }
        return copy(quarter = (quarter - turns + 4) % 4)
    }
}

internal fun gravityHorizon(x: Float, y: Float, previous: Horizon?): Horizon? {
    if (!x.isFinite() || !y.isFinite() || hypot(x,y) < 4f) return null
    val angle = Math.toDegrees(atan2(x,y).toDouble()).roundToInt()
    fun deviation(q: Int) = (angle - q * 90 + 540) % 360 - 180
    // 在自然坐标中保留 5° 滞回，避免 45° 附近基准边来回跳动。
    val q = previous?.quarter?.takeIf { abs(deviation(it)) <= 50 }
        ?: ((angle + 405) / 90) % 4
    return Horizon(q, deviation(q).toFloat())
}

@Composable internal fun observeRotation(view: View, active: Boolean, studio: Studio): Int {
    var rotation by remember(view) { mutableIntStateOf(view.display?.rotation ?: Surface.ROTATION_0) }
    DisposableEffect(active, view, studio, studio.showLevel) {
        val displays = view.context.getSystemService(DisplayManager::class.java)
        val sensors = view.context.getSystemService(SensorManager::class.java)
        var natural: Horizon? = null
        val displayListener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) = Unit
            override fun onDisplayRemoved(id: Int) = Unit
            override fun onDisplayChanged(id: Int) {
                view.display?.let {
                    rotation = it.rotation
                    studio.horizon = natural?.forDisplay(rotation)
                }
            }
        }
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                natural = gravityHorizon(event.values[0], event.values[1], natural)
                studio.horizon = natural?.forDisplay(rotation)
            }
        }
        if (active) {
            displayListener.onDisplayChanged(0)
            displays.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
            if (studio.showLevel) sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let {
                sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI)
            }
        }
        onDispose {
            displays.unregisterDisplayListener(displayListener)
            sensors.unregisterListener(listener)
            studio.horizon = null
        }
    }
    return rotation
}

@Composable internal fun SpeakCountdown(context: Context, studio: Studio, active: Boolean) {
    if (!studio.voice || !active) return
    var speaker by remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(context) {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context.applicationContext) { status ->
            val tts = engine
            if (status == TextToSpeech.SUCCESS && tts != null) {
                val voice = tts.voices?.firstOrNull { it.locale.language == "zh" && !it.isNetworkConnectionRequired }
                if (voice != null && tts.setVoice(voice) == TextToSpeech.SUCCESS) speaker = tts
            }
        }
        onDispose { engine?.shutdown(); engine = null }
    }
    LaunchedEffect(studio.countdown, speaker) {
        val n = studio.countdown
        if (n == null) speaker?.stop()
        else speaker?.speak(n.toString(), TextToSpeech.QUEUE_FLUSH, null, "timer")
    }
}
