package com.frameguide

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LutLibraryTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test fun metadataAndColorSurviveReopenUntilRemoved() {
        val store = LutStore(context)
        val (entry,lut) = store.add(sampleCube(swap=true).byteInputStream(),"old.cube")
        assertEquals("色卡",entry.name)
        assertEquals(12,entry.colors.size)
        val edited = entry.copy(name = "测试",category = "人像",favorite = true)
        store.save(edited)
        val again = LutStore(context)
        assertTrue(edited in again.list())
        assertEquals(lut.color(0xff123456.toInt(),1f),again.load(edited).color(0xff123456.toInt(),1f))
        again.remove(edited)
        assertFalse(edited in again.list())
        assertFalse(File(context.filesDir,"lut-library/${edited.id}.cube").exists())
        assertThrows(IllegalArgumentException::class.java) { store.remove(again.list().first()) }
    }

    @Test fun previewAndSelectionShareAnImmutableTableUntilRemoval() {
        val store = LutStore(context)
        val entry = store.add(sampleCube().byteInputStream(),"test.cube").first
        val first = store.load(entry)
        assertSame(first,store.load(entry.copy(name = "新名称")))
        store.remove(entry)
        assertThrows(java.io.FileNotFoundException::class.java) { store.load(entry) }
    }

    @Test fun badImportLeavesNothingBehind() {
        val store = LutStore(context)
        val before = store.list()
        val folder = File(context.filesDir, "lut-library")
        val files = folder.list().orEmpty().toSet()
        assertTrue(runCatching { store.add("bad".byteInputStream(),"bad.cube") }.isFailure)
        assertEquals(files,folder.list().orEmpty().toSet())
        assertEquals(before,store.list())
    }

    @Test fun compareOnlyChangesPreviewAndRemovalCannotChangeFrozenShot() = runBlocking {
        val source = File(context.cacheDir,"selection.cube")
        source.writeText(sampleCube(swap = true))
        val state = ColorState(context,this) {}
        try {
            state.importFile(Uri.fromFile(source))
            while (state.busy) yield()
            val selected = state.entries.single { it.id == state.selected }
            state.strength = .5f
            state.comparing = true
            assertEquals(0f,state.preview!!.strength)
            val shot = Shot(FrameGeometry(),PhotoOutput.CROP,state.grade)
            state.remove(selected)
            while (state.busy) yield()
            assertNull(state.grade)
            assertFalse(state.comparing)
            assertTrue(source.isFile)
            assertEquals(.5f,shot.grade!!.strength)
            assertEquals(0xff685d68.toInt(),shot.grade.lut.color(0xff0b5dc5.toInt(),shot.grade.strength))
        } finally { source.delete() }
    }

    @Test fun oversizedImportRejectedWithoutRetainedFiles() {
        val store = LutStore(context)
        val file = object : java.io.InputStream() {
            var remaining = CubeLut.LIMIT + 1
            override fun read(): Int = error("expected buffered import")
            override fun read(bytes: ByteArray, offset: Int, len: Int): Int {
                if (remaining == 0) return -1
                return minOf(len,remaining).also { remaining -= it }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { store.add(file,"huge.cube") }
        assertTrue(store.list().all { it.builtIn })
    }

    @Test fun titleAndFileNamesShareSanitizationAndCollisionHandling() {
        val store = LutStore(context)
        val added = mutableListOf<LutEntry>()
        fun add(title: String): String {
            val cube = sampleCube().replace("色卡",title)
            val entry = store.add(cube.byteInputStream(),"Fi\u0001le.cube").first
            added += entry
            return entry.name
        }
        try {
            assertEquals("清透 (2)",add(" 清\u202e透\u0007 "))
            assertEquals("File",add("\u202e"))
            assertEquals("file (2)",add("file"))
            assertEquals(47,add("a".repeat(47)+"🌄").length)
            assertEquals(48,add("a".repeat(47)+"🌄").length)
        } finally { added.forEach(store::remove) }
    }

    @Test fun allocationFailureDuringCopyDoesNotLeaveAnOrphan() {
        val folder = File(context.filesDir,"lut-library")
        val before = folder.list().orEmpty().toSet()
        val stream = object : java.io.InputStream() {
            override fun read(): Int = throw OutOfMemoryError("simulated")
        }
        assertThrows(OutOfMemoryError::class.java) { LutStore(context).add(stream,"out.cube") }
        assertEquals(before,folder.list().orEmpty().toSet())
    }
}
