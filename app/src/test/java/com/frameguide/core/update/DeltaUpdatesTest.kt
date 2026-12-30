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
        for (case in listOf("ok","split","modified","missing","corrupt","badIndex","future","wrongTarget","short","failure","oversize","path")) {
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
            val result = DeltaUpdates.download(full,out,base.takeUnless { case=="split" },"0.3.8",{},{}) { info,file,_ ->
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
            if (case in setOf("modified","split","missing","future","oversize","path","badIndex")) assertFalse(case,patchName in calls)
            assertEquals(case,2,dir.list()!!.size)
        }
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
