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
    val busy get() = owner != null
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
