package com.frameguide

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown

/** Only a real CameraX JPEG completion or a freed writer slot can request another exposure. */
internal class Burst(val shot: Shot) {
    var holding by mutableStateOf(true)
        private set
    var received by mutableIntStateOf(0)
        private set
    var saved by mutableIntStateOf(0)
        private set
    fun stop() { holding = false }
    fun jpeg() {
        received++
        if (received >= 30) stop()
    }
    fun settled(success: Boolean) {
        if (success) saved++ else stop()
    }
    fun advance(ready: Boolean, journal: CaptureJournal, session: Any, shoot: () -> Boolean): Boolean {
        if (!ready) stop()
        if (holding && journal.available(session) && !shoot()) stop()
        return !holding && !journal.busy
    }
    val status get() = "连拍 $received · 已存 $saved" + if (holding) " · 松手停止" else " · 正在收尾"
}

// Observe before clickable. A short tap still uses its press animation, haptics and semantics.
// Keep the pointer coroutine alive while the shutter disables itself during each exposure.
@Composable internal fun Modifier.holdShutter(enabled: Boolean, start: (() -> (() -> Unit))?): Modifier {
    if (start == null) return this
    val allowed by rememberUpdatedState(enabled)
    val begin by rememberUpdatedState(start)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(false,PointerEventPass.Initial)
            if (!allowed || (down.position - androidx.compose.ui.geometry.Offset(size.width/2f,size.height/2f))
                    .getDistance() > minOf(size.width,size.height)/2f) return@awaitEachGesture
            val short = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull()
                    if (change == null || !change.pressed || change.id != down.id ||
                        (change.position-down.position).getDistance() > viewConfiguration.touchSlop) break
                }
                true
            }
            if (short == null && allowed) {
                val release = begin()
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                        val change = event.changes.singleOrNull() ?: break
                        if (change.id != down.id || !change.pressed || change.isOutOfBounds(size,extendedTouchPadding)) break
                    }
                } finally { release() }
            }
        }
    }
}
