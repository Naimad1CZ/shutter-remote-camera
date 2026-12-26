package com.jojo.pebbleshutter

import kotlin.math.abs

fun main() {
    val bright = 0xffe08312.toInt()
    val black = 0xff000000.toInt()
    fun expect(got: Crop, expected: Crop) {
        check(abs(got.left - expected.left) < 0.001f && abs(got.top - expected.top) < 0.001f &&
            abs(got.right - expected.right) < 0.001f && abs(got.bottom - expected.bottom) < 0.001f) {
            "Expected $expected, got $got"
        }
    }

    // Asymmetric controls with icons, including a wide shutter button in the lower bar.
    expect(detectCrop(200, 400) { x, y ->
        if (y in 48..299 || (y in 8..31 && x in 60..72) || (y in 320..356 && x in 75..125))
            bright else black
    }, Crop(top = 0.12f, bottom = 0.75f))
    expect(detectCrop(400, 200) { x, _ -> if (x in 80..279) bright else black },
        Crop(left = 0.2f, right = 0.7f))
    expect(detectCrop(200, 400) { _, y -> if (y < 320) bright else 0xff080808.toInt() },
        Crop(bottom = 0.8f))

    // Full-bleed, dark, protected/blank and tiny images should suggest the full frame.
    expect(detectCrop(200, 400) { _, _ -> bright }, Crop())
    expect(detectCrop(200, 400) { x, y -> if (x in 60..120 && y in 120..240) bright else black }, Crop())
    expect(detectCrop(200, 400) { _, _ -> black }, Crop())
    expect(detectCrop(1, 1) { _, _ -> black }, Crop())
    println("Crop detection checks passed")
}
