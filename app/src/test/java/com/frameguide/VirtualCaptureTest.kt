package com.frameguide

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.unit.IntSize
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Synthetic inputs at the landmark and JPEG boundaries. No device or camera HAL. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class VirtualCaptureTest {
    @Test fun analysisFollowsConsumersAndReviewGrantsSingleImageOnly() {
        val studio = Studio()
        assertTrue(studio.needsPose)
        studio.chooseGuide(GuideChoice.SCENERY)
        assertFalse(studio.needsPose)
        studio.chooseGuide(GuideChoice.OFF)
        assertFalse(studio.needsPose)
        studio.load(preset(false),null)
        assertTrue(studio.needsPose)
        studio.select(Mode.LENS)
        assertFalse(studio.needsPose)
        studio.select(Mode.FRAME)
        studio.chooseGuide(GuideChoice.AUTO)
        assertTrue(studio.needsPose)
        val uri = android.net.Uri.parse("content://media/external/images/media/41")
        val intent = reviewMediaIntent(uri)
        assertEquals("video/mp4", reviewMediaIntent(uri, true).type)
        assertEquals(android.content.Intent.ACTION_VIEW,intent.action)
        assertEquals(uri,intent.data)
        assertEquals("image/jpeg",intent.type)
        assertEquals(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.flags)
    }

    private fun camera() = Studio().apply {
        viewport = IntSize(1080,1440)
        chooseGuide(GuideChoice.PORTRAIT); framing = Framing.CENTER
        ready = true
    }

    @Test fun guidanceSurvivesJitterAndResetsOnInterruptions() {
        val pose = preset(false).joints
        for (dt in listOf(33L,67L,100L,200L)) {
            val studio = camera()
            var time = 0L
            repeat(20) { cycle ->
                repeat(1+(600L/dt).toInt()+2) { i ->
                    val shift = if (i%2==0) .002f else -.002f
                    studio.updateAt(pose.map { it.copy(x=it.x+shift) },time)
                    assertEquals("cycle=$cycle interval=$dt frame=$i",i*dt>=600L,studio.canShootNow)
                    time += dt
                }
                when (cycle%4) {
                    0 -> studio.updateAt(emptyList(),time)
                    1 -> {
                        studio.menu = Menu.TOOLS
                        studio.updateAt(pose,time)
                        studio.menu = null
                    }
                    2 -> {
                        studio.disconnect()
                        studio.ready = true
                    }
                    else -> studio.updateAt(pose.map { it.copy(x=it.x+.2f) },time)
                }
                assertFalse(studio.canShootNow)
                assertEquals(0,studio.seconds)
                time += dt
            }
        }
    }

    @Test fun countdownInterruptionNeverRearmsItself() {
        val pose = preset(false).joints
        for (delay in listOf(3,5)) for (cause in 0..3) {
            val studio = camera()
            studio.seconds = delay
            for (time in 0L..1500L step 50L) studio.updateAt(pose,time)
            assertNotNull(studio.countdown)
            when (cause) {
                0 -> studio.updateAt(emptyList(),1550)
                1 -> studio.configure(Shot(FrameGeometry(1f),PhotoOutput.BOTH))
                2 -> studio.select(Mode.LENS)
                else -> studio.disconnect()
            }
            assertNull(studio.countdown)
            assertEquals(0,studio.seconds)
            studio.ready = true
            for (time in 1600L..9000L step 50L) {
                studio.updateAt(pose,time)
                assertNull(studio.countdown)
                assertEquals(0,studio.seconds)
            }
        }
    }

    private fun chart(block: (File) -> Unit) {
        val image = Bitmap.createBitmap(480,320,Bitmap.Config.ARGB_8888)
        val source = File.createTempFile("virtual-camera-", ".jpg", RuntimeEnvironment.getApplication().cacheDir)
        try {
            image.eraseColor(Color.RED)
            Canvas(image).drawRect(240f,0f,480f,320f,Paint().apply { color = Color.BLUE })
            source.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG,98,it)) }
            block(source)
        } finally { image.recycle(); source.delete() }
    }

    @Config(shadows = [PixelRegionDecoder::class])
    @Test fun sceneryAndReferenceCanBothReachJpegThroughManualShutter() = chart { source ->
        val studio = Studio().apply { viewport = IntSize(480,320); ready = true }
        studio.configure(Shot(FrameGeometry(1f),PhotoOutput.CROP))
        var captured = 0
        fun take() = studio.manualShot { shot ->
            withPhotos(source,shot) { outputs ->
                val image = BitmapFactory.decodeFile(outputs.single().path)
                assertEquals(320,image.width)
                assertEquals(320,image.height)
                image.recycle()
                captured++
            }
        }
        studio.updateAt(emptyList(),0)
        assertTrue(studio.tip.text.isEmpty())
        take()
        studio.load(preset(false),null)
        for (time in 100L..1100L step 100L) studio.updateAt(studio.mapped!!.first,time)
        assertEquals(Mode.POSE,studio.mode)
        take()
        checkNotNull(studio.captures.begin())
        take()
        assertEquals(2,captured)
    }

    @Config(shadows = [PixelRegionDecoder::class])
    @Test fun failedWriteRecoversOnlyTheRequestedSideOfTheJpeg() = chart { source ->
        val root = RuntimeEnvironment.getApplication().noBackupFilesDir
        val shot = Shot(FrameGeometry(.5f,1f),PhotoOutput.CROP)
        var attempts = 0
        savePhoto(shot,false,false,null,false, publish = { output,_ ->
            attempts++
            withPhotos(source,output) { files ->
                assertNotEquals(source,files.single())
                throw java.io.IOException("simulated media failure")
            }
        }, saveVideo = { error("unexpected video") }, recover = {
            PendingPhotos.keep(root,source,shot)
        })
        assertEquals(1,attempts)
        val held = PendingPhotos.list(root).single()
        PendingPhotos.resolve(held) {
            withPhotos(held,PendingPhotos.read(held)) { files ->
                assertNotEquals(held,files.single())
                val image = BitmapFactory.decodeFile(files.single().path)
                try {
                    assertEquals(160,image.width)
                    assertEquals(320,image.height)
                    for (x in listOf(0,80,159)) {
                        assertTrue(Color.blue(image.getPixel(x,160)) > 240)
                        assertTrue(Color.red(image.getPixel(x,160)) < 10)
                    }
                } finally { image.recycle() }
            }
        }
        assertTrue(PendingPhotos.list(root).isEmpty())
    }

    @Test fun fullFrameLutOnJpegKeepsTheOriginal() = chart { source ->
        normalizeExif(source)
        val original = source.readBytes()
        val lut = CubeLut.parse(sampleCube(swap=true).byteInputStream())
        for (strength in listOf(0f,.25f,.5f,.75f,1f)) {
            val shot = Shot(FrameGeometry(),PhotoOutput.BOTH,Grade(lut,strength))
            withPhotos(source,shot) { files ->
                assertEquals(if(strength==0f) 1 else 2,files.size)
                val result=BitmapFactory.decodeFile(files.last().absolutePath)
                try {
                    for (x in listOf(80,400)) {
                        val c=result.getPixel(x,160)
                        val blue=if(x<240) strength else 1-strength
                        assertEquals(blue*255f,Color.blue(c).toFloat(),4f)
                        assertEquals((1-blue)*255f,Color.red(c).toFloat(),4f)
                        assertTrue(Color.green(c)<=4)
                    }
                } finally { result.recycle() }
            }
            assertArrayEquals(original,source.readBytes())
        }
    }

    @Test fun rotatedCropGeometryAndOutputMetadata() = chart { source ->
        val tag=ExifInterface.TAG_ORIENTATION
        for (orientation in 1..8) {
            ExifInterface(source).apply { setAttribute(tag,orientation.toString());saveAttributes() }
            val original=source.readBytes()
            val w=if(orientation<5) 480 else 320
            val h=if(orientation<5) 320 else 480
            for (ratio in listOf(1f,4f/5,65f/24)) for (offset in listOf(0f,.5f,1f)) {
                val geometry=FrameGeometry(ratio,offset)
                val raw=geometry.rawBox(480,320,orientation)
                val cw=minOf(w,(h*ratio).roundToInt())
                val ch=minOf(h,(w/ratio).roundToInt())
                // Transform the four edges forward into the upright display coordinate system.
                val corners=listOf(raw.x,raw.x+raw.width).flatMap { x ->
                    listOf(raw.y,raw.y+raw.height).map { y ->
                        when(orientation) {
                            1 -> x to y
                            2 -> 480-x to y
                            3 -> 480-x to 320-y
                            4 -> x to 320-y
                            5 -> y to x
                            6 -> 320-y to x
                            7 -> 320-y to 480-x
                            else -> y to 480-x
                        }
                    }
                }
                val left=((w-cw)*offset).roundToInt()
                val top=((h-ch)*offset).roundToInt()
                assertEquals(setOf(left,left+cw),corners.map{ it.first }.toSet())
                assertEquals(setOf(top,top+ch),corners.map{ it.second }.toSet())
                // Region decoding under Robolectric does not validate the cropped pixel content.
                withPhotos(source,Shot(geometry,PhotoOutput.BOTH)) { files ->
                    assertEquals(2,files.size)
                    val file=files.last()
                    assertEquals(orientation,ExifInterface(file).getAttributeInt(tag,0))
                    val out=BitmapFactory.decodeFile(file.absolutePath)
                    try {
                        assertEquals(raw.width,out.width)
                        assertEquals(raw.height,out.height)
                    } finally { out.recycle() }
                }
                assertArrayEquals(original,source.readBytes())
            }
        }
    }
}
