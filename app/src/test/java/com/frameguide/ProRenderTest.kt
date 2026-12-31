package com.frameguide

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import java.io.File

class ProRenderTest : FinderFixture() {
    @Test @Config(qualifiers="zh-rCN-w390dp-h844dp-port-xhdpi")
    fun portrait() = render(false,"portrait")
    @Test @Config(qualifiers="zh-rCN-w640dp-h320dp-land-xhdpi")
    fun landscape() = render(true,"landscape")
    @Test @Config(qualifiers="en-w320dp-h568dp-port-xhdpi")
    fun small() = render(false,"small")

    @Test @Config(qualifiers="zh-rCN-w360dp-h720dp-port-xhdpi")
    fun largeType() = render(false,"large")

    private fun render(wide:Boolean,name:String) = isolated { activity ->
        val studio=Studio().apply { professional=true; ready=true }
        val rig=CameraRig()
        val limits=SensorLimits(50..6400,125000L..30000000000L,10f,listOf(1.8f),kelvin=2500..8500)
        val initial=SensorValues(400,5000000L,.7f,kelvin=5100)
        var state by mutableStateOf(initial)
        activity.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(density.density,if(name=="large") 1.6f else 1f)) {
            MaterialTheme(colorScheme=cameraColors,typography=cameraType) {
                DisposableEffect(Unit) {
                    val detach=rig.attach(RigLimits(true,-6..6,1f/3,true),{},{},{},{_,_->true})
                    val release=studio.zoom.attach(ZoomRange(.6f,6f),1f,24f) { _,done -> done(true) }
                    onDispose { release(); detach() }
                }
                CameraLayout(wide,tools={ ProTools(rig,PhotoSpec(),true,false,{},{}) },finder={
                    Box(Modifier.aspectRatio(if(wide) 4f/3 else .75f).testTag("frame")) {
                        Canvas(Modifier.fillMaxSize()) {
                            drawRect(Brush.verticalGradient(listOf(Color(0xff354069),Color(0xfff39c71),
                                Color(0xfff7b071),Color(0xff192135))))
                            val w=size.width
                            val h=size.height
                            drawCircle(Color(0xffffdf9b),size.minDimension*.078f,Offset(w*.66f,h*.39f))
                            for (row in 0..2) {
                                for (i in 0..200) {
                                    val f=i/200f
                                    val top=h*(.58f+row*.08f-.13f*kotlin.math.abs(f-.54f)*2+
                                        .03f*kotlin.math.sin(f*15f+row)+.013f*kotlin.math.sin(f*40f))
                                    drawLine(listOf(Color(0xff885663),Color(0xff493952),Color(0xff202439))[row],
                                        Offset(w*f,top),Offset(w*f,h),w*.008f)
                                }
                            }
                        }
                        Overlay(studio,null)
                    }
                },hints={},tray={
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState(),reverseScrolling=true)) {
                        ProStrip(rig,studio.zoom,studio.depth,null,{studio.depth=it},false,{},"模拟景深",
                            limits,state,{state=it.constrained(limits)})
                    }
                },modes={
                    ModeKey("照片",false,true){}
                    ModeKey("专业",true,true){}
                    ModeKey("视频",false,true){}
                },dock={
                    RecentButton(null,true){}
                    if(name=="portrait") SymbolButton(Mark.GRID,"构图参考线"){}
                    CaptureButton(true,"拍照"){}
                    if(name=="portrait") SymbolButton(Mark.PALETTE,"滤镜"){}
                    DockShortcut("切前置",Mark.FLIP,true){}
                })
            }
        }
        }
        fun shot(suffix:String) {
            ui.waitForIdle()
            ui.runOnUiThread {
                val view=activity.window.decorView
                val bitmap=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
                view.draw(android.graphics.Canvas(bitmap))
                val folder=File("build/reports/pro").apply { mkdirs() }
                File(folder,"$name-$suffix.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
                bitmap.recycle()
            }
        }
        val frame=ui.onNodeWithTag("frame").fetchSemanticsNode().boundsInRoot
        val album=button("暂无拍摄记录").assertIsNotEnabled().fetchSemanticsNode().boundsInRoot
        val shutter=button("拍照").fetchSemanticsNode().boundsInRoot
        button("专业参数 EV").assertIsNotEnabled()
        shot("base")
        button("专业参数 ISO").performScrollTo().performClick()
        val scale=button("ISO刻度")
        scale.performScrollTo().assertIsDisplayed()
        shot("iso")
        assertEquals(frame,ui.onNodeWithTag("frame").fetchSemanticsNode().boundsInRoot)
        assertEquals(shutter,button("拍照").fetchSemanticsNode().boundsInRoot)
        scale.performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        ui.waitForIdle()
        assertEquals(50,state.iso)
        scale.performTouchInput { swipeLeft() }
        ui.waitForIdle()
        assertTrue(state.iso!!>50)
        button("AUTO").performClick()
        ui.waitForIdle()
        assertNull(state.iso)
        button("专业参数 EV").assertIsEnabled()
        button("专业参数 景深").performScrollTo().performClick()
        button("景深刻度").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        ui.waitForIdle()
        assertEquals(SimulatedDepth(1.4f),studio.depth)
        shot("depth")
        assertEquals(frame,ui.onNodeWithTag("frame").fetchSemanticsNode().boundsInRoot)
        assertEquals(shutter,button("拍照").fetchSemanticsNode().boundsInRoot)
        assertEquals(album,button("暂无拍摄记录").fetchSemanticsNode().boundsInRoot)
        button("恢复自动").performScrollTo().performClick()
        ui.waitForIdle()
        assertNull(studio.depth)
    }
}

class ProScaleTest {
    @Test fun realIrisOnlyAndMutualExclusion() {
        val rig=CameraRig()
        val limits=SensorLimits(50..800,125000L..1000000000L,8f,listOf(1.4f,2.8f,4f),kelvin=3000..6200)
        var v=SensorValues()
        fun scale(key:Parameter, l:SensorLimits=limits) =
            scaleFor(key,l,v,SensorValues(200,5000000),rig,null,{v=it.constrained(l)},{fail("No simulated aperture")})
        assertNull(scale(Parameter.DEPTH))
        assertNull(scale(Parameter.IRIS,limits.copy(apertures=listOf(1.8f))))
        scale(Parameter.IRIS)!!.set(1)
        assertEquals(SensorValues(200,5000000,aperture=2.8f),v)
        assertNull(scale(Parameter.EV))
        val iso=scale(Parameter.ISO)!!
        iso.set(iso.labels.lastIndex)
        assertEquals(800,v.iso)
        val time=scale(Parameter.TIME)!!
        time.set(0)
        assertEquals(125000L,v.ns)
        scale(Parameter.WB)!!.set(21)
        assertEquals(5100,v.kelvin)
        scale(Parameter.FOCUS)!!.set(50)
        assertEquals(4f,v.focus)
        scale(Parameter.ISO)!!.reset()
        assertEquals(SensorValues(focus=4f,kelvin=5100),v)
        scale(Parameter.FOCUS)!!.reset()
        scale(Parameter.WB)!!.reset()
        assertEquals(SensorValues(),v)
    }
}
