package com.frameguide

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import android.provider.MediaStore.Images.Media
import androidx.exifinterface.media.ExifInterface
import java.io.File

internal fun normalizeExif(photo: File): Int {
    val exif = ExifInterface(photo)
    val value = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
    if (value in 1..8) return value
    exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
    exif.saveAttributes()
    return ExifInterface.ORIENTATION_NORMAL
}

/** 仅解码目标区域。保持 JPEG 像素方向，避免再分配完整的旋转副本。 */
@Suppress("DEPRECATION")
internal fun cropPhoto(source: File, dest: File, geometry: FrameGeometry, orientation: Int, grade: Grade? = null): Boolean {
    val decoder = checkNotNull(BitmapRegionDecoder.newInstance(source.absolutePath, false))
    try {
        val b = geometry.rawBox(decoder.width, decoder.height, orientation)
        val full = b.width == decoder.width && b.height == decoder.height
        if (full && grade == null) return false
        val rect = Rect(b.x, b.y, b.x+b.width, b.y+b.height)
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = grade != null
            if (grade != null) inPreferredColorSpace = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
        }
        val region = checkNotNull(if (full) BitmapFactory.decodeFile(source.absolutePath, options)
            else decoder.decodeRegion(rect, options))
        try {
            val image = if (grade == null) region else applyGrade(region, grade)
            try {
                dest.outputStream().buffered().use { check(image.compress(Bitmap.CompressFormat.JPEG, 96, it)) }
            } finally { if (image !== region) image.recycle() }
        } finally { region.recycle() }
        ExifInterface(dest).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
        return true
    } finally { decoder.recycle() }
}

internal fun <T> withPhotos(photo: File, shot: Shot, use: (List<File>) -> T): T {
    val orientation = normalizeExif(photo)
    val grade = shot.grade?.takeIf { it.strength > 0f }
    if (shot.output == PhotoOutput.ORIGINAL || (shot.geometry.aspect == null && grade == null)) return use(listOf(photo))
    val dest = File.createTempFile("crop-", ".jpg", photo.parentFile)
    try {
        val cropped = try {
            cropPhoto(photo, dest, shot.geometry, orientation, grade)
        } catch (oom: OutOfMemoryError) {
            throw IllegalStateException("照片过大，请改为仅保存原图", oom)
        }
        return use(when {
            !cropped -> listOf(photo)
            shot.output == PhotoOutput.BOTH -> listOf(photo, dest)
            else -> listOf(dest)
        })
    } finally { dest.delete() }
}

internal fun publishPhoto(resolver: ContentResolver, photo: File, shot: Shot, live: File? = null): Int =
    withPhotos(photo, if (live != null) shot.copy(output = PhotoOutput.BOTH) else shot) { files ->
        val pending = mutableListOf<Uri>()
        val stamp = System.currentTimeMillis()
        try {
            for (file in files.map { if (live != null && it == photo) live else it }) {
                val name = when {
                    file === live -> MotionPhoto.displayName(stamp)
                    file == photo -> "FrameGuide_${stamp}_original.jpg"
                    else -> "FrameGuide_${stamp}_crop.jpg"
                }
                val values = ContentValues().apply {
                    put(Media.DISPLAY_NAME, name)
                    put(Media.MIME_TYPE, "image/jpeg")
                    put(Media.RELATIVE_PATH, "Pictures/FrameGuide")
                    put(Media.IS_PENDING, 1)
                }
                val uri = checkNotNull(resolver.insert(Media.EXTERNAL_CONTENT_URI, values))
                pending.add(uri)
                checkNotNull(resolver.openOutputStream(uri)).use { out ->
                    file.inputStream().use { check(it.copyTo(out) == file.length() && file.length() > 0) }
                }
            }
            val done = ContentValues().apply { put(Media.IS_PENDING, 0) }
            for (uri in pending) check(resolver.update(uri, done, null, null) == 1)
            pending.size
        } catch (e: Exception) {
            for (uri in pending) runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

/** DNG 单独落盘到同一个相册目录，失败时清掉半成品。 */
internal fun publishRaw(resolver: ContentResolver, raw: File): Boolean {
    if (raw.length() <= 0) return false
    val values = ContentValues().apply {
        put(Media.DISPLAY_NAME, "FrameGuide_${System.currentTimeMillis()}_raw.dng")
        put(Media.MIME_TYPE, "image/x-adobe-dng")
        put(Media.RELATIVE_PATH, "Pictures/FrameGuide")
        put(Media.IS_PENDING, 1)
    }
    val uri = runCatching { resolver.insert(Media.EXTERNAL_CONTENT_URI, values) }.getOrNull() ?: return false
    return try {
        checkNotNull(resolver.openOutputStream(uri)).use { out -> raw.inputStream().use { it.copyTo(out) } }
        resolver.update(uri, ContentValues().apply { put(Media.IS_PENDING, 0) }, null, null) == 1
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        false
    }
}

/**
 * 返回调色后的位图。GPU 可用时返回新的位图（调用方负责回收原图），
 * 否则在可写副本上按条带处理并返回该副本，避免为整幅图多建一份 IntArray。
 */
internal fun applyGrade(image: Bitmap, grade: Grade): Bitmap {
    if (grade.strength == 0f) return image
    val start = SystemClock.elapsedRealtime()
    val before = (Debug.getPss() / 1024).toInt()
    val gpu = PhotoGrade.render(image, grade)
    if (gpu != null) {
        GradeProbe.record(image.width, image.height, true, SystemClock.elapsedRealtime() - start, before)
        return gpu
    }
    val target = if (image.isMutable && image.config == Bitmap.Config.ARGB_8888) image
        else image.copy(Bitmap.Config.ARGB_8888, true)
    val w = target.width
    val rows = (65536 / w).coerceIn(1, target.height)
    val pixels = IntArray(rows*w)
    for (y in 0 until target.height step rows) {
        val h = minOf(rows, target.height-y)
        target.getPixels(pixels, 0, w, 0, y, w, h)
        for (i in 0 until w*h) pixels[i] = grade.lut.color(pixels[i], grade.strength)
        target.setPixels(pixels, 0, w, 0, y, w, h)
    }
    GradeProbe.record(target.width, target.height, false, SystemClock.elapsedRealtime() - start, before)
    return target
}

/**
 * 调色耗时与内存探针：只保留数值，用于诊断显示与排查高分辨率调色的占用。
 * 内存取进程 PSS，调色前后的差值反映这一次的额外占用（近似峰值，不是逐帧采样）。
 */
internal object GradeProbe {
    private val rows = ArrayDeque<String>()
    @Volatile var latest: String = ""
        private set
    @Volatile var count: Int = 0
        private set

    @Synchronized fun record(width: Int, height: Int, gpu: Boolean, millis: Long, pssBeforeMb: Int) {
        val after = (Debug.getPss() / 1024).toInt()
        if (rows.size == 50) rows.removeFirst()
        rows.addLast("$width,$height,${if (gpu) "gpu" else "cpu"},$millis,$pssBeforeMb,$after")
        count = rows.size
        latest = "${if (gpu) "GPU" else "CPU"} ${millis}ms · 内存 $pssBeforeMb→$after MB"
    }

    @Synchronized fun csv() = "width,height,delegate,millis,pss_before_mb,pss_after_mb\n" +
        rows.joinToString("\n", postfix = "\n")

    @Synchronized fun clear() { rows.clear(); count = 0; latest = "" }
}
