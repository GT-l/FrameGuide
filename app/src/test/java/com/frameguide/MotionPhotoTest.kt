package com.frameguide

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class MotionPhotoTest {
    private fun jpeg(): ByteArray {
        val image = android.graphics.Bitmap.createBitmap(16, 12, android.graphics.Bitmap.Config.ARGB_8888)
        val out = java.io.ByteArrayOutputStream()
        image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
        image.recycle()
        return out.toByteArray()
    }

    private fun clip(): ByteArray =
        byteArrayOf(0, 0, 0, 0x18) + "ftypmp42".toByteArray() + ByteArray(32)

    private fun files(): Triple<File, File, File> {
        val dir = RuntimeEnvironment.getApplication().cacheDir
        val still = File.createTempFile("still-", ".jpg", dir).apply { writeBytes(jpeg()) }
        val video = File.createTempFile("clip-", ".mp4", dir).apply { writeBytes(clip()) }
        val dest = File.createTempFile("motion-", ".jpg", dir)
        return Triple(still, video, dest)
    }

    @Test fun appendsVideoAfterJpegAndDeclaresIt() {
        val (still, video, dest) = files()
        try {
            assertTrue(MotionPhoto.build(still, video, dest))
            val bytes = dest.readBytes()
            val clip = video.readBytes()
            assertTrue(bytes.size > still.length() + clip.size)
            assertEquals(clip.size.toLong(), MotionPhoto.videoOffset(dest))
            assertArrayEquals(clip, bytes.copyOfRange(bytes.size - clip.size, bytes.size))
            val text = String(bytes, Charsets.ISO_8859_1)
            assertTrue(text.contains("GCamera:MotionPhoto=\"1\""))
            assertTrue(text.contains("GCamera:MotionPhotoVersion=\"1\""))
            assertTrue(text.contains("GCamera:MicroVideo=\"1\""))
            assertTrue(text.contains("GCamera:MotionPhotoPresentationTimestampUs=\"0\""))
            assertTrue(text.contains("xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\""))
            assertTrue(text.contains("Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\" Item:Length=\"0\""))
            assertTrue(text.contains("Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\" Item:Length=\"${clip.size}\""))
            assertFalse(text.contains("Container:ItemSemantic"))
            assertFalse(text.contains("GCamera:MotionPhotoVideo"))
            assertTrue(text.contains("http://ns.adobe.com/xap/1.0/"))
            val decoded = android.graphics.BitmapFactory.decodeFile(dest.absolutePath)
            assertNotNull(decoded)
            decoded.recycle()
        } finally { still.delete(); video.delete(); dest.delete() }
    }

    @Test fun rejectsBrokenInputAndLeavesNoContent() {
        val (still, video, dest) = files()
        try {
            still.writeBytes(byteArrayOf(1, 2, 3, 4))
            assertFalse(MotionPhoto.build(still, video, dest))
            assertEquals(0L, dest.length())
            still.writeBytes(jpeg())
            video.writeBytes(ByteArray(2))
            assertFalse(MotionPhoto.build(still, video, dest))
            assertEquals(0L, dest.length())
        } finally { still.delete(); video.delete(); dest.delete() }
    }

    @Test fun writesPresentationTimestampOfStillFrame() {
        val (still, video, dest) = files()
        try {
            assertTrue(MotionPhoto.build(still, video, dest, 1_666_350L))
            val text = String(dest.readBytes(), Charsets.ISO_8859_1)
            assertTrue(text.contains("GCamera:MotionPhotoPresentationTimestampUs=\"1666350\""))
            assertTrue(text.contains("GCamera:MicroVideoPresentationTimestampUs=\"1666350\""))
            assertTrue(text.contains("Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\""))
        } finally { still.delete(); video.delete(); dest.delete() }
    }

    @Test fun nameEndsWithMpBeforeExtension() {
        assertTrue(MotionPhoto.displayName(42).endsWith("MP.jpg"))
    }
}
