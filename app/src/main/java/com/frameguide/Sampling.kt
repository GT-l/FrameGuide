package com.frameguide

import android.os.PowerManager

/** 保留最新帧。稳定负载后再改变采样率，避免初始化耗时造成反复跳变。 */
internal class Sampling {
    private var nextMs = 0L
    private var slow = 0
    private var fast = 0
    private var reduced = false

    fun allow(nowMs: Long, thermal: Int): Boolean {
        if (nowMs < nextMs) return false
        nextMs = nowMs + when {
            thermal >= PowerManager.THERMAL_STATUS_SEVERE -> 180
            thermal >= PowerManager.THERMAL_STATUS_MODERATE || reduced -> 90
            else -> 55
        }
        return true
    }

    fun limit(thermal: Int): Int =
        if (reduced || thermal >= PowerManager.THERMAL_STATUS_MODERATE) 384 else 640

    fun record(ms: Long) {
        slow = if (ms >= 100) slow+1 else 0
        fast = if (ms < 65) fast+1 else 0
        if (slow >= 5) reduced = true
        if (fast >= 60) reduced = false
    }
}
