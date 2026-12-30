package com.frameguide

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.io.StringReader
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.SAXException

/** Google Motion Photo 1.0，兼顾旧版 MicroVideo 读取器。原始 EXIF、ICC 及 JPEG 扫描数据不重编码。 */
internal object MotionPhoto {
    const val CAMERA_NS = "http://ns.google.com/photos/1.0/camera/"
    const val CONTAINER_NS = "http://ns.google.com/photos/1.0/container/"
    const val ITEM_NS = "http://ns.google.com/photos/1.0/container/item/"
    private const val RDF_NS = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
    private const val XMP_NS = "http://ns.adobe.com/xap/1.0/"
    private const val EXTENDED_XMP_NS = "http://ns.adobe.com/xmp/extension/"
    private const val BOM = "\uFEFF"
    private val xmpHeader = (XMP_NS + "\u0000").toByteArray(Charsets.US_ASCII)
    private val extendedHeader = (EXTENDED_XMP_NS + "\u0000").toByteArray(Charsets.US_ASCII)

    /** 同时满足旧相册的 MVIMG_ 前缀和 Motion Photo 1.0 的 MP 后缀要求。 */
    fun displayName(stamp: Long): String = "MVIMG_FrameGuide_${stamp}MP.jpg"
    fun videoName(stamp: Long): String = displayName(stamp).substringBeforeLast('.') + ".mp4"

    fun xmp(videoLength: Long, presentationTimestampUs: Long = 0L, attributes: String = ""): String {
        return """<?xpacket begin="$BOM" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/">
 <rdf:RDF xmlns:rdf="$RDF_NS">
  <rdf:Description rdf:about=""
    xmlns:GCamera="$CAMERA_NS"
    xmlns:Container="$CONTAINER_NS"
    xmlns:Item="$ITEM_NS"$attributes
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
      <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$videoLength" Item:Padding="0"/>
     </rdf:li>
    </rdf:Seq>
   </Container:Directory>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""
    }

    /** OPlus OLive v2 目录：主图、GainMap 占位图与内嵌视频；不写旧 MicroVideo 字段。 */
    fun xmpOplus(videoLength: Long, gainMapLength: Long, presentationTimestampUs: Long, attributes: String = ""): String {
        return """<?xpacket begin="$BOM" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/">
 <rdf:RDF xmlns:rdf="$RDF_NS">
  <rdf:Description rdf:about=""
    xmlns:GCamera="$CAMERA_NS"
    xmlns:Container="$CONTAINER_NS"
    xmlns:Item="$ITEM_NS"$attributes
    GCamera:MotionPhoto="1"
    GCamera:MotionPhotoVersion="1"
    GCamera:MotionPhotoPresentationTimestampUs="$presentationTimestampUs">
   <Container:Directory>
    <rdf:Seq>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
     </rdf:li>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="image/jpeg" Item:Semantic="GainMap" Item:Length="$gainMapLength" Item:Padding="0"/>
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
    }

    private const val GAIN_MAP_PADDING = 16
    private const val MPF_SEGMENT_SIZE = 90 // 2 标记 + 2 长度 + 86 负载

    /**
     * MPF APP2：记录主图（JPEG）与尾部 GainMap（第二幅图像）。偏移相对 TIFF 头。
     * OPlus OLive 读取器解析 JPEG 段时依赖这个段，缺少时整个文件会被当作普通照片。
     */
    private fun mpfSegment(primaryLength: Long, gainMapLength: Long, tiffOffset: Long): ByteArray {
        val dataOffset = primaryLength - tiffOffset
        require(primaryLength in 1..0xffffffffL && dataOffset in 0..0xffffffffL && gainMapLength in 1..0xffffffffL)
        val payload = java.nio.ByteBuffer.allocate(86).order(java.nio.ByteOrder.BIG_ENDIAN).apply {
            put("MPF".toByteArray(Charsets.US_ASCII)); put(0)
            put(0x4d); put(0x4d); putShort(0x2a.toShort()); putInt(8)
            putShort(3.toShort())
            putShort(0xb000.toShort()); putShort(7.toShort()); putInt(4); put("0100".toByteArray(Charsets.US_ASCII))
            putShort(0xb001.toShort()); putShort(4.toShort()); putInt(1); putInt(2)
            putShort(0xb002.toShort()); putShort(7.toShort()); putInt(32); putInt(50)
            putInt(0)
            putInt(0x00030000); putInt(primaryLength.toInt()); putInt(0); putShort(0.toShort()); putShort(0.toShort())
            putInt(0); putInt(gainMapLength.toInt()); putInt(dataOffset.toInt()); putShort(0.toShort()); putShort(0.toShort())
        }.array()
        return ByteArrayOutputStream().also { out ->
            DataOutputStream(out).use {
                it.writeShort(0xffe2)
                it.writeShort(payload.size + 2)
                it.write(payload)
            }
        }.toByteArray()
    }

