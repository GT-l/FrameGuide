package com.frameguide

import android.content.SharedPreferences
import androidx.compose.ui.unit.IntSize
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.min
import kotlin.math.tan

/** 保存实测的 4:3 基准全宽视场和测量时的持机方向。画幅与配方只改变可见范围。 */
@Serializable
internal data class PhoneCalibration(val degrees: Double, val landscape: Boolean) {
    init { require(degrees in 1.0..175.0) }

    // 以基准短边为 1。铺满时先算 CameraX 视口裁切，再算应用内的成片框裁切。
    fun widthScale(viewport: IntSize, crop: CropBox, horizontal: Boolean, zoom: Float = 1f): Double {
        require(zoom.isFinite() && zoom > 0 && viewport.width > 0 && viewport.height > 0 && crop.width in 1..viewport.width)
        val width = if (horizontal) 4.0/3 else 1.0
        val height = if (horizontal) 1.0 else 4.0/3
        val reference = if (landscape) 4.0/3 else 1.0
        val visible = min(width, height * viewport.width / viewport.height)
        return (visible / reference) * crop.width / viewport.width / zoom
    }

    fun effectiveDegrees(scale: Double) =
        Math.toDegrees(2 * atan(tan(Math.toRadians(degrees)/2) * scale))
}

private fun calibrationKey(front: Boolean, lens: String = ""): String {
    val base = if (front) "phoneFov.front" else "phoneFov.back"
    return if (lens.isEmpty()) base else "$base.lens.$lens"
}

internal fun SharedPreferences.phoneCalibration(front: Boolean, lens: String = ""): PhoneCalibration? {
    val raw = all[calibrationKey(front, lens)] as? String ?: return null
    return runCatching { Json.decodeFromString<PhoneCalibration>(raw) }.getOrNull()
}

internal fun SharedPreferences.Editor.setPhoneCalibration(front: Boolean, value: PhoneCalibration?, lens: String = "") =
    if (value == null) remove(calibrationKey(front, lens))
    else putString(calibrationKey(front, lens), Json.encodeToString(value))

/** 旧版未记录时间、持机方向或偏移。优先默认竖持/横持 4:3，保留旧数据且只迁移一次。 */
internal fun SharedPreferences.migratePhoneCalibration() {
    val marker = "phoneFov.migrated"
    if (contains(marker)) return
    val stored = all
    val editor = edit()
    for (front in listOf(false,true)) {
        if (calibrationKey(front) in stored) continue
        val prefix = if (front) "前置-" else "后置-"
        val legacy = stored.mapNotNull { (key, raw) ->
            if (!key.startsWith(prefix)) return@mapNotNull null
            val aspect = key.removePrefix(prefix).toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val angle = (raw as? String)?.toDoubleOrNull()?.takeIf { it in 1.0..175.0 } ?: return@mapNotNull null
            aspect to angle
        }.minWithOrNull(compareBy({ min(abs(it.first-750),abs(it.first-1333)) }, { it.first }))
        if (legacy != null) editor.setPhoneCalibration(front,PhoneCalibration(legacy.second,legacy.first > 1000))
    }
    editor.putBoolean(marker,true).apply()
}
