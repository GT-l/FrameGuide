package com.frameguide

import android.app.Activity
import android.os.*
import android.view.Window
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlin.math.ceil

/** workerMs 包含模型、格式转换及场景分析。skipped 仅统计应用节流，不包含 CameraX 覆盖的旧帧。 */
internal data class AnalysisCost(val workerMs: Long, val modelMs: Long, val skipped: Int)

internal data class AnalysisTotals(
    var processed: Int = 0, var skipped: Int = 0, var rejected: Int = 0,
    var workerMs: Long = 0, var modelMs: Long = 0
)

/** 只保留耗时，不保留画面或关键点。按最近 120 次分析计算 P95。 */
internal class FrameStats {
    private val durations = ArrayDeque<Long>()
    private var drawn = 0
    private var delivered = 0
    var totals = AnalysisTotals()
        private set
    fun draw() { drawn++ }
    fun analysis(elapsed: Long, accepted: Boolean, cost: AnalysisCost) {
        if (accepted) delivered++ else totals.rejected++
        totals.processed++
        totals.skipped += cost.skipped
        totals.workerMs += cost.workerMs
        totals.modelMs += cost.modelMs
        if (durations.size == 120) durations.removeFirst()
        durations.addLast(elapsed)
    }
    fun percentile(): Long? = durations.sorted().getOrNull(ceil(.95*durations.size).toInt()-1)
    fun rates(intervalMs: Long): Pair<Double,Double> {
        val scale = 1000.0 / intervalMs.coerceAtLeast(1)
        return drawn * scale to delivered * scale
    }
    fun report(intervalMs: Long): String {
        val (ui, analysis) = rates(intervalMs)
        val report = "界面 ${ui.pretty()} · 分析 ${analysis.pretty()} FPS · P95 ${percentile() ?: "—"} ms"
        drawn = 0
        delivered = 0
        totals = AnalysisTotals()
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
            studio.samples.record(studio.mode, studio.front, studio.box.width, studio.box.height,
                now-then, stats.rates(now-then), stats.percentile(), pss.toInt(), power.currentThermalStatus,stats.totals)
            val grade = GradeProbe.latest
            report = stats.report(now-then) + " · $pss MB · 热状态 ${power.currentThermalStatus}" +
                (if (grade.isEmpty()) "" else " · 调色 $grade")
            then = now
        }
    }
    return report
}

/** 仅含数值和枚举的滚动记录，保留最近 20 分钟，不含画面、关节、文件名或设备标识。 */
internal class PerformanceLog {
    private val rows = ArrayDeque<String>()
    var count by mutableIntStateOf(0)
        private set

    fun record(mode: Mode, front: Boolean, width: Int, height: Int, interval: Long,
               fps: Pair<Double,Double>, p95: Long?, pss: Int, thermal: Int, costs: AnalysisTotals) {
        if (rows.size == 600) rows.removeFirst()
        rows.addLast(listOf(mode.name, if (front) "front" else "back", width, height, interval,
            fps.first.pretty(), fps.second.pretty(), p95 ?: "", pss, thermal,
            costs.processed, costs.skipped, costs.rejected, costs.workerMs, costs.modelMs).joinToString(","))
        count = rows.size
    }

    fun csv() = "mode,camera,width,height,interval_ms,window_fps,analysis_fps,p95_ms,pss_mb,thermal," +
        "processed_frames,throttled_frames,rejected_frames,worker_total_ms,model_total_ms\n" +
        rows.joinToString("\n", postfix = "\n")

    fun clear() { rows.clear(); count = 0 }
}
