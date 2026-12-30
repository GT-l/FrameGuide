package com.frameguide

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** Monotonic elapsed times only. Missing callbacks remain blank, including failed publication. */
internal class CaptureTiming(
    private val live: Boolean, private val graded: Boolean,
    private val clock: () -> Long = SystemClock::elapsedRealtime
) {
    private val start = clock()
    private var exposure: Long? = null
    private var jpeg: Long? = null
    @Volatile private var published: Long? = null
    private var finished = false

    fun exposure() { if (exposure == null) exposure = clock() - start }
    fun jpeg() { if (jpeg == null) jpeg = clock() - start }
    fun published() { published = clock() - start }

    fun finish(): String? {
        if (finished) return null
        finished = true
        return listOf(live,graded,exposure,jpeg,published,clock()-start).joinToString(",") { it?.toString().orEmpty() }
    }
}

/** Main-thread-only, scoped to this activity. No media identifiers, paths or wall clock times. */
internal class CaptureLog {
    private val rows = ArrayDeque<String>()
    var count by mutableIntStateOf(0)
        private set
    fun record(row: String) {
        if (rows.size == 100) rows.removeFirst()
        rows.addLast(row)
        count = rows.size
    }
    fun clear() { rows.clear(); count = 0 }
    fun csv() = "live_requested,grade_requested,exposure_ms,jpeg_ms,published_ms,finished_ms\n" +
        rows.joinToString("\n",postfix = if (rows.isEmpty()) "" else "\n")
}
