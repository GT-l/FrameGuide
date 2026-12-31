package com.frameguide

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*

internal enum class Parameter(val title: String) {
    ISO("ISO"), TIME("S"), EV("EV"), FOCUS("MF"), WB("WB"), IRIS("光圈"), DEPTH("景深")
}

internal fun SensorLimits.variable() = apertures.size>1 && iso!=null && time!=null

internal data class Scale(val labels: List<String>,val index: Int,val auto: Boolean,
    val reset: ()->Unit,val set: (Int)->Unit) {
    val reading get() = labels.getOrNull(index) ?: "—"
}

private fun logStops(range: LongRange, standard: List<Long>): List<Long> =
    (standard.filter { it in range } + range.first + range.last).distinct().sorted()

internal fun scaleFor(key: Parameter, l: SensorLimits, v: SensorValues, m: SensorValues,
    rig: CameraRig, depth: SimulatedDepth?, change: (SensorValues)->Unit, simulate: (SimulatedDepth?)->Unit): Scale? {
    val auto = { change(v.copy(iso=null,ns=null,aperture=null)) }
    val manual = v.copy(iso=v.iso ?: m.iso ?: 100, ns=v.ns ?: m.ns ?: 10_000_000)
    if (key==Parameter.ISO || key==Parameter.TIME) {
        if (l.iso==null || l.time==null) return null
        val iso = key==Parameter.ISO
        val increments = if (iso) logStops(l.iso.first.toLong()..l.iso.last.toLong(),
            (0..13).flatMap { octave -> listOf(25L,32L,40L).map { it shl octave } })
        else logStops(l.time, listOf(32000,16000,12800,10000,8000,6400,5000,4000,3200,2500,2000,
            1600,1250,1000,800,640,500,400,320,250,200,160,125,100,80,60,50,40,30,25,20,15,13,10,8,6,5,4,3,2)
            .map { 1_000_000_000L/it } + listOf(1,2,3,4,5,6,8,10,13,15,20,25,30,60).map { it*1_000_000_000L })
        val value = if (iso) manual.iso!!.toLong() else manual.ns!!
        val list = if (v.iso!=null && value !in increments) (increments+value).sorted() else increments
        val index = list.indices.minBy { abs(list[it]-value) }
        return Scale(list.map { if (iso) it.toString() else exposureTimeLabel(it).replace(" s",if(it>=500_000_000) "s" else "") },
            index,v.iso==null,auto) { change(if (iso) manual.copy(iso=list[it].toInt()) else manual.copy(ns=list[it])) }
    }
    return when (key) {
        Parameter.EV -> if (!rig.evSupported || v.iso!=null) null else {
            val range = rig.limits.evRange
            Scale(range.map { "%+.1f".format(java.util.Locale.ROOT,it*rig.limits.evStep) },
                rig.ev-range.first,rig.ev==0,{rig.adjustEv(0)}) { rig.adjustEv(range.first+it) }
        }
        Parameter.FOCUS -> if (l.focus<=0) null else Scale((0..100).map {
            if (it==0) "∞" else (l.focus*it/100).zoomLabel()+"D"
        },(((v.focus ?: m.focus ?: 0f)/l.focus)*100).roundToInt().coerceIn(0,100),v.focus==null,
            { change(v.copy(focus=null)) }) { change(v.copy(focus=l.focus*it/100)) }
        Parameter.IRIS -> if (!l.variable()) null else {
            val values = l.apertures.sorted()
            Scale(values.map { "ƒ/"+it.zoomLabel() },values.indexOf(v.aperture ?: m.aperture).coerceAtLeast(0),
                v.aperture==null,{change(v.copy(aperture=null))}) { change(manual.copy(aperture=values[it])) }
        }
        Parameter.DEPTH -> if (l.variable()) null else Scale(stops.map { "ƒ/"+it.zoomLabel() },
            stops.indexOf(depth?.f ?: 2.8f),depth==null,{simulate(null)}) {
            simulate((depth ?: SimulatedDepth(2.8f)).copy(f=stops[it]))
        }
        Parameter.WB -> {
            val temps = l.kelvin?.let { ((it step 100).toList()+it.last).distinct() }.orEmpty()
            val labels = l.whites.map { presets.getValue(it) }+temps.map { "${it}K" }
            if (labels.isEmpty()) null else {
                val index = if (v.white!=null || temps.isEmpty()) l.whites.indexOf(v.white).coerceAtLeast(0)
                    else l.whites.size+temps.indices.minBy { abs(temps[it]-(v.kelvin ?: m.kelvin ?: 5000)) }
                Scale(labels,index,v.white==null && v.kelvin==null,{change(v.copy(white=null,kelvin=null))}) {
                    change(v.copy(white=l.whites.getOrNull(it),kelvin=temps.getOrNull(it-l.whites.size)))
                }
            }
        }
        else -> null
    }
}

