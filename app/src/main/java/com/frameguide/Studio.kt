package com.frameguide

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.unit.IntSize

internal sealed interface Tray
internal enum class ToolTray : Tray { COLOR, RATIO, ADJUST, CAMERA, FORMAT, GRID }
internal enum class Mode(val label: String) : Tray { FRAME("照片"), POSE("参考拍摄"), SCENE("锁定背景"), LENS("镜头模拟") }
internal enum class Menu { TOOLS, SELFIE, SAVE, LIBRARY, RECIPES, GEAR, ABOUT, FRAME, EDIT, DIAGNOSTICS, RECOVERY }

internal class Studio(private val message: (String) -> Unit = {}, val captures: CaptureJournal = CaptureJournal()) {
    private fun zoomChanged() {
        session?.stopBurst()
        cancel()
        if (locked) {
            lock(false)
            message("倍率已改变，请重新锁定背景")
        }
        current = emptyList()
        resetHint()
    }
    private val rearZoom = CameraZoom(::zoomChanged,message)
    private val selfieZoom = CameraZoom(::zoomChanged,message)
    val zoom get() = if (front) selfieZoom else rearZoom

    var mode by mutableStateOf(Mode.FRAME)
    var depth by mutableStateOf<SimulatedDepth?>(null)
    var professional by mutableStateOf(false)
    var autoFood by mutableStateOf(true)
    var food by mutableStateOf(false)
    val scenery get() = mode == Mode.FRAME && !professional && guide == GuideChoice.SCENERY
    /** 景物建议（推荐焦段/构图）在默认拍照模式下同样运行；人像指导与关闭指导时不打扰。 */
    val coach get() = mode == Mode.FRAME && !professional &&
        !free && !portrait
    var guide by mutableStateOf(GuideChoice.AUTO)
        private set
    private var detector = SubjectGuide()
    var subject by mutableStateOf(Subject.UNCERTAIN)
        private set
    val portrait get() = !professional && (seconds > 0 || guide == GuideChoice.PORTRAIT ||
        (guide == GuideChoice.AUTO && subject == Subject.PERSON))

    // No landmark consumer in manual scenery, free shooting or lens simulation.
    val needsPose get() = when (mode) {
        Mode.FRAME -> !professional && (seconds > 0 || (!free && guide != GuideChoice.SCENERY))
        Mode.POSE -> referenceVisible && !template?.joints.isNullOrEmpty()
        Mode.SCENE -> locked
        Mode.LENS -> false
    }

    private var photoGuide = GuideChoice.AUTO
    fun returnToPhoto() {
        if (guide == GuideChoice.SCENERY) chooseGuide(photoGuide)
        select(Mode.FRAME)
    }

    fun chooseGuide(choice: GuideChoice) {
        if (choice != GuideChoice.SCENERY) photoGuide = choice
        professional = false
        autoFood = true
        food = false
        guide = choice
        if (framing == Framing.FREE && choice != GuideChoice.OFF) framing = Framing.THIRD
        cancel()
        resetHint()
    }

    fun manualShot(capture: (Shot) -> Unit) {
        if (!ready || (saving && session?.repeatReady != true) || loading || zoom.pending) return
        cancel()
        capture(shot)
    }

    var framing by mutableStateOf(Framing.THIRD)
    var menu by mutableStateOf<Menu?>(null)
    var template by mutableStateOf<Template?>(null)
    var templateId by mutableStateOf<Long?>(null)
    var photo by mutableStateOf<Bitmap?>(null)
    var layer by mutableStateOf(Layer.BONES)
    var viewport by mutableStateOf(IntSize.Zero)
    var shot by mutableStateOf(Shot(FrameGeometry(), PhotoOutput.CROP))
        private set
    val crop get() = shot.geometry.box(viewport.width.coerceAtLeast(1), viewport.height.coerceAtLeast(1))
    val box get() = crop.size

    fun configure(value: Shot) {
        if (value.geometry != shot.geometry) {
            cancel()
            if (locked) lock(false)
            current = emptyList()
            resetHint()
        }
        shot = value
    }
    var front by mutableStateOf(false)
    var ready by mutableStateOf(false)
    val saving get() = captures.busy
    var error by mutableStateOf("")
    var loading by mutableStateOf(false)
    var current by mutableStateOf(emptyList<Joint>())
    var scene by mutableStateOf<Alignment?>(null)
    var locked by mutableStateOf(false)
    var referenceVisible by mutableStateOf(true)
        private set
    fun toggleReference() {
        if (mode != Mode.POSE || template == null) return
        cancel()
        referenceVisible = !referenceVisible
        current = emptyList()
        resetHint()
    }

    var showScore by mutableStateOf(false)
    var showReferenceDetails by mutableStateOf(true)
    var showLevel by mutableStateOf(true)
    var horizon by mutableStateOf<Horizon?>(null)
    val level get() = horizon?.tilt
    var tip by mutableStateOf(Tip(""))
    var countdown by mutableStateOf<Int?>(null)
    var seconds by mutableIntStateOf(0)
    var voice by mutableStateOf(false)
    var diagnostics by mutableStateOf(false)
    val samples = PerformanceLog()
    var stats: FrameStats? = null
    var session: CameraSession? = null
    private val readiness = Readiness()
    var phase by mutableStateOf(CapturePhase.ADJUST)
        private set
    var progress by mutableFloatStateOf(0f)
        private set

