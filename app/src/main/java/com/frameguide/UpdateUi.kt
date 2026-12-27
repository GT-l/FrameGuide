package com.frameguide

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.frameguide.core.update.GithubUpdateChecker
import com.frameguide.core.update.UpdateInfo
import com.frameguide.core.update.UpdateInstaller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 关于弹窗「检查更新」的状态机：检查 → 下载（带进度）→ 拉起系统安装器。
 * 实现仿 bookkeeper-app 的 AboutViewModel，只是不引 ViewModel/Hilt，直接用 Compose 状态。
 */
class UpdateState(private val context: Context) {
    var checking by mutableStateOf(false)
        private set
    var downloading by mutableStateOf(false)
        private set
    var progress by mutableIntStateOf(0)
        private set
    var progressDetail by mutableStateOf("")
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var messageIsError by mutableStateOf(false)
        private set
    var update by mutableStateOf<UpdateInfo?>(null)
        private set

    fun checkForUpdate(scope: CoroutineScope) {
        if (checking || downloading) return
        // 每次检查前清掉上次遗留的安装包（安装后会自动删，这里兜底进程被杀的情况）
        runCatching { UpdateInstaller.cleanupOldApks(context) }
        scope.launch {
            checking = true
            downloading = false
            progress = 0
            progressDetail = ""
            update = null
            messageIsError = false
            message = "正在检查 GitHub 更新…"
            val outcome = withContext(Dispatchers.IO) {
                GithubUpdateChecker.check(BuildConfig.VERSION_NAME)
            }
            if (outcome.error != null) {
                checking = false
                messageIsError = true
                message = "检查失败：${outcome.error}"
                return@launch
            }
            val found = outcome.update
            if (found == null) {
                checking = false
                message = "已是最新版本 v${BuildConfig.VERSION_NAME}"
                return@launch
            }

            checking = false
            downloading = true
            progress = 0
            progressDetail = ""
            update = found
            message = "发现 v${found.version}（${GithubUpdateChecker.formatSize(found.sizeBytes)}），正在下载…"
            val target = File(File(context.filesDir, "updates"), "frameguide-${found.version}.apk")
            val result = withContext(Dispatchers.IO) {
                GithubUpdateChecker.download(found, target) { p ->
                    progress = p.percent
                    progressDetail = p.detailText()
                }
            }
            val apk = result.file
            if (apk == null) {
                downloading = false
                progressDetail = ""
                messageIsError = true
                message = "下载失败：${result.error}\n" +
                    "已下载的部分会保留，重试会从断点接着下。" +
                    "也可点下方「浏览器下载」或「安装本地 APK」。代理用户请放行 githubusercontent.com。"
                return@launch
            }
            val opened = withContext(Dispatchers.IO) { UpdateInstaller.install(context, apk) }
            downloading = false
            messageIsError = !opened
            val size = GithubUpdateChecker.formatSize(result.bytes)
            message = if (opened) {
                "已下载完成（$size），正在打开系统安装器。点系统页面的「安装」即可（同签名可直接覆盖）"
            } else {
                "无法安装下载的文件（$size）。请核对安装包是否为「照着拍」，并检查系统的安装权限"
            }
        }
    }

    /** 兜底：交给系统浏览器下载，浏览器更容易沿用用户已配置好的代理。 */
    fun openInBrowser() {
        val url = update?.browserUrl ?: return
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            messageIsError = true
            message = "没有可用的浏览器，请复制下载链接后到浏览器打开"
        }
    }

    /** 兜底：电脑下载 APK 后传到手机，从文件选择器直接安装。 */
    fun installLocalApk(scope: CoroutineScope, uri: Uri) {
        if (checking || downloading) return
        checking = true
        message = "正在读取安装包…"
        scope.launch {
            try {
                val ok = withContext(Dispatchers.IO) { UpdateInstaller.installFromUri(context, uri) }
                messageIsError = !ok
                message = if (ok) "已打开系统安装器，点「安装」即可" else "无法读取此应用的安装包"
            } finally { checking = false }
        }
    }
}

/** 「关于」弹窗：版本号 + 隐私说明 + 检查更新 / 浏览器下载 / 安装本地 APK。 */
@Composable
fun AboutDialog(
    state: UpdateState,
    onCheck: () -> Unit,
    onBrowser: () -> Unit,
    onPickLocal: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("照着拍 v${BuildConfig.VERSION_NAME}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "参考照片、骨架模板与推理都在本机完成，不上传。只有点「检查更新」时才会访问 GitHub Releases 读取新版本并下载安装包。",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = .72f)
                )
                state.update?.let {
                    Text(
                        "发现新版本 v${it.version} · ${GithubUpdateChecker.formatSize(it.sizeBytes)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (state.downloading) {
                    LinearProgressIndicator(
                        progress = { state.progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (state.progressDetail.isNotBlank()) {
                        Text(
                            state.progressDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = .8f)
                        )
                    }
                }
                state.message?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.messageIsError) Color(0xffff8a80) else Color.White
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onCheck, enabled = !state.checking && !state.downloading) {
                Text(if (state.checking) "检查中…" else "检查更新")
            }
        },
        dismissButton = {
            Column(horizontalAlignment = Alignment.End) {
                Row {
                    if (state.update != null && !state.downloading) {
                        TextButton(onClick = onBrowser) { Text("浏览器下载") }
                    }
                    if (!state.checking && !state.downloading) {
                        TextButton(onClick = onPickLocal) { Text("安装本地 APK") }
                    }
                }
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        }
    )
}
