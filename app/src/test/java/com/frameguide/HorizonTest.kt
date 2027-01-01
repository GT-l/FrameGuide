package com.frameguide

import android.graphics.Bitmap
import android.view.Surface
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

private fun gravityAt(degrees: Int, previous: Horizon? = null): Horizon {
    val a = Math.toRadians(degrees.toDouble())
    return requireNotNull(gravityHorizon(9.8f*sin(a).toFloat(),9.8f*cos(a).toFloat(),previous))
}

class HorizonTest {
    @Test fun physicalTurnsAndDisplayTurnsAreIndependent() {
        val displays = listOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_180, Surface.ROTATION_270)
        for (q in 0..3) for (tilt in listOf(-12,0,12)) {
            val natural = gravityAt(q*90 + tilt)
            displays.forEachIndexed { display, rotation ->
                val screen = natural.forDisplay(rotation)
                assertEquals((q + 4 - display) % 4, screen.quarter)
                assertEquals(tilt.toFloat(), screen.tilt, .01f)
            }
        }
    }

    @Test fun crossingDiagonalsKeepsTheTrueSlopeAndDoesNotChatter() {
        for (sign in listOf(-1,1)) {
            var last = gravityAt(0)
            for ((a,side) in listOf(44 to false,46 to false,44 to false,50 to false,
                51 to true,46 to true,41 to true,39 to false)) {
                last = gravityAt(a*sign,last)
                assertEquals(if (side) (4+sign)%4 else 0, last.quarter)
                assertEquals(0f, (last.quarter*90 + last.tilt - a*sign) % 360, .01f)
            }
        }
        assertEquals(Horizon(2,1f), gravityAt(-179,gravityAt(179)))
        assertNull(gravityHorizon(1f,2f,gravityAt(90)))
        assertNull(gravityHorizon(Float.NaN,9f,null))
    }
}

class HorizonRenderTest : FinderFixture() {
    @Test @Config(qualifiers="w640dp-h320dp-land-xhdpi")
    fun landscapeAndLockedCropDrawRealOverlayPixels() = isolated { activity ->
        val studio = Studio()
        var bounds = Rect.Zero
        activity.setContent {
            Box(Modifier.size(400.dp,160.dp).background(Color.Black)
                .onGloballyPositioned { bounds = it.boundsInWindow() }) { Overlay(studio,null) }
        }
        // The same wide crop can be locked on an unrotated display or follow a rotated UI.
        for (front in listOf(false,true)) for (turn in 0..3) for (tilt in listOf(-12,12)) {
            ui.runOnIdle {
                studio.front = front
                studio.horizon = gravityAt(turn*90+tilt).forDisplay(Surface.ROTATION_90)
            }
            ui.runOnIdle {
                val view = activity.window.decorView
                val image = Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
                view.draw(android.graphics.Canvas(image))
                val width = image.width
                val pixels = IntArray(width*image.height)
                image.getPixels(pixels,0,width,0,0,width,image.height)
                image.recycle()
                val color = lime.toArgb()
                val points = pixels.indices.filter { pixels[it] == color }
                assertTrue("missing level", points.size > 40)
                val cx = points.map { it % width }.average()
                val cy = points.map { it / width }.average()
                val x = (cx-bounds.left)/bounds.width
                val y = (cy-bounds.top)/bounds.height
                val expected = listOf(.78 to .5, .5 to .78, .22 to .5, .5 to .22)[turn]
                assertEquals(expected.first,x,.01)
                assertEquals(expected.second,y,.01)
                val sideways = turn % 2 == 0
                val slope = points.sumOf { (it%width-cx)*(it/width-cy) } /
                    points.sumOf { (if (sideways) it/width-cy else it%width-cx).pow(2) }
                assertEquals(tan(Math.toRadians(tilt.toDouble())) * (if (sideways) -1 else 1), slope, .02)
            }
        }
    }
}
