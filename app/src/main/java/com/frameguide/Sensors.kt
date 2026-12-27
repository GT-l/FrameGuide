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

// 仅在前台采集重力。接近俯拍、仰拍时横滚角不可靠，不参与评分。
@Composable internal fun observeRotation(view: View, active: Boolean, studio: Studio): Int {
    var rotation by remember { mutableIntStateOf(Surface.ROTATION_0) }
    DisposableEffect(active, view) {
        val displays = view.context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) = Unit
            override fun onDisplayRemoved(id: Int) = Unit
            override fun onDisplayChanged(id: Int) {
                view.display?.let { rotation = it.rotation }
            }
        }
        if (active) {
            listener.onDisplayChanged(0)
            displays.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        }
        onDispose { displays.unregisterDisplayListener(listener) }
    }
    DisposableEffect(active, rotation, studio.showLevel) {
        val sensors = view.context.getSystemService(SensorManager::class.java)
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                val x = event.values[0]
                val y = event.values[1]
                val (dx,dy) = when (rotation) {
                    Surface.ROTATION_90 -> -y to x
                    Surface.ROTATION_180 -> -x to -y
                    Surface.ROTATION_270 -> y to -x
                    else -> x to y
                }
                studio.level = if (hypot(dx,dy) < 4f) null else
                    Math.toDegrees(atan2(dx,dy).toDouble()).roundToInt().toFloat()
            }
        }
        if (active && studio.showLevel) sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let {
            sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose { sensors.unregisterListener(listener); studio.level = null }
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
