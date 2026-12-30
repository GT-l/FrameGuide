package com.frameguide

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoStyleTest {
    private fun pixel(i: Int, warm: Boolean): Int {
        val value = i/2+64
        return if (warm) Color.rgb(value+24,value,value-24)
        else Color.rgb(value-24,value,value+24)
    }

    private fun profile(warm: Boolean): ColorProfile = ColorProfile.Stats().apply {
        repeat(256) { add(pixel(it,warm)) }
    }.finish()

    @Test fun singleAndMultiplePhotosGenerateAReusableSdrStyle() {
        val warm = profile(true)
        val cool = profile(false)
        val combined = ColorProfile.average(listOf(warm,cool))
        val neutral = Color.rgb(128,128,128)
        assertTrue(warm.styleName().startsWith("暖调"))
        assertTrue(cool.styleName().startsWith("冷调"))
        assertTrue(combined.styleName().startsWith("中性"))
        val warmColor = warm.styleLut().color(neutral,1f)
        val coolColor = cool.styleLut().color(neutral,1f)
        val mixedColor = combined.styleLut().color(neutral,1f)
        assertTrue(Color.red(warmColor) > Color.blue(warmColor))
        assertTrue(Color.blue(coolColor) > Color.red(coolColor))
        assertTrue(kotlin.math.abs(Color.red(mixedColor)-Color.blue(mixedColor)) <= 3)

        for (lut in listOf(warm.styleLut(),cool.styleLut(),combined.styleLut())) {
            assertEquals(17,lut.size)
            assertTrue(lut.data.all { it.isFinite() && it in 0f..1f })
            assertEquals(Color.BLACK,lut.color(Color.BLACK,1f))
            assertEquals(Color.WHITE,lut.color(Color.WHITE,1f))
        }
    }

    @Test fun namesCanBeAutomaticOrCustomAndNeverOverwriteExistingEntry() {
        val context = RuntimeEnvironment.getApplication()
        val store = LutStore(context)
        val style = profile(true)
        val lut = style.styleLut()
        val (automatic,_) = store.addStyle(lut,"",style.styleName())
        val (custom,_) = store.addStyle(lut,"  暖色 v1.2  ",style.styleName())
        val (duplicate,_) = store.addStyle(lut,"暖色 v1.2",style.styleName())
        try {
            assertEquals(style.styleName(),automatic.name)
            assertEquals("暖色 v1.2",custom.name)
            assertEquals("暖色 v1.2 (2)",duplicate.name)
            assertEquals("照片提取",automatic.category)
            assertEquals(3,setOf(automatic.id,custom.id,duplicate.id).size)
            assertArrayEquals(lut.data,LutStore(context).load(custom).data,0f)
            assertTrue(store.list().containsAll(listOf(automatic,custom,duplicate)))
        } finally { listOf(automatic,custom,duplicate).forEach { store.remove(it) } }
    }

    @Test fun pickerReturnsDistinctSelectedPhotosAndCancellationIsEmpty() {
        val first = Uri.parse("content://test/one")
        val second = Uri.parse("content://test/two")
        val selected = Intent().apply {
            data = first
            clipData = ClipData.newRawUri("one",first).apply {
                addItem(ClipData.Item(second))
                addItem(ClipData.Item(first))
            }
        }
        val picker = StylePhotoPicker()
        assertEquals(listOf(first,second),picker.parseResult(Activity.RESULT_OK,selected))
        assertTrue(picker.parseResult(Activity.RESULT_CANCELED,selected).isEmpty())
    }

    @Test fun photoBatchReadsLocallySkipsInvalidFilesAndAppliesSavedStyle() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val folder = File(context.cacheDir,"style-test-${System.nanoTime()}").apply { mkdirs() }
        fun photo(name: String, warm: Boolean): File {
            val file = File(folder,name)
            val bitmap = Bitmap.createBitmap(256,64,Bitmap.Config.ARGB_8888)
            try {
                for (x in 0..255) for (y in 0..63) bitmap.setPixel(x,y,pixel(x,warm))
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
            } finally { bitmap.recycle() }
            return file
        }
        val first = photo("warm.png",true)
        val second = photo("cool.png",false)
        val invalid = File(folder,"bad.png").apply { writeText("not an image") }
        val messages = mutableListOf<String>()
        val store = LutStore(context)
        val before = store.list().map { it.id }.toSet()
        val state = ColorState(context,this) { messages.add(it) }
        try {
            assertTrue(ColorProfile.read(context.contentResolver,Uri.fromFile(first)).styleName().startsWith("暖调"))
            assertTrue(ColorProfile.read(context.contentResolver,Uri.fromFile(second)).styleName().startsWith("冷调"))
            state.importing = true
            state.extractStyle(listOf(first,second,invalid).map { Uri.fromFile(it) },"双图风格")
            withTimeout(15_000) { while (state.busy) yield() }
            assertNotNull("Extraction failed: ${messages.joinToString()}",state.selected)
            val selected = state.entries.first { it.id == state.selected }
            assertEquals("双图风格",selected.name)
            assertEquals("照片提取",selected.category)
            assertNotNull(state.grade)
            assertEquals(.75f,state.strength)
            assertFalse(state.importing)
            assertTrue(state.opened)
            assertTrue(messages.last().contains("2 张照片"))
            assertTrue(messages.last().contains("跳过无效图"))
            state.extractStyle(listOf(Uri.fromFile(invalid)),"无效图")
            withTimeout(15_000) { while (state.busy) yield() }
            assertEquals(selected.id,state.selected)
            assertEquals(1,store.list().count { it.id !in before })
        } finally {
            store.list().filter { it.id !in before }.forEach { store.remove(it) }
            folder.deleteRecursively()
        }
    }

    @Test fun invalidCountsCancellationAndOomKeepTheActiveStyleAndLibrary() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val messages = mutableListOf<String>()
        val state = ColorState(context,this) { messages += it }
        val store = LutStore(context)
        val initial = store.list()
        suspend fun idle() {
            withTimeout(10_000) { while (state.busy) yield() }
            assertNull(state.extractionProgress)
            assertEquals(initial.first().id,state.selected)
            assertEquals(initial,store.list())
        }
        state.select(initial.first())
        idle()
        val uris = List(STYLE_PHOTO_LIMIT+1) { Uri.parse("content://test/$it") }
        for (bad in listOf(emptyList(),uris)) {
            state.extractStyle(bad,"无效") { throw AssertionError("unexpected decode") }
            idle()
            assertTrue(messages.last().contains("请选择"))
        }
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        state.extractStyle(uris.take(STYLE_PHOTO_LIMIT),"取消") {
            started.complete(Unit)
            kotlinx.coroutines.awaitCancellation()
        }
        withTimeout(10_000) { started.await() }
        state.cancelExtraction()
        idle()
        state.extractStyle(uris.take(1),"内存不足") { throw OutOfMemoryError("simulated") }
        idle()
        assertTrue(messages.last().contains("内存不足"))
    }
}
