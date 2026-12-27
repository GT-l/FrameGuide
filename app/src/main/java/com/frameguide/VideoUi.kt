package com.frameguide

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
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
    grade: Grade?, name: String, exit: () -> Unit
) {
    val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var original by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val active = grade?.takeIf { !original && it.strength > 0f }
    val session = remember(binding,rotation,wide,active,retry) {
        if (binding == null) null else VideoSession(owner,view,front,active)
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
    Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
            TextButton(exit,enabled = !busy) { Text("返回拍照") }
            val style = if (active == null) "原色" else "$name · ${(active.strength*100).roundToInt()}%"
            Text("静音视频 · $style",Modifier.weight(1f),maxLines = 1)
            if (grade != null && grade.strength > 0f) {
                TextButton({ original = !original },enabled = !busy) {
                    Text(if (original) "恢复调色" else "切原色")
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f),contentAlignment = Alignment.Center) {
            AndroidView({ view },Modifier.aspectRatio(if (wide) 16f/9 else 9f/16))
            val hint = when {
                error.isNotEmpty() -> error
                phase == ClipPhase.STARTING -> "正在启动…"
                phase == ClipPhase.RECORDING -> "● 录制中 · 保持手机方向"
                phase == ClipPhase.FINISHING -> "正在保存视频…"
                session?.ready != true -> "正在连接相机…"
                else -> "点开始录像 · 转屏会结束录制"
            }
            Text(hint, Modifier.align(Alignment.TopCenter).padding(6.dp)
                .background(Color.Black.copy(.82f)).padding(8.dp),color = Color.White)
        }
        if (error.isNotEmpty()) {
            Strip {
                TextButton({ retry++ },enabled = !busy) { Text("重试") }
            }
        }
        Button({
            if (busy) session?.stop() else session?.start()
        },enabled = if (busy) phase != ClipPhase.FINISHING else session?.ready == true,
            modifier = Modifier.padding(8.dp).heightIn(min = 56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = if (busy) Color(0xffb42035) else lime,
                contentColor = if (busy) Color.White else Color.Black)) {
            Text(clipLabel(phase,session?.clip?.seconds ?: 0L))
        }
    }
}
