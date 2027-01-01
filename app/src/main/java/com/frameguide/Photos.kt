package com.frameguide

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import android.provider.MediaStore.Images.Media
import androidx.exifinterface.media.ExifInterface
import java.io.File

internal fun normalizeExif(photo: File): Int {
    val exif = ExifInterface(photo)
    val value = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
    if (value in 1..8) return value
    exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
    exif.saveAttributes()
    return ExifInterface.ORIENTATION_NORMAL
}

/** 仅解码目标区域。保持 JPEG 像素方向，避免再分配完整的旋转副本。 */
@Suppress("DEPRECATION")
private fun cropPhoto(source: File, dest: Lazy<File>, exif: ExifInterface, geometry: FrameGeometry, orientation: Int, grade: Grade? = null, depth: SimulatedDepth? = null, timing: CaptureTiming? = null, skipped: ()->Unit = {}): Boolean {
    // EXIF only selects the cheaper probe. Actual JPEG dimensions decide every crop.
    fun full(w: Int,h: Int) = geometry.rawBox(w,h,orientation).let { it.width == w && it.height == h }
    val w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH,0)
    val h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH,0)
    val likelyCrop = w > 0 && h > 0 && !full(w,h)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    if (!likelyCrop) BitmapFactory.decodeFile(source.absolutePath,bounds)
    val decoder = if (!likelyCrop && full(bounds.outWidth,bounds.outHeight)) null
        else checkNotNull(BitmapRegionDecoder.newInstance(source.absolutePath,false))
    try {
        val width = decoder?.width ?: bounds.outWidth
        val height = decoder?.height ?: bounds.outHeight
        val b = geometry.rawBox(width,height,orientation)
        if (b.width == width && b.height == height && grade == null && depth == null) return false
        val rect = Rect(b.x,b.y,b.x+b.width,b.y+b.height)
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = grade != null || depth != null
            if (grade != null) inPreferredColorSpace = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
        }
        val region = checkNotNull(if (decoder == null) BitmapFactory.decodeFile(source.absolutePath, options)
            else decoder.decodeRegion(rect, options))
        timing?.decoded()
        try {
            val image = if (grade == null) region else applyGrade(region, grade)
            try {
                if (depth != null) {
                    val layer = Defocus.layer(image,DepthRequest(depth.raw(orientation),FrameGeometry(),null))
                    if (layer == null) skipped()
                    else try {
                        android.graphics.Canvas(image).drawBitmap(layer,null,Rect(0,0,image.width,image.height),
                            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                    } finally { layer.recycle() }
                }
                timing?.rendered()
                dest.value.outputStream().buffered(128*1024).use { check(image.compress(Bitmap.CompressFormat.JPEG, 96, it)) }
            } finally { if (image !== region) image.recycle() }
        } finally { region.recycle() }
        ExifInterface(dest.value).apply {
            for (tag in listOf(ExifInterface.TAG_DATETIME,ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,ExifInterface.TAG_EXPOSURE_TIME,ExifInterface.TAG_F_NUMBER,
                ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,ExifInterface.TAG_FOCAL_LENGTH,
                ExifInterface.TAG_MAKE,ExifInterface.TAG_MODEL)) {
                exif.getAttribute(tag)?.let { setAttribute(tag,it) }
            }
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
        timing?.encoded()
        return true
    } finally { decoder?.recycle() }
}

internal fun <T> withPhotos(photo: File, shot: Shot, skipped: ()->Unit = {}, timing: CaptureTiming? = null, use: (List<File>) -> T): T {
    val grade = shot.grade?.takeIf { it.active }
    if (shot.output == PhotoOutput.ORIGINAL || (shot.geometry.aspect == null && grade == null && shot.depth == null)) return use(listOf(photo))
    // Resolve missing orientation for the derivative without modifying the source JPEG.
    val exif = ExifInterface(photo)
    val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,1)
        .takeIf { it in 1..8 } ?: ExifInterface.ORIENTATION_NORMAL
    val dest = lazy(LazyThreadSafetyMode.NONE) { File.createTempFile(StagedJpeg.cropPrefix, ".jpg", photo.parentFile) }
    try {
        val cropped = try {
            cropPhoto(photo, dest, exif, shot.geometry, orientation, grade, shot.depth, timing, skipped)
        } catch (oom: OutOfMemoryError) {
            throw IllegalStateException("照片过大，请改为仅保存原图", oom)
        }
        return use(when {
            !cropped -> listOf(photo)
            shot.output == PhotoOutput.BOTH -> listOf(photo, dest.value)
            else -> listOf(dest.value)
        })
    } finally { if (dest.isInitialized()) dest.value.delete() }
}

