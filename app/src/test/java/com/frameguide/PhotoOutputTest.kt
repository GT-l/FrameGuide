package com.frameguide

import android.graphics.*
import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PhotoOutputTest {
    private fun sample(block: (File) -> Unit) {
        val f = File.createTempFile("source-", ".jpg", RuntimeEnvironment.getApplication().cacheDir)
        val bitmap = Bitmap.createBitmap(320,160,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.RED)
            Canvas(bitmap).drawRect(160f,0f,320f,160f, Paint().apply { color = Color.BLUE })
            f.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG,98,it)) }
            block(f)
        } finally { bitmap.recycle(); f.delete() }
    }

    @Test fun megapixelMonochromeMatchesScalarReferenceAcrossStripeBoundaries() {
        val lut = CubeLut.preset("mono")
        val reference = CubeLut.preset("mono")
        val image = Bitmap.createBitmap(1025,1027,Bitmap.Config.ARGB_8888)
        val row = IntArray(image.width) { 0xff000000.toInt() or ((it * 65687) and 0xffffff) }
        for (y in 0 until image.height) image.setPixels(row,0,row.size,0,y,row.size,1)
        val expected = row.map { reference.color(it,.7f) }.toIntArray()
        val result = applyGrade(image,Grade(lut,.7f))
        for (y in 0 until result.height) {
            result.getPixels(row,0,row.size,0,y,row.size,1)
            assertArrayEquals(expected,row)
        }
        result.recycle()
        if (image !== result) image.recycle()
    }

    @Test fun mirroredCropPreservesOrientationAndSource() = sample { f ->
        ExifInterface(f).apply { setAttribute(ExifInterface.TAG_ORIENTATION,"2"); saveAttributes() }
        val original = f.readBytes()
        lateinit var result: File
        withPhotos(f,Shot(FrameGeometry(1f,0f),PhotoOutput.BOTH)) { files ->
            assertEquals(2,files.size)
            assertEquals(f,files.first())
            result = files.last()
            assertEquals(2, ExifInterface(result).getAttributeInt(ExifInterface.TAG_ORIENTATION,0))
            // 用字节数组解码：Robolectric 原生解码器直接读文件时会在 Windows 上占住句柄，
            // 导致 withPhotos 结束时删不掉临时文件。
            val bytes = result.readBytes()
            val bmp = BitmapFactory.decodeByteArray(bytes,0,bytes.size)
            assertEquals(160,bmp.width)
            assertEquals(160,bmp.height)
            // Robolectric 4.14 的区域解码器仅创建等尺寸空白位图，色块位置从原 JPEG 另行取样。
            val area = FrameGeometry(1f,0f).rawBox(320,160,2)
            val src = BitmapFactory.decodeFile(f.absolutePath)
            assertTrue(Color.blue(src.getPixel(area.x+80,area.y+80)) > 200)
            src.recycle()
            bmp.recycle()
        }
        assertFalse(result.exists())
        assertArrayEquals(original,f.readBytes())
    }

    @Test fun originalOnlyAndNoCropAvoidDuplicates() = sample { f ->
        for (shot in listOf(Shot(FrameGeometry(1f),PhotoOutput.ORIGINAL),
            Shot(FrameGeometry(2f),PhotoOutput.BOTH), Shot(FrameGeometry(),PhotoOutput.BOTH))) {
            withPhotos(f,shot) { assertEquals(listOf(f),it) }
        }
    }

    @Test fun failureDuringPublicationCleansUpCrop() = sample { f ->
        lateinit var result: File
        assertThrows(IllegalStateException::class.java) {
            withPhotos(f, Shot(FrameGeometry(1f),PhotoOutput.CROP)) {
                result = it.single()
                assertNotEquals(f,result)
                error("simulated storage failure")
            }
        }
        assertFalse(result.exists())
        assertTrue(f.exists())
    }

    @Test fun fullFrameColorAndOriginalAreSeparate() = sample { f ->
        normalizeExif(f)
        val bytes = f.readBytes()
        val grade = Grade(CubeLut.parse(sampleCube(swap=true).byteInputStream()),1f)
        val shot = Shot(FrameGeometry(),PhotoOutput.BOTH,grade)
        withPhotos(f,shot) { files ->
            assertEquals(2,files.size)
            val result = BitmapFactory.decodeFile(files.last().absolutePath)
            assertEquals(320,result.width)
            assertTrue(Color.blue(result.getPixel(35,35)) > 240)
            assertTrue(Color.red(result.getPixel(290,35)) > 240)
            result.recycle()
        }
        assertArrayEquals(bytes,f.readBytes())
        for (unchanged in listOf(shot.copy(output=PhotoOutput.ORIGINAL), shot.copy(grade=grade.copy(strength=0f)))) {
            withPhotos(f,unchanged) { assertEquals(listOf(f),it) }
        }
    }

    @Test fun stripesIncludingLastPartialRowAreConsistent() {
        val image = Bitmap.createBitmap(517,257,Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.RED)
        val grade = Grade(CubeLut.parse(sampleCube(swap=true).byteInputStream()),1f)
        applyGrade(image,grade)
        for (row in 0 until image.height) assertEquals(Color.BLUE,image.getPixel(257,row))
        image.recycle()
    }
}
