package com.jojo.pebbleshutter

import java.util.Random

// Generate exact Pebble RGB levels so lossless cases can compare every decoded pixel.
private fun rgb(code: Int): Int {
    val red = (code shr 4) and 3
    val green = (code shr 2) and 3
    val blue = code and 3
    return (0xff shl 24) or (red * 85 shl 16) or (green * 85 shl 8) or (blue * 85)
}

fun main(args: Array<String>) {
    val decoder = args.single()
    val random = Random(42)
    var token = 255

    fun roundTrip(
        name: String, color: Boolean, w: Int, h: Int, pixels: IntArray, rle: Boolean? = null
    ): ByteArray {
        val id = token++.toByte() // Exercise 255 to 0 wraparound.
        val data = PreviewCodec.encode(id, pixels, w, h, color)
        val flags = data[2].toInt()
        check(data[0] == id && data[1].toInt() == 0)
        check((flags and 1 != 0) == color)
        check(data[3] == w.toByte() && data[4] == h.toByte())
        check(data.size + 8 <= 8192) // One dictionary entry, including tuple overhead.
        if (rle != null) check((flags and 2 != 0) == rle)
        val process = ProcessBuilder(decoder).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        process.outputStream.use { it.write(data) }
        val decoded = process.inputStream.use { it.readBytes() }
        check(process.waitFor() == 0 && decoded.size == w * h) { "Decode failed for $name" }
        val mode = if (color) "color" else "mono"
        println("$mode ${w}x$h $name: ${data.size} bytes")
        return decoded
    }

    for (color in listOf(false, true)) {
        val (w, h) = PreviewCodec.size(3000, 4000, color)
        check((w to h) == if (color) 108 to 144 else 144 to 192)
        check(PreviewCodec.size(4000, 3000, color) == (h to w))
        check(PreviewCodec.size(1, 2000, color) == (1 to h))
        val solid = if (color) 0xf0 else 0xff
        val solidFrame = roundTrip("solid", color, w, h, IntArray(w * h) { rgb(solid) }, true)
        check(solidFrame.all { it == solid.toByte() })

        fun noise(width: Int, height: Int, mixed: Boolean) {
            val expected = ByteArray(width * height) { i ->
                when {
                    mixed && i >= width * height / 2 -> solid
                    color -> 0xc0 + random.nextInt(16) * 4
                    random.nextBoolean() -> 0xff
                    else -> 0xc0
                }.toByte()
            }
            val pixels = IntArray(expected.size) { rgb(expected[it].toInt()) }
            val name = if (mixed) "noise + solid" else "noise"
            val actual = roundTrip(name, color, width, height, pixels, mixed)
            check(actual.contentEquals(expected)) { "Pixel mismatch in $name" }
        }
        noise(w, h, false)
        noise(w - 1, h - 1, true) // Odd row boundaries and mixed literal/repeat blocks.

        val gradient = IntArray(w * h) { rgb(0) or ((it % w * 255 / (w - 1)) * 0x010101) }
        val ramp = roundTrip("gray ramp", color, w, h, gradient)
        for (i in ramp.indices) {
            val x = i % w
            if (x == 0) check(ramp[i] == 0xc0.toByte())
            if (x == w - 1) check(ramp[i] == 0xff.toByte())
            // Compare like positions in the 4x4 dither matrix.
            if (x >= 4) check(ramp[i] >= ramp[i - 4])
        }
        check(ramp.toSet().size == if (color) 4 else 2)
    }
    // An input with more than 16 colors must use the reduced, opaque frame palette.
    val photoNoise = IntArray(108 * 144) { random.nextInt() or (0xff shl 24) }
    val palette = roundTrip("RGB noise", true, 108, 144, photoNoise, false).toSet()
    check(palette.size == 16 && palette.all { it.toInt() and 255 >= 0xc0 })
    val oversized = runCatching { PreviewCodec.encode(0, IntArray(109 * 144), 109, 144, true) }
    check(oversized.exceptionOrNull() is IllegalArgumentException)
    println("Preview codec and watch interop tests passed")
}
