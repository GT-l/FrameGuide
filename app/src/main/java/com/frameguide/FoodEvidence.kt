package com.frameguide

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.imageclassifier.ImageClassifier
import kotlin.math.abs

/** Confidence alone cannot identify a diner. Only explicit food classes qualify. */
internal class FoodEvidence {
    private var last = ""
    private var timestamp = -5000L
    var active = false
        private set
    fun record(label: String, score: Float, runnerUp: Float, now: Long): Boolean {
        val food = label in foods && score in .82f..1f && runnerUp in 0f.. .12f
        active = food && label == last && now-timestamp in 900..3000
        last = if (food) label else ""
        timestamp = now
        return active
    }
    companion object {
        private val foods = setOf("guacamole","consomme","hot pot","trifle","ice cream","French loaf",
            "bagel","pretzel","cheeseburger","hotdog","mashed potato","broccoli","cauliflower",
            "strawberry","pineapple","banana","pomegranate","carbonara","meat loaf","pizza","potpie","burrito")
    }
}

/** Owned by the serial analysis executor. Never queues frames or retains the full camera image. */
internal class FoodProbe(private val app: Context) {
    private var model: ImageClassifier? = null
    private var next = 0L
    private var failed = false
    private var votes = FoodEvidence()
    private var previous: IntArray? = null
    private var request: SceneRequest? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun check(bitmap: Bitmap, q: SceneRequest, now: Long, cool: Boolean): Boolean {
        if (!cool || failed || !q.autoFood || q.food || q.front) {
            clear()
            return false
        }
        val box = q.frame.box(bitmap.width,bitmap.height)
        val pixels = IntArray(16) { i ->
            bitmap.getPixel(box.x + box.width*(2*(i%4)+1)/8,box.y + box.height*(2*(i/4)+1)/8)
        }
        val old = previous
        if (request !== q || old == null || pixels.indices.count {
                abs((pixels[it] shr 8 and 255)-(old[it] shr 8 and 255)) > 42
            } >= 6) {
            votes = FoodEvidence()
            request = q
        }
        if (now < next) return votes.active
        previous = pixels
        next = now + 1250
        return try {
            val classifier = model ?: ImageClassifier.createFromOptions(app,
                ImageClassifier.ImageClassifierOptions.builder().setBaseOptions(
                    BaseOptions.builder().setModelAssetPath("food.task").build()
                ).setMaxResults(2).build()).also { model = it }
            val side = minOf(box.width,box.height)
            val x = box.x+(box.width-side)/2
            val y = box.y+(box.height-side)/2
            val square = Bitmap.createBitmap(224,224,Bitmap.Config.ARGB_8888)
            try {
                Canvas(square).drawBitmap(bitmap,Rect(x,y,x+side,y+side),Rect(0,0,224,224),paint)
                val input = BitmapImageBuilder(square).build()
                val top = try {
                    classifier.classify(input).classificationResult().classifications().first().categories()
                } finally { input.close() }
                if (SystemClock.elapsedRealtime()-now > 80) next = now+2500
                votes.record(top.first().categoryName(),top.first().score(),top.getOrNull(1)?.score() ?: 1f,now)
            } finally { if (!square.isRecycled) square.recycle() }
        } catch (e: Throwable) {
            e.checkRecoverable()
            failed = true
            clear()
            false
        }
    }

    fun clear() {
        if (request == null && model == null) return
        request = null
        previous = null
        votes = FoodEvidence()
        runCatching { model?.close() }
        model = null
    }
}
