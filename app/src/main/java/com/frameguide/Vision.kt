package com.frameguide

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.calib3d.Calib3d
import org.opencv.core.*
import org.opencv.features2d.DescriptorMatcher
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc
import kotlin.math.*

private val visionReady by lazy { runCatching { OpenCVLoader.initLocal() }.getOrDefault(false) }

internal fun extractContour(width: Int, height: Int, pixels: ByteArray): List<Joint> {
    if (!visionReady) return emptyList()
    val binary = Mat(height, width, CvType.CV_8UC1)
    val hierarchy = Mat()
    val paths = mutableListOf<MatOfPoint>()
    val curve = MatOfPoint2f()
    val approx = MatOfPoint2f()
    try {
        binary.put(0, 0, pixels)
        Imgproc.findContours(binary, paths, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        val outer = paths.maxByOrNull { Imgproc.contourArea(it) } ?: return emptyList()
        if (Imgproc.contourArea(outer) < width * height * .005) return emptyList()
        curve.fromArray(*outer.toArray())
        Imgproc.approxPolyDP(curve, approx, max(width, height) * .002, true)
        return approx.toArray().map { Joint(it.x.toFloat()/width, it.y.toFloat()/height) }
            .takeIf { it.size in 3..2048 }.orEmpty()
    } finally {
        paths.forEach { it.release() }
        listOf(binary, hierarchy, curve, approx).forEach { it.release() }
    }
}

internal data class Alignment(val ghost: Bitmap?, val label: String, val corners: List<Joint> = emptyList(),
    val matched: Boolean = false)

// 生命周期限定为一次相机绑定。仅在分析线程访问 Mat，不写入相册或模板库。
internal class SceneTracker(private val mirror: Boolean, private val geometry: FrameGeometry = FrameGeometry()) {
    private var ghost: Bitmap? = null
    private var reference: Array<KeyPoint>? = null
    private var descriptors: Mat? = null
    private val orb by lazy { ORB.create(500) }
    private val matcher by lazy { DescriptorMatcher.create(DescriptorMatcher.BRUTEFORCE_HAMMING) }
    private fun fallback() = Alignment(ghost, "特征不足 · 请按透明图对齐或重新锁定")

    // 背景对齐失败只回退提示，绝不向上抛出中断实时姿势分析。
    fun analyze(image: Bitmap, pose: List<Joint>): Alignment {
        return try {
            if (ghost == null && pose.isNotEmpty()) return Alignment(null, "请让人物离开画面再锁定")
            val b = geometry.rawBox(image.width, image.height, if (mirror) 2 else 1)
            val region = Bitmap.createBitmap(image, b.x, b.y, b.width, b.height)
            try {
                if (ghost == null) ghost = region.copy(Bitmap.Config.ARGB_8888, false)
                if (!visionReady) fallback() else compare(region)
            } finally {
                if (region !== image) region.recycle()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            fallback()
        }
    }

    private fun compare(image: Bitmap): Alignment {
        val w = image.width
        val h = image.height
        val gray = Mat()
        val mask = Mat()
        val points = MatOfKeyPoint()
        val desc = Mat()
        val matches = mutableListOf<MatOfDMatch>()
        val from = MatOfPoint2f()
        val to = MatOfPoint2f()
        val inliers = Mat()
        var transform: Mat? = null
        try {
            Utils.bitmapToMat(image, gray)
            Imgproc.cvtColor(gray, gray, Imgproc.COLOR_RGBA2GRAY)
            orb.detectAndCompute(gray, mask, points, desc)
            val keys = points.toArray()
            if (reference == null) {
                reference = keys
                descriptors = desc.clone()
            }
            val original = checkNotNull(reference)
            if (original.size < 25 || keys.size < 25) return fallback()
            matcher.knnMatch(descriptors, desc, matches, 2)
            val good = matches.mapNotNull {
                val pair = it.toArray()
                if (pair.size == 2 && pair[0].distance < .72f * pair[1].distance) pair[0] else null
            }.distinctBy { it.trainIdx }
            if (good.size < 16) return fallback()
            val src = good.map { original[it.queryIdx].pt }
            from.fromList(src)
            to.fromList(good.map { keys[it.trainIdx].pt })
            val affine = Calib3d.estimateAffinePartial2D(from, to, inliers, Calib3d.RANSAC, 3.0)
            transform = affine
            if (affine.empty()) return fallback()
            val reliable = src.filterIndexed { i, _ -> inliers.get(i, 0)[0] > 0 }
            if (reliable.size < max(12.0, good.size * .55) ||
                reliable.maxOf { it.x } - reliable.minOf { it.x } < w*.25 ||
                reliable.maxOf { it.y } - reliable.minOf { it.y } < h*.25) return fallback()
            val a = DoubleArray(6)
            affine.get(0, 0, a)
            fun map(x: Double, y: Double): Joint {
                val u = ((a[0]*x*w + a[1]*y*h + a[2])/w).toFloat()
                val v = ((a[3]*x*w + a[4]*y*h + a[5])/h).toFloat()
                return Joint(if (mirror) 1f-u else u, v)
            }
            val scale = hypot(a[0], a[3])
            if (scale !in .65..1.5) return fallback()
            val center = map(.5, .5)
            val instruction = when {
                abs(center.x-.5) > .035 -> if (center.x > .5) "向右转动取景" else "向左转动取景"
                abs(center.y-.5) > .035 -> if (center.y > .5) "向下转动取景" else "向上转动取景"
                abs(scale-1) > .05 -> if (scale > 1) "后退一点" else "靠近一点"
                abs(atan2(a[3], a[0])) > .04 -> "沿虚线调整倾斜"
                else -> null
            }
            return Alignment(ghost, instruction ?: "背景已对齐",
                listOf(map(0.0,0.0), map(1.0,0.0), map(1.0,1.0), map(0.0,1.0)), instruction == null)
        } finally {
            transform?.release()
            matches.forEach { it.release() }
            listOf(gray, mask, points, desc, from, to, inliers).forEach { it.release() }
        }
    }

    fun close() {
        descriptors?.release()
        ghost = null
    }
}
