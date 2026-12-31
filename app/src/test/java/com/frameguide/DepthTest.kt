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
@Config(sdk=[35])
class DepthTest {
    private val root get() = RuntimeEnvironment.getApplication().cacheDir
    private fun scene(w:Int,h:Int) = Bitmap.createBitmap(IntArray(w*h) { i ->
        val x=i%w
        val y=i/w
        if (x in w/3..w*2/3 && y in h/4..h*3/4) Color.rgb(211,48,33)
        else if ((x/5+y/5)%2==0) Color.rgb(10,55,110) else Color.rgb(80,152,222)
    },w,h,Bitmap.Config.ARGB_8888)

    @Test fun matteConfidenceAndCoordinates() {
        assertFalse(Defocus.render(IntArray(400){Color.GRAY},20,20,SimulatedDepth(2f)))
        val plan=SimulatedDepth(2f,.25f,.75f)
        assertEquals(plan,plan.raw(6).raw(8))
        for(i in 1..8) assertEquals(plan,plan.raw(i).raw(if(i==6) 8 else if(i==8) 6 else i))
        val scene=scene(192,256)
        val work = Defocus.Scratch()
        fun layer(f:Float)=checkNotNull(Defocus.layer(scene,DepthRequest(SimulatedDepth(f),FrameGeometry(),null),work))
        val wide=layer(1.4f)
        val narrow=layer(16f)
        assertEquals(0,Color.alpha(wide.getPixel(98,130)))
        assertTrue(Color.alpha(wide.getPixel(10,10))>Color.alpha(narrow.getPixel(10,10)))
        assertTrue(Color.red(wide.getPixel(62,130))<100)
        assertNull(Defocus.layer(scene,DepthRequest(SimulatedDepth(2f,.05f,.05f),FrameGeometry(),null)))
        val ms=List(12) {
            val t=System.nanoTime()
            layer(2.8f).recycle()
            (System.nanoTime()-t)/1_000_000.0
        }.drop(2).sorted()
        println("SimulatedDepth grid 192x256 warm ms $ms")
    }

    @Test fun outputIsSelectiveAndRecoveryKeepsOriginal() {
        val source=File(root,"source-depth.jpg")
        val scene=scene(384,512)
        source.outputStream().use { scene.compress(Bitmap.CompressFormat.JPEG,98,it) }
        val shot=Shot(FrameGeometry(),PhotoOutput.BOTH,depth=SimulatedDepth(1.4f))
        val original=source.readBytes()
        val report=File("build/reports/pro").apply { mkdirs() }
        File(report,"sharp.jpg").writeBytes(original)
        withPhotos(source,shot.copy(output=PhotoOutput.ORIGINAL)) { assertEquals(listOf(source),it) }
        withPhotos(source,shot) { files ->
            assertEquals(2,files.size)
            File(report,"blur.jpg").writeBytes(files.last().readBytes())
            val result=BitmapFactory.decodeFile(files.last().path)
            assertTrue(Color.red(result.getPixel(192,256))>195)
            fun contrast(image:Bitmap):Int {
                val values=(10..90).map { Color.blue(image.getPixel(it,80)) }
                return values.max()-values.min()
            }
            println("Blue range input=${contrast(scene)} output=${contrast(result)}")
            assertTrue(contrast(result)<contrast(scene)/2)
            assertNull(ExifInterface(files.last()).getAttribute(ExifInterface.TAG_F_NUMBER))
        }
        assertArrayEquals(original,source.readBytes())
        assertTrue(PendingPhotos.keep(root,source,shot))
        assertEquals(shot,PendingPhotos.read(PendingPhotos.list(root).single { it.name==source.name }))
    }
}
