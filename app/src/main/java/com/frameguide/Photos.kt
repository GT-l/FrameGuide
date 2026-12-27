package com.frameguide

import android.content.ContentResolver
import android.content.ContentValues
import android.provider.MediaStore.Images.Media
import androidx.exifinterface.media.ExifInterface
import java.io.File

internal enum class PhotoRatio(val label: String, private val landscape: Float?) {
    STANDARD("4:3", 4f / 3), WIDE("16:9", 16f / 9), FILL("铺满", null);

    fun aspect(horizontal: Boolean): Float? = landscape?.let { if (horizontal) it else 1f / it }
}

// CameraX 已完成裁剪、旋转和前置镜像。仅修正无效标签，保留有效旋转和翻转值。
internal fun normalizeExif(photo: File) {
    val exif = ExifInterface(photo)
    val value = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
    if (value !in 1..8) {
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        exif.saveAttributes()
    }
}

internal fun publishPhoto(resolver: ContentResolver, photo: File) {
    require(photo.length() > 0)
    normalizeExif(photo)
    val values = ContentValues().apply {
        put(Media.DISPLAY_NAME, "FrameGuide_${System.currentTimeMillis()}.jpg")
        put(Media.MIME_TYPE, "image/jpeg")
        put(Media.RELATIVE_PATH, "Pictures/FrameGuide")
        put(Media.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(Media.EXTERNAL_CONTENT_URI, values))
    try {
        checkNotNull(resolver.openOutputStream(uri)).use { output ->
            photo.inputStream().use { input -> check(input.copyTo(output) == photo.length()) }
        }
        val done = ContentValues().apply { put(Media.IS_PENDING, 0) }
        check(resolver.update(uri, done, null, null) == 1)
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
}
