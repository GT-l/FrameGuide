package com.frameguide.core.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Locale

/**
 * GitHub Releases 的更新检查与 APK 下载。
 *
 * 实现仿照 bookkeeper-app 的 core/update/GithubUpdateChecker：
 * 只依赖 JDK 的 HttpURLConnection + kotlinx.serialization，纯 JVM 可单测。
 * FrameGuide 只有在用户主动点「检查更新」时才会联网，其余功能保持离线。
 */

@Serializable
data class GithubRelease(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("name") val releaseName: String? = null,
    val assets: List<GithubAsset> = emptyList()
)

@Serializable
data class GithubAsset(
    val name: String,
    val id: Long = 0L,
    @SerialName("browser_download_url") val browserDownloadUrl: String,
    val size: Long = 0L,
    val digest: String? = null
)

/**
 * 一个可安装的更新。
 *
 * 通道顺序：[downloadUrl] 是 `releases/download` 直链（一跳到底），
 * [fallbackUrl] 是 `api.github.com` 的 asset 接口（多一次 302 握手）作兜底。
 */
data class UpdateInfo(
    val version: String,
    val downloadUrl: String,
    val fallbackUrl: String,
    val assetName: String,
    val sizeBytes: Long,
    val pageUrl: String,
    val digest: String? = null,
    val assets: List<GithubAsset> = emptyList()
) {
    /** 浏览器 / 外部打开用：优先真实下载直链，缺失时退回兜底地址。 */
    val browserUrl: String get() = downloadUrl.ifBlank { fallbackUrl }
}

data class CheckOutcome(val update: UpdateInfo?, val error: String?)

/** 下载进度：已下字节、总量、实时速率与剩余时间，让「慢」和「停了」能区分。 */
data class DownloadProgress(
    val percent: Int,
    val bytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    val etaSeconds: Long
) {
    /** 「12.3 MB / 88.3 MB · 480 KB/s · 剩余 3 分 12 秒」；速率未知时只显示字节数。 */
    fun detailText(): String {
        val totalText = if (totalBytes > 0L) GithubUpdateChecker.formatSize(totalBytes) else "未知大小"
        val head = "${GithubUpdateChecker.formatSize(bytes)} / $totalText"
        val speed = GithubUpdateChecker.formatSpeed(bytesPerSecond)
        if (speed.isBlank()) return head
        val eta = GithubUpdateChecker.formatEta(etaSeconds)
        return if (eta.isBlank()) "$head · $speed" else "$head · $speed · $eta"
    }
}

/** 下载结果：失败时 error 说明 HTTP 码 / 域名 / 异常类型，不吞成一句「请检查网络」。 */
data class DownloadOutcome(
    val file: File?,
    val error: String?,
    val channelHost: String = "",
    val bytes: Long = 0L,
    val elapsedMs: Long = 0L,
    val resumed: Boolean = false,
    val reused: Boolean = false
) {
    val ok: Boolean get() = file != null && error == null
    val avgBytesPerSecond: Long get() = if (elapsedMs <= 0L) 0L else bytes * 1000L / elapsedMs
}

/** 进度节流窗口：否则每读 128KB 就回调一次，UI 会被重组淹没。 */
private const val PROGRESS_INTERVAL_MS = 200L

/**
 * GitHub Releases 更新检查 + APK 下载。
 *
 * - 检查：GET releases/latest，比较 tag 与当前版本，找约定文件名的附件；
 * - 下载：手动逐跳跟随重定向并保留每跳 HTTP 码与 host，双通道（直链→API asset）自动降级；
 *   支持 `Range` 断点续传（`.part` 续写）、200ms 节流进度、实时速率与剩余时间；
 * - 断点安全：服务器忽略 Range（回 200）就截断重下；416 视为「断点文件已完整」直接收尾。
 */
object GithubUpdateChecker {

