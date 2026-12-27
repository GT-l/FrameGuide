package com.frameguide

import android.app.Activity
import android.os.*
import android.view.Window
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlin.math.ceil

/** 只保留耗时，不保留画面或关键点。按最近 120 次分析计算 P95。 */
internal class FrameStats {
    private val durations = ArrayDeque<Long>()
    private var drawn = 0
    private var delivered = 0
    fun draw() { drawn++ }
    fun analysis(elapsed: Long, accepted: Boolean) {
        if (accepted) delivered++
        if (durations.size == 120) durations.removeFirst()
        durations.addLast(elapsed)
    }
    fun percentile(): Long? = durations.sorted().getOrNull(ceil(.95*durations.size).toInt()-1)
    fun report(intervalMs: Long): String {
        fun fps(count: Int) = (count * 1000.0 / intervalMs.coerceAtLeast(1)).pretty()
        val report = "界面 ${fps(drawn)} · 分析 ${fps(delivered)} FPS · P95 ${percentile() ?: "—"} ms"
        drawn = 0
        delivered = 0
        return report
    }
}

@Composable internal fun Activity.monitor(studio: Studio, active: Boolean): String {
    if (!active || !studio.diagnostics) return ""
    val stats = remember { FrameStats() }
    var report by remember { mutableStateOf("采样中…") }
    DisposableEffect(stats) {
        studio.stats = stats
        val listener = Window.OnFrameMetricsAvailableListener { _, _, _ -> stats.draw() }
        window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        onDispose {
            studio.stats = null
            window.removeOnFrameMetricsAvailableListener(listener)
        }
    }
    LaunchedEffect(stats) {
        val power = getSystemService(PowerManager::class.java)
        var then = SystemClock.elapsedRealtime()
        while (isActive) {
            delay(2000)
            val pss = withContext(Dispatchers.IO) { Debug.getPss() / 1024 }
            val now = SystemClock.elapsedRealtime()
            report = stats.report(now-then) + " · $pss MB · 热状态 ${power.currentThermalStatus}"
            then = now
        }
    }
    return report
}
