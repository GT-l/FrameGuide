package com.frameguide

import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.util.Locale
import kotlin.math.roundToInt

// The microphone is enabled on PendingRecording, never on a camera surface.
internal fun ClipSpec.videoBinding() = copy(audio = false)

internal enum class VideoTray : Tray { NONE, COLOR, SPEC }
internal val videoRecordingBadge = Color(0xffa01629)

internal fun videoColorWarning(loading: Boolean, comparing: Boolean): String? = when {
    loading -> "正在加载色彩，请稍后录像"
    comparing -> "请先结束原色对比再录像"
    else -> null
}

internal fun canUseRecorder(phase: ClipPhase, ready: Boolean, zoomPending: Boolean, colorWarning: String?) =
    when (phase) {
        ClipPhase.IDLE -> ready && !zoomPending && colorWarning == null
        ClipPhase.STARTING, ClipPhase.RECORDING -> true
        ClipPhase.FINISHING -> false
    }

// 原色也要锁定。色彩托盘使用的零强度直通管线在停录完成以前不能随托盘一起拆掉。
internal data class VideoLook(val render: Grade?, val name: String) {
    val active get() = render?.takeIf { it.active }
    val label get() = active?.let { if (it.strength == 0f) name else "$name · ${(it.strength*100).roundToInt()}%" } ?: "原色"
}

internal class RecordingLook {
    private var locked by mutableStateOf<VideoLook?>(null)
    fun current(preview: VideoLook) = locked ?: preview
    fun lock(look: VideoLook) { if (locked == null) locked = look }
    fun clear() { locked = null }
}

internal fun clipLabel(phase: ClipPhase, seconds: Long): String = when (phase) {
    ClipPhase.IDLE -> "开始录像"
    ClipPhase.STARTING -> "取消启动"
    ClipPhase.RECORDING -> String.format(Locale.ROOT,"停止 %02d:%02d",seconds/60,seconds%60)
    ClipPhase.FINISHING -> "正在保存…"
}

