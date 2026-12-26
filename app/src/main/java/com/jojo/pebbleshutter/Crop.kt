package com.jojo.pebbleshutter

/** Fractions of the captured image, independent of the size of the editor. */
data class Crop(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f)

/** Suggest a crop only. A black scene, controls or a protected preview can look like bars. */
fun detectCrop(width: Int, height: Int, pixel: (Int, Int) -> Int): Crop {
    if (width < 32 || height < 32) return Crop()

    fun inset(vertical: Boolean, reverse: Boolean): Float {
        val length = if (vertical) height else width
        val across = if (vertical) width else height
        val step = (across / 100).coerceAtLeast(1)
        val minBar = (length / 40).coerceAtLeast(2)
        val maxBar = length / 3
        val minRun = (length / 80).coerceAtLeast(2)
        var barLines = 0
        var sceneRun = 0
        for (i in 0 until maxBar + minRun) {
            val line = if (reverse) length - 1 - i else i
            var samples = 0
            var dark = 0
            var lit = 0
            for (p in across / 12 until across - across / 12 step step) {
                val color = if (vertical) pixel(p, line) else pixel(line, p)
                val peak = maxOf(color ushr 16 and 255, color ushr 8 and 255, color and 255)
                if (peak <= 14) dark++
                if (peak >= 32) lit++
                samples++
            }
            // Tolerate icons in black bars. Require several mostly lit lines to end the bar.
            if (dark * 3 >= samples * 2) barLines++
            sceneRun = if (lit * 2 >= samples) sceneRun + 1 else 0
            if (sceneRun >= minRun) {
                val edge = i + 1 - minRun
                return if (edge >= minBar && barLines * 4 >= edge * 3) edge.toFloat() / length else 0f
            }
        }
        return 0f
    }

    return Crop(inset(false, false), inset(true, false), 1f - inset(false, true), 1f - inset(true, true))
}
