package com.frameguide

import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.util.Locale
import kotlin.math.roundToInt

internal enum class VideoTray : Tray { NONE, COLOR, SPEC }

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
    filters: FilterFrames? = null, colorBar: @Composable (() -> Unit) -> Unit, exit: () -> Unit
) {
    val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var retry by remember { mutableIntStateOf(0) }
    var tray by remember { mutableStateOf(VideoTray.NONE) }
    val active = grade?.takeIf { it.strength > 0f }
    // 方向与布局变化不参与会话标识，录制中转屏不会重建绑定。
    val passthrough = remember { Grade(CubeLut.preset("clear"), 0f) }
    val render = if (tray == VideoTray.COLOR) grade ?: passthrough else active
    val session = remember(binding,front,render != null,retry,zoom,spec,audioGranted) {
        if (binding == null) null else VideoSession(owner,view,front,render,zoom,spec,audioGranted,filters) {
            Toast.makeText(view.context,it,Toast.LENGTH_SHORT).show()
        }
    }
    SideEffect { if (render != null) session?.updateGrade(render) }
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
    LaunchedEffect(session,rotation) { session?.setRotation(rotation) }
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
            busy -> session?.stop()
            tray != VideoTray.NONE -> tray = VideoTray.NONE
            else -> exit()
        }
    }
    val style = if (active == null) "原色" else "$name · ${(active.strength*100).roundToInt()}%"
    val label = clipLabel(phase,session?.clip?.seconds ?: 0L)
    val hint = when {
        error.isNotEmpty() -> error
        phase == ClipPhase.STARTING -> "正在启动…"
        phase == ClipPhase.RECORDING -> label.removePrefix("停止 ")
        phase == ClipPhase.FINISHING -> "正在保存视频…"
        session?.ready != true -> "正在连接相机…"
        session.lastFile.isNotEmpty() -> "上次 · ${session.lastFile}"
        else -> "点红色按钮开始 · 切后台会结束录制"
    }
    val canRecord = if (busy) phase != ClipPhase.FINISHING else session?.ready == true && !zoom.pending
    CameraLayout(wide,
        tools = {
            SymbolButton(Mark.BACK,"返回拍照",enabled = !busy,action = exit)
            SymbolButton(Mark.FLIP,if (front) "切后置" else "切前置",enabled = !busy,action = onFlip)
            SymbolButton(Mark.PALETTE,"色彩",active = tray == VideoTray.COLOR || active != null,enabled = !busy) {
                tray = if (tray == VideoTray.COLOR) VideoTray.NONE else VideoTray.COLOR
            }
            SymbolButton(Mark.SETTINGS,"录像设置",active = tray == VideoTray.SPEC,enabled = !busy) {
                tray = if (tray == VideoTray.SPEC) VideoTray.NONE else VideoTray.SPEC
            }
        },
        finder = {
            Box(Modifier.aspectRatio(if (wide) 16f/9 else 9f/16).clipToBounds().background(Color.Black)) {
                AndroidView({ view },Modifier.fillMaxSize())
                if (session?.ready == true && zoom.available && (phase == ClipPhase.IDLE || phase == ClipPhase.RECORDING)) {
                    Box(Modifier.fillMaxSize().finderGesture(zoom))
                }
            }
        },
        hints = {
            Column(Modifier.align(Alignment.TopCenter).padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(hint,Modifier.background(if (busy) Color(0xffc32931) else Color(0xdd232326),CircleShape)
                    .padding(horizontal = 15.dp,vertical = 8.dp),color = Color.White,
                    fontSize = if (busy) 18.sp else 14.sp,fontWeight = FontWeight.SemiBold)
                val specLabel = if (session == null) spec.label else "目标 " + session.effective.label
                Text("$style · $specLabel",Modifier.padding(top = 6.dp)
                    .background(Color.Black.copy(.6f),CircleShape).padding(horizontal = 10.dp,vertical = 4.dp),
                    color = secondaryText,fontSize = 12.sp)
                if (busy && session?.audioWarning == true) Text("录音异常，请检查麦克风", color = gold)
                if (error.isNotEmpty()) TextButton({ retry++ },enabled = !busy) { Text("重试") }
            }
        },
        tray = {
            AnimatedTray(tray) { current ->
                when (current) {
                    VideoTray.COLOR -> if (!busy) colorBar { tray = VideoTray.NONE }
                    VideoTray.SPEC -> VideoSpecPanel(session?.effective ?: spec,audioGranted,!busy,onSpec,onAudio)
                    else -> Unit
                }
            }
        },
        modes = {
            if (session?.ready == true && zoom.available &&
                (phase == ClipPhase.IDLE || phase == ClipPhase.RECORDING)) ZoomBar(zoom)
        },
        dock = {
            CaptureButton(canRecord,label,saving = phase == ClipPhase.FINISHING,video = true,
                recording = busy,pulse = session?.clip?.seconds?.toInt() ?: 0) {
                if (busy) session?.stop() else session?.start()
            }
        })
}

@Composable private fun VideoSpecPanel(
    spec: ClipSpec, audioGranted: Boolean, enabled: Boolean,
    onSpec: (ClipSpec) -> Unit, onAudio: () -> Unit
) {
    Column(Modifier.fillMaxWidth(),horizontalAlignment = Alignment.CenterHorizontally) {
        Strip {
            for (quality in ClipQuality.entries) Segment(quality.label,spec.quality == quality,enabled = enabled) {
                onSpec(spec.copy(quality = quality))
            }
        }
        Strip {
            for (rate in listOf(30,60)) Segment("${rate}fps",spec.fps == rate,enabled = enabled) {
                onSpec(spec.copy(fps = rate))
            }
            Segment("防抖",spec.stabilization,enabled = enabled) {
                onSpec(spec.copy(stabilization = !spec.stabilization))
            }
            Segment(if (audioGranted) "有声" else "开启声音",spec.audio && audioGranted,enabled = enabled) {
                if (audioGranted) onSpec(spec.copy(audio = !spec.audio)) else onAudio()
            }
        }
        Note("这里显示目标规格。保存后在取景顶部查看文件分辨率、平均帧率和音轨。")
    }
}
