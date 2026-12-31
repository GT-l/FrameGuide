package com.frameguide

import androidx.camera.core.Camera
import androidx.camera.view.PreviewView
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal enum class FlashChoice(val label: String, val mode: Int) {
    OFF("关", ImageCapture.FLASH_MODE_OFF),
    AUTO("自动", ImageCapture.FLASH_MODE_AUTO),
    ON("开", ImageCapture.FLASH_MODE_ON)
}

internal data class RigLimits(
    val hasFlash: Boolean = false,
    val evRange: IntRange = 0..0,
    val evStep: Float = 0f,
    val canFocus: Boolean = false
)

/** 手动相机能力：闪光、常亮补光、曝光补偿与点按对焦。状态只在主线程读写。 */
internal data class FocusMark(val x: Float, val y: Float, val success: Boolean? = null)

internal class CameraRig(
    private val changed: () -> Unit = {},
    private val message: (String) -> Unit = {}
) {
    val pro = ProControl(this)
    var motionFormat by mutableStateOf(MotionFormat.AUTO)
    var companionVideo by mutableStateOf(false)
    var flash by mutableStateOf(FlashChoice.OFF)
        private set
    var torch by mutableStateOf(false)
        private set
    var ev by mutableIntStateOf(0)
        private set
    var limits by mutableStateOf(RigLimits())
        private set
    var focusing by mutableStateOf(false)
        private set
    var focusMark by mutableStateOf<FocusMark?>(null, referentialEqualityPolicy())
        private set
    private var boundLens: String? = null
    private var token: Any? = null
    private var applyFlash: ((Int) -> Unit)? = null
    private var applyTorch: ((Boolean) -> Unit)? = null
    private var applyEv: ((Int) -> Unit)? = null
    private var applyFocus: ((Float, Float) -> Boolean)? = null

    val evSupported get() = limits.evStep > 0f && limits.evRange.last > limits.evRange.first
    val evLabel: String get() = if (!evSupported) "自动曝光"
        else String.format(Locale.ROOT, "%+.1f EV", ev * limits.evStep)
    // 闪光灯按钮自己会亮，不再让“更多”跟着亮；只有补光或曝光补偿这类藏在面板里的设置才提示。
    val adjusted get() = torch || ev != 0

    fun attach(
        limits: RigLimits,
        flash: (Int) -> Unit,
        torch: (Boolean) -> Unit,
        ev: (Int) -> Unit,
        focus: (Float, Float) -> Boolean,
        lensId: String? = null
    ): () -> Unit {
        val mine = Any()
        token = mine
        focusMark = null
        focusing = false
        this.limits = limits
        applyFlash = flash
        applyTorch = torch
        applyEv = ev
        applyFocus = focus
        // EV 索引和步长属于当前镜头，首次下发前就要清除旧镜头的补偿。
        this.ev = if (boundLens != lensId) 0 else this.ev.coerceIn(limits.evRange)
        boundLens = lensId
        if (!limits.hasFlash) { this.flash = FlashChoice.OFF; this.torch = false }
        push()
        return {
            if (token === mine) {
                token = null
                focusMark = null
                applyFlash = null
                applyTorch = null
                applyEv = null
                applyFocus = null
                focusing = false
            }
        }
    }

    private fun push() {
        // 没有闪光灯的镜头不推闪光与补光，避免对不支持的硬件下发指令。
        if (limits.hasFlash) {
            applyFlash?.invoke(flash.mode)
            applyTorch?.invoke(torch)
        }
        applyEv?.invoke(ev)
    }

    fun chooseFlash(choice: FlashChoice) {
        if (pro.values.iso != null && choice != FlashChoice.OFF) { message("手动曝光时不能开启闪光灯"); return }
        if (!limits.hasFlash) { message("当前镜头没有闪光灯"); return }
        flash = choice
        applyFlash?.invoke(choice.mode)
        changed()
    }

    fun switchTorch(on: Boolean) {
        if (!limits.hasFlash) { message("当前镜头没有补光灯"); return }
        torch = on
        applyTorch?.invoke(on)
        changed()
    }

    internal fun evFailed(index: Int, actual: Int) {
        if (ev != index || pro.values.iso != null) return
        ev = actual.coerceIn(limits.evRange)
        message("镜头未接受曝光补偿，已显示当前值")
    }

    fun adjustEv(index: Int) {
        if (pro.values.iso != null && index != 0) { message("手动曝光时不能使用 EV"); return }
        val value = index.coerceIn(limits.evRange)
        if (value == ev) return
        ev = value
        applyEv?.invoke(value)
        changed()
    }

    /** x、y 为预览视图内的归一化坐标。 */
    fun focus(x: Float, y: Float) {
        if (pro.values.focus != null) { message("请先切回自动对焦"); return }
        val action = applyFocus
        if (action == null || !limits.canFocus) { message("当前镜头不支持点按对焦"); return }
        val point = FocusMark(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
        focusMark = point
        focusing = true
        changed()
        if (!runCatching { action(point.x, point.y) }.getOrDefault(false)) focusSettled(point, false)
    }

    fun focusSettled(point: FocusMark? = focusMark, success: Boolean = false) {
        if (!focusing || point == null || focusMark !== point) return
        focusing = false
        focusMark = point.copy(success = success)
        changed()
    }

    fun dismissFocus(point: FocusMark) {
        if (focusMark === point && !focusing) focusMark = null
    }
}

/** 读取镜头能力并把当前设置推给 CameraX。返回解绑函数。 */
internal fun CameraRig.bindTo(
    camera: Camera, capture: ImageCapture, view: PreviewView, main: Executor, lensId: String?
): () -> Unit {
    val info = camera.cameraInfo
    val state = info.exposureState
    val supported = state.isExposureCompensationSupported
    val range = if (supported) state.exposureCompensationRange.lower..state.exposureCompensationRange.upper else 0..0
    val step = if (supported) state.exposureCompensationStep.toFloat() else 0f
    fun action(point: androidx.camera.core.MeteringPoint) = FocusMeteringAction.Builder(
        point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
    ).setAutoCancelDuration(4, TimeUnit.SECONDS).build()
    // The preview transformation is only available once streaming starts. Probe capability independently.
    val center = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(.5f, .5f)
    val canFocus = runCatching { info.isFocusMeteringSupported(action(center)) }.getOrDefault(false)
    var evRequest = 0
    val detach = attach(
        RigLimits(info.hasFlashUnit(), range, step, canFocus),
        lensId = lensId,
        flash = { capture.flashMode = it },
        torch = { on -> camera.cameraControl.enableTorch(on) },
        ev = { requested ->
            if (supported) {
                val ticket = ++evRequest
                val result = camera.cameraControl.setExposureCompensationIndex(requested)
                result.addListener({
                    if (ticket == evRequest && runCatching { result.get() }.getOrNull() != requested)
                        evFailed(requested,info.exposureState.exposureCompensationIndex)
                },main)
            }
        },
        focus = { x, y ->
            val mark = focusMark
            val point = view.meteringPointFactory.createPoint(x * view.width, y * view.height)
            val request = action(point)
            if (!info.isFocusMeteringSupported(request)) false else {
                val result = camera.cameraControl.startFocusAndMetering(request)
                result.addListener({
                    focusSettled(mark, runCatching { result.get().isFocusSuccessful }.getOrDefault(false))
                }, main)
                true
            }
        }
    )
    return { evRequest++; detach() }
}

@Composable internal fun CameraTray(
    rig: CameraRig, live: Boolean, onLive: (Boolean) -> Unit,
    photo: PhotoSpec, onPhoto: (PhotoSpec) -> Unit, info: PhotoInfo, onFormat: (MotionFormat) -> Unit, done: () -> Unit
) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (rig.limits.hasFlash) {
            Strip {
                Text("闪光", color = secondaryText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                for (choice in FlashChoice.entries) Segment(choice.label, rig.flash == choice) { rig.chooseFlash(choice) }
            }
            Choice("常亮补光", rig.torch) { rig.switchTorch(it) }
        } else Note("当前镜头没有闪光灯或补光灯")
        if (rig.evSupported) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(rig.evLabel, color = gold, fontSize = 14.sp)
                RoundSlider(
                    rig.ev.toFloat(), { rig.adjustEv(it.roundToInt()) },
                    Modifier.weight(1f).padding(horizontal = 8.dp)
                        .semantics { contentDescription = "曝光补偿" },
                    valueRange = rig.limits.evRange.first.toFloat()..rig.limits.evRange.last.toFloat(),
                    steps = (rig.limits.evRange.last - rig.limits.evRange.first - 1).coerceAtLeast(0)
                )
                TextButton({ rig.adjustEv(0) }, enabled = rig.ev != 0) { Text("复位") }
            }
        } else Note("当前镜头不支持曝光补偿")
        Note(if (rig.limits.canFocus) "点按取景画面可对焦并测光" else "当前镜头不支持点按对焦")
        Choice("实况照片", live) {
            if (it && photo.hdr) onPhoto(photo.copy(hdr = false))
            if (!it) rig.companionVideo = false
            onLive(it)
        }
        Note(if (live) "前台循环预录，允许麦克风时录环境声，快门后再录约 1 秒，保留未裁切的实况原图。准备中可拍静态照片。"
            else "开启后预录短片，麦克风不可用时静音，会保留未裁切的实况原图，同时关闭 HDR。")
        if (live) {
            val profile = rig.motionFormat.resolve()
            SectionLabel("实况格式")
            Strip {
                for (format in MotionFormat.entries) Segment(format.label, rig.motionFormat == format) {
                    onFormat(format)
                }
            }
            Note(if (profile === GoogleMotion) "使用 Google 标准。能否播放取决于相册支持。"
                else "尝试 OPlus 增强，保留 Google 标准。未逐机型验证，不适用时自动回退。")
            Choice("另存兼容短片", rig.companionVideo) { rig.companionVideo = it }
            Note(if (rig.companionVideo) "另存独立 MP4，删除照片后短片仍会保留。裁切或调色时可能生成三份文件。"
                else "只保存实况照片和所选成片。相册不支持实况播放时可开启另存。")
        }
        SectionLabel("拍照规格")
        Choice("高像素输出", photo.highRes) { onPhoto(photo.copy(highRes = it)) }
        if (photo.highRes && !live && !photo.raw && !photo.hdr)
            Note("静态 JPEG 优先画质，按下快门后可能需要多等一会。")
        if (info.limits.raw || info.limits.hdr) {
            Strip {
                Text("格式", color = secondaryText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Segment("JPEG", !photo.raw && !photo.hdr) { onPhoto(photo.copy(raw = false, hdr = false)) }
                if (info.limits.hdr) Segment("HDR", photo.hdr) { rig.companionVideo = false; onLive(false); onPhoto(photo.copy(raw = false, hdr = true)) }
                if (info.limits.raw) Segment("RAW", photo.raw) { onPhoto(photo.copy(raw = true, hdr = false)) }
            }
        }
        if (photo.raw) Note("RAW 另存为 DNG 文件，包含裁切框外的内容。")
        if (info.limits.lenses.size > 1) {
            Strip {
                Text("镜头", color = secondaryText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                for (lens in info.limits.lenses) {
                    Segment(lens.label, photo.lens == lens.key) { onPhoto(photo.copy(lens = lens.key)) }
                }
            }
        }
        Note(buildString {
            val actual = info.effective
            if (info.actual.isNotEmpty()) {
                val lens = info.limits.lenses.find { it.key == actual.lens }?.label ?: "默认"
                val format = when { actual.raw -> "JPEG + DNG"; actual.hdr -> "Ultra HDR"; else -> "JPEG" }
                append("当前输出 · $lens · $format · ${info.actual}")
                if (actual.highRes) append(" · 高像素优先")
            }
            if (actual.hdr) append(" 保留 HDR 原图，裁切或调色另存。")
            if (live) append(" ${info.liveStatus}")
        })
        if (info.actual.isNotEmpty() && info.effective != photo) {
            PanelStatus("设备已降低拍摄规格，以上为实际输出。")
            TextButton({ onPhoto(info.effective) }) { Text("采用当前输出") }
        }
        TextButton(done) { Text("完成") }
    }
}