internal fun publishPhoto(resolver: ContentResolver, photo: File, shot: Shot, live: File? = null, stamp: Long = System.currentTimeMillis(),
                          skipped: ()->Unit = {}, timing: CaptureTiming? = null, onPublished: (Uri) -> Unit = {}): Int =
    withPhotos(photo, shot, skipped, timing) { files ->
        timing?.writing()
        val pending = mutableListOf<Uri>()
        try {
            // 相册按入库顺序倒排时，优先展示带视频段的原件。
            val ordered = if (live != null) files.sortedBy { it == photo } else files
            for (file in ordered.map { if (live != null && it == photo) live else it }) {
                val name = when {
                    file === live -> MotionPhoto.displayName(stamp)
                    file == photo -> "FrameGuide_${stamp}_original.jpg"
                    else -> "FrameGuide_${stamp}_crop.jpg"
                }
                val values = ContentValues().apply {
                    put(Media.DISPLAY_NAME, name)
                    put(Media.MIME_TYPE, "image/jpeg")
                    put(Media.RELATIVE_PATH, "Pictures/FrameGuide")
                    put(Media.DATE_TAKEN, stamp)
                    put(Media.IS_PENDING, 1)
                }
                val uri = checkNotNull(resolver.insert(Media.EXTERNAL_CONTENT_URI, values))
                pending.add(uri)
                checkNotNull(resolver.openOutputStream(uri)).use { out ->
                    file.inputStream().use { check(it.copyTo(out,128*1024) == file.length() && file.length() > 0) }
                }
            }
            val done = ContentValues().apply { put(Media.IS_PENDING, 0) }
            for (uri in pending) check(resolver.update(uri, done, null, null) == 1)
            // Last is the graded/cropped copy, or MP.jpg when a live photo was published.
            // A UI notification failure must never roll back committed media.
            try { onPublished(pending.last()) } catch (_: Exception) { }
            pending.size
        } catch (e: Throwable) {
            for (uri in pending) runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

/**
 * Motion Photo 是一种 JPEG+MP4 标准容器，但 Android 并没有保证所有原厂相册都能识别。
 * 仅在明确开启另存短片时发布配套标准 MP4（同名、同时间），在任何普通视频相册中都可查看实况片段。
 * 视频发布失败不得删除已保存照片。
 */
internal fun publishLiveVideo(resolver: ContentResolver, video: File, stamp: Long): Boolean {
    if (!MotionPhoto.isCompleteMp4(video)) return false
    val values = ContentValues().apply {
        put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, MotionPhoto.videoName(stamp))
        put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(android.provider.MediaStore.Video.Media.RELATIVE_PATH, "Movies/FrameGuide/Live")
        put(android.provider.MediaStore.Video.Media.DATE_TAKEN, stamp)
        put(android.provider.MediaStore.Video.Media.IS_PENDING, 1)
    }
    val uri = runCatching {
        resolver.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
    }.getOrNull() ?: return false
    return try {
        checkNotNull(resolver.openOutputStream(uri)).use { out ->
            video.inputStream().use { check(it.copyTo(out) == video.length()) }
        }
        check(resolver.update(uri, ContentValues().apply {
            put(android.provider.MediaStore.Video.Media.IS_PENDING, 0)
        }, null, null) == 1)
        true
    } catch (_: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        false
    }
}

/** DNG 单独落盘到同一个相册目录，失败时清掉半成品。 */
internal fun publishRaw(resolver: ContentResolver, raw: File): Boolean {
    if (raw.length() <= 0) return false
    val values = ContentValues().apply {
        put(Media.DISPLAY_NAME, "FrameGuide_${System.currentTimeMillis()}_raw.dng")
        put(Media.MIME_TYPE, "image/x-adobe-dng")
        put(Media.RELATIVE_PATH, "Pictures/FrameGuide")
        put(Media.IS_PENDING, 1)
    }
    val uri = runCatching { resolver.insert(Media.EXTERNAL_CONTENT_URI, values) }.getOrNull() ?: return false
    return try {
        checkNotNull(resolver.openOutputStream(uri)).use { out -> raw.inputStream().use { check(it.copyTo(out) == raw.length()) } }
        check(resolver.update(uri, ContentValues().apply { put(Media.IS_PENDING, 0) }, null, null) == 1)
        true
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        false
    }
}

/**
 * 返回调色后的位图。GPU 可用时返回新的位图（调用方负责回收原图），
 * 否则在可写副本上按条带处理并返回该副本，避免为整幅图多建一份 IntArray。
 */
internal fun applyGrade(image: Bitmap, grade: Grade): Bitmap {
    if (!grade.active) return image
    val sample = GradeProbe.start()
    var delegate = "failed"
    try {
        val gpu = PhotoGrade.render(image, grade, sample::observe)
        if (gpu != null) {
            delegate = "gpu"
            return gpu
        }
        val target = if (image.isMutable && image.config == Bitmap.Config.ARGB_8888) image
            else image.copy(Bitmap.Config.ARGB_8888, true)
        val w = target.width
        // Only the IO coordinator touches the bitmap. Two exact LUT maps, no second image.
        val parallel = w.toLong()*target.height >= 1_000_000 && Runtime.getRuntime().availableProcessors() > 1
        val rows = ((if (parallel) 196608 else 49152) / w).coerceIn(1,target.height)
        val pixels = IntArray(rows*w)
        val colors = ExportColors(grade.lut,grade.strength,grade.tone)
        val other = if (parallel) ExportColors(grade.lut,grade.strength,grade.tone) else null
        for (y in 0 until target.height step rows) {
            val h = minOf(rows,target.height-y)
            val count = h*w
            target.getPixels(pixels,0,w,0,y,w,h)
            if (other == null) colors.map(pixels,count)
            else {
                val split = count/2
                val task = gradeWorker.submit { other.map(pixels,count,split) }
                colors.map(pixels,split)
                task.get()
            }
            target.setPixels(pixels,0,w,0,y,w,h)
        }
        delegate = "cpu"
        return target
    } finally { sample.finish(image.width, image.height, delegate) }
}

/** 调色期间定时采进程 PSS，另在显存读回点采样。不能代表独立显存或瞬时绝对峰值。 */
internal object GradeProbe {
    private val rows = ArrayDeque<String>()
    private val sampler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor {
        Thread(it, "Grade-PSS").apply { isDaemon = true }
    }
    @Volatile var latest: String = ""
        private set
    @Volatile var count: Int = 0
        private set

    fun start() = Sample { (Debug.getPss() / 1024).toInt() }

    class Sample(private val read: () -> Int) {
        private val before = read()
        private var peak = before
        private val start = SystemClock.elapsedRealtime()
        private val task = sampler.scheduleWithFixedDelay(::observe, 50, 50, java.util.concurrent.TimeUnit.MILLISECONDS)

        @Synchronized fun observe() { peak = maxOf(peak, read()) }

        @Synchronized fun finish(w: Int, h: Int, delegate: String) {
            task.cancel(false)
            val ms = SystemClock.elapsedRealtime() - start
            val after = read()
            record(w, h, delegate, ms, before, maxOf(peak,after), after)
        }
    }

    @Synchronized private fun record(w: Int, h: Int, delegate: String, ms: Long, before: Int, peak: Int, after: Int) {
        if (rows.size == 50) rows.removeFirst()
        rows.addLast("$w,$h,$delegate,$ms,$before,$peak,$after")
        count = rows.size
        latest = "${delegate.uppercase()} ${ms}ms · 峰值 PSS $peak MB"
    }

    @Synchronized fun csv() = "width,height,delegate,millis,pss_before_mb,pss_peak_mb,pss_after_mb\n" +
        rows.joinToString("\n", postfix = "\n")

    @Synchronized fun clear() { rows.clear(); count = 0; latest = "" }
}

private val gradeWorker = java.util.concurrent.Executors.newSingleThreadExecutor {
    Thread(it,"PhotoGradeCPU").apply { isDaemon = true }
}
