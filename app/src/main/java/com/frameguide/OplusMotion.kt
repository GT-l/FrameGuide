package com.frameguide

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Optional OLive v2 profile. Never move media, rewrite sample tables or edit the source clip. */
internal object OplusMotion : MotionProfile {
    override val label = "OPlus 兼容"
    /**
     * 64×48 中性灰占位 GainMap（基线 JPEG，170 字节）。
     * OLive v2 读取器按目录解析第二幅图像；没有 hdrgm 元数据，不触发 HDR 合成。
     */
    private val GAIN_MAP: ByteArray = java.util.Base64.getDecoder().decode(
        "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAAwAEABAREA/8QAFAABAAAAAAAAAAAAAAAAAAAAAP/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AAAAAAAAAAAAAAAAA/9k="
    )

    const val NS = "http://ns.oplus.com/photos/1.0/camera/"

    fun supported(brand: String?, maker: String?) = listOf(brand, maker).any {
        it?.trim()?.lowercase() in setOf("realme", "oppo", "oneplus")
    }

    override fun prepare(clip: File, ptsUs: Long, oldXmp: List<ByteArray>): MotionExtension? {
        if (ptsUs < 0 || oldXmp.any { NS in it.toString(Charsets.UTF_8) }) return null
        val prefix = plan(clip, ptsUs) ?: return null
        val attributes = """
    xmlns:OpCamera="$NS"
    OpCamera:MotionPhotoPrimaryPresentationTimestampUs="$ptsUs"
    OpCamera:MotionPhotoOwner="oplus"
    OpCamera:OLivePhotoVersion="2"
    OpCamera:VideoLength="${clip.length()}""""
        return MotionExtension(attributes, prefix, GAIN_MAP)
    }

    private data class Box(val start: Long, val data: Long, val end: Long, val type: String) {
        val size get() = end - start
    }

    private fun RandomAccessFile.uint() = readInt().toLong() and 0xffffffffL
    private fun RandomAccessFile.type() = String(ByteArray(4).also { readFully(it) }, Charsets.US_ASCII)

    private fun RandomAccessFile.boxes(from: Long, limit: Long): List<Box> {
        val list = mutableListOf<Box>()
        var at = from
        while (at < limit) {
            require(limit - at >= 8 && list.size < 256)
            seek(at)
            val small = uint()
            val type = type()
            val size = when (small) {
                0L -> { require(type == "mdat"); limit - at }
                1L -> { require(limit - at >= 16); readLong() }
                else -> small
            }
            require(size in (filePointer - at)..(limit - at))
            list += Box(at, filePointer, at + size, type)
            at += size
        }
        return list
    }

    private fun RandomAccessFile.children(box: Box) = boxes(box.data, box.end)
    private fun List<Box>.one(name: String) = single { it.type == name }

    // ISO BMFF tkhd 16.16 matrix. Translation doesn't affect orientation.
    private fun RandomAccessFile.rotation(header: Box): Int {
        seek(header.data)
        val offset = when (readUnsignedByte()) { 0 -> 40; 1 -> 52; else -> error("tkhd version") }
        require(header.end - header.data >= offset + 44)
        seek(header.data + offset)
        val m = IntArray(9) { readInt() }
        require(m[2] == 0 && m[5] == 0 && m[8] == 0x40000000)
        val u = 65536
        return when (listOf(m[0],m[1],m[3],m[4])) {
            listOf(u,0,0,u) -> 0
            listOf(0,u,-u,0) -> 90
            listOf(-u,0,0,-u) -> 180
            listOf(0,-u,u,0) -> 270
            else -> error("unsupported transform")
        }
    }

    private fun RandomAccessFile.validateTrack(track: Box, media: Box): Int? {
        val fields = children(track)
        val mdia = children(fields.one("mdia"))
        val handler = mdia.one("hdlr")
        require(handler.end - handler.data >= 12)
        seek(handler.data + 8)
        val video = type() == "vide"
        val table = children(children(mdia.one("minf")).one("stbl"))
            .single { it.type == "stco" || it.type == "co64" }
        val width = if (table.type == "co64") 8 else 4
        require(table.end - table.data >= 8)
        seek(table.data)
        require(readInt() == 0)
        val count = uint()
        require(count in 1L..65536L && count * width == table.end - filePointer)
        repeat(count.toInt()) {
            val position = if (width == 8) readLong() else uint()
            require(position in media.data until media.end)
        }
        return if (video) rotation(fields.one("tkhd")) else null
    }

    // Match the realme OLive v2 cover time to both XMP timestamps (microseconds).
    private fun extension(angle: Int, ptsUs: Long): ByteArray {
        val json = """LivePhotoExtension{"coverFramePts":$ptsUs,"desc":"OppoMotionVideoExt","matrixCount":0,"photoCropFactor":0.0,"subVideoScaleFactor":1.0,"version":1,"videoOrientation":$angle}"""
        val payload = json.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(payload.size + 8).apply {
            putInt(capacity())
            putInt(0x6c706578) // lpex
            put(payload)
        }.array()
    }

    /** Replace only a bounded prefix. Copy the rest, including every mdat byte, verbatim. */
    private fun plan(clip: File, ptsUs: Long): ByteArray? = try {
        RandomAccessFile(clip, "r").use { input ->
            with(input) {
                val top = boxes(0, length())
                require(top.first().type == "ftyp" && top.all { it.type in setOf("ftyp","moov","free","mdat") })
                val movie = top.one("moov")
                val media = top.one("mdat")
                require(movie.end <= 1024 * 1024 && movie.end <= media.start)
                val items = children(movie)
                require(items.none { it.type == "mvex" })
                val angle = items.filter { it.type == "trak" }.mapNotNull { validateTrack(it, media) }.single()
                val extra = extension(angle, ptsUs)
                val existing = items.filter { it.type == "lpex" }
                if (existing.isNotEmpty()) {
                    val old = existing.single()
                    require(old.size == extra.size.toLong())
                    seek(old.start)
                    require(extra.contentEquals(ByteArray(extra.size).also { readFully(it) }))
                    return ByteArray(0)
                }
                val free = top.single { it.start == movie.end && it.type == "free" }
                val left = free.size - extra.size
                require(left == 0L || left in 8L..0xffffffffL)
                val prefix = ByteBuffer.allocate(movie.end.toInt() + extra.size + if (left > 0) 8 else 0)
                seek(0)
                readFully(prefix.array(), 0, movie.end.toInt())
                if (movie.data - movie.start == 16L) prefix.putLong(movie.start.toInt() + 8, movie.size + extra.size)
                else prefix.putInt(movie.start.toInt(), movie.size.toInt() + extra.size)
                prefix.position(movie.end.toInt())
                prefix.put(extra)
                if (left > 0) {
                    prefix.putInt(left.toInt())
                    prefix.putInt(0x66726565) // free
                }
                prefix.array()
            }
        }
    } catch (_: Exception) { null }
}
