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
internal fun cropPhoto(source: File, dest: File, geometry: FrameGeometry, orientation: Int): Boolean {
    val decoder = checkNotNull(BitmapRegionDecoder.newInstance(source.absolutePath, false))
    try {
        val b = geometry.rawBox(decoder.width, decoder.height, orientation)
        if (b.width == decoder.width && b.height == decoder.height) return false
        val rect = Rect(b.x, b.y, b.x+b.width, b.y+b.height)
        val region = checkNotNull(decoder.decodeRegion(rect, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }))
        try {
            dest.outputStream().buffered().use { check(region.compress(Bitmap.CompressFormat.JPEG, 96, it)) }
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
    if (shot.output == PhotoOutput.ORIGINAL || shot.geometry.aspect == null) return use(listOf(photo))
    val dest = File.createTempFile("crop-", ".jpg", photo.parentFile)
    try {
        val cropped = try {
            cropPhoto(photo, dest, shot.geometry, orientation)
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
