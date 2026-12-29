package com.frameguide

import java.io.File

/**
 * 按 Google《动态照片格式 1.0》把 JPEG 与短视频合成一个文件。
 * 视频附加在 JPEG 之后，JPEG 内写入 Camera XMP 与 Container XMP 目录。
 * 目录项属性属于 Item 命名空间（http://ns.google.com/photos/1.0/container/item/），
 * 主要图片必须是第一项且长度写 0（由读取方解析），次要项必须写长度。
 * 同时保留旧版 MicroVideo 字段，兼容只识别旧标签的相册；规范要求读取方忽略它们。
 */
internal object MotionPhoto {
    const val CAMERA_NS = "http://ns.google.com/photos/1.0/camera/"
    const val CONTAINER_NS = "http://ns.google.com/photos/1.0/container/"
    const val ITEM_NS = "http://ns.google.com/photos/1.0/container/item/"
    private const val XMP_NS = "http://ns.adobe.com/xap/1.0/"
    private const val BOM = "\uFEFF"

    /** 附加视频后的文件名必须以 MP 结尾再接扩展名。 */
    fun displayName(stamp: Long): String = "FrameGuide_${stamp}MP.jpg"

    /**
     * [presentationTimestampUs] 是主图在视频里的时间位置（微秒）：读取方据此从视频里取出与主图对应的帧。
     * 0 表示主图对应视频第一帧；写错会让播放位置与静态画面错位。
     */
    fun xmp(videoLength: Long, presentationTimestampUs: Long = 0L): String = """<?xpacket begin="$BOM" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
    xmlns:GCamera="$CAMERA_NS"
    xmlns:Container="$CONTAINER_NS"
    xmlns:Item="$ITEM_NS"
    GCamera:MotionPhoto="1"
    GCamera:MotionPhotoVersion="1"
    GCamera:MotionPhotoPresentationTimestampUs="$presentationTimestampUs"
    GCamera:MicroVideo="1"
    GCamera:MicroVideoVersion="1"
    GCamera:MicroVideoOffset="$videoLength"
    GCamera:MicroVideoPresentationTimestampUs="$presentationTimestampUs">
   <Container:Directory>
    <rdf:Seq>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
     </rdf:li>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$videoLength"/>
     </rdf:li>
    </rdf:Seq>
   </Container:Directory>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""

    /**
     * 合成成功返回 true。still 必须是完整 JPEG，clip 必须是非空 MP4。
     * [presentationTimestampUs] 是主图在视频里的时间位置（微秒）。
     * 失败时不留下半成品。
     */
    fun build(still: File, clip: File, dest: File, presentationTimestampUs: Long = 0L): Boolean {
        if (dest == still || dest == clip) return false
        return try {
            val size = clip.length()
            require(size >= 12 && presentationTimestampUs >= 0)
            java.io.RandomAccessFile(clip, "r").use {
                it.seek(4)
                require(it.readInt() == 0x66747970) // ftyp
            }
            java.io.RandomAccessFile(still, "r").use {
                require(it.length() >= 4 && it.readUnsignedShort() == 0xffd8)
                it.seek(it.length() - 2)
                require(it.readUnsignedShort() == 0xffd9)
            }
            val packet = (XMP_NS + "\u0000" + xmp(size, presentationTimestampUs)).toByteArray()
            require(packet.size + 2 <= 0xffff)
            java.io.DataOutputStream(dest.outputStream().buffered()).use { out ->
                out.writeShort(0xffd8)
                out.writeShort(0xffe1)
                out.writeShort(packet.size + 2)
                out.write(packet)
                still.inputStream().use {
                    check(it.skip(2) == 2L && it.copyTo(out) == still.length() - 2)
                }
                clip.inputStream().use { check(it.copyTo(out) == size) }
            }
            true
        } catch (_: Exception) {
            dest.delete()
            false
        }
    }

    /** 从合成文件中取出视频的起始偏移，用于自检与测试。 */
    fun videoOffset(file: File): Long {
        val bytes = ByteArray(minOf(file.length(), 65536L).toInt())
        java.io.DataInputStream(file.inputStream()).use { it.readFully(bytes) }
        val marker = "GCamera:MicroVideoOffset=\"".toByteArray(Charsets.UTF_8)
        val index = indexOf(bytes, marker)
        if (index < 0) return -1
        var end = index + marker.size
        var value = 0L
        while (end < bytes.size && bytes[end] >= '0'.code.toByte() && bytes[end] <= '9'.code.toByte()) {
            value = value * 10 + (bytes[end] - '0'.code.toByte())
            end++
        }
        return value
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        for (start in 0..haystack.size - needle.size) {
            var match = true
            for (i in needle.indices) if (haystack[start+i] != needle[i]) { match = false; break }
            if (match) return start
        }
        return -1
    }
}