@Composable internal fun VideoFinder(
    owner: LifecycleOwner, view: PreviewView, binding: Any?, rotation: Int, front: Boolean,
    grade: Grade?, name: String, zoom: CameraZoom, spec: ClipSpec, audioGranted: Boolean,
    onSpec: (ClipSpec) -> Unit, onFlip: () -> Unit, onAudio: () -> Unit,
    filters: FilterFrames? = null, colors: ColorState? = null,
    recent: Recent? = null, captures: CaptureJournal = remember { CaptureJournal() }, review: () -> Unit = {},
    colorBar: @Composable (() -> Unit) -> Unit, exit: () -> Unit
) {
    val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var retry by remember { mutableIntStateOf(0) }
    var lensKey by remember(front) { mutableStateOf("") }
    var bypass by remember { mutableStateOf(false) }
    var diagnostics by remember { mutableStateOf(false) }
    val history = remember { VideoHistory() }
    var tray by remember { mutableStateOf(VideoTray.NONE) }
    // 方向与布局变化不参与会话标识，录制中转屏不会重建绑定。

    val passthrough = remember { lazy { Grade(CubeLut.preset("clear"), 0f) } }
    LaunchedEffect(tray, colors) {
        if (tray == VideoTray.COLOR && colors != null && colors.entries.isEmpty()) colors.initialize()
    }
    val config = spec.videoBinding()
    val recordingLook = remember(binding,front,lensKey,bypass,retry,zoom,config,audioGranted) { RecordingLook() }
    var effectBound by remember(binding,front,lensKey,bypass,retry,config,audioGranted) { mutableStateOf(false) }
    val wantsEffect = !bypass && (tray == VideoTray.COLOR || grade?.active == true)
    val preview = if (wantsEffect || effectBound) grade ?: passthrough.value else null
    SideEffect { if (wantsEffect) effectBound = true }
    val look = recordingLook.current(VideoLook(preview,name))
    val render = look.render
    val session = remember(binding,front,lensKey,bypass,render != null,retry,zoom,config,audioGranted) {
        if (binding == null) null else VideoSession(owner,view,front,render,zoom,spec,audioGranted,filters,lensKey,history,captures) {
            Toast.makeText(view.context,it,Toast.LENGTH_SHORT).show()
        }
    }
    SideEffect {
        if (session?.clip?.busy != true) {
            recordingLook.clear()
            session?.updateAudio(spec.audio)
            if (render != null) session?.updateGrade(render)
        }
    }
    DisposableEffect(session) {
        val listener = LifecycleEventObserver { _,event ->
            if (event == Lifecycle.Event.ON_PAUSE) session?.close()
        }
        owner.lifecycle.addObserver(listener)
        session?.bind()
        onDispose {
            owner.lifecycle.removeObserver(listener)
            session?.close()
        }
    }
    LaunchedEffect(session,rotation) { session?.rig?.unlock(); session?.setRotation(rotation) }
    LaunchedEffect(session,zoom.pending,tray) {
        if (zoom.pending || tray != VideoTray.NONE) session?.rig?.unlock()
    }
    val phase = session?.clip?.phase ?: ClipPhase.IDLE
    val busy = phase != ClipPhase.IDLE
    DisposableEffect(view, busy) {
        val previous = view.keepScreenOn
        if (busy) view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
    val error = session?.error.orEmpty()
    BackHandler {
        when {
            session?.clip?.busy == true -> session.stop()
            tray != VideoTray.NONE -> tray = VideoTray.NONE
            else -> exit()
        }
    }
    fun colorWarning() = videoColorWarning(colors?.busy == true,colors?.comparing == true)
    val warning = colorWarning()
    val label = clipLabel(phase,session?.clip?.seconds ?: 0L)
    val hint = when {
        error.isNotEmpty() -> error
        !busy && captures.busy -> "正在保存上一次拍摄…"
        phase == ClipPhase.STARTING -> "正在启动…"
        phase == ClipPhase.RECORDING -> label.removePrefix("停止 ")
        phase == ClipPhase.FINISHING -> "正在保存视频…"
        warning != null -> warning
        session?.ready != true -> "正在连接相机…"
        history.summary.isNotEmpty() -> "上次 · ${history.summary}"
        else -> "点红色按钮开始 · 切后台会结束录制"
    }
    val canRecord = (busy || !captures.busy) && canUseRecorder(phase,session?.ready == true,zoom.pending,warning)
    CameraLayout(wide,
        tools = {
            SymbolButton(Mark.BACK,"返回拍照",enabled = !busy,action = { if (session?.clip?.busy != true) exit() })
            val audio = audioGranted && (if (busy) session?.effective?.audio == true else spec.audio)
            SymbolButton(if (audio) Mark.MIC else Mark.SOUND_OFF,
                if (audio) "关闭录音" else "开启录音", audio, enabled = !busy) {
                if (session?.clip?.busy == true) return@SymbolButton
                if (!audioGranted) onAudio()
                else onSpec(spec.copy(audio = !audio))
            }
            SymbolButton(Mark.PALETTE,"色彩",active = tray == VideoTray.COLOR || look.active != null,enabled = !busy) {
                if (session?.clip?.busy == true) return@SymbolButton
                bypass = false
                tray = if (tray == VideoTray.COLOR) VideoTray.NONE else VideoTray.COLOR
            }
            SymbolButton(Mark.SETTINGS,"录像设置",active = tray == VideoTray.SPEC,enabled = !busy) {
                tray = if (tray == VideoTray.SPEC) VideoTray.NONE else VideoTray.SPEC
            }
        },
        finder = {
            Box(Modifier.dismissFilters(tray == VideoTray.COLOR && !busy) { tray = VideoTray.NONE }.aspectRatio(if (wide) 16f/9 else 9f/16).clipToBounds().background(Color.Black)) {
                AndroidView({ view },Modifier.fillMaxSize())
                if (session?.ready == true && (phase == ClipPhase.IDLE || phase == ClipPhase.RECORDING)) {
                    val meter = session.rig.takeIf { busy || tray == VideoTray.NONE }
                    Box(Modifier.fillMaxSize().finderGesture(zoom,rig = meter))
                    if (meter != null) FocusIndicator(meter)
                }
            }
        },
        hints = {
            val metering = session?.rig?.focusMark != null && (busy || tray == VideoTray.NONE)
            val badge = panelShape
            val scroll = rememberScrollState()
            Column(Modifier.align(Alignment.TopCenter).padding(6.dp).verticalScroll(scroll,enabled = scroll.maxValue > 0),
                horizontalAlignment = Alignment.CenterHorizontally) {
                val announce = if (busy) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                if (!metering || busy || warning != null) Text(hint,announce.background(if (busy) videoRecordingBadge else card,badge)
                    .padding(horizontal = 12.dp,vertical = 6.dp),color = Color.White,textAlign = TextAlign.Center,
                    fontSize = if (busy) 18.sp else 14.sp,fontWeight = FontWeight.SemiBold)
                val specLabel = session?.selection?.ifBlank { "请求 " + spec.label } ?: spec.label
                val details = Modifier.padding(top = 4.dp).background(ink.copy(alpha = .94f),badge)
                if (error.isNotEmpty()) TextButton({ tray = VideoTray.NONE; if (render != null) bypass = true; retry++ },details,enabled = !busy) { Text(if (render == null) "重试" else "原色重试",color = gold) }
                else if (busy && session?.audioWarning == true)
                    Text("录音异常，请检查麦克风",details.semantics { liveRegion = LiveRegionMode.Assertive }
                        .padding(horizontal = 10.dp,vertical = 5.dp),color = gold,textAlign = TextAlign.Center)
                else if (!metering) Text("${look.label} · $specLabel",details.padding(horizontal = 10.dp,vertical = 4.dp),
                    color = secondaryText,fontSize = 13.sp,textAlign = TextAlign.Center)
            }
        },
        tray = {
            // 变焦使用取景区的整行宽度，不进入横屏拍照模式的窄侧栏。
            AnimatedTray(if (busy) VideoTray.NONE else tray) { current ->
                when (current) {
                    VideoTray.COLOR -> if (!busy) colorBar { if (session?.clip?.busy != true) tray = VideoTray.NONE }
                    VideoTray.SPEC -> VideoSpecPanel(spec,audioGranted,!busy,
                        { if (session?.clip?.busy != true) onSpec(it) },
                        { if (session?.clip?.busy != true) onAudio() }) {
                        if (session?.clip?.busy != true) diagnostics = true
                    }
                    VideoTray.NONE -> if (session?.ready == true && zoom.available &&
                        (phase == ClipPhase.IDLE || phase == ClipPhase.RECORDING)) ZoomBar(zoom)
                    else -> Unit
                }
            }
        },
        dock = {
            RecentButton(recent,!busy && !captures.busy,review)
            CaptureButton(canRecord,label,saving = phase == ClipPhase.FINISHING,video = true,
                recording = busy,pulse = session?.clip?.seconds?.toInt() ?: 0) {
                // 两指操作和读屏点击可能早于下一次重组，按下时再次核对实际状态及预览。
                if (busy) session?.stop()
                else if (session != null && session.clip.phase == ClipPhase.IDLE &&
                    canUseRecorder(session.clip.phase,session.ready,zoom.pending,colorWarning()) &&
                    (colors == null || colors.grade == grade)) {
                    session.start()
                    if (session.clip.busy) recordingLook.lock(look)
                }
            }
            DockShortcut(if (front) "切后置" else "切前置",Mark.FLIP,!busy,front) {
                if (session?.clip?.busy != true) onFlip()
            }
        })
    if (diagnostics && !busy) {
        val lens = session?.lens
        val report by produceState("",lens,spec.quality,spec.fps) {
            value = ""
            if (lens != null) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { videoDiagnostics(view.context.applicationContext,lens,spec) }
                    .getOrDefault("系统能力不可读")
            }
        }
        Panel("镜头与录像诊断",{ diagnostics = false }) {
            Note("请求 · ${spec.label}")
            Note(error.ifBlank { session?.selection.orEmpty().ifBlank { "尚未选定录像规格" } })
            Note((lens?.label ?: "镜头 ID 未知") + if (render != null) " · 滤镜管线" else " · 原色直出")
            Strip {
                for (option in session?.lenses ?: listOf(LensOption("","默认"))) {
                    val suffix = option.key.substringAfter(':',"").replace(":","→")
                    Segment((option.label + " " + suffix).trim(),lensKey == option.key) {
                        if (session?.clip?.busy != true) lensKey = option.key
                    }
                }
            }
            if (spec.stabilization || render != null || bypass) Strip {
                if (spec.stabilization) Segment("关闭防抖",false) { onSpec(spec.copy(stabilization = false)) }
                if (render != null || bypass) Segment(if (bypass) "恢复滤镜" else "关闭滤镜",false) {
                    bypass = !bypass
                }
            }
            if (!session?.sessionRates.isNullOrBlank()) Note("CameraX 会话报告 · ${session?.sessionRates}fps")
            if (!session?.attempts.isNullOrBlank()) Note("跳过的请求\n${session?.attempts}")
            if (history.detail.isNotEmpty()) Note("最近一次录像\n${history.detail}")
            if (lens != null) Note(report.ifBlank { "正在读取系统能力…" })
            Note("物理镜头为请求值。单路上限、独立高速模式和硬编声明不能保证组合录制。请以文件实测为准，抽样无法排除全片掉帧。")
        }
    }
}

