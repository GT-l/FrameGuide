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
    var fallback = false
    var embedded = motion != null
    val count = try {
        publish(output, motion)
    } catch (_: Exception) {
        if (!preserveOriginal) return recoverMessage(recover())
        fallback = true
        val original = shot.copy(output = PhotoOutput.ORIGINAL)
        try {
            publish(original, motion)
        } catch (_: Exception) {
            embedded = false
            if (motion != null) runCatching { publish(original, null) }.getOrDefault(0) else 0
        }
    }
    val saved = when {
        count == 0 -> recoverMessage(recover())
        fallback && embedded -> "已保存实况原图，成片处理失败"
        fallback -> "已保留原图，其他输出失败"
        embedded && count == 2 -> "实况请打开 MP.jpg，裁切或调色成片为静态"
        embedded -> "已保存实况原图 MP.jpg"
        live && media != null -> "实况封装失败，照片已按设置静态保存"
        live && count == 2 -> "实况未就绪，已保存原图和成片"
        live -> "未取得有效预录，已保存静态照片"
        count == 2 -> "已保存原图和成片"
        else -> "已保存至相册 FrameGuide"
    }
    if (!companion || media == null) return saved
    return saved + if (runCatching { saveVideo(media.video) }.getOrDefault(false)) "，已另存短片" else "，另存短片失败"
}

private fun recoverMessage(kept: Boolean) =
    if (kept) "照片未写入相册，已暂存到应用内" else "无法保存或暂存照片，请检查存储空间"

internal fun publishCapture(
    context: Context, file: File, shot: Shot, hdr: Boolean,
    live: Boolean, media: LiveMedia?, companion: Boolean, onPublished: (android.net.Uri) -> Unit = {}
): String {
    val stamp = System.currentTimeMillis()
    val resolver = context.contentResolver
    var skipped = false
    return try {
        val result = savePhoto(shot, hdr, live, media, companion,
            publish = { output, motion -> publishPhoto(resolver, file, output, motion, stamp, { skipped = true }, onPublished) },
            saveVideo = { publishLiveVideo(resolver, it, stamp) },
            recover = { PendingPhotos.keep(context.noBackupFilesDir, file, shot) })
        if (skipped) "$result · 主体不明确，未虚化" else result
    } finally {
        media?.delete()
    }
}
