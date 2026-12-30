package com.frameguide.core.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * 拉起系统安装器（实现仿 bookkeeper-app 的 UpdateInstaller）。
 *
 * Android 不允许普通 App 静默安装，所以「自动安装」的合法实现是：下载完 APK 后
 * 立刻把系统安装界面推到前台，用户只需点一次「安装」。不做任何越权尝试。
 */
object UpdateInstaller {

    fun install(context: Context, apk: File, targetVersion: String? = null, digest: String? = null): Boolean = runCatching {
        if (targetVersion != null && !GithubUpdateChecker.matchesDigest(apk,digest)) return@runCatching false
        val packages = context.packageManager
        val flags = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        val archive = packages.getPackageArchiveInfo(apk.absolutePath, flags) ?: return@runCatching false
        if (archive.packageName != context.packageName) return@runCatching false
        val installed = packages.getPackageInfo(context.packageName, flags)
        val expected = installed.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val actual = archive.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        if (!acceptsArchive(expected, actual, installed.longVersionCode, archive.longVersionCode,
                archive.versionName, targetVersion))
            return@runCatching false
        val uri: Uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", apk
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false).also { ok ->
        // 安装器已经拿到 FileProvider URI，稍后把安装包删掉，别在私有目录里留垃圾。
        if (ok) scheduleCleanup(apk)
    }

    internal fun <T> acceptsArchive(expected: Set<T>, actual: Set<T>, installed: Long, incoming: Long,
                                      name: String?, target: String?) =
        expected.isNotEmpty() && expected == actual &&
            if (target == null) incoming >= installed else incoming > installed && name == target

    /** 延迟删除已交给安装器的 APK。 */
    fun scheduleCleanup(apk: File, delayMs: Long = 120_000L) {
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching { if (apk.exists()) apk.delete() }
        }, delayMs)
    }

    /**
     * 清理上次更新遗留的安装包（App 被杀 / 用户没点安装）。
     * 仅清理更新目录中的旧安装包和差分暂存，断点保留七天。
     */
    fun cleanupOldApks(context: Context, keep: File? = null) {
        runCatching {
            val dir = File(context.filesDir, "updates")
            val cutoff = System.currentTimeMillis() - 30L * 60L * 1000L
            dir.listFiles()?.forEach { file ->
                if (keep != null && file.absolutePath == keep.absolutePath) return@forEach
                if (!file.isFile) return@forEach
                val partial = file.name.endsWith(".part")
                val stale = if (partial) System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000 else cutoff
                if ((file.name.endsWith(".apk") || partial || file.name.startsWith("delta-")) &&
                    file.lastModified() < stale) file.delete()
            }
        }
    }

    /**
     * 更新完成后静默删除已下载的安装包（覆盖安装已生效，APK 不再有用）。
     * 只删 `.apk`，保留 `.part` 断点分片。调用时机：App 启动。
     */
    fun cleanupDownloadedApks(context: Context) {
        runCatching {
            listOf(File(context.filesDir, "updates"), File(context.cacheDir, "incoming-apk"))
                .forEach { dir ->
                    dir.listFiles()?.forEach { file ->
                        if (file.isFile && file.name.endsWith(".apk")) file.delete()
                    }
                }
        }
    }

    /**
     * 从用户选择的本地 APK（例如电脑上下载后传到手机）安装。
     * 文件选择器 URI 的权限是一次性的，先复制到应用私有目录再授权给安装器。
     */
    fun installFromUri(context: Context, uri: Uri): Boolean = runCatching {
        val dir = File(context.cacheDir, "incoming-apk").apply { mkdirs() }
        val target = File.createTempFile("incoming-", ".apk",dir)
        var opened = false
        try {
            val limit = minOf(DeltaUpdates.MAX_APK,dir.usableSpace-16L*1024*1024)
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(target).use { out ->
                    val buffer = ByteArray(64*1024)
                    var bytes = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        bytes += n
                        if (bytes > limit) return@runCatching false
                        out.write(buffer,0,n)
                    }
                }
            } ?: return@runCatching false
            if (target.length() < 1024L) return@runCatching false
            opened = install(context,target)
            opened
        } finally { if (!opened) target.delete() }
    }.getOrDefault(false)
}
