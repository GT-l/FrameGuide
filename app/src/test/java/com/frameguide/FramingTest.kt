package com.frameguide

import androidx.compose.ui.unit.IntSize
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class FramingTest {
    @Test fun legacyValuesAndCorruptPreferences() {
        for (ratio in listOf(PhotoRatio.STANDARD, PhotoRatio.WIDE, PhotoRatio.FILL)) {
            val restored = FrameSettings.restore(null, ratio.name)
            for (wide in listOf(true, false)) assertEquals(ratio.aspect(wide), restored.geometry(wide).aspect)
        }
        assertEquals(FrameSettings(), FrameSettings.restore("broken", "old"))
        assertEquals(FrameSettings(), FrameSettings.restore("""{"offset":9}""", null))
        val custom = FrameSettings(width=2.4f, height=1f, mask=FrameMask.DIM, output=PhotoOutput.BOTH)
            .select(PhotoRatio.CUSTOM).copy(offset=.8f)
        assertEquals(custom, FrameSettings.restore(Json.encodeToString(custom), "FILL"))
        assertEquals(2.4f, custom.geometry(false).aspect)
        assertEquals(1f/2.4f, custom.copy(direction=FrameDirection.VERTICAL).geometry(true).aspect)
    }

    @Test fun invalidDimensionsCannotBecomeSettings() {
        for (w in listOf(-1f, 0f, Float.NaN, Float.POSITIVE_INFINITY, 4.1f, .2f)) {
            assertThrows(IllegalArgumentException::class.java) { FrameSettings(width=w,height=1f) }
        }
        assertTrue(FrameSettings.validDimensions(65f,24f))
        assertEquals(.8f, FrameSettings().select(PhotoRatio.SOCIAL).geometry(true).aspect)
        assertEquals(1.25f, FrameSettings().select(PhotoRatio.LARGE).geometry(false).aspect)
    }

    @Test fun everyPresetStaysInsideEvenForOddDimensions() {
        for (ratio in PhotoRatio.entries) for (wide in listOf(true,false)) for (offset in listOf(0f,.5f,1f)) {
            val g = FrameSettings().select(ratio).copy(offset=offset).geometry(wide)
            for ((w,h) in listOf(4031 to 3023, 979 to 1299, 1 to 1)) {
                val b = g.box(w,h)
                assertTrue(b.x >= 0 && b.y >= 0 && b.x+b.width <= w && b.y+b.height <= h)
                assertTrue(b.width == w || b.height == h)
                assertTrue(b.width > 0 && b.height > 0)
                if (w > 1 && g.aspect != null) {
                    if (b.width == w) assertEquals(w/g.aspect, b.height.toFloat(), .501f)
                    else assertEquals(h*g.aspect, b.width.toFloat(), .501f)
                }
            }
        }
    }

    @Test fun allExifOrientationsInvertOffsetOnCorrectAxis() {
        val g = FrameGeometry(1f, 0f)
        for (o in 1..8) {
            val x = if (o in listOf(2,3,7,8)) 100 else 0
            val y = if (o in listOf(3,4,6,7)) 100 else 0
            assertEquals(CropBox(x,0,300,300), g.rawBox(400,300,o))
            assertEquals(CropBox(0,y,300,300), g.rawBox(300,400,o))
        }
        assertEquals(CropBox(0,0,150,300), FrameGeometry(2f,0f).rawBox(400,300,6))
        assertEquals(CropBox(250,0,150,300), FrameGeometry(2f,1f).rawBox(400,300,6))
    }

    @Test fun projectionRejectsPointsOutsideSelectedFrame() {
        val b = FrameGeometry(1f,1f).box(400,300)
        val size = IntSize(400,300)
        assertEquals(0f, b.project(Joint(.2f,.3f),size).confidence)
        assertEquals(Joint(.5f,.5f), b.project(Joint(.625f,.5f),size))
        assertEquals(CropBox(0,0,300,300), FrameGeometry(1f,1f).rawBox(400,300,2))
    }
}
