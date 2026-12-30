package com.frameguide.core.update

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeltaUpdatesTest {
    @get:Rule val folder = TemporaryFolder()
    private val source = ByteArray(5000) { it.toByte() }
    private val target = "PK".toByteArray() + source.copyOfRange(20,4020)
    private fun hash(data: ByteArray) = "sha256:" + MessageDigest.getInstance("SHA-256")
        .digest(data).joinToString("") { "%02x".format(it) }
    private fun patch(offset: Int = 20, length: Int = -4000): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use {
            it.writeBytes("FGD1")
            it.writeInt(2)
            it.writeBytes("PK")
            it.writeInt(length)
            it.writeInt(offset)
            it.writeInt(0)
        }
        return bytes.toByteArray()
    }

    @Test fun usesOnlyMatchedSourceAndFallsBackOnErrors() {
        for (case in listOf("ok","split","modified","missing","corrupt","badIndex","future","wrongTarget","short","failure","oversize","path","lowPatchSpace","shrinking")) {
            val dir = folder.newFolder(case)
            val base = File(dir,"base.apk").apply { writeBytes(if (case=="modified") source.reversedArray() else source) }
            val out = File(dir,"result.apk")
            val bytes = if (case=="oversize") ByteArray(3900) else patch(if (case=="wrongTarget") 21 else 20)
            val record = DeltaSource("0.3.8",hash(source),bytes.size.toLong(),hash(bytes))
            val manifest = DeltaManifest(if (case=="future") 2 else 1,"0.3.9",hash(target),target.size.toLong(), listOf(record))
            val index = Json.encodeToString(manifest).toByteArray()
            val patchName = "frameguide-from-0.3.8.fgd"
            fun asset(name: String, data: ByteArray) = GithubAsset(name,1,
                "https://github.com/GT-l/FrameGuide/releases/download/v0.3.9/$name",data.size.toLong(),hash(data))
            val assets = listOf(asset(DeltaUpdates.INDEX,index),asset(if (case=="path") "../$patchName" else patchName,bytes))
            val full = UpdateInfo("0.3.9","","","frameguide-release.apk",target.size.toLong(),"",hash(target),
                if (case=="missing") emptyList() else assets)
            val calls = mutableListOf<String>()
            var checks = 0
            val result = DeltaUpdates.download(full,out,base.takeUnless { case=="split" },"0.3.8",{},{},available = {
                checks++
                when {
                    case == "lowPatchSpace" -> 16L*1024*1024 + target.size
                    case == "shrinking" && checks == 2 -> 0L
                    else -> Long.MAX_VALUE
                }
            }) { info,file,_ ->
                calls += info.assetName
                when (info.assetName) {
                    DeltaUpdates.INDEX -> file.writeBytes(if (case=="badIndex") index.reversedArray() else index)
                    patchName -> when(case) {
                        "failure" -> throw java.io.IOException()
                        "short" -> file.writeBytes(bytes.copyOf(12))
                        "corrupt" -> file.writeBytes(bytes.reversedArray())
                        else -> file.writeBytes(bytes)
                    }
                    else -> file.writeBytes(target)
                }
                DownloadOutcome(file,null,bytes=file.length())
            }
            assertTrue(case,result.ok)
            assertArrayEquals(case,target,out.readBytes())
            assertEquals(case,case!="ok",full.assetName in calls)
            if (case in setOf("modified","split","missing","future","oversize","path","badIndex","lowPatchSpace")) assertFalse(case,patchName in calls)
            assertEquals(case,2,dir.list()!!.size)
        }
    }

    @Test fun spaceAndNetworkRecoveryKeepProgress() {
        val out = File(folder.root,"full.apk")
        val part = File(folder.root,"full.apk.part")
        val full = UpdateInfo("0.3.10","","","full.apk",target.size.toLong(),"",hash(target))
        var calls = 0
        fun download(space: Long) = DeltaUpdates.download(full,out,null,"0.3.8",{},{},{ space }) { _,file,_ ->
            calls++
            if (calls == 1) {
                part.writeBytes(target.copyOf(1000))
                throw java.io.IOException("offline")
            }
            file.writeBytes(part.readBytes()+target.copyOfRange(1000,target.size))
            DownloadOutcome(file,null,bytes=file.length())
        }
        val minimum = 16L*1024*1024 + target.size
        assertFalse(download(minimum-1).ok)
        assertEquals(0,calls)
        assertFalse(download(minimum).ok)
        assertEquals(1000L,part.length())
        assertFalse(download(minimum-1001).ok)
        assertTrue(download(minimum-1000).ok)
        assertEquals(2,calls)
        assertArrayEquals(target,out.readBytes())
    }

    @Test fun boundsRejectTruncationOverflowAndArbitrarySeek() {
        val base = folder.newFile().apply { writeBytes(source) }
        val temp = File(folder.root,"out")
        for (payload in listOf(patch(-1),patch(4000),patch(20,Int.MIN_VALUE),patch().copyOf(17))) {
            val file = folder.newFile().apply { writeBytes(payload) }
            assertThrows(Exception::class.java) {
                DeltaUpdates.reconstruct(base,file,temp,target.size.toLong(),hash(target))
            }
            assertFalse(temp.exists())
        }
    }

    @Test fun partialPatchResumesExactlyAndIgnoredRangeRestartsWithoutAppending() {
        val bytes = patch()
        val info = UpdateInfo("0.3.9","https://github.com/GT-l/FrameGuide/releases/download/v0.3.9/patch.fgd",
            "","patch.fgd",bytes.size.toLong(),"",hash(bytes))
        for (code in listOf(206,200,416)) {
            val file = File(folder.root,"$code.fgd")
            val part = File(folder.root,"${file.name}.part")
            val prefix = if (code==416) bytes.size else 9
            part.writeBytes(bytes.copyOf(prefix))
            val result = GithubUpdateChecker.downloadUsing(info,file,{}) { url ->
                object : java.net.HttpURLConnection(url) {
                    override fun connect() {}
                    override fun disconnect() {}
                    override fun usingProxy() = false
                    override fun getResponseCode(): Int {
                        assertEquals("bytes=$prefix-",getRequestProperty("Range"))
                        return code
                    }
                    override fun getContentType() = "application/octet-stream"
                    override fun getHeaderField(name: String?) =
                        if (name=="Content-Range") "bytes $prefix-${bytes.size-1}/${bytes.size}" else null
                    override fun getInputStream(): java.io.InputStream =
                        java.io.ByteArrayInputStream(if (code==206) bytes.copyOfRange(prefix,bytes.size) else bytes)
                }
            }
            assertTrue(result.error,result.ok)
            assertArrayEquals(bytes,file.readBytes())
            assertFalse(part.exists())
        }
    }

    @Test fun actualDownloaderResumesInterruptedBodyAndRejectsLostPrefixOrBadSha() {
        val file = File(folder.root,"release.apk")
        val part = File(folder.root,"release.apk.part")
        val info = UpdateInfo("0.3.10","https://github.com/GT-l/FrameGuide/releases/download/v0.3.10/release.apk",
            "","release.apk",target.size.toLong(),"",hash(target))
        fun step(mode: String) = GithubUpdateChecker.downloadUsing(info,file,{}) { url ->
            object : java.net.HttpURLConnection(url) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy() = false
                override fun getContentType() = "application/octet-stream"
                override fun getResponseCode(): Int {
                    if (mode == "break" || mode == "bad") {
                        assertNull(getRequestProperty("Range"))
                        return 200
                    }
                    assertEquals("bytes=1500-",getRequestProperty("Range"))
                    if (mode == "lost") assertTrue(part.delete())
                    return 206
                }
                override fun getHeaderField(name: String?) =
                    if (name == "Content-Range") "bytes 1500-${target.size-1}/${target.size}" else null
                override fun getInputStream(): java.io.InputStream = when (mode) {
                    "break" -> object : java.io.InputStream() {
                        var offset = 0
                        override fun read(): Int {
                            if (offset == 1500) throw java.io.IOException("disconnected")
                            return target[offset++].toInt() and 255
                        }
                    }
                    "bad" -> target.copyOf().apply { this[1200] = 0 }.inputStream()
                    else -> target.copyOfRange(1500,target.size).inputStream()
                }
            }
        }
        assertFalse(step("bad").ok)
        assertFalse(file.exists())
        assertFalse(step("break").ok)
        assertEquals(1500L,part.length())
        assertFalse(step("lost").ok)
        assertFalse(file.exists())
        assertFalse(step("break").ok)
        assertTrue(step("resume").ok)
        assertArrayEquals(target,file.readBytes())
    }

    @Test fun resumedRangesAndInstallIdentity() {
        assertTrue(GithubUpdateChecker.validRange("bytes 10-99/100",10,100))
        for (value in listOf(null,"bytes 9-99/100","bytes 10-100/100","bytes 10-99/101"))
            assertFalse(GithubUpdateChecker.validRange(value,10,100))
        assertFalse(DeltaUpdates.validVersion("../0.3.9"))
        val keys = setOf("a")
        assertTrue(UpdateInstaller.acceptsArchive(keys,keys,11,12,"0.3.9","0.3.9"))
        assertFalse(UpdateInstaller.acceptsArchive(keys,keys,11,11,"0.3.9","0.3.9"))
        assertFalse(UpdateInstaller.acceptsArchive(keys,keys,11,12,"0.3.8","0.3.9"))
        assertFalse(UpdateInstaller.acceptsArchive(keys,setOf("b"),11,12,"0.3.9","0.3.9"))
        assertFalse(UpdateInstaller.acceptsArchive(emptySet<String>(),emptySet(),11,12,"0.3.9","0.3.9"))
    }
}
