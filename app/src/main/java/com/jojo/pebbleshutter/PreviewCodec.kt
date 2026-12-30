package com.jojo.pebbleshutter

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** What the watch that asked for a frame can show. */
internal data class WatchScreen(val width: Int, val height: Int, val color: Boolean)

/** A single message, and the picture the watch has after drawing it. */
internal class EncodedFrame(val message: ByteArray, val shown: ShownPicture)

/** A picture before dithering, with three values from 0 to 255 per pixel for colour or one for black and white. */
internal class ShownPicture(val spec: PreviewCodec.FrameSpec, val tiles: FloatArray)

/**
 * Pictures in tiles of 8 × 4 pixels, so that a message only needs the tiles that changed.
 * See watch/src/c/preview.c for the inverse operation.
 */
internal object PreviewCodec {
    data class FrameSpec(val width: Int, val height: Int, val color: Boolean) {
        val across get() = (width + TILE_WIDTH - 1) / TILE_WIDTH
        val tiles get() = across * ((height + TILE_HEIGHT - 1) / TILE_HEIGHT)
    }

    private const val TILE_WIDTH = 8
    private const val TILE_HEIGHT = 4
    private const val TILE = TILE_WIDTH * TILE_HEIGHT

    // Pebble accepts up to 8200 bytes per message, including 8 for the dictionary.
    private const val MAX_MESSAGE = 8184
    private const val HEADER = 5
    private const val COLOR_TILE = 12

    // Tile kinds and their payload
    private const val KEEP = 0   // still looks right on the watch
    private const val FLAT = 1   // colour: RGB565. Black and white: two grey levels for 4 × 4 pixels each
    private const val COARSE = 2 // black and white only: four grey levels for 4 × 2 pixels each
    private const val FULL = 3   // colour: two RGB565 ends and a 2-bit position between them per pixel. Else all dots

    // Mean square errors that are hard to see, on a scale from 0 to 255. One step of the dither pattern is 5.
    private const val FLAT_COLOR_ERROR = 16f
    private const val FLAT_GREY_ERROR = 100f // black and white dots hide more
    // A tile on the watch can stay if a new one would hardly be better, or if it's off by no more than this. The
    // limits leave some room for camera noise above the ones for flat tiles.
    private const val KEEP_COLOR_ERROR = 45f
    private const val KEEP_GREY_ERROR = 130f
    private const val KEEP_RATIO = 1.5f

    /** The same 4 × 4 pattern as in preview.c. */
    private val dither = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

    /**
     * Black and white uses the exact size of the picture on the watch, so every dot is one pixel. In colour a
     * full screen doesn't fit into one message, so use the largest picture that does.
     */
    fun frameSpec(
        sourceWidth: Int, sourceHeight: Int, screen: WatchScreen, preferColor: Boolean, turns: Int = 0
    ): FrameSpec {
        val width = if (turns % 2 == 0) sourceWidth else sourceHeight
        val height = if (turns % 2 == 0) sourceHeight else sourceWidth
        require(width > 0 && height > 0)
        val color = screen.color && preferColor
        val scale = min(screen.width.toDouble() / width, screen.height.toDouble() / height)
        fun spec(scale: Double) = FrameSpec(
            (width * scale + 0.001).toInt().coerceIn(1, screen.width),
            (height * scale + 0.001).toInt().coerceIn(1, screen.height), color)
        if (!color) return spec(scale)
        val longest = (max(width, height) * scale).toInt()
        return (longest downTo 1).asSequence().map { spec(it.toDouble() / max(width, height)) }
            .first { HEADER + it.tiles * COLOR_TILE <= MAX_MESSAGE }
    }

