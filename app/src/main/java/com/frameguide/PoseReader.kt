package com.frameguide

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker

class PoseReader(private val context:Context) {
    private val model=lazy {
        val base=BaseOptions.builder().setModelAssetPath("pose.task").build()
        PoseLandmarker.createFromOptions(context,PoseLandmarker.PoseLandmarkerOptions.builder().setBaseOptions(base).build())
    }
    @Synchronized fun read(bitmap:Bitmap):List<Joint> {
        val input=BitmapImageBuilder(bitmap).build()
        return try {
            model.value.detect(input).landmarks().firstOrNull()?.map {
                Joint(it.x(),it.y(),it.visibility().orElse(0f))
            }.orEmpty()
        } finally { input.close() }
    }
    @Synchronized fun close() { if(model.isInitialized()) model.value.close() }
}
