package com.frameguide

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.unit.IntSize

internal enum class Mode(val label: String) { FRAME("构图"), POSE("跟拍"), SCENE("复刻"), LENS("镜头") }
internal enum class Menu { TOOLS, SAVE, LIBRARY, IMPORT, GEAR, ABOUT }

internal class Studio {
    var mode by mutableStateOf(Mode.FRAME)
    var framing by mutableStateOf(Framing.THIRD)
    var menu by mutableStateOf<Menu?>(null)
    var template by mutableStateOf<Template?>(null)
    var photo by mutableStateOf<Bitmap?>(null)
    var layer by mutableStateOf(Layer.BONES)
    var box by mutableStateOf(IntSize.Zero)
    var front by mutableStateOf(false)
    var ready by mutableStateOf(false)
    var error by mutableStateOf("")
    var loading by mutableStateOf(false)
    var current by mutableStateOf(emptyList<Joint>())
    var scene by mutableStateOf<Alignment?>(null)
    var locked by mutableStateOf(false)
    var showScore by mutableStateOf(true)
    var showLevel by mutableStateOf(true)
    var level by mutableStateOf<Float?>(null)
    var tip by mutableStateOf(Tip("请让人物进入画面"))
    var countdown by mutableStateOf<Int?>(null)
    var seconds by mutableIntStateOf(0)
    var voice by mutableStateOf(false)
    var diagnostics by mutableStateOf(false)
    val samples = PerformanceLog()
    var stats: FrameStats? = null
    var session: CameraSession? = null
    private var filter = TipFilter()
    private val shutter = AutoShutter()
    private var lastFrameMs: Long? = null
    private var history by mutableStateOf(emptyList<Placement>())
    val canUndo get() = history.isNotEmpty()
    val mapped by derivedStateOf { template?.projectTo(box.width, box.height, front) }
    val aspect get() = box.width.coerceAtLeast(1).toFloat()/box.height.coerceAtLeast(1)

    fun select(mode: Mode) {
        cancel()
        if (locked) lock(false)
        this.mode = mode
        menu = null
        resetHint()
    }
    fun resetHint() {
        filter = TipFilter()
        tip = Tip("请让人物进入画面")
    }

    fun load(value: Template?, image: Bitmap?) {
        photo = image
        template = value
        history = emptyList()
        layer = when {
            value?.outline?.isNotEmpty() == true -> Layer.OUTLINE
            value?.joints?.isNotEmpty() == true -> Layer.BONES
            else -> Layer.PHOTO
        }
        select(if (value == null) Mode.FRAME else Mode.POSE)
    }

    fun checkpoint() {
        cancel()
        val p = template?.place ?: return
        if (history.lastOrNull() != p) history = (history + p).takeLast(30)
    }
    fun edit(change: (Placement) -> Placement) {
        template = template?.let { it.copy(place = change(it.place)) }
    }
    fun undo() {
        cancel()
        val previous = history.lastOrNull() ?: return
        history = history.dropLast(1)
        edit { previous }
    }
    fun lock(value: Boolean) {
        locked = value
        scene = null
        session?.lockBackground(value)
    }

    fun cancel() {
        shutter.cancel()
        lastFrameMs = null
        seconds = 0
        countdown = null
    }
    fun disconnect() {
        cancel()
        session?.close()
        session = null
        ready = false
        locked = false
        scene = null
        current = emptyList()
        resetHint()
    }

    fun update(pose: List<Joint>) = updateAt(pose, SystemClock.elapsedRealtime())

    internal fun updateAt(pose: List<Joint>, now: Long) {
        current = pose
        if (lastFrameMs?.let { now-it >= FRAME_LIFETIME_MS } == true) {
            shutter.cancel()
            resetHint()
        }
        lastFrameMs = now
        val level = level.takeIf { showLevel }
        val raw = when (mode) {
            Mode.FRAME -> composeTip(pose, framing, level)
            Mode.POSE -> {
                val target = mapped?.first.orEmpty()
                if (target.isEmpty()) Tip("拖动参考图 · 双指缩放") else coach(target, pose, aspect, level)
            }
            else -> Tip("")
        }
        tip = filter.update(raw, now)
        val target = mapped?.first
        val eligible = ready && menu == null && !loading && raw.aligned && tip.aligned &&
            (mode != Mode.POSE || (target != null && listOf(15,16,27,28).all { i ->
                target[i].confidence < .6f || pose[i].confidence >= .6f
            }))
        if (countdown != null && !eligible) cancel()
        if (shutter.frame(pose, eligible, seconds, now)) {
            seconds = 0
            session?.takePicture()
        }
        countdown = shutter.remaining
    }
}
