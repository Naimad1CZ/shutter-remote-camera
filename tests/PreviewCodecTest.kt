package com.jojo.pebbleshutter

import java.util.Random
import kotlin.math.abs

private fun rgb(r: Int, g: Int, b: Int) = (0xff shl 24) or (r shl 16) or (g shl 8) or b

/** The real decoder from the watch app. Returns the screen after each message. */
private class Watch(private val decoder: String, val screen: WatchScreen, private val limit: Int) {
    private val messages = ArrayList<ByteArray>()

    fun screens(): List<ByteArray> {
        val process = ProcessBuilder(decoder).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        process.outputStream.use { out ->
            for (m in messages) out.write(byteArrayOf((m.size shr 8).toByte(), m.size.toByte()) + m)
        }
        val size = screen.width * screen.height
        val output = process.inputStream.use { it.readBytes() }
        check(process.waitFor() == 0 && output.size == messages.size * size) { "Decoding failed" }
        return messages.indices.map { output.copyOfRange(it * size, (it + 1) * size) }
    }

    fun show(frame: EncodedFrame) = frame.also {
        check(it.message.size + 8 <= limit) { "${it.message.size} bytes" } // including the dictionary
        messages.add(it.message)
    }
}

fun main(args: Array<String>) {
    val time2 = WatchScreen(200, 228, true)
    val small = WatchScreen(144, 168, false)
    fun colorWatch() = Watch(args[0], time2, 8192)
    fun monoWatch() = Watch(args[1], small, 3072)

    // Black and white has the exact size of the picture on screen, also if colour is preferred.
    for (preference in listOf(true, false)) {
        fun mono(w: Int, h: Int) = PreviewCodec.frameSpec(w, h, small, preference)
        check(mono(4000, 3000) == PreviewCodec.FrameSpec(144, 108, false))
        check(mono(3000, 4000) == PreviewCodec.FrameSpec(126, 168, false))
        check(mono(1440, 1680) == PreviewCodec.FrameSpec(144, 168, false))
    }
    fun emery(w: Int, h: Int, color: Boolean) = PreviewCodec.frameSpec(w, h, time2, color)
    check(emery(3000, 4000, false) == PreviewCodec.FrameSpec(171, 228, false))
    check(emery(1080, 1920, false) == PreviewCodec.FrameSpec(128, 228, false))
    // Colour has to fit into one message.
    check(emery(3000, 4000, true) == PreviewCodec.FrameSpec(126, 168, true))
    check(emery(4000, 3000, true) == PreviewCodec.FrameSpec(168, 126, true))
    check(emery(1, 2000, true) == PreviewCodec.FrameSpec(1, 228, true))
    for (w in 100..4000 step 97) for (h in 100..4000 step 89) {
        val color = emery(w, h, true)
        check(color.width <= 200 && color.height <= 228 && 5 + color.tiles * 12 <= 8184)
        // The shape stays the same, apart from rounding to whole pixels.
        if (h >= w) check(abs(color.width - color.height.toDouble() * w / h) <= 1)
        else check(abs(color.height - color.width.toDouble() * h / w) <= 1)
        val mono = emery(w, h, false)
        check(mono.width == 200 || mono.height == 228)
    }

    val random = Random(42)
    fun noise(spec: PreviewCodec.FrameSpec) = IntArray(spec.width * spec.height) { random.nextInt() or (0xff shl 24) }
    fun solid(spec: PreviewCodec.FrameSpec, c: Int) = IntArray(spec.width * spec.height) { c }
    // A smooth scene with a dark and a light area, and optional camera noise
    fun scene(spec: PreviewCodec.FrameSpec, noise: Int = 0) = IntArray(spec.width * spec.height) {
        val x = it % spec.width * 255 / spec.width
        val y = it / spec.width * 255 / spec.height
        fun level(v: Int) = (v + if (noise > 0) random.nextInt(2 * noise + 1) - noise else 0).coerceIn(0, 255)
        rgb(level(x), level((x + y) / 2), level(255 - y))
    }
    fun encode(token: Int, pixels: IntArray, spec: PreviewCodec.FrameSpec, before: ShownPicture? = null) =
        PreviewCodec.encode(token.toByte(), pixels, spec, before)

    for (watch in listOf(colorWatch(), monoWatch())) for (color in setOf(true, watch.screen.color.not())) {
        val spec = PreviewCodec.frameSpec(3000, 4000, watch.screen, color)
        val name = "${watch.screen.width} × ${watch.screen.height}, ${if (spec.color) "colour" else "black and white"}"
        val full = watch.show(encode(1, scene(spec), spec)!!)
        // Neither an identical picture nor camera noise is worth a message.
        check(encode(2, scene(spec), spec, full.shown) == null)
        check(encode(2, scene(spec, noise = 3), spec, full.shown) == null)
        // Something small moves. Only the tiles around it may change.
        val moved = scene(spec)
        for (y in 40 until 60) for (x in 30 until 50) moved[y * spec.width + x] = rgb(255, 255, 255)
        val part = watch.show(encode(2, moved, spec, full.shown)!!)
        check(part.message.size < 400 && part.message.size < full.message.size / 2)
        // The largest possible message, and one that contains everything although a picture was shown before
        val worst = watch.show(encode(3, noise(spec), spec, part.shown)!!)
        val again = watch.show(encode(4, moved, spec, worst.shown)!!)
        val fresh = watch.show(encode(5, moved, spec)!!)
        println("$name: ${full.message.size} bytes, part ${part.message.size}, worst ${worst.message.size}")

        val screens = watch.screens().takeLast(5)
        val left = (watch.screen.width - (if (spec.color) 171 else spec.width)) / 2
        val scale = if (spec.color) 228.0 / 168 else 1.0
        fun changedOutside(a: ByteArray, b: ByteArray) = a.indices.count {
            val x = (it % watch.screen.width - left) / scale
            val y = it / watch.screen.width / scale
            a[it] != b[it] && !(x in 22.0..58.0 && y in 34.0..66.0)
        }
        check(changedOutside(screens[0], screens[1]) == 0)
        check(!screens[0].contentEquals(screens[1]))
        check(screens[3].contentEquals(screens[4])) // no trace of the noise left
    }

    // Every dot of a detailed black and white picture is sent as is.
    val dots = monoWatch()
    val spec = PreviewCodec.FrameSpec(144, 168, false)
    val checkered = IntArray(144 * 168) { if ((it % 144 + it / 144) % 2 == 0) rgb(255, 255, 255) else rgb(0, 0, 0) }
    val sharp = dots.show(encode(1, checkered, spec)!!)
    check(sharp.message.size == 5 + 144 * 168 / 8)
    dots.screens().single().forEachIndexed { i, c -> check(c.toInt() and 255 == if (checkered[i] == -1) 0xff else 0xc0) }

    // Colours: the dithered result must look like the original on the real screen, where that's possible.
    val solidSpec = PreviewCodec.FrameSpec(126, 168, true)
    val wanted = listOf(rgb(0, 0, 0), rgb(255, 255, 255), rgb(128, 128, 128), rgb(60, 60, 60), rgb(200, 90, 100),
        rgb(90, 130, 90), rgb(60, 100, 150), rgb(230, 200, 170))
    val colors = colorWatch()
    for ((i, c) in wanted.withIndex()) colors.show(encode(i, solid(solidSpec, c), solidSpec)!!)
    for ((i, screen) in colors.screens().withIndex()) {
        val area = (0 until 160 * 160).map { screen[(30 + it / 160) * 200 + 20 + it % 160].toInt() and 63 }
        val difference = WatchColors.difference(area, wanted[i])
        check(difference < 6) { "Colour ${Integer.toHexString(wanted[i])} is off by $difference" }
    }
    println("Preview codec and watch interop tests passed")
}
