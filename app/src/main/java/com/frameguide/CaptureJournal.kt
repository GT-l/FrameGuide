package com.frameguide

import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel

/** Main thread. A camera binding may disappear while its output is still being finalized. */
internal class CaptureJournal : ViewModel() {
    private var preferences: SharedPreferences? = null
    private var issued = 0L
    private var committed = 0L
    private var owner by mutableStateOf<Long?>(null)
    // Keep global ownership across rebinds. Only this exact photo session may pipeline
    // a second JPEG. At most two files total, with a single full-resolution processor.
    private val writers = mutableStateListOf<Long>()
    private var pipeline: Any? = null
    val busy get() = owner != null || writers.isNotEmpty()
    val exposing get() = owner != null
    val waiting get() = writers.size
    fun available(session: Any) = owner == null && (writers.isEmpty() ||
        (pipeline === session && writers.size < 2))
    fun beginPhoto(session: Any): Long? {
        if (!available(session)) return null
        pipeline = session
        return next().also { owner = it }
    }
    private var stalled: CaptureTiming? = null
    fun enqueue(id: Long, timing: CaptureTiming? = null) {
        if (owner != id) return
        writers.add(id)
        owner = null
        if (pipeline != null && writers.size < 2) timing?.slotReady() else stalled = timing
    }

    var recent by mutableStateOf<Recent?>(null)
        private set

    fun restore(store: SharedPreferences) {
        if (preferences != null) return
        preferences = store
        recent = store.getString("uri",null)?.let { Recent(Uri.parse(it),store.getBoolean("video",false)) }
    }

    fun begin(): Long? {
        if (busy) return null
        return next().also { owner = it }
    }

    fun next(): Long = ++issued

    fun finish(id: Long) {
        if (owner == id) owner = null
        writers.remove(id)
        if (owner == null && (writers.isEmpty() || (pipeline != null && writers.size < 2))) {
            stalled?.slotReady()
            stalled = null
        }
        if (!busy) pipeline = null
    }

    fun publish(id: Long, item: Recent) {
        if (id <= committed || item.uri == Uri.EMPTY) return
        committed = id
        remember(item)
    }

    fun forget(item: Recent) {
        if (recent == item) remember(null)
    }

    private fun remember(item: Recent?) {
        recent = item
        preferences?.edit()?.putString("uri",item?.uri?.toString())
            ?.putBoolean("video",item?.video == true)?.apply()
    }
}
