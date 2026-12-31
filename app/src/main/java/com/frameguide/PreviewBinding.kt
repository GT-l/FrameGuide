package com.frameguide

import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/** Release both the pending layout callback and its captured session when switching cameras. */
internal class PreviewBinding(private val view: View, private val owner: LifecycleOwner) {
    private val handler = Handler(Looper.getMainLooper())
    private var action: (() -> Unit)? = null
    private var cancelled = false
    private val run = Runnable {
        if (cancelled || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@Runnable
        if (view.width <= 0 || view.height <= 0 || view.isLayoutRequested) {
            view.addOnLayoutChangeListener(layout)
        } else dispatch()
    }
    private val layout = View.OnLayoutChangeListener { _,l,t,r,b,_,_,_,_ ->
        if (r > l && b > t) dispatch()
    }

    private fun dispatch() {
        val bind = action ?: return
        cancel()
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) bind()
    }

    fun schedule(bind: () -> Unit) {
        if (cancelled || action != null) return
        action = bind
        // Let the current composition and layout finish disposing any superseded use cases.
        handler.post(run)
    }

    fun cancel() {
        cancelled = true
        action = null
        handler.removeCallbacks(run)
        view.removeOnLayoutChangeListener(layout)
    }
}