    /**
     * Encode what differs from [before], the picture the watch still shows. Returns null if it can stay as it is.
     */
    fun encode(token: Byte, pixels: IntArray, spec: FrameSpec, before: ShownPicture?): EncodedFrame? {
        require(spec.width in 1..255 && spec.height in 1..255 && pixels.size == spec.width * spec.height)
        val values = if (spec.color) WatchColors.correct(pixels) else grey(pixels)
        val old = before?.takeIf { it.spec == spec }?.tiles
        val tiles = Tiles(spec, values, old).apply { encode(onlyFull = false) }
        if (old != null && tiles.unchanged) return null
        // The list of kinds can cost more than it saves. All tiles in full always fit into one message.
        var kinds = tiles.packedKinds()
        if (tiles.size + kinds.size > spec.tiles * tiles.fullBytes) {
            tiles.encode(onlyFull = true)
            kinds = ByteArray(0)
        }
        val flags = (if (spec.color) 1 else 0) or (if (tiles.onlyFull) 0 else 2)
        val header = byteArrayOf(token, 0, flags.toByte(), spec.width.toByte(), spec.height.toByte())
        return EncodedFrame(header + kinds + tiles.payload.copyOf(tiles.size), ShownPicture(spec, tiles.shown))
    }

    // Dots mix brighter than their nominal value, because the eye averages light. Darken the picture to
    // compensate, but not fully. That would hide details in the shadows.
    private fun grey(pixels: IntArray) = FloatArray(pixels.size) {
        val c = pixels[it]
        val luma = 0.299f * (c shr 16 and 255) + 0.587f * (c shr 8 and 255) + 0.114f * (c and 255)
        255 * (luma / 255).pow(1.4f)
    }

    private class Tiles(private val spec: FrameSpec, private val values: FloatArray, private val old: FloatArray?) {
        private val channels = if (spec.color) 3 else 1
        val fullBytes = if (spec.color) COLOR_TILE else TILE / 8
        val shown = old?.copyOf() ?: FloatArray(spec.tiles * TILE * channels)
        private val kinds = ByteArray(spec.tiles)
        val payload = ByteArray(spec.tiles * fullBytes)
        var size = 0
        var unchanged = true
        var onlyFull = false

        private val tile = FloatArray(TILE * channels)
        private val flat = FloatArray(tile.size)
        private val full = FloatArray(tile.size)
        private val best = FloatArray(tile.size)

        fun encode(onlyFull: Boolean) {
            this.onlyFull = onlyFull
            size = 0
            for (t in 0 until spec.tiles) {
                val left = t % spec.across * TILE_WIDTH
                val top = t / spec.across * TILE_HEIGHT
                for (p in 0 until TILE) {
                    // Repeat the last pixels where a tile reaches over the edge.
                    val x = min(left + p % TILE_WIDTH, spec.width - 1)
                    val y = min(top + p / TILE_WIDTH, spec.height - 1)
                    values.copyInto(tile, p * channels, (y * spec.width + x) * channels, (y * spec.width + x + 1) * channels)
                }
                val kind = if (spec.color) color(t * tile.size) else grey(t * tile.size)
                kinds[t] = kind.toByte()
                if (kind != KEEP) unchanged = false
            }
        }

        /** One bit for each group of 8 tiles that has changes, then two bits for each tile in those groups. */
        fun packedKinds(): ByteArray {
            val groups = (spec.tiles + 7) / 8
            val overview = ByteArray((groups + 7) / 8)
            val list = ByteArray(groups * 2)
            var used = 0
            for (group in 0 until groups) {
                var bits = 0
                for (t in group * 8 until group * 8 + 8) bits = bits shl 2 or if (t < spec.tiles) kinds[t].toInt() else KEEP
                if (bits == 0) continue
                overview[group / 8] = (overview[group / 8].toInt() or (0x80 shr (group % 8))).toByte()
                list[used++] = (bits shr 8).toByte()
                list[used++] = bits.toByte()
            }
            return overview + list.copyOf(used)
        }

        private fun put(value: Int, bytes: Int) {
            for (i in bytes - 1 downTo 0) payload[size++] = (value shr (8 * i)).toByte()
        }

