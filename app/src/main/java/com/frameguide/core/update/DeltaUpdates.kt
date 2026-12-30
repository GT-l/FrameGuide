package com.frameguide.core.update

import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.GZIPInputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable internal data class DeltaManifest(
    val format: Int, val toVersion: String, val targetSha: String, val targetSize: Long,
    val patches: List<DeltaSource>
)
@Serializable internal data class DeltaSource(
    val fromVersion: String, val baseSha: String, val patchSize: Long, val patchSha: String
)

/** Release asset digests come from the GitHub API over HTTPS. The manifest supplies no paths or URLs. */
internal object DeltaUpdates {
    const val MAX_APK = 512L * 1024 * 1024
    const val INDEX = "frameguide-deltas.json"
    private val version = Regex("[0-9]{1,5}\\.[0-9]{1,5}\\.[0-9]{1,5}")
    private val hash = Regex("sha256:[a-f0-9]{64}")

    fun validVersion(text: String) = version.matches(text)

    private fun asset(full: UpdateInfo, name: String, limit: Long): UpdateInfo? {
        val item = full.assets.singleOrNull { it.name == name } ?: return null
        val url = "https://github.com/GT-l/FrameGuide/releases/download/v${full.version}/$name"
        if (item.size !in 1..limit || !hash.matches(item.digest.orEmpty()) || item.browserDownloadUrl != url) return null
        val api = if (item.id > 0) "https://api.github.com/repos/GT-l/FrameGuide/releases/assets/${item.id}" else ""
        return UpdateInfo(full.version,url,api,name,item.size,full.pageUrl,item.digest)
    }

    /** Positive lengths insert bytes. Negative lengths copy an absolute range of the installed APK. */
    fun reconstruct(base: File, patch: File, out: File, expectedSize: Long, expectedSha: String) {
        require(expectedSize in 1024..MAX_APK && base.length() in 1024..MAX_APK)
        require(out.createNewFile())
        var verified = false
        try {
            var written = 0L
            val buffer = ByteArray(128 * 1024)
            RandomAccessFile(base,"r").use { source ->
                patch.inputStream().buffered().use { stream ->
                    DataInputStream(GZIPInputStream(stream,65536)).use { data ->
                        check(data.readInt() == 0x46474431)
                        out.outputStream().buffered().use { dest ->
                            var commands = 0
                            while (true) {
                                check(++commands <= 65536)
                                val command = data.readInt()
                                if (command == 0) break
                                var remaining = kotlin.math.abs(command.toLong())
                                check(remaining <= expectedSize - written)
                                if (command < 0) {
                                    val offset = data.readInt().toLong()
                                    check(offset >= 0 && offset <= source.length() - remaining)
                                    source.seek(offset)
                                }
                                while (remaining > 0) {
                                    val n = minOf(buffer.size.toLong(),remaining).toInt()
                                    if (command < 0) source.readFully(buffer,0,n) else data.readFully(buffer,0,n)
                                    dest.write(buffer,0,n)
                                    written += n
                                    remaining -= n
                                }
                            }
                            check(written == expectedSize && data.read() == -1)
                        }
                    }
                }
            }
            check(GithubUpdateChecker.matchesDigest(out,expectedSha))
            verified = true
        } finally { if (!verified) out.delete() }
    }

    // Single writer across Activity recreation. All work, including base hashing, runs on IO.
    @Synchronized fun download(
        full: UpdateInfo, target: File, installed: File?, current: String,
        status: (String) -> Unit, progress: (DownloadProgress) -> Unit,
        available: (File) -> Long = { it.usableSpace },
        fetch: (UpdateInfo, File, (DownloadProgress) -> Unit) -> DownloadOutcome = GithubUpdateChecker::download
    ): DownloadOutcome {
        if (!validVersion(full.version) || full.sizeBytes !in 1024..MAX_APK || !hash.matches(full.digest.orEmpty()))
            return DownloadOutcome(null,"更新包信息无效")
        val directory = checkNotNull(target.parentFile)
        if (!directory.isDirectory && !directory.mkdirs()) return DownloadOutcome(null,"无法创建更新目录")
        val reserve = 16L*1024*1024
        val part = File(directory,target.name+".part")
        val prefix = "delta-${full.version}-$current"
        val output = File(directory,"$prefix.tmp")
        // A killed reconstruction is never a valid resume source. Only remove our named scratch file.
        if (validVersion(current) && output.isFile) output.delete()
        val index = asset(full, INDEX, 32768)
        val patch = if (validVersion(current)) asset(full,"frameguide-from-$current.fgd",full.sizeBytes*4/5) else null
        var fallback = false
        if (installed != null && installed.length() in 1024..MAX_APK && index != null && patch != null &&
            !target.exists() && !part.exists() &&
            available(directory) >= full.sizeBytes + patch.sizeBytes + index.sizeBytes + reserve) {
            val metadata = File(directory,"$prefix.json")
            val diff = File(directory,"$prefix.fgd")
            try {
                status("正在核对本机版本…")
                check(fetch(index,metadata) {}.ok && metadata.length() == index.sizeBytes)
                check(GithubUpdateChecker.matchesDigest(metadata,index.digest))
                val info = Json.decodeFromString<DeltaManifest>(metadata.readText())
                check(info.format == 1 && info.toVersion == full.version && info.targetSha == full.digest &&
                    info.targetSize == full.sizeBytes && info.patches.size <= 8)
                val entry = info.patches.single { it.fromVersion == current }
                check(entry.patchSize == patch.sizeBytes && entry.patchSha == patch.digest &&
                    hash.matches(entry.baseSha) && GithubUpdateChecker.matchesDigest(installed,entry.baseSha))
                status("正在下载增量包（${GithubUpdateChecker.formatSize(patch.sizeBytes)}）")
                val result = fetch(patch,diff,progress)
                check(result.ok && diff.length() == patch.sizeBytes && GithubUpdateChecker.matchesDigest(diff,entry.patchSha))
                status("正在合成并校验安装包…")
                check(available(directory) >= full.sizeBytes + reserve)
                reconstruct(installed,diff,output,full.sizeBytes,info.targetSha)
                check(output.renameTo(target))
                return result.copy(file = target)
            } catch (cancel: java.util.concurrent.CancellationException) {
                throw cancel
            } catch (_: Exception) {
                fallback = true
            } finally {
                output.delete()
                diff.delete()
                metadata.delete()
            }
        }
        val label = if (fallback) "增量不可用，改下完整包" else "正在下载完整包"
        status("$label（${GithubUpdateChecker.formatSize(full.sizeBytes)}）")
        val done = part.length().takeIf { it in 1..full.sizeBytes } ?: 0L
        val reuse = target.isFile && target.length() == full.sizeBytes &&
            GithubUpdateChecker.matchesDigest(target,full.digest)
        if (!reuse && available(directory) < full.sizeBytes-done+reserve)
            return DownloadOutcome(null,"存储空间不足，至少需要 ${GithubUpdateChecker.formatSize(full.sizeBytes-done+reserve)} 可用空间")
        return try { fetch(full,target,progress) }
        catch (cancel: java.util.concurrent.CancellationException) { throw cancel }
        catch (_: java.io.IOException) { DownloadOutcome(null,"连接中断，请稍后重试") }
    }
}