    val free get() = mode == Mode.FRAME && (framing == Framing.FREE || guide == GuideChoice.OFF)
    val selfieHint get() = if (seconds == 0) null else missingForSelfie(current,
        if (mode == Mode.POSE) mapped?.first else null)
    val canShootNow get() = (mode != Mode.SCENE || (locked && scene?.matched == true)) &&
        phase == CapturePhase.READY && seconds == 0 && ready && !saving && error.isEmpty()

    private fun clearReadiness() {
        readiness.clear()
        phase = CapturePhase.ADJUST
        progress = 0f
    }

    private var filter = TipFilter()
    private val shutter = AutoShutter()
    private var lastFrameMs: Long? = null
    private var history by mutableStateOf(emptyList<Placement>())
    val canUndo get() = history.isNotEmpty()
    val mapped by derivedStateOf { template?.projectTo(box.width, box.height, front) }
    val mappedDetails by derivedStateOf { template?.projectDetails(box.width, box.height) }
    val aspect get() = box.width.coerceAtLeast(1).toFloat()/box.height.coerceAtLeast(1)

    fun select(mode: Mode) {
        cancel()
        if (locked) lock(false)
        referenceVisible = true
        professional = false
        autoFood = true
        food = false
        this.mode = mode
        menu = null
        resetHint()
    }
    fun resetHint(invalidate: Boolean = true) {
        current = emptyList()
        if (invalidate) session?.invalidateGuidance()
        clearReadiness()
        detector = SubjectGuide()
        subject = Subject.UNCERTAIN
        filter = TipFilter()
        tip = Tip("")
    }

    fun load(value: Template?, image: Bitmap?, sourceId: Long? = null) {
        templateId = sourceId
        photo = image
        template = value
        history = emptyList()
        layer = when {
            value?.outline?.isNotEmpty() == true -> Layer.OUTLINE
            value?.joints?.isNotEmpty() == true || value?.details?.hasGeometry == true -> Layer.BONES
            else -> Layer.PHOTO
        }
        select(if (value == null) Mode.FRAME else Mode.POSE)
    }

    fun onTemplateDeleted(id: Long?) {
        val active = templateId ?: return
        if (active <= 0L || (id != null && active != id)) return
        templateId = null
        photo = null
        template = null
        history = emptyList()
        layer = Layer.BONES
        if (mode == Mode.POSE) {
            cancel()
            mode = Mode.FRAME
            resetHint()
        }
    }

    fun checkpoint() {
        cancel()
        val p = template?.place ?: return
        if (history.lastOrNull() != p) history = (history + p).takeLast(30)
    }
    fun edit(change: (Placement) -> Placement) {
        clearReadiness()
        template = template?.let { it.copy(place = change(it.place)) }
    }
    fun undo() {
        cancel()
        val previous = history.lastOrNull() ?: return
        history = history.dropLast(1)
        edit { previous }
    }
    fun lock(value: Boolean) {
        clearReadiness()
        locked = value
        scene = null
        session?.lockBackground(value, shot.geometry)
    }

    fun cancel() {
        clearReadiness()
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

    fun update(pose: List<Joint>) {
        val area = crop
        updateAt(pose.map { area.project(it, viewport) }, SystemClock.elapsedRealtime())
    }

    internal fun updateAt(pose: List<Joint>, now: Long) {
        if (mode == Mode.POSE && !referenceVisible) return
        if (lastFrameMs?.let { now-it >= FRAME_LIFETIME_MS } == true) {
            shutter.cancel()
            resetHint(invalidate = false)
        }
        lastFrameMs = now
        if (mode == Mode.FRAME && !needsPose) {
            current = emptyList()
            return
        }
        current = pose
        val level = level.takeIf { showLevel }
        if (mode == Mode.FRAME && !free && guide == GuideChoice.AUTO) {
            subject = detector.observe(pose, now)
        }
        val raw = when (mode) {
            Mode.FRAME -> if (free || !portrait) Tip("") else composeTip(pose, framing, level)
            Mode.POSE -> {
                val target = mapped?.first.orEmpty()
                if (target.isEmpty()) Tip("拖动参考图 · 点微调缩放") else coach(target, pose, aspect, level)
            }
            Mode.SCENE -> Tip("", aligned = locked && scene?.matched == true)
            Mode.LENS -> Tip("")
        }
        tip = filter.update(raw, now, quiet = mode == Mode.FRAME && seconds == 0)
        val aligned = selfieHint == null && ready && !saving && error.isEmpty() && menu == null && !loading && raw.aligned
        val anchors = when (mode) {
            Mode.FRAME -> pose.take(1)
            Mode.SCENE -> scene?.corners.orEmpty()
            Mode.POSE -> listOf(0,11,12,13,14,15,16,23,24,25,26,27,28).mapNotNull { pose.getOrNull(it) }
            Mode.LENS -> emptyList()
        }
        progress = readiness.progress(anchors, aligned, now)
        phase = when {
            !aligned -> CapturePhase.ADJUST
            progress >= 1f -> CapturePhase.READY
            else -> CapturePhase.HOLD
        }
        val eligible = aligned && tip.aligned
        if (countdown != null && !eligible) cancel()
        if (shutter.frame(pose, eligible, seconds, now)) {
            seconds = 0
            session?.takePicture(shot)
        }
        countdown = shutter.remaining
    }
}
