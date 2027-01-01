package com.frameguide

import android.graphics.Bitmap
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Copy to app/src/test/java/com/frameguide for an opt-in host benchmark. No sensor or provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SaveBenchTest {
    @Test fun processJpeg() {
        val dir = org.robolectric.RuntimeEnvironment.getApplication().cacheDir
        val lut = Grade(CubeLut.preset("mono"),.7f)
        for (w in listOf(1600,4000)) {
            val src = File(dir,"bench.jpg")
            val out = File(dir,"published.jpg")
            val image = Bitmap.createBitmap(w,w*3/4,Bitmap.Config.ARGB_8888)
            val row = IntArray(w)
            for (y in 0 until image.height) {
                for (x in row.indices) row[x] = 0xff000000.toInt() or ((x*65687 + y*193) and 0xffffff)
                image.setPixels(row,0,w,0,y,w,1)
            }
            src.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG,94,it)) }
            image.recycle()
            for (kind in listOf("4:3","16:9","mono")) {
                val shot = Shot(FrameGeometry(if(kind=="16:9") 16f/9 else 4f/3),PhotoOutput.CROP,
                    if(kind=="mono") lut else null)
                val times = (0..20).map {
                    val start = System.nanoTime()
                    val timing = CaptureTiming(false,kind=="mono") { System.nanoTime()/1000 }
                    withPhotos(src,shot,timing=timing) { files ->
                        val ready = System.nanoTime()
                        files.single().copyTo(out,overwrite=true)
                        check(out.length()>0)
                        listOf((ready-start)/1000,(System.nanoTime()-start)/1000)+timing.details().split(",").slice(5..7).map { it.toLongOrNull() ?: 0L }
                    }
                }.drop(1)
                println("SAVE $w $kind source=${src.length()} median_p95_us="+times.first().indices.map { k -> times.map { it[k] }.sorted().let { listOf((it[9]+it[10])/2,it[18]) } }+" bytes="+out.length())
            }
            src.delete()
            out.delete()
        }
    }
}
