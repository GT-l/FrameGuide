package com.frameguide

import kotlinx.serialization.Serializable

@Serializable
data class Joint(val x: Float, val y: Float, val confidence: Float = 1f)

internal val links = listOf(
    11 to 12, 11 to 13, 13 to 15, 12 to 14, 14 to 16,
    11 to 23, 12 to 24, 23 to 24, 23 to 25, 25 to 27,
    24 to 26, 26 to 28, 27 to 31, 28 to 32
)
