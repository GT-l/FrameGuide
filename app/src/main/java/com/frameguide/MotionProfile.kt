package com.frameguide

import android.os.Build
import java.io.File

/** The standard JPEG/XMP writer always owns the directory, timestamps and original media.
 * Optional profiles may add metadata and replace a same-length MP4 prefix as a single unit. */
internal interface MotionProfile {
    val label: String
    fun prepare(clip: File, ptsUs: Long, oldXmp: List<ByteArray>): MotionExtension?
}

internal class MotionExtension(val attributes: String, val prefix: ByteArray, val gainMap: ByteArray? = null)

internal object GoogleMotion : MotionProfile {
    override val label = "Google 标准"
    override fun prepare(clip: File, ptsUs: Long, oldXmp: List<ByteArray>): MotionExtension? = null
}

internal enum class MotionFormat(val label: String) {
    AUTO("自动"), STANDARD(GoogleMotion.label), OPLUS(OplusMotion.label);

    fun resolve(brand: String? = Build.BRAND, maker: String? = Build.MANUFACTURER): MotionProfile =
        when (this) {
            AUTO -> if (OplusMotion.supported(brand, maker)) OplusMotion else GoogleMotion
            STANDARD -> GoogleMotion
            OPLUS -> OplusMotion
        }

    companion object {
        const val KEY = "motionFormat"
        fun restore(value: String?) = entries.firstOrNull { it.name == value } ?: AUTO
    }
}
