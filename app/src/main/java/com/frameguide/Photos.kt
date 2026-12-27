package com.frameguide

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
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
            val image = if (grade == null || region.isMutable) region else region.copy(Bitmap.Config.ARGB_8888, true)
            try {
                if (grade != null) applyGrade(image, grade)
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

internal fun publishPhoto(resolver: ContentResolver, photo: File, shot: Shot): Int =
    withPhotos(photo, shot) { files ->
        val pending = mutableListOf<Uri>()
        val stamp = System.currentTimeMillis()
        try {
            for (file in files) {
                val suffix = if (file == photo) "original" else "crop"
                val values = ContentValues().apply {
                    put(Media.DISPLAY_NAME, "FrameGuide_${stamp}_$suffix.jpg")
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

// 复用约 256 KiB 的像素条带，避免为每帧多创建一份全分辨率 IntArray。
internal fun applyGrade(image: Bitmap, grade: Grade) {
    if (grade.strength == 0f) return
    val w = image.width
    val rows = (65536 / w).coerceIn(1, image.height)
    val pixels = IntArray(rows*w)
    for (y in 0 until image.height step rows) {
        val h = minOf(rows, image.height-y)
        image.getPixels(pixels, 0, w, 0, y, w, h)
        for (i in 0 until w*h) pixels[i] = grade.lut.color(pixels[i], grade.strength)
        image.setPixels(pixels, 0, w, 0, y, w, h)
    }
}