@Composable private fun Dial(key: Parameter, scale: Scale) {
    val latest by rememberUpdatedState(scale)
    val haptic = LocalHapticFeedback.current
    val step = with(LocalDensity.current) { 15.dp.toPx() }
    var pending by remember(key) { mutableFloatStateOf(0f) }
    val drag = rememberDraggableState { delta ->
        pending -= delta/step
        val next = pending.roundToInt().coerceIn(0,latest.labels.lastIndex)
        pending = pending.coerceIn(0f,latest.labels.lastIndex.toFloat())
        if (next!=latest.index || latest.auto) {
            latest.set(next)
            if (next%5==0 && latest.index!=next) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    Row(Modifier.fillMaxWidth().height(52.dp).background(Color(0xdc090a0c)),
        verticalAlignment=Alignment.CenterVertically) {
        val reset = when(key) {
            Parameter.DEPTH -> if (scale.auto) "开启" else "关闭"
            Parameter.EV -> "归零"
            else -> "AUTO"
        }
        Press(reset,Modifier.width(56.dp),selected=scale.auto,action={
            if (scale.auto && key!=Parameter.EV) scale.set(scale.index) else scale.reset()
        }) { Text(reset,color=if(scale.auto) gold else Color.White,fontSize=11.sp,maxLines=1) }
        Canvas(Modifier.weight(1f).fillMaxHeight().semantics {
            contentDescription = key.title+"刻度"
            stateDescription = scale.reading
            progressBarRangeInfo = ProgressBarRangeInfo(scale.index.toFloat(),0f..scale.labels.lastIndex.toFloat(),
                (scale.labels.size-2).coerceAtLeast(0))
            setProgress { scale.set(it.roundToInt().coerceIn(scale.labels.indices)); true }
        }.draggable(drag,Orientation.Horizontal,onDragStarted={ pending=latest.index.toFloat() })
            .pointerInput(key,step) {
                detectTapGestures { tap ->
                    latest.set((latest.index + ((tap.x-size.width/2)/step).roundToInt()).coerceIn(latest.labels.indices))
                }
            }) {
            for(i in scale.labels.indices) {
                val x = center.x+(i-scale.index)*step
                if (x<0 || x>size.width) continue
                val half = when { i==scale.index -> 14.dp; i%5==0 -> 9.dp; else -> 5.dp }.toPx()
                drawLine(if(i==scale.index) gold else Color.White.copy(if(i%5==0) .9f else .48f),
                    Offset(x,center.y-half),Offset(x,center.y+half),if(i==scale.index) 2.dp.toPx() else 1.dp.toPx())
            }
        }
        Press("使用当前刻度",Modifier.widthIn(min=68.dp).padding(horizontal=5.dp),
            action={scale.set(scale.index)}) {
            Text(scale.reading,fontSize=13.sp,color=gold,fontWeight=FontWeight.SemiBold,maxLines=1)
        }
    }
}

@Composable internal fun ProStrip(rig: CameraRig, zoom: CameraZoom, depth: SimulatedDepth?,
    reason: String?, changeDepth: (SimulatedDepth?)->Unit, compare: Boolean, toggleCompare: ()->Unit,
    status: String, limits: SensorLimits = rig.pro.limits, values: SensorValues = rig.pro.values,
    change: (SensorValues)->Unit = rig.pro::change) {
    val scope = rememberCoroutineScope()
    var active by remember(limits) { mutableStateOf<Parameter?>(null) }
    BackHandler(active!=null) { active=null }
    val p = rig.pro
    val observed = p.observed
    val options = remember(limits,values,observed,rig.ev,rig.limits,depth,change,changeDepth) {
        val excluded = if (limits.variable()) Parameter.DEPTH else Parameter.IRIS
        Parameter.entries.filter { it!=excluded }
            .associateWith { scaleFor(it,limits,values,observed,rig,depth,change,changeDepth) }
    }
    val current = options[active]
    val key = active
    Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally) {
        val note = when {
            p.mismatch.isNotBlank() -> "实测偏差 · "+p.mismatch
            p.status.isNotBlank() && p.status!="参数已提交" -> p.status
            key==Parameter.DEPTH || depth!=null -> reason ?: if (depth==null) "模拟光圈 · 点刻度启用" else status
            else -> ""
        }
        if (note.isNotBlank()) Text(note,Modifier.background(Color(0xbe000000),CircleShape)
            .horizontalScroll(rememberScrollState()).padding(10.dp,3.dp),color=Color.White,fontSize=12.sp,maxLines=1)
        val compact = LocalConfiguration.current.screenWidthDp < 350
        val reset = { p.reset(); changeDepth(null); active=null }
        val bounds = zoom.range
        if (compact || bounds!=null && zoom.available) {
            Row(Modifier.horizontalScroll(rememberScrollState()).background(Color(0xbb101012),CircleShape),
                verticalAlignment=Alignment.CenterVertically) {
                if(compact) Press("恢复自动",action=reset) { Glyph(Mark.UNDO,Color.White,19.dp) }
                val ratios = bounds?.presets.orEmpty().takeIf { zoom.available }.orEmpty()
                val selected = ratios.minByOrNull { abs(it-zoom.ratio) }
                ratios.forEach { stop ->
                    val on = stop==selected
                    Press("切换到 ${stop.zoomLabel()} 倍",selected=on,action={zoom.switchTo(scope,stop)}) {
                        Text(if(on) zoom.ratio.zoomLabel()+"×" else stop.zoomLabel(),
                            color=if(on) gold else Color.White,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                    }
                }
                if (depth!=null) Press("对比景深",selected=compare,action=toggleCompare) {
                    Glyph(Mark.EYE,if(compare) gold else Color.White)
                }
            }
        } else if (depth!=null) Press("对比景深",selected=compare,action=toggleCompare) { Glyph(Mark.EYE, gold) }
        // Only parameter changes should replace a dial. Values and callbacks change during a drag.
        val animateDial = LocalMotionEnabled.current
        AnimatedContent(targetState = key?.takeIf { current != null && (it != Parameter.DEPTH || reason == null) },
            transitionSpec = {
                fadeIn(if (animateDial) tween(150) else snap()) togetherWith
                    fadeOut(if (animateDial) tween(90) else snap())
            },
            contentAlignment=Alignment.Center,label="pro dial") { parameter ->
            if (parameter != null) options[parameter]?.let { Dial(parameter,it) }
        }
        val density = LocalDensity.current
        val cell = with(density) { maxOf(48.dp,46.sp.toDp()) }
        Row(Modifier.fillMaxWidth().background(Color(0xef0b0b0e)).horizontalScroll(rememberScrollState()),
            horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
            if (!compact) Press("恢复自动",action=reset) { Glyph(Mark.UNDO,Color.White,19.dp) }
            for ((option,scale) in options) {
                val selected = key==option
                val motion = LocalMotionEnabled.current
                val mark by animateDpAsState(if (selected) 16.dp else 0.dp,
                    if (motion) Motion.size else snap(),label="pro mark")
                val name = if (option==Parameter.FOCUS && values.focus==null) "AF" else option.title
                val value = when {
                    scale==null -> "—"
                    option==Parameter.DEPTH && depth==null -> "关"
                    !scale.auto || option==Parameter.EV -> scale.reading
                    option==Parameter.ISO -> p.observed.iso?.let { "A$it" } ?: "Auto"
                    option==Parameter.TIME -> p.observed.ns?.let { "A"+exposureTimeLabel(it).removeSuffix(" s") } ?: "Auto"
                    else -> "Auto"
                }
                Press("专业参数 "+option.title,Modifier.widthIn(min=cell).padding(horizontal=1.dp),
                    enabled=scale!=null,selected=selected,round=false,action={active=if(selected) null else option}) {
                    Column(Modifier.padding(horizontal=3.dp,vertical=6.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        Text(name,color=if(selected) gold else Color(0xffbdbdc2),fontSize=11.sp,maxLines=1)
                        Text(value,color=if(selected || scale?.auto==false) gold else Color.White,fontSize=13.sp,
                            fontWeight=FontWeight.SemiBold,maxLines=1)
                    }
                    Box(Modifier.align(Alignment.BottomCenter).width(mark).height(2.dp).background(gold,CircleShape))
                }
            }
        }
    }
}

@Composable internal fun ProTools(rig: CameraRig, spec: PhotoSpec, unlocked: Boolean, tray: Boolean,
    format: ()->Unit, more: ()->Unit) {
    SymbolButton(Mark.FLASH,"闪光灯 · ${rig.flash.label}",rig.flash!=FlashChoice.OFF,
        enabled=unlocked && rig.limits.hasFlash && rig.pro.values.iso==null) {
        rig.chooseFlash(if (rig.flash==FlashChoice.OFF) FlashChoice.ON else FlashChoice.OFF)
    }
    val screen=LocalConfiguration.current
    if (screen.orientation!=android.content.res.Configuration.ORIENTATION_LANDSCAPE)
        Spacer(Modifier.width((screen.screenWidthDp.dp-180.dp).coerceAtLeast(0.dp)))
    val name = when {spec.hdr -> "HDR"; spec.raw -> "RAW+"; else -> "JPG"}
    Press("格式与镜头",enabled=unlocked,selected=tray,action=format) {
        Text(name,color=if(tray) gold else Color.White,fontSize=13.sp,fontWeight=FontWeight.SemiBold)
    }
    SymbolButton(if(tray) Mark.CLOSE else Mark.SETTINGS,if(tray) "收起专业相机" else "更多",
        enabled=unlocked,action=if(tray) format else more)
}
