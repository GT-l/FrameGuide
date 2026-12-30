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

internal fun checkTracks(context: Context, uri: Uri): String = runCatching {
    val reader = MediaExtractor()
    try {
        reader.setDataSource(context,uri,null)
        fun span(prefix: String): TrackSpan? {
            for (i in 0 until reader.trackCount) {
                val format = reader.getTrackFormat(i)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith(prefix) != true ||
                    !format.containsKey(MediaFormat.KEY_DURATION)) continue
                reader.selectTrack(i)
                try {
                    reader.seekTo(0,MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    val first = reader.sampleTime
                    if (first < 0L || reader.sampleTrackIndex != i) return null
                    return TrackSpan(first,format.getLong(MediaFormat.KEY_DURATION))
                } finally { reader.unselectTrack(i) }
            }
            return null
        }
        trackWarning(span("video/"),span("audio/"))
    } finally { reader.release() }
}.getOrDefault("轨道时序未知")
