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
    // A wide shutter button can occupy most of the bottom panel's height.
    expect(detectCrop(200, 400) { x, y ->
        if (y in 48..299 || (y in 316..389 && x in 70..130)) bright else black
    }, Crop(top = 0.12f, bottom = 0.75f))
    expect(detectCrop(400, 200) { x, _ -> if (x in 80..279) bright else black },
        Crop(left = 0.2f, right = 0.7f))
    expect(detectCrop(200, 400) { _, y -> if (y < 320) bright else 0xff080808.toInt() },
        Crop(bottom = 0.8f))

    // A shadow at the edge of the photo can be dimmer than the UI icons.
    expect(detectCrop(200, 400) { x, y ->
        when (y) {
            in 40..189 -> bright
            in 190..279 -> if (x % 5 == 0) black else 0xff121619.toInt()
            else -> black
        }
    }, Crop(top = 0.1f, bottom = 0.7f))

    // Scan past bright text and multiple separators to the two closest to the viewfinder.
    // The control panels are not black. Each black separator is just one pixel wide.
    fun withSeparators(line: Int) = when (line) {
        12, 47, 250, 380 -> black
        in 48..249 -> bright
        else -> 0xff404040.toInt()
    }
    expect(detectCrop(200, 400) { _, y -> withSeparators(y) }, Crop(top = 0.12f, bottom = 0.625f))
    expect(detectCrop(400, 200) { x, _ -> withSeparators(x) }, Crop(left = 0.12f, right = 0.625f))
    // Outer status and navigation bars must not hide these inner separators.
    expect(detectCrop(200, 400) { _, y ->
        if (y < 14 || y >= 380) black else withSeparators(y)
    }, Crop(top = 0.12f, bottom = 0.625f))

    // Two bright control strips and icons reaching the edge of a bar. A dark horizontal
    // detail in the scene must not displace the real edges.
    expect(detectCrop(200, 400) { x, y ->
        when {
            y in 142..143 -> black
            y in 56..289 || y in 10..29 || y in 320..359 -> bright
            y in 42..55 && x in 54..83 -> bright
            else -> black
        }
    }, Crop(top = 0.14f, bottom = 0.725f))

    // Full-bleed, dark, protected/blank and tiny images should suggest the full frame.
    expect(detectCrop(200, 400) { _, _ -> bright }, Crop())
    expect(detectCrop(200, 400) { _, y -> if (y in 100..103) black else bright }, Crop())
    expect(detectCrop(200, 400) { _, y -> if (y in 80..97 || y in 272..285) bright else black }, Crop())
    expect(detectCrop(200, 400) { x, y -> if (x in 60..120 && y in 120..240) bright else black }, Crop())
    expect(detectCrop(200, 400) { _, _ -> black }, Crop())
    expect(detectCrop(1, 1) { _, _ -> black }, Crop())
    // The scene is almost black along one edge, but not in the exact colour of the panels. Phone with a 4:3 picture:
    fun camera(shadow: IntRange, level: Int) = { x: Int, y: Int ->
        when {
            y !in 126..845 -> if (y in 920..1020 && x in 220..320) bright else black // shutter button
            y in shadow -> 0xff000000.toInt() or (level + ((x * 73856093) xor (y * 19349663) ushr 9) % 5) // camera noise
            else -> bright
        }
    }
    val fourThirds = Crop(top = 126f / 1170, bottom = 846f / 1170)
    for (shadow in listOf(800..845, 600..845, 126..160, 126..400)) for (level in listOf(0, 9))
        expect(detectCrop(540, 1170, camera(shadow, level)), fourThirds)
    // Stripes in the same black, such as a keyboard, can hide an edge. Then the shape of the picture tells where it is.
    for (stripes in listOf(780..845, 126..190))
        expect(detectCrop(540, 1170) { x, y -> if (y in stripes && y % 6 in 1..4) black else camera(0..0, 0)(x, y) }, fourThirds)
    check(fourThirds.isCameraShape(540, 1170) && !Crop(top = 126f / 1170).isCameraShape(540, 1170))
    println("Crop detection checks passed")
}
