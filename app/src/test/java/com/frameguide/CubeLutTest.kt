package com.frameguide

import org.junit.Assert.*
import org.junit.Test

internal fun sampleCube(n: Int = 17, swap: Boolean = false, header: String = "") = buildString {
    append("\uFEFF# FrameGuide\r\nTITLE \"色卡\"\nLUT_3D_SIZE $n\n$header")
    val axis = List(n) { (it.toFloat()/(n-1)).toString() }
    for (b in axis) for (g in axis) for (r in axis) {
        append(if (swap) b else r).append(' ').append(g).append(' ').append(if (swap) r else b).append('\n')
    }
}

class CubeLutTest {
    private fun parse(text: String) = text.byteInputStream().use(CubeLut::parse)

    @Test fun identityAllSizesInclBounds() {
        for (n in listOf(17,33,65)) {
            val lut = parse(sampleCube(n))
            assertEquals(n,lut.size)
            assertEquals("色卡",lut.title)
            for (v in 0..255) {
                val rgb = (v shl 16) or ((255-v) shl 8) or v or (0x84 shl 24)
                assertEquals(rgb,lut.color(rgb,1f))
            }
        }
    }
    @Test fun redIsFastestAndStrengthBlendsBetweenNodes() {
        val lut = parse(sampleCube(swap=true))
        assertEquals(0xffc55d0b.toInt(), lut.color(0xff0b5dc5.toInt(),1f))
        assertEquals(0xff0b5dc5.toInt(), lut.color(0xff0b5dc5.toInt(),0f))
        assertEquals(0xff685d68.toInt(), lut.color(0xff0b5dc5.toInt(),.5f))
        assertThrows(IllegalArgumentException::class.java) { Grade(lut, Float.NaN) }
    }
    @Test fun domainScaledPerChannelBeforeLookup() {
        val lut = parse(sampleCube(header="DOMAIN_MIN .25 0 0\nDOMAIN_MAX 7.5e-1 1 0.5 # scaled\n"))
        assertEquals(0xff00ffff.toInt(),lut.color(0xff01ffff.toInt(),1f))
        assertEquals(0xffff0080.toInt(),lut.color(0xffff0040.toInt(),1f))
    }
    @Test fun rejectsMalformedTables() {
        val cube = sampleCube()
        for (bad in listOf("", "LUT_3D_SIZE 999999", "LUT_1D_SIZE 17", "X".repeat(1025),
            cube.dropLast(16), cube+"1 2 3", cube+"DOMAIN_MIN 1 1 1",
            sampleCube(header="LUT_3D_SIZE 17\n"),sampleCube(header="DOMAIN_MAX 0 0 0\n"),
            sampleCube(header="DOMAIN_MIN 0 0 0\nDOMAIN_MIN 0 0 0\n"),
            sampleCube(header="1 NaN 0\n"),sampleCube(header="1 1e999 0\n"))) {
            assertTrue(runCatching { parse(bad) }.isFailure)
        }
    }
    @Test fun builtinMonoIsNeutral() {
        val rgb = CubeLut.preset("mono").color(0xff286c5a.toInt(),1f)
        assertEquals(rgb and 255, rgb ushr 8 and 255)
        assertEquals(rgb and 255, rgb ushr 16 and 255)
    }
}
