package com.frameguide

import java.io.InputStream
import java.io.InputStreamReader
import kotlin.math.roundToInt

/** SDR RGB 码值，红轴最快。第四通道用于 GL_RGBA16F 上传。 */
internal class CubeLut private constructor(
    val size: Int, val min: FloatArray, val max: FloatArray,
    val data: FloatArray, val title: String?
) {
    // A monochrome cube has identical channels at every lattice point.
    private val monochrome = (data.indices step 4).all { data[it] == data[it+1] && data[it] == data[it+2] }
    private val row = size * 4
    private val plane = row * size
    private val axis = Array(3) { c -> FloatArray(256) { i ->
        ((i / 255f - min[c]) / (max[c] - min[c])).coerceIn(0f,1f) * (size-1)
    } }

    private fun blend(i: Int, dx: Float, dy: Float, dz: Float): Float {
        val a = data[i] * (1-dx) + data[i+4] * dx
        val b = data[i+row] * (1-dx) + data[i+row+4] * dx
        val c = data[i+plane] * (1-dx) + data[i+plane+4] * dx
        val d = data[i+plane+row] * (1-dx) + data[i+plane+row+4] * dx
        return (a * (1-dy) + b * dy) * (1-dz) + (c * (1-dy) + d * dy) * dz
    }

    fun color(argb: Int, strength: Float): Int {
        if (strength == 0f) return argb
        val x = axis[0][argb ushr 16 and 255]
        val y = axis[1][argb ushr 8 and 255]
        val z = axis[2][argb and 255]
        val r = x.toInt().coerceAtMost(size-2)
        val g = y.toInt().coerceAtMost(size-2)
        val b = z.toInt().coerceAtMost(size-2)
        val base = r*4 + g*row + b*plane
        var result = argb and 0xff000000.toInt()
        val gray = if (monochrome) blend(base,x-r,y-g,z-b).coerceIn(0f,1f) else 0f
        for (channel in 0..2) {
            val shift = 16 - channel * 8
            val input = argb ushr shift and 255
            val mapped = if (monochrome) gray else blend(base+channel, x-r, y-g, z-b).coerceIn(0f,1f)
            val out = (input + (mapped * 255f - input) * strength).roundToInt()
            result = result or (out shl shift)
        }
        return result
    }

    companion object {
        internal fun restore(input: java.io.DataInputStream): CubeLut {
            val n = input.readInt()
            require(n == 17 || n == 33 || n == 65)
            fun values(count: Int) = FloatArray(count) { input.readFloat().also { require(it.isFinite()) } }
            val lo = values(3)
            val hi = values(3)
            require((0..2).all { hi[it] - lo[it] >= 1e-6f })
            return CubeLut(n, lo, hi, values(n*n*n*4), null)
        }

        const val LIMIT = 20 * 1024 * 1024
        private val spaces = Regex("\\s+")
        private val number = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")

        // 文件入口另有字节上限。逐行解析，同时限制没有换行的异常文件。
        fun parse(input: InputStream): CubeLut {
            val reader = InputStreamReader(input, Charsets.UTF_8).buffered()
            var n = 0
            var values = FloatArray(0)
            var index = 0
            var title: String? = null
            var low: FloatArray? = null
            var high: FloatArray? = null
            var total = 0
            var line = 0
            val buffer = StringBuilder()
            while (true) {
                buffer.setLength(0)
                var ch = reader.read()
                if (ch == -1) break
                while (ch != -1 && ch != 10 && ch != 13) {
                    require(buffer.length < 1024) { "单行过长" }
                    buffer.append(ch.toChar())
                    ch = reader.read()
                }
                total += buffer.length + 1
                require(total <= LIMIT) { "文件过大" }
                line++
                val text = buffer.toString().removePrefix("\uFEFF").substringBefore('#').trim()
                if (text.isEmpty()) continue
                val fields = text.split(spaces)
                fun checkLine(ok: Boolean) = require(ok) { "第 ${line} 行格式错误" }
                fun value(i: Int): Float {
                    val token = fields[i]
                    checkLine(token.length <= 40 && number.matches(token))
                    val v = token.toFloat()
                    checkLine(v.isFinite() && v in -65504f..65504f)
                    return v
                }
                when (fields[0]) {
                    "TITLE" -> {
                        checkLine(index == 0 && title == null && fields.size >= 2)
                        title = text.removePrefix("TITLE").trim().trim('"').take(48)
                    }
                    "LUT_3D_SIZE" -> {
                        checkLine(n == 0 && fields.size == 2)
                        n = fields[1].toIntOrNull() ?: 0
                        require(n == 17 || n == 33 || n == 65) { "仅支持 17、33 或 65 阶 3D LUT" }
                        values = FloatArray(n*n*n*4)
                    }
                    "DOMAIN_MIN", "DOMAIN_MAX" -> {
                        val lower = fields[0] == "DOMAIN_MIN"
                        checkLine(fields.size == 4 && index == 0 && (if (lower) low else high) == null)
                        val bounds = FloatArray(3) { value(it+1) }
                        if (lower) low = bounds else high = bounds
                    }
                    "LUT_1D_SIZE" -> error("不支持一维 LUT")
                    else -> {
                        checkLine(n != 0 && fields.size == 3 && index < values.size)
                        for (i in 0..2) values[index++] = value(i)
                        values[index++] = 1f
                    }
                }
            }
            require(n != 0 && index == values.size) { "色彩数据不完整" }
            val lo = low ?: FloatArray(3)
            val hi = high ?: FloatArray(3) { 1f }
            require((0..2).all { hi[it] - lo[it] >= 1e-6f }) { "输入范围无效" }
            return CubeLut(n, lo, hi, values, title)
        }

        /** 本机生成的原创色彩变换。 */
        fun preset(id: String): CubeLut = generate { r,g,b ->
            val y = .2126f*r + .7152f*g + .0722f*b
            val gray = (y-.5f)*1.12f+.5f
            when (id) {
                "clear" -> floatArrayOf(.86f*r+.11f*y+.051f, .87f*g+.11f*y+.057f, .88f*b+.10f*y+.065f)
                "film" -> floatArrayOf(.89f*r+.05f*y+.07f, .83f*g+.09f*y+.051f, .78f*b+.05f*y+.09f)
                "cinema" -> floatArrayOf(1.06f*r+.16f*y-.11f, g+.035f-.04f*y, b+.12f-.24f*y)
                "mono" -> floatArrayOf(gray,gray,gray)
                "peach" -> floatArrayOf(.93f*r+.07f*y+.065f, .83f*g+.14f*y+.032f, .85f*b+.11f*y+.06f)
                "dusk" -> floatArrayOf(1.08f*r+.08f*y, .94f*g+.035f*y, .82f*b+.105f-.13f*y)
                "glacier" -> floatArrayOf(.83f*r+.10f*y, .89f*g+.09f*y+.03f, .98f*b+.085f)
                "jade" -> floatArrayOf(.86f*r+.14f*y-.035f, 1.07f*g-.03f*y, .81f*b+.09f*y+.045f)
                "milk" -> floatArrayOf(.74f*r+.13f*y+.15f, .74f*g+.13f*y+.13f, .71f*b+.13f*y+.12f)
                "amber" -> floatArrayOf(.53f*r+.57f*y+.032f, .49f*g+.48f*y+.016f, .33f*b+.42f*y+.035f)
                "ink" -> {
                    val v = (y-.48f)*1.43f+.47f
                    floatArrayOf(v,v,v+.025f*(1-y))
                }
                "night" -> floatArrayOf(1.23f*r-.085f, 1.09f*g-.115f, 1.19f*b+.08f-.12f*y)
                "rose" -> floatArrayOf(1.0f*r+.04f*y+.02f, .92f*g+.05f*y+.005f, 1.03f*b+.03f*y)
                "sand" -> floatArrayOf(1.0f*r+.06f*y+.02f, .90f*g+.07f*y+.025f, .76f*b+.05f*y+.05f)
                "mist" -> {
                    val yy = (y-.5f)*.9f+.5f
                    floatArrayOf(.82f*r+.18f*yy, .82f*g+.18f*yy, .84f*b+.16f*yy)
                }
                else -> error("未知预设")
            }
        }

        fun generate(transform: (Float,Float,Float) -> FloatArray): CubeLut {
            val n = 17
            val table = FloatArray(n*n*n*4)
            var i = 0
            for (blue in 0 until n) for (green in 0 until n) for (red in 0 until n) {
                val r = red/16f; val g = green/16f; val b = blue/16f
                val rgb = transform(r,g,b)
                for (channel in rgb) table[i++] = channel
                table[i++] = 1f
            }
            return CubeLut(n, FloatArray(3), FloatArray(3){1f}, table, null)
        }
    }
}

