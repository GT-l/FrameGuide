package com.frameguide

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** Monotonic elapsed times only. Missing callbacks remain blank, including failed publication. */
internal class CaptureTiming(
    private val live: Boolean, private val graded: Boolean, click: Long? = null,
    private val clock: () -> Long = SystemClock::elapsedRealtime
) {
    private val start = click ?: clock()
    private var exposure: Long? = null
    private var jpeg: Long? = null
    @Volatile private var published: Long? = null
    private var finished = false

    var profile = ""
    var resolution = ""
    var exposureNs: Long? = null
    val success get() = published != null
    private var processing: Long? = null
    private var decoded: Long? = null
    private var rendered: Long? = null
    private var encoded: Long? = null
    private var writing: Long? = null
    private var thumbnail: Long? = null
    private var feedback: Long? = null
    private var slot: Long? = null
    fun feedback() { feedback = clock()-start }
    fun slotReady() { if (slot == null) slot = clock()-start }
    private var requested: Long? = null
    fun requested() { requested = clock()-start }
    fun processing() { processing = clock()-start }
    fun decoded() { decoded = clock()-start }
    fun rendered() { rendered = clock()-start }
    fun encoded() { encoded = clock()-start }
    fun writing() { writing = clock()-start }
    fun thumbnail() { if (thumbnail == null) thumbnail = clock()-start }
    fun details() = listOf(profile,resolution,exposureNs,requested,processing,decoded,rendered,encoded,writing,thumbnail,feedback,slot)
        .joinToString(",") { it?.toString().orEmpty() }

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
    private val rows = ArrayDeque<Pair<String,CaptureTiming?>>()
    var count by mutableIntStateOf(0)
        private set
    fun record(timing: CaptureTiming) { timing.finish()?.let { append(it,timing) } }
    fun record(row: String) = append(row,null)
    private fun append(row: String,timing: CaptureTiming?) {
        if (rows.size == 100) rows.removeFirst()
        rows.addLast(row to timing)
        count = rows.size
    }
    fun clear() { rows.clear(); count = 0 }
    fun csv() = "live_requested,grade_requested,exposure_ms,jpeg_ms,published_ms,finished_ms,mode,resolution,exposure_ns,requested_ms,processing_ms,decoded_ms,rendered_ms,encoded_ms,writing_ms,thumbnail_ms,feedback_state_ms,slot_ready_ms\n" +
        rows.joinToString("\n",postfix = if (rows.isEmpty()) "" else "\n") { (row,timing) -> if (timing == null) row else row+","+timing.details() }
}