        /** Mean square difference between the tile and another version of it. */
        private fun error(other: FloatArray, offset: Int = 0): Float {
            var sum = 0f
            if (!spec.color) {
                for (i in tile.indices) {
                    val d = tile[i] - other[offset + i]
                    sum += d * d
                }
                return sum / TILE
            }
            var i = 0
            while (i < tile.size) {
                val r = tile[i] - other[offset + i]
                val g = tile[i + 1] - other[offset + i + 1]
                val b = tile[i + 2] - other[offset + i + 2]
                sum += RED * r * r + GREEN * g * g + BLUE * b * b
                i += 3
            }
            return sum / TILE
        }

        /** How far off the tile on the watch is now. */
        private fun oldError(offset: Int) =
            if (onlyFull || old == null) Float.POSITIVE_INFINITY else error(old, offset)

        // This runs for hundreds of tiles per picture, so it reuses its arrays and avoids creating objects.
        private val mean = FloatArray(3)
        private val first = FloatArray(3)
        private val last = FloatArray(3)
        private val spread = FloatArray(9)
        private val axis = FloatArray(3)
        private val next = FloatArray(3)
        private val steps = IntArray(12)
        private val picked = IntArray(TILE)

        private fun color(offset: Int): Int {
            val oldError = oldError(offset)
            if (oldError < KEEP_COLOR_ERROR) return KEEP
            mean.fill(0f)
            for (i in tile.indices) mean[i % 3] += tile[i]
            for (c in 0..2) mean[c] /= TILE
            val single = rgb565(mean)
            for (i in flat.indices) flat[i] = expand(single, i % 3).toFloat()
            val flatError = error(flat)
            if (!onlyFull && flatError < FLAT_COLOR_ERROR) {
                put(single, 2)
                flat.copyInto(shown, offset)
                return FLAT
            }

            // Find the two ends of a line through the colours of the tile, then improve them twice.
            findEnds()
            var bestError = Float.POSITIVE_INFINITY
            var bestFirst = 0
            var bestLast = 0
            var bestIndices = 0L
            for (round in 0..2) {
                val a = rgb565(first)
                val b = rgb565(last)
                for (c in 0..2) {
                    val from = expand(a, c)
                    val to = expand(b, c)
                    for (i in 0..3) steps[i * 3 + c] = (from * (3 - i) + to * i + 1) / 3
                }
                var indices = 0L
                for (p in 0 until TILE) {
                    var closest = 0
                    var distance = Float.POSITIVE_INFINITY
                    for (i in 0..3) {
                        val red = tile[p * 3] - steps[i * 3]
                        val green = tile[p * 3 + 1] - steps[i * 3 + 1]
                        val blue = tile[p * 3 + 2] - steps[i * 3 + 2]
                        val d = RED * red * red + GREEN * green * green + BLUE * blue * blue
                        if (d < distance) {
                            distance = d
                            closest = i
                        }
                    }
                    picked[p] = closest
                    indices = indices shl 2 or closest.toLong()
                    for (c in 0..2) full[p * 3 + c] = steps[closest * 3 + c].toFloat()
                }
                val e = error(full)
                if (e < bestError) {
                    bestError = e
                    bestFirst = a
                    bestLast = b
                    bestIndices = indices
                    full.copyInto(best)
                }
                if (round == 2 || !fitEnds()) break
            }
            if (oldError <= bestError * KEEP_RATIO) return KEEP
            if (!onlyFull && flatError <= bestError) {
                put(single, 2)
                flat.copyInto(shown, offset)
                return FLAT
            }
            best.copyInto(shown, offset)
            put(bestFirst, 2)
            put(bestLast, 2)
            put((bestIndices shr 32).toInt(), 4)
            put(bestIndices.toInt(), 4)
            return FULL
        }

