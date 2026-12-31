package com.frameguide

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlin.math.abs

/** Track boundaries indicate gross offsets, not lip-sync. No frame decoding on the phone. */
internal data class TrackSpan(val start: Long, val duration: Long)

internal fun trackWarning(video: TrackSpan?, audio: TrackSpan?): String {
    if (video == null || audio == null || video.duration <= 0 || audio.duration <= 0) return "轨道时序未知"
    val start = audio.start-video.start
    val end = start + audio.duration-video.duration
    return if (abs(start) > 200_000 || abs(end) > 200_000)
        "音画时差异常（首 ${start/1000} / 尾 ${end/1000} ms）" else ""
}

internal data class Cadence(val samples: Int, val fps: Double, val duplicates: Int, val largestGapUs: Long) {
    fun warning(target: Int) = fps < target * 0.90 || duplicates > 0 || largestGapUs * target > 2_500_000L

    fun describe(target: Int): String = String.format(java.util.Locale.ROOT,
        "%d 帧 · %.1ffps · 最大间隔 %.1fms · 重复时间戳 %d%s",
        samples,fps,largestGapUs / 1000.0,duplicates,if (warning(target)) " · 波动或低于目标" else "")
}

// MP4 may store B frames in decode order. Measure presentation intervals within each window only.
internal fun cadence(times: List<Long>): Cadence? {
    if (times.size < 12 || times.any { it < 0 }) return null
    val ordered = times.sorted()
    val duration = ordered.last() - ordered.first()
    if (duration == 0L) return null
    val gaps = ordered.zipWithNext { a,b -> b-a }
    return Cadence(times.size,gaps.size * 1_000_000.0 / duration,gaps.count { it == 0L },gaps.max())
}

internal fun samplePositions(durationUs: Long): List<Long> =
    if (durationUs < 12_000_000) listOf(0L) else listOf(0L,durationUs / 2,durationUs - 4_000_000)

internal data class TrackReport(val hasVideoSample: Boolean, val timing: String)

internal fun checkTracks(context: Context, uri: Uri, target: Int, sound: Boolean): TrackReport = runCatching {
    val reader = MediaExtractor()
    try {
        reader.setDataSource(context,uri,null)
        val lines = mutableListOf<String>()
        fun span(prefix: String): TrackSpan? {
            for (i in 0 until reader.trackCount) {
                val format = reader.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith(prefix)) continue
                val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0
                reader.selectTrack(i)
                try {
                    reader.seekTo(0,MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    val first = reader.sampleTime
                    if (first < 0L || reader.sampleTrackIndex != i || reader.sampleSize <= 0) return null
                    if (prefix == "video/") {
                        lines += "$mime · PTS 抽样"
                        var previous = -1L
                        for (position in samplePositions(duration)) {
                            reader.seekTo(position,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                            val start = reader.sampleTime
                            if (start <= previous) continue
                            previous = start
                            val times = ArrayList<Long>(120)
                            while (times.size < 120 && reader.sampleTrackIndex == i) {
                                times.add(reader.sampleTime)
                                if (times.size == 120 || !reader.advance()) break
                            }
                            lines += "${start/1000}ms 起 · " + (cadence(times)?.describe(target) ?: "帧时序未知")
                        }
                    }
                    return TrackSpan(first,duration)
                } finally { reader.unselectTrack(i) }
            }
            return null
        }
        val video = span("video/")
        if (video == null) lines += "帧时序未知"
        if (sound) lines += trackWarning(video,runCatching { span("audio/") }.getOrNull())
        TrackReport(video != null,lines.filter { it.isNotBlank() }.joinToString("\n"))
    } finally { reader.release() }
}.getOrDefault(TrackReport(false,"轨道时序未知"))
