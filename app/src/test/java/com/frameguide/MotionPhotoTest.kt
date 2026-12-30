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

    private fun box(type: String, payload: ByteArray): ByteArray =
        java.io.ByteArrayOutputStream().also { out ->
            java.io.DataOutputStream(out).use { data ->
                data.writeInt(8 + payload.size)
                data.writeBytes(type)
                data.write(payload)
            }
        }.toByteArray()

    private fun clip(): ByteArray = box("ftyp", "isom".toByteArray() + ByteArray(4)) +
        box("moov", ByteArray(4)) + box("mdat", ByteArray(8))

    private fun app(marker: Int, bytes: ByteArray): ByteArray =
        java.io.ByteArrayOutputStream().also { out ->
            java.io.DataOutputStream(out).use { data ->
                data.writeShort(marker)
                data.writeShort(bytes.size + 2)
                data.write(bytes)
            }
        }.toByteArray()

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

    @Test fun preservesLeadingJfifAndMergesExistingXmpIntoOnePacket() {
        val (still, video, dest) = files()
        try {
            val source = still.readBytes()
            val jfif = app(0xffe0, "JFIF\u0000".toByteArray() +
                byteArrayOf(1, 1, 0, 0, 1, 0, 1, 0, 0))
            val packet = ("http://ns.adobe.com/xap/1.0/\u0000" +
                """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description xmlns:xmp="http://ns.adobe.com/xap/1.0/" xmp:CreatorTool="CameraX"/></rdf:RDF></x:xmpmeta>""").toByteArray()
            still.writeBytes(source.copyOfRange(0, 2) + jfif + app(0xffe1, packet) + source.copyOfRange(2, source.size))
            assertTrue(MotionPhoto.build(still, video, dest, -1))
            val bytes = dest.readBytes()
            assertArrayEquals(jfif, bytes.copyOfRange(2, jfif.size + 2))
            val text = String(bytes, Charsets.ISO_8859_1)
            assertEquals(1, Regex("http://ns.adobe.com/xap/1.0/\u0000").findAll(text).count())
            assertTrue(text.contains("CreatorTool"))
            assertTrue(text.contains("CameraX"))
            assertTrue(text.contains("MotionPhotoPresentationTimestampUs=\"-1\""))
            assertEquals(video.length(), MotionPhoto.videoOffset(dest))
            val exif = androidx.exifinterface.media.ExifInterface(dest)
            assertTrue(exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_XMP)?.contains("MotionPhoto") == true)
        } finally { still.delete(); video.delete(); dest.delete() }
    }

    @Test fun rejectsTruncatedMovieAndSecondaryImage() {
        val (still, video, dest) = files()
        try {
            video.writeBytes(clip().copyOf(clip().size - 1))
            assertFalse(MotionPhoto.isCompleteMp4(video))
            assertFalse(MotionPhoto.build(still, video, dest))
            video.writeBytes(clip())
            assertTrue(MotionPhoto.isCompleteMp4(video))
            still.appendBytes(jpeg())  // 例如 Ultra HDR 增益图已有独立图像尾部
            assertFalse(MotionPhoto.build(still, video, dest))
        } finally { still.delete(); video.delete(); dest.delete() }
    }

    @Test fun nameMatchesBothMotionPhotoConventions() {
        assertTrue(MotionPhoto.displayName(42).startsWith("MVIMG_"))
        assertTrue(MotionPhoto.displayName(42).endsWith("MP.jpg"))
        assertEquals(MotionPhoto.displayName(42).substringBeforeLast('.'), MotionPhoto.videoName(42).substringBeforeLast('.'))
    }

    private fun withPacket(jpeg: ByteArray, xml: String, extended: Boolean = false): ByteArray {
        val ns = if (extended) "http://ns.adobe.com/xmp/extension/" else "http://ns.adobe.com/xap/1.0/"
        return jpeg.copyOfRange(0,2) + app(0xffe1,(ns+"\u0000"+xml).toByteArray()) +
            jpeg.copyOfRange(2,jpeg.size)
    }

    private fun metadata(label: String) =
        """<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description xmlns:t="urn:test" t:label="$label"/></rdf:RDF>"""

    @Test fun rejectsDoctypesExtendedPacketsAndOversizedMetadataWithoutChangingSource() {
        val (still,video,dest) = files()
        try {
            val initial = still.readBytes()
            val unsafe = """<!DOCTYPE rdf:RDF [<!ENTITY sample SYSTEM "urn:test">]>""" + metadata("&sample;")
            for (bytes in listOf(withPacket(initial,unsafe),withPacket(initial,"extended",true),
                withPacket(initial,metadata("x".repeat(65000))))) {
                still.writeBytes(bytes)
                assertFalse(MotionPhoto.build(still,video,dest))
                assertArrayEquals(bytes,still.readBytes())
                assertFalse(dest.exists())
            }
        } finally { still.delete(); video.delete(); dest.delete() }
    }

    @Test fun multiplePacketsMergeAndOnlyConflictingOffsetsAreRejected() {
        val (still,video,dest) = files()
        try {
            still.writeBytes(withPacket(withPacket(still.readBytes(),metadata("first")),metadata("second")))
            assertTrue(MotionPhoto.build(still,video,dest))
            val text = dest.readBytes().toString(Charsets.ISO_8859_1)
            assertTrue(text.contains("first") && text.contains("second"))
            dest.writeBytes(withPacket(dest.readBytes(),metadata("extra")))
            assertEquals(video.length(),MotionPhoto.videoOffset(dest))
            dest.writeBytes(withPacket(dest.readBytes(),MotionPhoto.xmp(video.length()+1)))
            assertEquals(-1L,MotionPhoto.videoOffset(dest))
        } finally { still.delete(); video.delete(); dest.delete() }
    }

    @Test fun multiScanJpegBoundariesAndWriteFailurePreserveInputs() {
        val (still,video,dest) = files()
        try {
            val source = still.readBytes()
            // 模拟第二个 SOS 及熵编码中的转义 0xff 和 restart 标记，仅验证容器边界。
            val scans = source.copyOf(source.size-2) + app(0xffda,byteArrayOf(1,1,0,0,63,0)) +
                byteArrayOf(7,-1,0,1,-1,-48,2,-1,-39)
            still.writeBytes(scans)
            assertTrue(MotionPhoto.build(still,video,dest))
            assertEquals(video.length(),MotionPhoto.videoOffset(dest))
            assertFalse(MotionPhoto.build(still,video,File(dest,"cannot-write.jpg")))
            assertArrayEquals(scans,still.readBytes())
            assertArrayEquals(clip(),video.readBytes())
        } finally { still.delete(); video.delete(); dest.delete() }
    }
}