        /** The extremes along the direction in which the colours vary the most. */
        private fun findEnds() {
            spread.fill(0f)
            for (p in 0 until TILE) for (r in 0..2) for (c in 0..2)
                spread[r * 3 + c] += (tile[p * 3 + r] - mean[r]) * (tile[p * 3 + c] - mean[c])
            var start = 0
            for (c in 1..2) if (spread[c * 4] > spread[start * 4]) start = c
            for (c in 0..2) axis[c] = spread[start * 3 + c]
            repeat(4) {
                var length = 0f
                for (r in 0..2) {
                    next[r] = spread[r * 3] * axis[0] + spread[r * 3 + 1] * axis[1] + spread[r * 3 + 2] * axis[2]
                    length += next[r] * next[r]
                }
                length = sqrt(length)
                if (length > 0) for (c in 0..2) axis[c] = next[c] / length
            }
            var low = Float.POSITIVE_INFINITY
            var high = Float.NEGATIVE_INFINITY
            for (p in 0 until TILE) {
                var along = 0f
                for (c in 0..2) along += (tile[p * 3 + c] - mean[c]) * axis[c]
                low = min(low, along)
                high = max(high, along)
            }
            for (c in 0..2) {
                first[c] = mean[c] + axis[c] * low
                last[c] = mean[c] + axis[c] * high
            }
        }

        /** Least squares: the ends that fit best if each pixel keeps its position between them. */
        private fun fitEnds(): Boolean {
            var aa = 0f
            var ab = 0f
            var bb = 0f
            axis.fill(0f)
            next.fill(0f)
            for (p in 0 until TILE) {
                val b = picked[p] / 3f
                val a = 1 - b
                aa += a * a
                ab += a * b
                bb += b * b
                for (c in 0..2) {
                    axis[c] += a * tile[p * 3 + c]
                    next[c] += b * tile[p * 3 + c]
                }
            }
            val det = aa * bb - ab * ab
            if (det < 0.001f) return false
            for (c in 0..2) {
                first[c] = (axis[c] * bb - next[c] * ab) / det
                last[c] = (next[c] * aa - axis[c] * ab) / det
            }
            return true
        }

        private fun grey(offset: Int): Int {
            val oldError = oldError(offset)
            if (oldError < KEEP_GREY_ERROR) return KEEP
            if (!onlyFull) for (kind in intArrayOf(FLAT, COARSE)) {
                val height = if (kind == FLAT) 4 else 2
                var levels = 0
                for (top in 0 until TILE_HEIGHT step height) for (left in 0..4 step 4) {
                    var sum = 0f
                    for (y in top until top + height) for (x in left until left + 4) sum += tile[y * TILE_WIDTH + x]
                    val level = (sum / (4 * height) / 17).roundToInt()
                    levels = levels shl 4 or level
                    for (y in top until top + height) for (x in left until left + 4) flat[y * TILE_WIDTH + x] = 17f * level
                }
                val error = error(flat)
                if (error <= FLAT_GREY_ERROR) {
                    if (oldError <= error * KEEP_RATIO) return KEEP
                    put(levels, if (kind == FLAT) 1 else 2)
                    flat.copyInto(shown, offset)
                    return kind
                }
            }
            var dots = 0
            for (p in 0 until TILE) {
                val white = tile[p] >= 16 * dither[p / TILE_WIDTH * 4 + p % 4] + 8
                dots = dots shl 1 or if (white) 1 else 0
            }
            put(dots, 4)
            tile.copyInto(shown, offset)
            return FULL
        }
    }

    // How much an error in red, green and blue matters
    private const val RED = 2 / 6f
    private const val GREEN = 3 / 6f
    private const val BLUE = 1 / 6f

    private fun rgb565(c: FloatArray): Int {
        fun level(value: Float, top: Int) = (value.coerceIn(0f, 255f) * top / 255).roundToInt()
        return level(c[0], 31) shl 11 or (level(c[1], 63) shl 5) or level(c[2], 31)
    }

    private fun expand(c: Int, channel: Int): Int = when (channel) {
        0 -> ((c shr 11) * 510 + 31) / 62
        1 -> ((c shr 5 and 63) * 510 + 63) / 126
        else -> ((c and 31) * 510 + 31) / 62
    }
}
