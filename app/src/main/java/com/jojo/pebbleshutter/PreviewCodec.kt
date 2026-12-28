package com.jojo.pebbleshutter

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What the watch that asked for a frame can show. */
internal data class WatchScreen(val width: Int, val height: Int, val color: Boolean)

/** Single-message frames. See watch/src/c/preview.c for the inverse operation. */
internal object PreviewCodec {
    private val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

    data class FrameSpec(val width: Int, val height: Int, val color: Boolean)

    // Pebble accepts up to 8200 bytes per message.
    private const val MAX_PACKED = 7776

    /**
     * Black and white uses the exact size of the picture on the watch, so every dot is one pixel. Colour takes
     * four times the data, so a full screen doesn't fit. Use as many pixels as one message can hold.
     */
    fun frameSpec(
        sourceWidth: Int, sourceHeight: Int, screen: WatchScreen, preferColor: Boolean, turns: Int = 0
    ): FrameSpec {
        val width = if (turns % 2 == 0) sourceWidth else sourceHeight
        val height = if (turns % 2 == 0) sourceHeight else sourceWidth
        require(width > 0 && height > 0)
        val color = screen.color && preferColor
        var scale = min(screen.width.toDouble() / width, screen.height.toDouble() / height)
        if (color) scale = min(scale, sqrt(2.0 * MAX_PACKED / (width.toDouble() * height)))
        fun fit(size: Int, limit: Int) = (size * scale + 0.001).toInt().coerceIn(1, limit)
        return FrameSpec(fit(width, screen.width), fit(height, screen.height), color)
    }

    fun encode(token: Byte, pixels: IntArray, width: Int, height: Int, color: Boolean): ByteArray {
        require(width in 1..255 && height in 1..255 && pixels.size == width * height)
        val perByte = if (color) 2 else 8
        val packed = ByteArray((pixels.size + perByte - 1) / perByte)
        require(packed.size <= MAX_PACKED)
        val palette = if (color) ByteArray(16) else ByteArray(0)
        val counts = IntArray(64)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p ushr 16) and 255
            val g = (p ushr 8) and 255
            val b = p and 255
            val threshold = bayer[(((i / width) and 3) shl 2) or ((i % width) and 3)]
            if (color) {
                val bias = (2 * threshold + 1) * 85 / 32
                val rgb = (((r + bias) / 85) shl 4) or (((g + bias) / 85) shl 2) or ((b + bias) / 85)
                pixels[i] = rgb // the caller supplies a disposable array
                counts[rgb]++
            } else {
                val luma = (77 * r + 150 * g + 29 * b) ushr 8
                if (luma >= 16 * threshold + 8) {
                    val bit = 128 ushr (i and 7)
                    packed[i / 8] = (packed[i / 8].toInt() or bit).toByte()
                }
            }
        }
        if (color) {
            val indices = selectPalette(counts, palette)
            for (i in pixels.indices) {
                val shift = if (i % 2 == 0) 4 else 0
                packed[i / 2] = (packed[i / 2].toInt() or (indices[pixels[i]] shl shift)).toByte()
            }
        }
        val payload = compressIfUseful(packed)
        val flags = (if (color) 1 else 0) or (if (payload !== packed) 2 else 0)
        return byteArrayOf(token, 0, flags.toByte(), width.toByte(), height.toByte()) + palette + payload
    }

    // Start with the most common display color. Add the color with the largest aggregate
    // error until every used color is represented or all 16 slots have been spent.
    private fun selectPalette(counts: IntArray, palette: ByteArray): IntArray {
        val index = IntArray(64)
        val error = IntArray(64) { 100 }
        for (slot in palette.indices) {
            val chosen = counts.indices.maxBy { counts[it] * error[it] }
            palette[slot] = (0xc0 or chosen).toByte() // opaque GColor8
            for (i in counts.indices) {
                val dr = (i shr 4) - (chosen shr 4)
                val dg = ((i shr 2) and 3) - ((chosen shr 2) and 3)
                val db = (i and 3) - (chosen and 3)
                val distance = 2 * dr * dr + 3 * dg * dg + db * db
                if (distance < error[i]) {
                    error[i] = distance
                    index[i] = slot
                }
            }
        }
        return index
    }

    // Literal blocks and repeated byte runs, both 1..128 bytes. Only pay for a watch-side
    // decode if the saving is at least 1/8. Stop as soon as the encoded data would exceed it.
    internal fun compressIfUseful(raw: ByteArray): ByteArray {
        val output = ByteArray(raw.size * 7 / 8)
        var src = 0
        var dst = 0
        fun repeated(i: Int) = i + 2 < raw.size && raw[i] == raw[i + 1] && raw[i] == raw[i + 2]
        while (src < raw.size) {
            val start = src
            val limit = min(start + 128, raw.size)
            if (repeated(src)) {
                if (dst + 2 > output.size) return raw
                while (src < limit && raw[src] == raw[start]) src++
                output[dst++] = (128 or (src - start - 1)).toByte()
                output[dst++] = raw[start]
            } else {
                do { src++ } while (src < limit && !repeated(src))
                val size = src - start
                if (dst + 1 + size > output.size) return raw
                output[dst++] = (size - 1).toByte()
                raw.copyInto(output, dst, start, src)
                dst += size
            }
        }
        return output.copyOf(dst)
    }
}