@Composable private fun VideoSpecPanel(
    spec: ClipSpec, audioGranted: Boolean, enabled: Boolean,
    onSpec: (ClipSpec) -> Unit, onAudio: () -> Unit, diagnostics: () -> Unit
) {
    Column(Modifier.fillMaxWidth(),horizontalAlignment = Alignment.CenterHorizontally) {
        Strip {
            for (quality in ClipQuality.entries) Segment(quality.label,spec.quality == quality,enabled = enabled) {
                onSpec(spec.copy(quality = quality))
            }
        }
        Strip {
            // 120fps 只有设备帧率范围明确包含才会绑定，否则按候选顺序自动回退并在顶部显示实际值。
            for (rate in listOf(30,60,120)) Segment("${rate}fps",spec.fps == rate,enabled = enabled) {
                onSpec(spec.copy(fps = rate))
            }
            Segment("防抖",spec.stabilization,enabled = enabled) {
                onSpec(spec.copy(stabilization = !spec.stabilization))
            }
            Segment(if (audioGranted) "有声" else "开启声音",spec.audio && audioGranted,enabled = enabled) {
                if (audioGranted) onSpec(spec.copy(audio = !spec.audio)) else onAudio()
            }
        }
        Strip {
            Text("码率",color = secondaryText,fontSize = 13.sp,fontWeight = FontWeight.Medium)
            Segment("标准",spec.boost == 1f,enabled = enabled) { onSpec(spec.copy(boost = 1f)) }
            Segment("高",spec.boost == 1.6f,enabled = enabled) { onSpec(spec.copy(boost = 1.6f)) }
            Segment("极高",spec.boost == 2.4f,enabled = enabled) { onSpec(spec.copy(boost = 2.4f)) }
        }
        Strip {
            TextButton(diagnostics,enabled = enabled) { Text("镜头与诊断",color = gold) }
            TextButton({ onSpec(ClipSpec(audio = spec.audio && audioGranted)) },enabled = enabled) {
                Text("恢复默认录像规格")
            }
        }
        Note("选项保留你的请求。优先保留分辨率，同一帧率先尝试关闭防抖，再依次降至 60 或 30fps。成片规格见诊断。")
    }
}
