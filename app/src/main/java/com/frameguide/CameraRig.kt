package com.frameguide

import androidx.camera.core.ImageCapture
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
    val canFocus: Boolean = false, val canMeter: Boolean = false, val canLockAe: Boolean = false
)

/** 手动相机能力：闪光、常亮补光、曝光补偿与点按对焦。状态只在主线程读写。 */
internal data class FocusMark(val x: Float, val y: Float, val success: Boolean? = null, val hold: Boolean = false)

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
    internal var evPending by mutableStateOf(false)
    var ev by mutableIntStateOf(0)
        private set
    var limits by mutableStateOf(RigLimits())
        private set
    var focusing by mutableStateOf(false)
        private set
    var focusMark by mutableStateOf<FocusMark?>(null, referentialEqualityPolicy())
        private set
    var locks by mutableStateOf(LockState())
        private set
    private var cancelFocus: (() -> Unit)? = null
    val canTouch get() = limits.canFocus || limits.canMeter || limits.canLockAe || evSupported
    val canAdjust get() = evSupported && pro.values.iso == null
    val holding get() = focusMark?.hold == true && (locks.any || focusing)
    private var boundLens: String? = null
    private var token: Any? = null
    private var applyFlash: ((Int) -> Unit)? = null
    private var applyTorch: ((Boolean) -> Unit)? = null
    private var applyEv: ((Int) -> Unit)? = null
    private var applyFocus: ((Float, Float) -> Boolean)? = null

    val evSupported get() = limits.evStep > 0f && limits.evRange.last > limits.evRange.first
    val evLabel: String get() = if (!evSupported) "自动曝光"
        else String.format(Locale.ROOT, "%+.1f EV", ev * limits.evStep) + if (evPending) "…" else ""
    // 闪光灯按钮自己会亮，不再让“更多”跟着亮；只有补光或曝光补偿这类藏在面板里的设置才提示。
    val adjusted get() = torch || ev != 0

    fun attach(
        limits: RigLimits,
        flash: (Int) -> Unit,
        torch: (Boolean) -> Unit,
        ev: (Int) -> Unit,
        focus: (Float, Float) -> Boolean,
        lensId: String? = null, cancel: () -> Unit = {}
    ): () -> Unit {
        unlock()
        cancelFocus = cancel
        evPending = false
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
                unlock()
                cancelFocus = null
                evPending = false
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
        if (holding) unlock()
        flash = choice
        applyFlash?.invoke(choice.mode)
        changed()
    }

    fun switchTorch(on: Boolean) {
        if (!limits.hasFlash) { message("当前镜头没有补光灯"); return }
        if (holding) unlock()
        torch = on
        applyTorch?.invoke(on)
        changed()
    }

    internal fun evFailed(index: Int, actual: Int) {
        if (ev != index || pro.values.iso != null) return
        ev = actual.coerceIn(limits.evRange)
        message("曝光补偿未确认，显示上次确认值")
    }

    fun adjustEv(index: Int) {
        if (pro.values.iso != null && index != 0) { message("手动曝光时不能使用 EV"); return }
        val value = index.coerceIn(limits.evRange)
        if (value == ev) return
        if (holding && (locks.ae || focusing)) {
            val anchor = focusMark
            unlock()
            focusMark = anchor?.copy(success = null,hold = false)
            message("已解除锁定，使用曝光补偿")
        }
        ev = value
        applyEv?.invoke(value)
        changed()
    }

    /** x、y 为预览视图内的归一化坐标。 */
    fun unlock() {
        cancelFocus?.invoke()
        locks = LockState()
        focusMark = null
        focusing = false
    }

    fun lockWarning(text: String) = message(text)

    fun settleLock(point: FocusMark, actual: LockState) {
        if (focusMark !== point || !focusing) return
        locks = actual
        focusSettled(point,actual.any)
        if (!actual.any) message("镜头未确认锁定")
    }

    fun lostLock(remaining: LockState) {
        if (locks == remaining) return
        locks = remaining
        if (!remaining.any) focusMark = null
        message(if (remaining.any) remaining.label else "相机锁定已解除")
    }

    fun focus(x: Float, y: Float, hold: Boolean = false) {
        val action = applyFocus
        if (action == null || !canTouch) { message("当前镜头不支持点按对焦"); return }
        unlock()
        val af = limits.canFocus && pro.values.focus == null
        val ae = limits.canMeter && pro.values.iso == null
        val lock = hold && (af || (limits.canLockAe && pro.values.iso == null && flash == FlashChoice.OFF))
        if (hold && !lock) message("当前设置不支持锁定")
        if (!af && !ae && !lock && !canAdjust) { message("请先恢复自动对焦或自动曝光"); return }
        val point = FocusMark(x.coerceIn(0f,1f),y.coerceIn(0f,1f),hold = lock)
        focusMark = point
        focusing = true
        changed()
        if (!runCatching { action(point.x, point.y) }.getOrDefault(false)) focusSettled(point,false)
    }

    fun focusSettled(point: FocusMark? = focusMark, success: Boolean = false) {
        if (!focusing || point == null || focusMark !== point) return
        focusing = false
        focusMark = point.copy(success = success)
        changed()
    }

    fun dismissFocus(point: FocusMark) {
        if (focusMark === point && !focusing && !locks.any) focusMark = null
    }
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
        if (rig.canAdjust) {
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
        } else Note(if (rig.pro.values.iso != null) "手动曝光时 EV 停用" else "当前镜头不支持曝光补偿")
        Note(if (rig.canTouch) "轻点取景，长按尝试锁定。上下拖动太阳调亮度，调整时解除曝光锁定。" else "当前镜头不支持点按对焦")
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
