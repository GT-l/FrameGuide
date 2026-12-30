package com.frameguide

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.frameguide.core.update.GithubUpdateChecker
import com.frameguide.core.update.DeltaUpdates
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
        checking = true
        scope.launch {
            try {
                downloading = false
                progress = 0
                progressDetail = ""
                update = null
                messageIsError = false
                message = "正在检查 GitHub 更新…"
                val outcome = withContext(Dispatchers.IO) {
                    UpdateInstaller.cleanupOldApks(context)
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
                    val app = context.applicationInfo
                    val base = if (app.splitSourceDirs.isNullOrEmpty()) app.sourceDir?.let(::File) else null
                    DeltaUpdates.download(found, target, base, BuildConfig.VERSION_NAME, status = {
                        progress = 0
                        progressDetail = ""
                        message = it
                    }, progress = { p ->
                        progress = p.percent
                        progressDetail = p.detailText()
                    })
                }
                val apk = result.file
                if (apk == null) {
                    downloading = false
                    progressDetail = ""
                    messageIsError = true
                    message = "下载失败：${result.error}\n" +
                        "重试时会复用有效断点。" +
                        "也可点下方「浏览器下载」或「安装本地 APK」。代理用户请放行 githubusercontent.com。"
                    return@launch
                }
                val opened = withContext(Dispatchers.IO) { UpdateInstaller.install(context, apk, found.version, found.digest) }
                downloading = false
                messageIsError = !opened
                val size = GithubUpdateChecker.formatSize(found.sizeBytes)
                message = if (opened) {
                    "已下载完成（$size），正在打开系统安装器。点系统页面的「安装」即可（同签名可直接覆盖）"
                } else {
                    "无法安装下载的文件（$size）。请核对安装包是否为「照着拍」，并检查系统的安装权限"
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                messageIsError = true
                message = "更新中断，请检查网络及存储空间后重试"
            } finally {
                checking = false
                downloading = false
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
    val idle = !state.checking && !state.downloading
    Panel("关于照着拍",onDismiss, footer = {
        Button(onCheck,Modifier.fillMaxWidth(),enabled = idle) {
            Text(if (state.checking) "检查中…" else if (state.downloading) "正在下载…" else "检查更新")
        }
    }) {
        Group {
            SectionLabel("当前版本  v${BuildConfig.VERSION_NAME}")
            Note("内部自测版使用公开签名。请仅安装来源可信的 APK。")
            Note("照片、模板和识别结果都留在本机。点「检查更新」后才会连接 GitHub 检查版本并下载更新。")
        }
        state.update?.let {
            Text("发现新版本 v${it.version} · ${GithubUpdateChecker.formatSize(it.sizeBytes)}",color = gold)
        }
        if (state.downloading) {
            LinearProgressIndicator(progress = { state.progress / 100f },modifier = Modifier.fillMaxWidth())
            if (state.progressDetail.isNotBlank()) Note(state.progressDetail)
        }
        state.message?.let {
            PanelStatus(it,error = state.messageIsError)
        }
        if (idle) {
            if (state.update != null) TextButton(onBrowser,Modifier.fillMaxWidth()) { Text("浏览器下载") }
            TextButton(onPickLocal,Modifier.fillMaxWidth()) { Text("安装本地 APK") }
        }
    }
}