    private const val API_URL = "https://api.github.com/repos/GT-l/FrameGuide/releases/latest"
    private const val REPO_API = "https://api.github.com/repos/GT-l/FrameGuide"
    private const val PAGE_URL = "https://github.com/GT-l/FrameGuide/releases"
    private const val ASSET_NAME = "frameguide-release.apk"
    private const val UA = "frameguide-update-check"
    private const val MAX_REDIRECTS = 5

    /** 一次性 read 的缓冲：128KB 比 32KB 少 3/4 的 syscall。 */
    private const val BUFFER_BYTES = 128 * 1024

    private val json = Json { ignoreUnknownKeys = true }

    /** 把 releases/latest 的 JSON 解析成更新信息（纯函数，可单测；不联网）。 */
    fun parseLatest(body: String, currentVersion: String): CheckOutcome {
        val release = json.decodeFromString<GithubRelease>(body)
        val latest = release.tagName.trim().removePrefix("v").substringBefore("-")
        if (latest.isBlank()) return CheckOutcome(null, "最新 Release 没有版本号（tag_name 为空）")
        if (!DeltaUpdates.validVersion(latest)) return CheckOutcome(null, "版本号格式无效")
        if (!isNewer(latest, currentVersion)) return CheckOutcome(null, null)
        val asset = release.assets.singleOrNull { it.name == ASSET_NAME }
            ?: return CheckOutcome(null, "最新版本 v$latest 没有 $ASSET_NAME 附件")
        val apiDownloadUrl = if (asset.id > 0L) "$REPO_API/releases/assets/${asset.id}" else ""
        return CheckOutcome(
            UpdateInfo(
                version = latest,
                downloadUrl = asset.browserDownloadUrl,
                fallbackUrl = apiDownloadUrl,
                assetName = asset.name,
                sizeBytes = asset.size,
                pageUrl = PAGE_URL,
                digest = asset.digest, assets = release.assets
            ),
            null
        )
    }

