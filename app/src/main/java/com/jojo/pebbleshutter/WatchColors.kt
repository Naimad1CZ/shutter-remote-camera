package com.jojo.pebbleshutter

import kotlin.math.cbrt
import kotlin.math.pow

/**
 * The Time 2 has 64 colours, four levels each for red, green and blue. On its reflective screen they look much
 * paler than their nominal values. This finds the nominal colour that looks closest to the wanted one after dithering.
 */
internal object WatchColors {
    // How each colour looks on screen, in GColor8 order. From the colour correction in the Pebble tool.
    private val LOOK = ("000000 001e41 004387 0068ca 2b4a2c 27514f 16638d 007dce 5e9860 5c9b72 57a5a2 4cb4db 8ee391 " +
        "8ee69e 8aebc0 84f5f1 4a161b 482748 40488a 2f6bcc 564e36 545454 4f6790 4180d0 759a64 759d76 71a6a4 69b5dd " +
        "9ee594 9de7a0 9becc2 95f6f2 99353f 983e5a 955694 8f74d2 9d5b4d 9d6064 9a7099 9587d5 afa072 aea382 ababab " +
        "a7bae2 c9e89d c9eaa7 c7f0c8 c3f9f7 e35462 e25874 e16aa3 de83dc e66e6b e6727c e37fa7 e194df f1aa86 f1ad93 " +
        "efb5b8 ecc3eb ffeeab fff1b5 fff6d3 ffffff").split(' ').map { it.toInt(16) }

    private fun linear(level: Int): Float {
        val c = level / 255f
        return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }

    private val light = FloatArray(64 * 3) { linear(LOOK[it / 3] shr (16 - 8 * (it % 3)) and 255) }

    /** CIELAB, where distances match what the eye sees. */
    private fun lab(r: Float, g: Float, b: Float, out: FloatArray) {
        fun f(t: Float) = if (t > 0.008856f) cbrt(t) else 7.787f * t + 16f / 116
        val x = f((0.4124f * r + 0.3576f * g + 0.1805f * b) / 0.9505f)
        val y = f(0.2126f * r + 0.7152f * g + 0.0722f * b)
        val z = f((0.0193f * r + 0.1192f * g + 0.9505f * b) / 1.089f)
        out[0] = 116 * y - 16
        out[1] = 500 * (x - y)
        out[2] = 200 * (y - z)
    }

    /** The average look of a nominal colour, dithered like in preview.c on the watch. */
    private fun look(nominal: IntArray, out: FloatArray) {
        var r = 0f
        var g = 0f
        var b = 0f
        for (threshold in 0..15) {
            val step = (2 * threshold + 1) * 85 / 32
            val color = (nominal[0] + step) / 85 * 16 + (nominal[1] + step) / 85 * 4 + (nominal[2] + step) / 85
            r += light[color * 3]
            g += light[color * 3 + 1]
            b += light[color * 3 + 2]
        }
        lab(r / 16, g / 16, b / 16, out)
    }

    private const val GRID = 9
    private const val CELL = 255f / (GRID - 1)
    private const val STEP_B = 3
    private const val STEP_G = GRID * 3
    private const val STEP_R = GRID * GRID * 3

    /** Nominal colours for a coarse grid of wanted ones. Worked out once, then interpolated for each pixel. */
    private val nominal: FloatArray by lazy {
        val table = FloatArray(GRID * GRID * GRID * 3)
        val wanted = FloatArray(3)
        val seen = FloatArray(3)
        for (i in 0 until GRID * GRID * GRID) {
            val rgb = intArrayOf(i / (GRID * GRID), i / GRID % GRID, i % GRID).map { (it * CELL + 0.5f).toInt() }
            lab(linear(rgb[0]), linear(rgb[1]), linear(rgb[2]), wanted)
            fun distance(c: IntArray): Float {
                look(c, seen)
                return (0..2).sumOf { ((seen[it] - wanted[it]) * (seen[it] - wanted[it])).toDouble() }.toFloat()
            }
            // Try ever smaller steps away from the wanted colour itself.
            var best = rgb.toIntArray()
            var error = distance(best)
            var step = 64
            while (step >= 2) {
                val center = best
                for (n in 0 until 27) {
                    val c = intArrayOf(n / 9 - 1, n / 3 % 3 - 1, n % 3 - 1)
                    val next = IntArray(3) { (center[it] + c[it] * step).coerceIn(0, 255) }
                    val d = distance(next)
                    if (d < error) {
                        error = d
                        best = next
                    }
                }
                if (best === center) step /= 2
            }
            for (c in 0..2) table[i * 3 + c] = best[c].toFloat()
        }
        table
    }

    /** Work out the table ahead of time, so that the first picture isn't late. */
    fun prepare() {
        nominal
    }

    // Grid cell and position in it for each level of a channel
    private val cell = IntArray(256) { (it / CELL).toInt().coerceAtMost(GRID - 2) }
    private val part = FloatArray(256) { it / CELL - cell[it] }

    /** Replace each wanted colour with the nominal one, as three values from 0 to 255 per pixel. */
    fun correct(pixels: IntArray): FloatArray {
        val table = nominal
        val out = FloatArray(pixels.size * 3)
        for (i in pixels.indices) {
            val r = pixels[i] shr 16 and 255
            val g = pixels[i] shr 8 and 255
            val b = pixels[i] and 255
            val at = ((cell[r] * GRID + cell[g]) * GRID + cell[b]) * 3
            val x = part[r]
            val y = part[g]
            val z = part[b]
            for (c in 0..2) {
                val n = at + c
                val low = (table[n] * (1 - z) + table[n + STEP_B] * z) * (1 - y) +
                    (table[n + STEP_G] * (1 - z) + table[n + STEP_G + STEP_B] * z) * y
                val m = n + STEP_R
                val high = (table[m] * (1 - z) + table[m + STEP_B] * z) * (1 - y) +
                    (table[m + STEP_G] * (1 - z) + table[m + STEP_G + STEP_B] * z) * y
                out[i * 3 + c] = low * (1 - x) + high * x
            }
        }
        return out
    }

    /** For tests: how far the average look of these screen pixels is from the wanted colour. Below 2 is hard to see. */
    internal fun difference(pixels: List<Int>, wanted: Int): Float {
        val seen = FloatArray(3)
        val target = FloatArray(3)
        fun average(channel: Int) = pixels.sumOf { light[it * 3 + channel].toDouble() }.toFloat() / pixels.size
        lab(average(0), average(1), average(2), seen)
        lab(linear(wanted shr 16 and 255), linear(wanted shr 8 and 255), linear(wanted and 255), target)
        return kotlin.math.sqrt((0..2).sumOf { ((seen[it] - target[it]) * (seen[it] - target[it])).toDouble() }).toFloat()
    }
}
