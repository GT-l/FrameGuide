package com.frameguide

import android.graphics.*
import kotlin.math.*

internal val stops = listOf(1.4f,1.8f,2f,2.8f,4f,5.6f,8f,11f,16f)
internal data class SimulatedDepth(val f: Float, val x: Float = .5f, val y: Float = .5f) {
    init { require(f in stops && x in 0f..1f && y in 0f..1f) }
    fun raw(exif: Int): SimulatedDepth {
        val swap = exif in 5..8
        val u = if (swap) y else x
        val v = if (swap) x else y
        return copy(x = if (exif in listOf(2,3,7,8)) 1-u else u,
            y = if (exif in listOf(3,4,6,7)) 1-v else v)
    }
}

internal data class DepthRequest(val depth: SimulatedDepth, val frame: FrameGeometry, val grade: Grade?, val zoom: Float = 1f)
internal data class DepthFrame(val request: DepthRequest, val layer: Bitmap?)

/** A conservative connected subject estimate. Blur only normalized background samples.
 * Work buffers are bounded by the analysis grid, independent of capture resolution. */
internal object Defocus {
    // Owned by a single analysis executor. Captures use independent storage.
    class Scratch {
        private var buffers = emptyArray<IntArray>()
        private var mask = BooleanArray(0)
        fun prepare(n: Int) {
            if (mask.size != n) {
                buffers = Array(5) { IntArray(n) }
                mask = BooleanArray(n)
            }
        }
        fun mask() = mask.apply { fill(false) }
        operator fun get(index: Int) = buffers[index]
    }

    fun layer(image: Bitmap, request: DepthRequest, work: Scratch = Scratch()): Bitmap? {
        val b = request.frame.box(image.width,image.height)
        if (min(b.width,b.height)<16) return null
        val scale = min(1f,256f/max(b.width,b.height))
        val w = (b.width*scale).roundToInt().coerceAtLeast(1)
        val h = (b.height*scale).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        try {
            Canvas(scaled).drawBitmap(image,Rect(b.x,b.y,b.x+b.width,b.y+b.height),
                Rect(0,0,w,h),Paint(Paint.FILTER_BITMAP_FLAG))
            work.prepare(w*h)
            val data = work[0]
            scaled.getPixels(data,0,w,0,0,w,h)
            request.grade?.takeIf { it.active }?.let { ExportColors(it.lut,it.strength,it.tone).map(data,data.size) }
            if (render(data,w,h,request.depth,work)) {
                scaled.setPixels(data,0,w,0,0,w,h)
                return scaled
            }
        } catch (error: Throwable) {
            scaled.recycle()
            throw error
        }
        scaled.recycle()
        return null
    }

    private fun distance(a: Int,b: Int) = abs((a shr 16 and 255)-(b shr 16 and 255))+
        abs((a shr 8 and 255)-(b shr 8 and 255))+abs((a and 255)-(b and 255))

    fun render(p: IntArray,w: Int,h: Int,d: SimulatedDepth,work: Scratch = Scratch()): Boolean {
        if (min(w,h)<16) return false
        val n = w*h
        val start = (d.y*(h-1)).roundToInt()*w+(d.x*(w-1)).roundToInt()
        work.prepare(n)
        val subject = work.mask()
        val queue = work[1]
        subject[start] = true
        queue[0] = start
        var count = 1
        var cursor = 0
        var border = 0
        var edges = 0
        var strong = 0
        fun visit(a: Int,b: Int) {
            if (subject[b]) return
            val gap = distance(p[a],p[b])
            if (gap > 78 || distance(p[start],p[b]) > 175) {
                edges++
                if (gap > 94) strong++
            } else {
                subject[b] = true
                queue[count++] = b
            }
        }
        while (cursor < count) {
            val i = queue[cursor++]
            val x = i%w
            if (x==0 || x==w-1 || i<w || i>=n-w) border++
            if (x>0) visit(i,i-1)
            if (x<w-1) visit(i,i+1)
            if (i>=w) visit(i,i-w)
            if (i<n-w) visit(i,i+w)
        }
        if (count !in n/40..n*3/4 || border>(w+h)/3 || strong<min(w,h)/3 || strong*3<edges) return false
        val radius = (min(w,h)*.058f*1.4f/d.f).roundToInt().coerceAtLeast(1)
        val tmp = work[2]
        val channel = work[3]
        val weights = work[4]
        // Separable sliding window with foreground excluded, feathered at the matte edge.
        fun blur(shift: Int, result: IntArray) {
            fun sample(i: Int) = if (subject[i]) 0 else if (shift<0) 1 else (p[i] shr shift and 255)
            for (y in 0 until h) {
                val row = y*w
                var sum = 0
                for (x in -radius until w) {
                    if (x+radius<w) sum+=sample(row+x+radius)
                    if (x>radius) sum-=sample(row+x-radius-1)
                    if (x>=0) tmp[row+x]=sum
                }
            }
            for (x in 0 until w) {
                var sum = 0
                for (y in -radius until h) {
                    if (y+radius<h) sum+=tmp[(y+radius)*w+x]
                    if (y>radius) sum-=tmp[(y-radius-1)*w+x]
                    if (y>=0) result[y*w+x]=sum
                }
            }
        }
        blur(-1,weights)
        val result = queue.apply { fill(0) }
        for (shift in intArrayOf(16,8,0)) {
            blur(shift,channel)
            for (i in 0 until n) if (weights[i]>0 && !subject[i])
                result[i] = result[i] or ((channel[i]/weights[i]) shl shift)
        }
        val opacity = (255f*(1.4f/d.f).pow(.56f)).roundToInt()
        for (i in 0 until n) {
            if (subject[i] || weights[i]==0) { p[i]=0; continue }
            var alpha = opacity
            if ((i>=w && subject[i-w]) || (i<n-w && subject[i+w]) ||
                (i%w>0 && subject[i-1]) || (i%w<w-1 && subject[i+1])) alpha/=3
            p[i] = result[i] or (alpha shl 24)
        }
        return true
    }
}