    /** 检查是否有比当前更新的正式包。网络/解析失败返回 error，不抛异常。 */
    fun check(currentVersion: String): CheckOutcome = runCatching {
        val conn = URL(API_URL).openConnection() as HttpURLConnection
        conn.apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", UA)
        }
        val (code, body) = try {
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            status to stream?.bufferedReader(Charsets.UTF_8)?.use { it.readBounded() }.orEmpty()
        } finally { conn.disconnect() }
        if (code !in 200..299) {
            val extra = when (code) {
                403 -> "（可能是代理或 GitHub 限流）"
                404 -> "（仓库或 Release 不可见）"
                else -> ""
            }
            return@runCatching CheckOutcome(null, "api.github.com 返回 HTTP $code$extra")
        }
        parseLatest(body, currentVersion)
    }.getOrElse { t ->
        CheckOutcome(null, "${t.javaClass.simpleName}: ${t.message ?: "无详细消息"}")
    }

    /**
     * 下载到应用私有目录，支持断点续传。先试直链通道，失败再试 API asset 通道。
     * 成功返回文件；失败返回带原因的 [DownloadOutcome.error]。
     */
    fun download(
        update: UpdateInfo,
        target: File,
        onProgress: (DownloadProgress) -> Unit
    ): DownloadOutcome = downloadUsing(update,target,onProgress) { it.openConnection() as HttpURLConnection }

    internal fun downloadUsing(
        update: UpdateInfo, target: File, onProgress: (DownloadProgress) -> Unit,
        connect: (URL) -> HttpURLConnection
    ): DownloadOutcome {
        if (update.digest?.matches(Regex("sha256:[a-fA-F0-9]{64}")) != true) {
            return DownloadOutcome(null, "发布页缺少有效的 SHA-256 摘要，已停止自动下载")
        }
        if (update.sizeBytes !in 1..DeltaUpdates.MAX_APK) return DownloadOutcome(null,"文件大小超出限制")
        val startedAt = System.currentTimeMillis()
        val part = partOf(target)

        // 上次已经下完、只是没来得及装：验证大小和 GitHub 提供的摘要后复用。
        if (target.exists() && target.length() == update.sizeBytes && validHeader(target,target) &&
            matchesDigest(target, update.digest)
        ) {
            onProgress(
                DownloadProgress(100, target.length(), maxOf(update.sizeBytes, target.length()), 0L, 0L)
            )
            return DownloadOutcome(target, null, bytes = target.length(), reused = true)
        }

        val candidates = LinkedHashSet<String>()
        if (update.downloadUrl.isNotBlank()) candidates.add(update.downloadUrl)
        if (update.fallbackUrl.isNotBlank() && update.fallbackUrl != update.downloadUrl) {
            candidates.add(update.fallbackUrl)
        }
        if (candidates.isEmpty()) return DownloadOutcome(null, "更新信息里没有下载地址")

        // 断点比远端还大 → 一定是脏文件（换过包 / 换过通道），丢掉重来
        var resumeFrom = if (part.exists()) part.length() else 0L
        if (update.sizeBytes > 0L && resumeFrom > update.sizeBytes) {
            runCatching { part.delete() }
            resumeFrom = 0L
        }
        val hadResume = resumeFrom > 0L

        val failures = mutableListOf<String>()
        candidates.forEachIndexed { index, url ->
            val result = downloadOne(url, target, resumeFrom, update.sizeBytes, onProgress, connect)
            if (result.ok && !matchesDigest(target, update.digest)) {
                target.delete()
                failures += "通道${index + 1} 的安装包 SHA-256 校验失败"
                resumeFrom = 0L
                return@forEachIndexed
            }
            if (result.ok) {
                return result.copy(
                    channelHost = hostOf(url),
                    elapsedMs = System.currentTimeMillis() - startedAt,
                    resumed = hadResume || result.resumed
                )
            }
            result.error?.let { failures += "通道${index + 1}（${hostOf(url)}）：$it" }
            // 换通道时保留断点：同一个 asset，能接着下就接着下
            resumeFrom = if (part.exists()) part.length() else 0L
        }
        return DownloadOutcome(null, failures.joinToString("；"))
    }

    private fun downloadOne(
        startUrl: String,
        target: File,
        initialResume: Long,
        expectedSize: Long,
        onProgress: (DownloadProgress) -> Unit,
        connect: (URL) -> HttpURLConnection
    ): DownloadOutcome {
        var current = startUrl
        var resumeFrom = initialResume
        var rangeRejected = false
        try {
            for (hop in 0..MAX_REDIRECTS) {
                val url = URL(current)
                require(url.protocol == "https" && (url.host in setOf("github.com","api.github.com") ||
                    url.host.endsWith(".githubusercontent.com")))
                val conn = connect(url)
                try {
                    // GitHub asset API 只有在 Accept 精确为 application/octet-stream 时才 302 到 CDN，
                    // 写成 "application/octet-stream, */*" 会退化成 JSON 元数据。
                    val isAssetApi = current.contains("api.github.com") &&
                        current.contains("/releases/assets/")
                    conn.apply {
                        requestMethod = "GET"
                        connectTimeout = 15_000
                        readTimeout = 30_000
                        setRequestProperty("User-Agent", UA)
                        setRequestProperty(
                            "Accept",
                            if (isAssetApi) "application/octet-stream" else "application/octet-stream, */*"
                        )
                        // Range 续传必须拿到原始字节流，别让中间层压缩改写长度
                        setRequestProperty("Accept-Encoding", "identity")
                        if (resumeFrom > 0L) setRequestProperty("Range", "bytes=$resumeFrom-")
                        instanceFollowRedirects = false // 自己跟，才能看到每一跳的 HTTP 码
                    }
                    when (val code = conn.responseCode) {
                        in 200..299 -> {
                            // 如果拿到的仍是 JSON 元数据（Accept 被代理改写等），解析出直链再下一跳
                            val contentType = conn.contentType.orEmpty()
                            if (target.extension != "json" && contentType.contains("json", ignoreCase = true)) {
                                val body = conn.inputStream.bufferedReader(Charsets.UTF_8)
                                    .use { it.readBounded() }
                                val asset = runCatching {
                                    json.decodeFromString<GithubAsset>(body)
                                }.getOrNull()
                                val next = asset?.browserDownloadUrl.orEmpty()
                                if (next.isNotBlank() && next != current) {
                                    current = next
                                    continue // 跳到 releases/download 直链继续下载
                                }
                                return DownloadOutcome(
                                    null,
                                    "api.github.com 返回的是 JSON 元数据而不是安装包；请稍后重试，或改用浏览器下载"
                                )
                            }
                            // 206 = 服务器认可 Range，接着断点写；200 = 忽略 Range，必须从头写
                            val append = code == 206 && resumeFrom > 0L
                            if (code == 206 && !validRange(conn.getHeaderField("Content-Range"),resumeFrom,expectedSize)) {
                                partOf(target).delete()
                                return DownloadOutcome(null,"断点范围无效")
                            }
                            val remaining = runCatching { conn.contentLengthLong }.getOrDefault(-1L)
                            val total = when {
                                append && remaining > 0L -> resumeFrom + remaining
                                remaining > 0L -> remaining
                                else -> expectedSize
                            }
                            return saveBody(
                                conn = conn,
                                url = current,
                                target = target,
                                startAt = if (append) resumeFrom else 0L,
                                total = total,
                                expectedSize = expectedSize,
                                onProgress = onProgress
                            )
                        }
                        // 断点文件已经和远端一样大（上次只差最后一步落盘）：直接收尾，不再重下
                        416 -> {
                            val part = partOf(target)
                            if (part.length() == expectedSize && validHeader(part,target)) {
                                return finishApk(part, target, part.length(), onProgress)
                            }
                            runCatching { part.delete() }
                            if (rangeRejected) {
                                return DownloadOutcome(
                                    null,
                                    "HTTP 416 @ ${hostOf(current)}：断点文件与远端不匹配，已丢弃"
                                )
                            }
                            rangeRejected = true
                            resumeFrom = 0L
                            continue // 不带 Range 重新请求
                        }
                        301, 302, 303, 307, 308 -> {
                            val location = conn.getHeaderField("Location")
                            if (location.isNullOrBlank()) {
                                return DownloadOutcome(
                                    null,
                                    "HTTP $code @ ${hostOf(current)} 但没有 Location 跳转地址"
                                )
                            }
                            current = URL(URL(current), location).toString()
                        }
                        else -> {
                            val body = runCatching {
                                conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readBounded() }
                                    ?.take(160)
                            }.getOrNull().orEmpty()
                            return DownloadOutcome(
                                null,
                                "HTTP $code @ ${hostOf(current)}" +
                                    (if (body.isNotBlank()) "：$body" else "") +
                                    hint(code, hostOf(current))
                            )
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }
            return DownloadOutcome(
                null,
                "重定向超过 $MAX_REDIRECTS 次，最后停在 ${hostOf(current)}；请检查代理规则是否把下载请求循环代理"
            )
        } catch (e: SocketTimeoutException) {
            return DownloadOutcome(
                null,
                "连接/读取超时 @ ${hostOf(current)}：代理未放行 GitHub 下载域名，或网络不稳定"
            )
        } catch (e: IOException) {
            return DownloadOutcome(
                null,
                "网络异常 @ ${hostOf(current)}：${e.javaClass.simpleName} ${e.message ?: ""}"
            )
        } catch (t: Throwable) {
            return DownloadOutcome(null, "${t.javaClass.simpleName}: ${t.message ?: "无详细消息"}")
        }
    }

    /**
     * 把响应体写进 `.part`：
     * - [startAt] > 0 表示续写（追加模式打开，进度从已下字节起算）；
     * - 网络中断时**保留**断点文件；只有「内容不是 APK」「大小对不上」才删断点。
     */
    private fun saveBody(
        conn: HttpURLConnection,
        url: String,
        target: File,
        startAt: Long,
        total: Long,
        expectedSize: Long,
        onProgress: (DownloadProgress) -> Unit
    ): DownloadOutcome {
        val part = partOf(target)
        target.parentFile?.mkdirs()
        // A range response cannot become a new file after losing its prefix.
        val from = startAt
        if (from > 0L && part.length() != from) {
            part.delete()
            return DownloadOutcome(null,"断点文件已变化，请重试")
        }
        var done = from
        var keepPart = false
        var completed = false
        val emitter = ProgressEmitter(onProgress)
        emitter.emit(done, total, force = true)
        try {
            FileOutputStream(part, from > 0L).use { out ->
                conn.inputStream.use { input ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n > expectedSize - done) return DownloadOutcome(null,"文件超过声明大小")
                        out.write(buffer, 0, n)
                        done += n
                        emitter.emit(done, total)
                    }
                    out.flush()
                    // 断点续传的前提是「已下到的字节真的在文件里」：进程被杀也不丢进度
                    runCatching { out.fd.sync() }
                }
            }
            completed = true
        } catch (e: IOException) {
            keepPart = done > 0L
            throw e
        } finally {
            if (!completed && !keepPart) runCatching { if (part.exists()) part.delete() }
        }
        if (!validHeader(part,target)) {
            runCatching { part.delete() }
            return DownloadOutcome(
                null,
                "${hostOf(url)} 返回的内容不是有效 APK（$done 字节）。通常是代理拦截页，请放行 githubusercontent.com 后重试"
            )
        }
        // 「看着下完、其实少一截」是断点续传最容易引入的坑：大小对不上就保留断点，下次续
        if (expectedSize > 0L && done < expectedSize) {
            return DownloadOutcome(
                null,
                "下载不完整（$done/$expectedSize 字节）@ ${hostOf(url)}，已保留断点，重试会接着下"
            )
        }
        return finishApk(part, target, done, onProgress)
    }

    /** 落盘收尾：`.part` 改成正式文件名，并回报 100%。 */
    private fun finishApk(
        part: File,
        target: File,
        bytes: Long,
        onProgress: (DownloadProgress) -> Unit
    ): DownloadOutcome {
        if (target.exists() && !target.delete()) {
            return DownloadOutcome(null, "旧 APK 文件无法覆盖：${target.absolutePath}")
        }
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            if (!part.delete()) part.deleteOnExit()
        }
        onProgress(DownloadProgress(100, bytes, bytes, 0L, 0L))
        return DownloadOutcome(target, null, bytes = bytes)
    }

    /** APK 本质是 ZIP，头两个字节必须是 PK；顺带挡掉代理返回的 HTML 错误页。 */
    // 自动更新拒绝没有可信摘要的附件。
    internal fun matchesDigest(file: File, expected: String?): Boolean {
        if (expected == null) return false
        return runCatching {
            val sha = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { stream ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    sha.update(buffer, 0, n)
                }
            }
            val hex = sha.digest().joinToString("") { "%02x".format(it) }
            expected.equals("sha256:$hex", ignoreCase = true)
        }.getOrDefault(false)
    }

    internal fun validRange(header: String?, start: Long, total: Long): Boolean {
        val match = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(header.orEmpty()) ?: return false
        val (first,last,length) = match.destructured
        return first.toLongOrNull() == start && length.toLongOrNull() == total &&
            (last.toLongOrNull() ?: return false) in start until total
    }

    private fun java.io.Reader.readBounded(): String {
        val text = StringBuilder()
        val buffer = CharArray(4096)
        while (true) {
            val n = read(buffer)
            if (n < 0) return text.toString()
            require(text.length + n <= 1024 * 1024)
            text.append(buffer,0,n)
        }
    }

    private fun validHeader(file: File,target: File) = when (target.extension) {
        "json", "fgd" -> file.length() > 0
        else -> file.length() >= 1024 && looksLikeApk(file)
    }

    private fun looksLikeApk(file: File): Boolean = runCatching {
        FileInputStream(file).use { input -> input.read() == 'P'.code && input.read() == 'K'.code }
    }.getOrDefault(false)

    private fun partOf(target: File): File = File(target.parentFile, "${target.name}.part")

    private fun hostOf(url: String): String = runCatching { URL(url).host }.getOrDefault(url)

    /** 把最常见的失败原因翻译成用户能照着做的提示。 */
    fun hint(code: Int, host: String): String = when {
        code == 403 || code == 404 ->
            "（$host 是 GitHub 下载 CDN，代理需放行 githubusercontent.com；" +
                "若用 HTTP 代理模式请改 TUN/全局模式，或直接用浏览器下载）"
        code in 500..599 -> "（GitHub/CDN 服务暂时不可用，稍后重试）"
        code == 429 -> "（请求过于频繁，稍后再试）"
        else -> ""
    }

    /** 纯数字版本比较：1.3.1 > 1.3.0；无法解析的段按 0 处理。 */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = candidate.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        val size = maxOf(a.size, b.size, 3)
        for (i in 0 until size) {
            val av = a.getOrNull(i) ?: 0
            val bv = b.getOrNull(i) ?: 0
            if (av != bv) return av > bv
        }
        return false
    }

    fun formatSize(bytes: Long): String = when {
        bytes <= 0L -> "未知大小"
        bytes < 1024L * 1024L -> "%.1f KB".format(bytes / 1024.0)
        else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    }

    /** 实时速率：0 表示还没测出来，返回空串让调用方省掉这一段。 */
    fun formatSpeed(bytesPerSecond: Long): String = when {
        bytesPerSecond <= 0L -> ""
        bytesPerSecond < 1024L -> "$bytesPerSecond B/s"
        bytesPerSecond < 1024L * 1024L -> String.format(Locale.US, "%.0f KB/s", bytesPerSecond / 1024.0)
        else -> String.format(Locale.US, "%.1f MB/s", bytesPerSecond / (1024.0 * 1024.0))
    }

    /** 剩余时间：不足 1 分钟只给秒，超过 1 小时给小时+分。 */
    fun formatEta(seconds: Long): String = when {
        seconds <= 1L -> ""
        seconds < 60L -> "剩余 $seconds 秒"
        seconds < 3600L -> "剩余 ${seconds / 60} 分 ${seconds % 60} 秒"
        else -> "剩余 ${seconds / 3600} 小时 ${(seconds % 3600) / 60} 分"
    }

    /** 进度百分比（0..100）：先乘后除，避免整数除法下溢成 0。 */
    fun percentOf(bytes: Long, total: Long): Int = when {
        total <= 0L -> 0
        bytes <= 0L -> 0
        else -> ((bytes * 100L) / total).toInt().coerceIn(0, 100)
    }
}

/**
 * 进度节流器：200ms 或百分比变化才推一次；速率用四次采样平滑，避免数字乱跳；
 * 剩余时间按当前速率折算，速率为 0 时不猜。
 */
private class ProgressEmitter(private val sink: (DownloadProgress) -> Unit) {
    private var lastEmitAt = 0L
    private var lastPercent = -1
    private var lastSampleAt = 0L
    private var lastBytes = 0L
    private var speed = 0L

    fun emit(bytes: Long, total: Long, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val percent = GithubUpdateChecker.percentOf(bytes, total)
        if (!force && now - lastEmitAt < PROGRESS_INTERVAL_MS && percent == lastPercent) return
        if (lastSampleAt > 0L && now > lastSampleAt) {
            val instant = (bytes - lastBytes) * 1000L / (now - lastSampleAt)
            speed = if (speed <= 0L) instant else (speed * 3L + instant) / 4L
        }
        lastSampleAt = now
        lastBytes = bytes
        lastEmitAt = now
        lastPercent = percent
        val eta = if (total > bytes && speed > 0L) (total - bytes) / speed else 0L
        sink(DownloadProgress(percent, bytes, total, speed, eta))
    }
}
