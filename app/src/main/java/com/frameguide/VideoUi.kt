package com.frameguide

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.util.Locale
import kotlin.math.roundToInt

internal fun clipLabel(phase: ClipPhase, seconds: Long): String = when (phase) {
    ClipPhase.IDLE -> "开始录像"
    ClipPhase.STARTING -> "取消启动"
    ClipPhase.RECORDING -> String.format(Locale.ROOT,"停止 %02d:%02d",seconds/60,seconds%60)
    ClipPhase.FINISHING -> "正在保存…"
}

@Composable internal fun VideoFinder(
    owner: LifecycleOwner, view: PreviewView, binding: Any?, rotation: Int, front: Boolean,
    grade: Grade?, name: String, zoom: CameraZoom, exit: () -> Unit
) {
    val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var original by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val active = grade?.takeIf { !original && it.strength > 0f }
    val session = remember(binding,rotation,wide,active,retry,zoom) {
        if (binding == null) null else VideoSession(owner,view,front,active,zoom)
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
    val phase = session?.clip?.phase ?: ClipPhase.IDLE
    val busy = phase != ClipPhase.IDLE
    val error = session?.error.orEmpty()
    BackHandler { if (busy) session?.stop() else exit() }
    val style = if (active == null) "原色" else "$name · ${(active.strength*100).roundToInt()}%"
    val label = clipLabel(phase,session?.clip?.seconds ?: 0L)
    val hint = when {
        error.isNotEmpty() -> error
        phase == ClipPhase.STARTING -> "正在启动…"
        phase == ClipPhase.RECORDING -> label.removePrefix("停止 ")
        phase == ClipPhase.FINISHING -> "正在保存视频…"
        session?.ready != true -> "正在连接相机…"
        else -> "点红色按钮开始 · 转屏会结束录制"
    }
    val canRecord = if (busy) phase != ClipPhase.FINISHING else session?.ready == true && !zoom.pending
    Box(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
        Box(Modifier.fillMaxSize().padding(horizontal = if (wide) 86.dp else 0.dp,
                vertical = if (wide) 0.dp else 60.dp),contentAlignment = Alignment.Center) {
            AndroidView({ view },Modifier.aspectRatio(if (wide) 16f/9 else 9f/16))
            if (session?.ready == true && zoom.available && (phase == ClipPhase.IDLE || phase == ClipPhase.RECORDING)) {
                Box(Modifier.fillMaxSize().finderGesture(zoom))
                ZoomBar(zoom,Modifier.align(Alignment.BottomCenter).padding(bottom = if (wide) 8.dp else 48.dp))
            }
            Column(Modifier.align(Alignment.TopCenter).padding(top = if (wide) 58.dp else 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(hint,Modifier.background(if (busy) Color(0xffc32931) else Color(0xdd232326),CircleShape)
                    .padding(horizontal = 15.dp,vertical = 8.dp),color = Color.White,
                    fontSize = if (busy) 18.sp else 14.sp,fontWeight = FontWeight.SemiBold)
                if (error.isNotEmpty()) TextButton({ retry++ },enabled = !busy) { Text("重试") }
            }
        }
        Row(Modifier.fillMaxWidth().background(Color.Black.copy(.75f)).padding(horizontal = 7.dp,vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SymbolButton(Mark.BACK,"返回拍照",enabled = !busy,action = exit)
            Glyph(Mark.SOUND_OFF,gold,16.dp)
            Text("静音视频 · $style",Modifier.weight(1f),maxLines = 1,overflow = TextOverflow.Ellipsis,
                color = Color.White,fontSize = 14.sp)
            if (grade != null && grade.strength > 0f) {
                TextButton({ original = !original },enabled = !busy) {
                    Text(if (original) "恢复调色" else "切原色")
                }
            }
        }
        Box(Modifier.align(if (wide) Alignment.CenterEnd else Alignment.BottomCenter)
            .padding(horizontal = 4.dp,vertical = 9.dp)) {
            CaptureButton(canRecord,label,saving = phase == ClipPhase.FINISHING,video = true,recording = busy) {
                if (busy) session?.stop() else session?.start()
            }
        }
    }
}