    private data class Span(val start: Long, val end: Long)
    private data class JpegLayout(val insertion: Long, val scan: Long, val oldSpans: List<Span>, val oldXmp: List<ByteArray>)

    private fun ByteArray.startsWith(prefix: ByteArray) =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    /** 读取头部 APP 段；把 XMP 写在 JFIF/EXIF 等头部之后、图像数据之前，移除原有标准 XMP 段。 */
    private fun jpegLayout(file: File): JpegLayout = RandomAccessFile(file, "r").use { input ->
        require(input.length() >= 4 && input.readUnsignedShort() == 0xffd8)
        val spans = ArrayList<Span>()
        val oldXmp = ArrayList<ByteArray>()
        var insertion: Long? = null
        while (true) {
            val start = input.filePointer
            require(input.readUnsignedByte() == 0xff)
            var marker = input.readUnsignedByte()
            while (marker == 0xff) marker = input.readUnsignedByte()
            require(marker !in 0xd0..0xd9 && marker != 0 && marker != 1)
            if (marker !in 0xe0..0xef && marker != 0xfe && insertion == null) insertion = start
            val length = input.readUnsignedShort()
            require(length >= 2 && input.filePointer + length - 2 <= input.length())
            val body = input.filePointer
            val end = body + length - 2
            if (marker == 0xe1) {
                val data = ByteArray(length - 2)
                input.readFully(data)
                if (data.startsWith(xmpHeader)) {
                    // 限制异常文件重复堆叠 APP1 占用的内存。
                    require(oldXmp.size < 8 && oldXmp.sumOf { it.size } + data.size <= 256 * 1024)
                    spans.add(Span(start, end))
                    oldXmp.add(data.copyOfRange(xmpHeader.size, data.size))
                }
                // Extended XMP 可能与现有容器（例如增益图）绑定；避免破坏它，使用普通照片+兼容视频保底。
                require(!data.startsWith(extendedHeader))
            } else input.seek(end)
            if (marker == 0xda) {
                return@use JpegLayout(insertion ?: start, end, spans, oldXmp)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("missing JPEG scan")
    }

    private fun InputStream.skipFully(count: Long) {
        var left = count
        while (left > 0) {
            val n = skip(left)
            if (n > 0) left -= n else {
                check(read() >= 0)
                left--
            }
        }
    }

    /** 不允许把增益图、旧实况视频或未知尾部直接当普通 JPEG 拼接。支持逐行/渐进式 JPEG 的多次扫描。 */
    private fun endsAtFirstEoi(file: File, scan: Long): Boolean =
        DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
            input.skipFully(scan)
            var inScan = true
            while (true) {
                if (inScan) {
                    var byte = input.read()
                    while (byte >= 0 && byte != 0xff) byte = input.read()
                    if (byte < 0) return@use false
                } else if (input.read() != 0xff) return@use false
                var marker = input.readUnsignedByte()
                while (marker == 0xff) marker = input.readUnsignedByte()
                when {
                    marker == 0xd9 -> return@use input.read() == -1
                    marker == 0 || marker in 0xd0..0xd7 -> if (!inScan) return@use false
                    marker == 0xd8 || marker == 1 -> return@use false
                    else -> {
                        val length = input.readUnsignedShort()
                        if (length < 2) return@use false
                        input.skipFully((length - 2).toLong())
                        inScan = marker == 0xda
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            false
        }

    fun isCompleteJpeg(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use {
            if (it.length() < 4 || it.readUnsignedShort() != 0xffd8) return@use false
            it.seek(it.length() - 2)
            it.readUnsignedShort() == 0xffd9
        }
    }.getOrDefault(false)

    /** CameraX 成功结束的 MP4 还须具有完整的 BMFF 顶层 box，不能把空文件/截断视频标为实况。 */
    fun isCompleteMp4(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use { input ->
            val length = input.length()
            var position = 0L
            var moov = false
            var mdat = false
            while (position < length) {
                if (length - position < 8) return@use false
                input.seek(position)
                val size32 = input.readInt().toLong() and 0xffffffffL
                val type = input.readInt()
                if (position == 0L && type != 0x66747970) return@use false // ftyp
                val header = if (size32 == 1L) 16L else 8L
                val size = when (size32) {
                    0L -> length - position
                    1L -> input.readLong()
                    else -> size32
                }
                if (size < header || size > length - position) return@use false
                if (position == 0L && size < header + 8) return@use false
                if (type == 0x6d6f6f76 && size > header) moov = true
                if (type == 0x6d646174 && size > header) mdat = true
                position += size
            }
            position == length && moov && mdat
        }
    }.getOrDefault(false)

    private fun parseXmp(text: String): Document {
        // 始终用已解码的字符流，避免外部编码声明改变安全检查所见的内容。
        require(!text.contains("<!DOCTYPE", ignoreCase = true) && !text.contains("<!ENTITY", ignoreCase = true))
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isExpandEntityReferences = false
        // Android 的部分 DOM 实现不支持 Xerces 特性，所有实现均须安装拒绝外部解析的 resolver。
        for ((key, value) in listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false
        )) {
            try {
                factory.setFeature(key, value)
                check(factory.getFeature(key) == value)
            } catch (_: ParserConfigurationException) {
                // 不支持的特性由上方声明检查和下方实体解析器共同兜底。
            }
        }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw SAXException("External XML references are forbidden") }
        val document = builder.parse(InputSource(StringReader(text)))
        require(document.doctype == null)
        // DOM 导入和序列化会递归遍历，拒绝异常深度以免耗尽调用栈。
        fun checkDepth(node: org.w3c.dom.Node, depth: Int) {
            require(depth <= 32)
            var child = node.firstChild
            while (child != null) {
                checkDepth(child, depth + 1)
                child = child.nextSibling
            }
        }
        checkDepth(document, 0)
        return document
    }

    private val motionProperties = setOf("MotionPhoto", "MotionPhotoVersion", "MotionPhotoPresentationTimestampUs",
        "MicroVideo", "MicroVideoVersion", "MicroVideoOffset", "MicroVideoPresentationTimestampUs")

    /** 将其它标准 XMP 元数据合并进唯一数据包，并让实况描述在最前，兼顾只检查首个 RDF 描述的旧读取器。 */
    private fun mergedXmp(videoLength: Long, pts: Long, old: List<ByteArray>, attributes: String,
                          gainMapLength: Long? = null): ByteArray {
        val text = if (gainMapLength != null) xmpOplus(videoLength, gainMapLength, pts, attributes)
            else xmp(videoLength, pts, attributes)
        if (old.isEmpty()) return xmpHeader + text.toByteArray(Charsets.UTF_8)
        val doc = parseXmp(text)
        val rdf = doc.getElementsByTagNameNS(RDF_NS, "RDF").item(0)
        for (bytes in old) {
            val source = parseXmp(bytes.toString(Charsets.UTF_8).trimEnd('\u0000'))
            val descriptions = source.getElementsByTagNameNS(RDF_NS, "Description")
            require(descriptions.length > 0)
            for (i in 0 until descriptions.length) {
                val original = descriptions.item(i) as Element
                // 内嵌 Description 随其父节点一起导入。
                if (original.parentNode.namespaceURI != RDF_NS || original.parentNode.localName != "RDF") continue
                // 原有 XMP 容器目录可能描述另一个文件布局，不能强行覆写。
                require(original.getElementsByTagNameNS(CONTAINER_NS, "Directory").length == 0)
                val node = doc.importNode(original, true) as Element
                for (property in motionProperties) {
                    node.removeAttributeNS(CAMERA_NS, property)
                    val children = node.getElementsByTagNameNS(CAMERA_NS, property)
                    while (children.length > 0) children.item(0).parentNode.removeChild(children.item(0))
                }
                rdf.appendChild(node)
            }
        }
        val output = StringWriter()
        TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        }.transform(DOMSource(doc), StreamResult(output))
        return xmpHeader + output.toString().toByteArray(Charsets.UTF_8)
    }

    private fun InputStream.copyExactly(out: DataOutputStream, count: Long) {
        val buffer = ByteArray(64 * 1024)
        var left = count
        while (left > 0) {
            val n = read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            check(n > 0)
            out.write(buffer, 0, n)
            left -= n
        }
    }

    /** 仅为完整 JPEG + MP4 生成规范实况原件，失败不留下半成品。 */
    fun build(still: File, clip: File, dest: File, presentationTimestampUs: Long = 0L, profile: MotionProfile = GoogleMotion): Boolean {
        if (dest.isDirectory || dest == still || dest == clip) return false
        return try {
            require(presentationTimestampUs >= -1 && isCompleteMp4(clip))
            val size = clip.length()
            val layout = jpegLayout(still)
            require(endsAtFirstEoi(still, layout.scan))
            // Only use the prefix if the matching XMP packet also fits the JPEG segment.
            val enhanced = try {
                profile.prepare(clip, presentationTimestampUs, layout.oldXmp)?.let { extension ->
                    require(extension.prefix.size <= size)
                    val gainLength = extension.gainMap?.let { it.size.toLong() + GAIN_MAP_PADDING }
                    val xml = mergedXmp(size, presentationTimestampUs, layout.oldXmp, extension.attributes, gainLength)
                    if (xml.size + 2 <= 0xffff) Triple(xml, extension.prefix, extension.gainMap) else null
                }
            } catch (failure: Exception) {
                failure.checkRecoverable()
                null
            }
            val packet = enhanced?.first ?: mergedXmp(size, presentationTimestampUs, layout.oldXmp, "")
            val gainMap = enhanced?.third
            require(packet.size + 2 <= 0xffff)
            // 新 XMP 与可选的 MPF 都写在第一个非 APP 段之前，所以主图长度可提前算出。
            val insertPosition = layout.insertion - layout.oldSpans.sumOf { it.end - it.start }
            val mpf = gainMap?.let {
                // 2 字节标记 + 2 字节长度 + 数据包
                val packetEnd = insertPosition + 4 + packet.size
                val primaryLength = packetEnd + MPF_SEGMENT_SIZE + (still.length() - layout.insertion)
                mpfSegment(primaryLength, it.size.toLong() + GAIN_MAP_PADDING, packetEnd + 8)
            }
            DataOutputStream(dest.outputStream().buffered()).use { out ->
                still.inputStream().buffered().use { source ->
                    var cursor = 0L
                    var inserted = false
                    fun insert() {
                        out.writeShort(0xffe1)
                        out.writeShort(packet.size + 2)
                        out.write(packet)
                        if (mpf != null) out.write(mpf)
                        inserted = true
                    }
                    for (span in layout.oldSpans) {
                        if (!inserted && layout.insertion <= span.start) {
                            source.copyExactly(out, layout.insertion - cursor)
                            cursor = layout.insertion
                            insert()
                        }
                        source.copyExactly(out, span.start - cursor)
                        source.skipFully(span.end - span.start)
                        cursor = span.end
                    }
                    if (!inserted) {
                        source.copyExactly(out, layout.insertion - cursor)
                        cursor = layout.insertion
                        insert()
                    }
                    source.copyExactly(out, still.length() - cursor)
                }
                if (gainMap != null) {
                    out.write(gainMap)
                    out.write(ByteArray(GAIN_MAP_PADDING))
                }
                clip.inputStream().use { input ->
                    val prefix = enhanced?.second
                    if (prefix != null) {
                        input.skipFully(prefix.size.toLong())
                        out.write(prefix)
                    }
                    check(input.copyTo(out) + (prefix?.size ?: 0) == size)
                }
            }
            true
        } catch (_: Exception) {
            dest.delete()
            false
        }
    }

    /** 返回从文件末尾计算的视频长度，保留旧调用契约。 */
    fun videoOffset(file: File): Long = runCatching {
        val layout = jpegLayout(file)
        // 厂商可能另附无关的标准 XMP。只接受唯一且不相互冲突的实况偏移。
        val lengths = mutableSetOf<Long>()
        for (packet in layout.oldXmp) {
            val xml = packet.toString(Charsets.UTF_8).trimEnd('\u0000')
            val attrs = parseXmp(xml).getElementsByTagNameNS(RDF_NS, "Description")
            for (i in 0 until attrs.length) {
                val description = attrs.item(i) as Element
                if (description.getAttributeNS(CAMERA_NS, "MotionPhoto") != "1") continue
                val length = description.getAttributeNS(CAMERA_NS, "MicroVideoOffset").toLongOrNull()
                    ?: description.getAttributeNS(OplusMotion.NS, "VideoLength").toLongOrNull()
                if (length != null) lengths.add(length)
            }
        }
        val length = lengths.single()
        require(length > 0 && length < file.length())
        RandomAccessFile(file, "r").use {
            it.seek(file.length() - length)
            require(it.readInt() > 0)
            require(it.readInt() == 0x66747970) // 文件末尾为内嵌 MP4
        }
        length
    }.getOrDefault(-1L)
}
