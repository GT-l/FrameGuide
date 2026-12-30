package com.frameguide

import android.graphics.Bitmap
import kotlin.math.*

internal data class SceneRequest(val frame: FrameGeometry, val grid: Framing, val food: Boolean,
    val front: Boolean, val zoom: Float, val maxZoom: Float)

/** 32 x 24 samples in the output crop. No object class or optical zoom inferred from contrast. */
internal class LandscapeCoach {
    private var last: SceneRequest? = null
    private var previous = ""
    private var count = 0
    private var displayed = ""
    private var changed = -3000L

    fun observe(image: Bitmap, request: SceneRequest, now: Long): String {
        val box = request.frame.box(image.width,image.height)
        val pixels = IntArray(768) { i ->
            val x = box.x + ((i%32 + .5f)*box.width/32).toInt()
            image.getPixel(if (request.front) image.width-1-x else x,box.y + ((i/32+.5f)*box.height/24).toInt())
        }
        return stable(request,suggest(pixels,request),now)
    }

    fun stable(request: SceneRequest, value: String, now: Long): String {
        if (last != request) {
            last = request
            previous = ""
            count = 0
            displayed = ""
            changed = now-3000
        }
        count = if (value == previous) count+1 else 1
        previous = value
        if (value.isEmpty() || value != displayed && count >= 4 && now-changed >= 2500) {
            if (displayed != value) changed = now
            displayed = value
        }
        return displayed
    }

    fun suggest(pixels: IntArray, q: SceneRequest): String {
        val y = IntArray(768)
        var clipped = 0
        var warm = 0
        for (i in y.indices) {
            val r = pixels[i] shr 16 and 255
            val g = pixels[i] shr 8 and 255
            val b = pixels[i] and 255
            y[i] = (r*3+g*6+b)/10
            if (y[i] >= 248) clipped++
            if (r-b > 70) warm++
        }
        if (y.max()-y.min() < 42) return ""
        if (clipped > 150) return if (q.food) "避开直射光，试试窗边侧光" else "亮部过曝，试着降低 EV"
        if (q.food && warm > 520) return "画面偏暖，试试自然光下的白平衡"
        val rows = IntArray(24)
        var total = 0
        var border = 0
        var center = 0
        var sx = 0
        var sy = 0
        val edges = IntArray(24)
        val left = IntArray(24)
        val right = IntArray(24)
        for (j in 1..22) for (i in 1..30) {
            val k = j*32+i
            val dy = abs(y[k]-y[k-32])
            val dx = abs(y[k]-y[k-1])
            if (dy > 32 && dx < 15) rows[j]++
            if (max(dx,dy) < 38) continue
            if (dx > 36 && i < 16) left[j] = i
            if (dx > 36 && i > 16 && right[j] == 0) right[j] = i
            edges[j]++
            total++
            sx += i
            sy += j
            if (i <= 3 || i >= 28 || j <= 2 || j >= 21) border++
            if (i in 11..20 && j in 8..15) center++
        }
        if (total < 18) return ""
        val x = sx.toFloat()/total/31
        val h = sy.toFloat()/total/23
        if (q.food) return when {
            border > total*.45 -> "稍微退后，给盘边留白"
            border > 55 -> "换个角度，避开杂乱背景"
            center > 32 -> "试试 45° 侧光，突出食物纹理"
            center > total*.68 && q.zoom <= 1.1f && q.maxZoom >= 1.5f -> "试试 1.5× 变焦，靠太近失焦时先后退"
            center >= 15 && abs(x-.5)<.1 -> "试试正上方俯拍，让盘面更完整"
            else -> ""
        }
        val horizon = rows.indices.maxBy { rows[it] }
        val guide = when (q.grid) {
            Framing.THIRD -> 1f/3
            Framing.GOLDEN -> .382f
            Framing.CENTER -> .5f
            else -> null
        }
        if (guide != null && rows[horizon] >= 22 && rows.count { it >= 16 } == 1) {
            val target = if (horizon <= 12) guide else 1-guide
            val delta = horizon/23f-target
            if (abs(delta) > .09) return if (delta > 0) "略向下取景，让水平边缘靠近参考线" else "略抬高镜头，让水平边缘靠近参考线"
        }
        val converging = (12..22).filter { left[it]>0 && right[it]>0 && edges[it]<=6 }
        if (converging.size >= 8 && converging.zipWithNext().count { (a,b) ->
            left[b] <= left[a] && right[b] >= right[a]
        } >= 7 && left[converging.first()]-left[converging.last()] >= 4 &&
            right[converging.last()]-right[converging.first()] >= 4) return "沿两侧线条的汇聚方向取景"
        if (center > total*.75 && q.zoom <= 1.1 && q.maxZoom >= 2f) return "主体集中在中央，试试 2× 变焦（可能数码裁切）"
        if (guide != null && border < total*.15 && h in .25f.. .75f && total in 24..90) {
            if (x < guide-.13f) return "镜头稍向左，让主体靠近参考线"
            if (x > 1-guide+.13f) return "镜头稍向右，让主体靠近参考线"
        }
        return ""
    }
}
