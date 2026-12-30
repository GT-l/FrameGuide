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

    // Synthetic ISO boxes only. No camera image, device identifier or sample payload.
    private fun profileClip(free: Int = 1906, wide: Boolean = false, rotate: Boolean = false,
                            corrupt: Boolean = false, extended: Boolean = false): ByteArray {
        val ftyp = box("ftyp", ByteArray(16))
        val tkhd = java.nio.ByteBuffer.allocate(84).apply {
            position(40)
            val u = 65536
            val matrix = if (rotate) intArrayOf(0,u,0,-u,0,0,0,0,1 shl 30)
                else intArrayOf(u,0,0,0,u,0,0,0,1 shl 30)
            matrix.forEach { putInt(it) }
        }.array()
        val handler = box("hdlr", ByteArray(8) + "vide".toByteArray())
        val offset = if (corrupt) 32 else 24 + 1286 + free + 16
        val offsets = java.nio.ByteBuffer.allocate(if (wide) 16 else 12).apply {
            putInt(0); putInt(1)
            if (wide) putLong(offset.toLong()) else putInt(offset)
        }.array()
        val table = box("stbl",box(if (wide) "co64" else "stco", offsets))
        val track = box("trak", box("tkhd",tkhd) + box("mdia", handler + box("minf",table)))
        val header = if (extended) 16 else 8
        val fields = track + box("free", ByteArray(1286 - header - track.size - 8))
        val movie = if (extended) java.nio.ByteBuffer.allocate(16).apply {
            putInt(1); put("moov".toByteArray()); putLong(1286)
        }.array() + fields else box("moov", fields)
        val media = java.nio.ByteBuffer.allocate(48).apply {
            putInt(1); put("mdat".toByteArray()); putLong(48); put(ByteArray(32) { it.toByte() })
        }.array()
        return ftyp + movie + box("free",ByteArray(free - 8)) + media
    }

    @Test fun autoUsesOnlyKnownOplusBrandsAndHonorsOverrides() {
        for (brand in listOf("realme", "OPPO", "OnePlus", " onePLUS ")) {
            assertSame(OplusMotion, MotionFormat.AUTO.resolve(brand, null))
            assertSame(OplusMotion, MotionFormat.AUTO.resolve(null, brand))
            assertSame(GoogleMotion, MotionFormat.STANDARD.resolve(brand, brand))
        }
        for (brand in listOf(null, "", "google", "Samsung", "Xiaomi", "vivo", "not-oppo")) {
            assertSame(GoogleMotion, MotionFormat.AUTO.resolve(brand, brand))
        }
        assertSame(OplusMotion, MotionFormat.OPLUS.resolve("Unknown", "Other"))
        for (format in MotionFormat.entries) assertEquals(format, MotionFormat.restore(format.name))
        assertEquals(MotionFormat.AUTO, MotionFormat.restore(null))
        assertEquals(MotionFormat.AUTO, MotionFormat.restore("invalid"))
    }

    @Test fun standardAndFailedExtensionsPreserveGooglePacketAndOriginalVideoExactly() {
        val (still,video,dest) = files()
        try {
            val src = profileClip()
            video.writeBytes(src)
            assertTrue(MotionPhoto.build(still,video,dest,5678))
            val expected = dest.readBytes()
            assertArrayEquals(src, expected.copyOfRange(expected.size-src.size,expected.size))
            val xml = expected.toString(Charsets.ISO_8859_1)
            assertTrue(xml.contains("GCamera:MotionPhotoPresentationTimestampUs=\"5678\""))
            assertTrue(xml.contains("Item:Semantic=\"MotionPhoto\" Item:Length=\"${src.size}\""))
            assertFalse(xml.contains(OplusMotion.NS))
            val broken = object : MotionProfile {
                override val label = "failed"
                override fun prepare(clip: File, ptsUs: Long, oldXmp: List<ByteArray>): MotionExtension =
                    throw java.io.IOException("invalid header")
            }
            val oversized = object : MotionProfile {
                override val label = "oversize"
                override fun prepare(clip: File, ptsUs: Long, oldXmp: List<ByteArray>) =
                    MotionExtension(" ".repeat(65536), byteArrayOf(1,2))
            }
            for (profile in listOf(MotionFormat.STANDARD.resolve("Realme",null),
                MotionFormat.AUTO.resolve("Samsung",null), broken, oversized)) {
                assertTrue(MotionPhoto.build(still,video,dest,5678,profile))
                assertArrayEquals(expected,dest.readBytes())
                assertEquals(src.size.toLong(), MotionPhoto.videoOffset(dest))
            }
        } finally { still.delete(); video.delete(); dest.delete() }
    }

    @Test fun oplusProfilePreservesChunksAndBothDirectories() {
        val (still,video,dest) = files()
        try {
            assertTrue(OplusMotion.supported("realme","unknown"))
            assertTrue(OplusMotion.supported("other","OPPO"))
            assertFalse(OplusMotion.supported("other","other"))
            for (wide in listOf(false,true)) for (free in listOf(176,184,1906)) {
                val src = profileClip(free,wide,extended = wide)
                video.writeBytes(src)
                assertTrue(MotionPhoto.build(still,video,dest,2043952,OplusMotion))
                assertArrayEquals(src,video.readBytes())
                val result = dest.readBytes()
                val out = result.copyOfRange(result.size-src.size,result.size)
                val text = result.toString(Charsets.ISO_8859_1)
                assertEquals(src.size.toLong(),MotionPhoto.videoOffset(dest))
                for (tag in listOf("OpCamera:VideoLength","Item:Length"))
                    assertTrue(text.contains("$tag=\"${src.size}\""))
                assertTrue(text.contains("OpCamera:MotionPhotoPrimaryPresentationTimestampUs=\"2043952\""))
                assertTrue(text.contains("GCamera:MotionPhotoPresentationTimestampUs=\"2043952\""))
                assertTrue(text.contains("OpCamera:OLivePhotoVersion=\"2\""))
                // OLive v2 需要三项目录、尾随增益图占位与 MPF 段；旧 MicroVideo 字段不再写入。
                assertTrue(text.contains("Item:Semantic=\"GainMap\""))
                assertFalse(text.contains("MicroVideo"))
                val gainLength = Regex("Item:Semantic=\"GainMap\" Item:Length=\"(\\d+)\"").find(text)!!.groupValues[1].toLong()
                assertTrue(gainLength > 16)
                val end = primaryJpegEnd(result)
                val gain = result.copyOfRange(end.toInt(), end.toInt() + gainLength.toInt())
                assertEquals(0xff.toByte(), gain[0]); assertEquals(0xd8.toByte(), gain[1])
                assertEquals(0xff.toByte(), gain[gain.size-18]); assertEquals(0xd9.toByte(), gain[gain.size-17])
                for (i in gain.size-16 until gain.size) assertEquals(0, gain[i].toInt())
                val mp4Start = end.toInt() + gainLength.toInt()
                assertEquals("ftyp", String(result, mp4Start + 4, 4, Charsets.US_ASCII))
                // MPF APP2 位于主图段内：主图大小与增益图偏移都和文件实际布局一致。
                val mpfAt = text.indexOf("MPF\u0000")
                assertTrue(mpfAt > 4)
                assertEquals(0xffe2, ((result[mpfAt-4].toInt() and 255) shl 8) or (result[mpfAt-3].toInt() and 255))
                val entries = java.nio.ByteBuffer.wrap(result.copyOfRange(mpfAt + 4 + 50, mpfAt + 4 + 82))
                assertEquals(0x00030000, entries.getInt(0)); assertEquals(end.toInt(), entries.getInt(4))
                assertEquals(0, entries.getInt(8))
                assertEquals(0, entries.getInt(16)); assertEquals(gainLength.toInt(), entries.getInt(20))
                assertEquals(end.toInt(), mpfAt + 4 + entries.getInt(24))
                assertEquals(1, Regex("http://ns.adobe.com/xap/1.0/\u0000").findAll(text).count())
                val bytes = java.nio.ByteBuffer.wrap(out)
                assertEquals(1462L, if (wide) bytes.getLong(32) else bytes.getInt(24).toLong())
                assertEquals(176,bytes.getInt(1310))
                assertTrue(out.toString(Charsets.US_ASCII).startsWith("lpexLivePhotoExtension{",1314))
                assertTrue(out.toString(Charsets.US_ASCII).contains("\"coverFramePts\":2043952,"))
                if (free != 176) assertEquals(free-176,bytes.getInt(1486))
                val start = 1310 + free
                assertArrayEquals(src.copyOfRange(start,src.size),out.copyOfRange(start,out.size))
                video.writeBytes(out)
                assertTrue(MotionPhoto.build(still,video,dest,2043952,OplusMotion))
                assertArrayEquals(result,dest.readBytes())
            }
            video.writeBytes(profileClip(rotate = true))
            assertTrue(MotionPhoto.build(still,video,dest,789,OplusMotion))
            assertTrue(dest.readBytes().toString(Charsets.ISO_8859_1).contains("\"videoOrientation\":90}"))
        } finally { still.delete(); video.delete(); dest.delete() }
    }

    @Test fun invalidOrUnsupportedProfileFallsBackWithoutChangingStandardVideo() {
        val (still,video,dest) = files()
        try {
            for (src in listOf(profileClip(170),profileClip(178),profileClip(corrupt = true),
                profileClip().also { java.nio.ByteBuffer.wrap(it).putInt(32,Int.MAX_VALUE) },clip())) {
                video.writeBytes(src)
                assertTrue(MotionPhoto.build(still,video,dest,100,OplusMotion))
                val bytes = dest.readBytes()
                assertFalse(bytes.toString(Charsets.ISO_8859_1).contains(OplusMotion.NS))
                assertEquals(src.size.toLong(),MotionPhoto.videoOffset(dest))
                assertArrayEquals(src,bytes.copyOfRange(bytes.size-src.size,bytes.size))
            }
            video.writeBytes(profileClip())
            assertTrue(MotionPhoto.build(still,video,dest,100,GoogleMotion))
            assertFalse(dest.readBytes().toString(Charsets.ISO_8859_1).contains(OplusMotion.NS))
        } finally { still.delete(); video.delete(); dest.delete() }
    }

    private fun primaryJpegEnd(bytes: ByteArray): Long {
        var i = 2
        while (i + 4 <= bytes.size) {
            assertEquals(0xff, bytes[i].toInt() and 255)
            val marker = bytes[i+1].toInt() and 255
            if (marker == 0xda) {
                var j = i + 2
                while (j + 1 < bytes.size) {
                    if ((bytes[j].toInt() and 255) == 0xff && (bytes[j+1].toInt() and 255) == 0xd9) return (j + 2).toLong()
                    j++
                }
                error("no EOI")
            }
            val length = ((bytes[i+2].toInt() and 255) shl 8) or (bytes[i+3].toInt() and 255)
            i += 2 + length
        }
        error("no SOS")
    }
}