internal data class Grade(val lut: CubeLut, val strength: Float, val tone: Develop = neutralTone) {
    val active get() = strength > 0f || tone != neutralTone
    init { require(strength in 0f..1f) }
}

/** One CPU export, one fixed LUT/strength. Cache only exact ARGB values, never approximate.
 * Direct-mapped tables use 64 KiB. Stop probing on high-entropy images. */
internal class ExportColors(private val lut: CubeLut, private val strength: Float, tone: Develop = neutralTone) {
    private val adjustment = tone.takeUnless { it == neutralTone }
    private fun transform(pixel: Int): Int {
        val base = lut.color(pixel,strength)
        return adjustment?.color(base) ?: base
    }
    private val keys = IntArray(8192)
    private val colors = IntArray(keys.size)
    private var probe = true

    fun map(pixels: IntArray, count: Int, start: Int = 0) {
        var i = start
        if (probe) {
            var hits = 0
            while (i < count) {
                val pixel = pixels[i]
                val index = (pixel * -1640531527) ushr 19
                if (pixel != 0 && keys[index] == pixel) {
                    pixels[i] = colors[index]
                    hits++
                } else {
                    val out = transform(pixel)
                    keys[index] = pixel
                    colors[index] = out
                    pixels[i] = out
                }
                i++
            }
            if (count-start >= 4096 && hits * 100 < (count-start) * 15) probe = false
        }
        while (i < count) {
            pixels[i] = transform(pixels[i])
            i++
        }
    }
}
