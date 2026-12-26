package com.frameguide

import kotlin.math.*

data class Joint(val x:Float,val y:Float,val confidence:Float=1f)
val links = listOf(11 to 12,11 to 13,13 to 15,12 to 14,14 to 16,11 to 23,12 to 24,23 to 24,23 to 25,25 to 27,24 to 26,26 to 28,27 to 31,28 to 32)

/**
 * 参考图（fit 策略）关键点 → 预览归一化坐标，再叠加用户的镜像 / 缩放 / 平移。
 * 几何核心已迁到 [PreviewTransform]（FG-101），这里只保留参考图这一层的参数语义。
 */
fun project(p:Joint,ratio:Float,mirror:Boolean,scale:Float,dx:Float,dy:Float):Joint {
    val fit=PreviewTransform(
        imageWidth=maxOf(1,(ratio*1000f).roundToInt()),imageHeight=1000,
        viewWidth=1000,viewHeight=1000,mirror=mirror,mode=FitMode.FIT
    )
    val q=fit.toView(NormPoint(p.x,p.y))
    return p.copy(x=.5f+dx+(q.x-.5f)*scale,y=.5f+dy+(q.y-.5f)*scale)
}

fun hint(target:List<Joint>,actual:List<Joint>):String {
    if(actual.isEmpty()) return "请让人物进入画面"
    val nose=actual[0]
    if(target.isEmpty()) return when {
        nose.confidence<.6f -> "请让面部进入画面"
        nose.y<.08f -> "镜头稍向上抬，留出头顶空间"
        abs(nose.x-.33f)<.05f || abs(nose.x-.67f)<.05f -> "已靠近三分线"
        nose.x<.5f -> "让面部靠近左侧三分线"
        else -> "让面部靠近右侧三分线"
    }
    val labels=mapOf(0 to "头部",15 to "画面中的手腕",16 to "画面中的手腕",27 to "脚踝",28 to "脚踝")
    val visible=labels.keys.filter{min(target[it].confidence,actual[it].confidence)>.6f}
    if(visible.size<3) return "请露出更多关节"
    val i=visible.maxBy{hypot(target[it].x-actual[it].x,target[it].y-actual[it].y)}
    val x=target[i].x-actual[i].x
    val y=target[i].y-actual[i].y
    if(hypot(x,y)<.065f) return "可见关键点已对齐"
    val dir=if(abs(x)>abs(y)) { if(x>0) "向右" else "向左" } else if(y>0) "向下" else "向上"
    return "${labels[i]} · $dir 微调"
}
