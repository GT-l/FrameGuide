package com.frameguide

import android.content.Context
import java.io.File

/** Only an explicitly selected original, HDR or motion format may publish uncropped pixels. */
internal fun savePhoto(
    shot: Shot, hdr: Boolean, live: Boolean, media: LiveMedia?, companion: Boolean,
    publish: (Shot, File?) -> Int, saveVideo: (File) -> Boolean, recover: () -> Boolean
): String {
    val motion = media?.motion
    val preserveOriginal = hdr || motion != null || shot.output != PhotoOutput.CROP
    val output = if (preserveOriginal && shot.output == PhotoOutput.CROP)
        shot.copy(output = PhotoOutput.BOTH) else shot
    // Retry only distinct outputs. A broken MP must never grant permission to publish a full static JPEG.
    val original = shot.copy(output = PhotoOutput.ORIGINAL)
    val plans = buildList {
        add(output to motion)
        if (preserveOriginal && output.output == PhotoOutput.BOTH) add(original to motion)
        if (motion != null) {
            add(shot to null)
            if (shot.output == PhotoOutput.BOTH) add(original to null)
        }
    }.distinct()
    var saved: String? = null
    for ((candidate,container) in plans) {
        val count = try { publish(candidate,container) } catch (_: Exception) { continue }
        if (count <= 0) continue
        val onlyOriginal = output.output == PhotoOutput.BOTH && candidate.output == PhotoOutput.ORIGINAL
        saved = when {
            onlyOriginal && container != null -> "已保存实况原图，成片处理失败"
            container != null && count == 2 -> "实况请打开 MP.jpg，裁切或调色成片为静态"
            container != null -> "已保存实况原图 MP.jpg"
            onlyOriginal && live -> "实况和成片未保存，仅保留静态原图"
            onlyOriginal -> "已保留原图，其他输出失败"
            motion != null -> "实况写入失败，照片已按设置静态保存"
            live && media != null -> "实况封装失败，照片已按设置静态保存"
            live && count == 2 -> "实况未就绪，已保存原图和成片"
            live -> "未取得有效预录，已保存静态照片"
            count == 2 -> "已保存原图和成片"
            else -> "已保存至相册 FrameGuide"
        }
        break
    }
    val result = saved ?: recoverMessage(recover())
    if (!companion || media == null) return result
    return result + if (runCatching { saveVideo(media.video) }.getOrDefault(false)) "，已另存短片" else "，另存短片失败"
}

private fun recoverMessage(kept: Boolean) =
    if (kept) "照片未写入相册，已暂存到应用内" else "无法保存或暂存照片，请检查存储空间"

internal fun publishCapture(
    context: Context, file: File, shot: Shot, hdr: Boolean,
    live: Boolean, media: LiveMedia?, companion: Boolean, timing: CaptureTiming? = null,
    stamp: Long = System.currentTimeMillis(), onPublished: (android.net.Uri) -> Unit = {}
): String {
    val resolver = context.contentResolver
    var skipped = false
    return try {
        val result = savePhoto(shot, hdr, live, media, companion,
            publish = { output, motion -> publishPhoto(resolver, file, output, motion, stamp, { skipped = true }, timing, onPublished) },
            saveVideo = { publishLiveVideo(resolver, it, stamp) },
            recover = { PendingPhotos.keep(context.noBackupFilesDir, file, shot, media?.motion) })
        if (skipped) "$result · 主体不明确，未虚化" else result
    } finally {
        media?.delete()
    }
}
