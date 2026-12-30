package com.jojo.pebbleshutter

fun main() {
    val black = 0xff000000.toInt()
    val light = 0xffb8955b.toInt()
    val panel = 0xff404040.toInt()
    // 360 × 800 display, first calibrated to a 4:3 viewfinder.
    val saved = Crop(top = 120f / 800, bottom = 600f / 800)
    val auto = Framing(saved, automatic = true)
    fun portrait(pixel: (Int, Int) -> Int) = auto.forImage(360, 800, pixel)
    val wide = Crop(top = 60f / 800, bottom = 700f / 800)
    val square = Crop(top = 170f / 800, bottom = 530f / 800)
    check(portrait { _, y -> if (y in 60..699) light else black } == wide)
    check(portrait { _, y -> if (y in 170..529) light else black } == square)
    // A wide shutter button and scene details should not move the boundaries.
    check(portrait { x, y ->
        when {
            y in 210..240 -> black
            y in 60..699 || (y in 720..790 && x in 120..240) -> light
            else -> black
        }
    } == wide)
    // A pair of single-pixel separators between the scene and grey controls.
    check(portrait { _, y ->
        when (y) {
            59, 700 -> black
            in 60..699 -> light
            else -> panel
        }
    } == wide)
    // Bottom controls over the viewfinder, with no trailing black band.
    check(portrait { _, y -> if (y < 160) black else light } == Crop(top = 0.2f))
    check(portrait { _, y -> if (y >= 640) black else light } == Crop(bottom = 0.8f))
    val landscape = Framing(Crop(left = 0.15f, right = 0.75f), automatic = true)
    check(landscape.forImage(800, 360) { x, _ -> if (x in 100..739) light else black } ==
        Crop(left = 100f / 800, right = 740f / 800))
    // Missing sensor angle does not prevent finding the viewfinder.
    check(previewTurns(0, null) == 0)
    check(portrait { _, y -> if (y in 200..679) light else black } == Crop(top = 0.25f, bottom = 0.85f))

    // No reliable bars, a blocked screenshot or a false separator must not
    // silently turn the preview into the entire screen.
    check(portrait { _, _ -> light } == saved)
    check(portrait { _, _ -> black } == saved)
    check(portrait { _, y -> if (y == 159) black else light } == saved)
    // Even two black lines at exactly 16:9 can belong to the scene.
    check(portrait { _, y -> if (y == 59 || y == 700) black else light } == saved)
    // A black stripe inside the scene must not override a clearer outer panel.
    check(portrait { _, y -> if (y in 60..699 && y !in 145..159) light else black } == wide)
    check(portrait { _, y -> if (y in 99..609) light else black } == saved)
    check(portrait { _, y -> if (y in 60..699) 0xff070707.toInt() else black } == saved)
    check(portrait { _, y -> if (y in 60..699) 0xff101010.toInt() else black } == saved)
    // A shadow adjoining the top panel must not look like a 3:2 frame. Unlike the panel, it has some texture.
    check(portrait { x, y ->
        when (y) {
            in 60..159 -> black or (x % 11)
            in 160..699 -> light
            else -> black
        }
    } == wide)
    // The round shutter button can reach into the picture.
    check(portrait { x, y -> if (y in 60..699 || (y in 680..720 && x in 150..210)) light else black } == wide)
    val inset = Crop(0.1f, 0.1f, 0.9f, 0.9f)
    check(!inset.canFollowBorders && Crop().canFollowBorders)
    check(adaptiveCrop(360, 800, inset) { _, _ -> error("Unsupported frame should stay fixed") } == null)
    check(auto.crop == saved)

    // Live: pan a 16:9 camera across a scene with a dark top, using a layout saved at 4:3.
    val screen = PreviewLayout(360, 800, 0)
    var live = LiveFraming()
    val clear = { _: Int, y: Int -> if (y in 60..699) light else black }
    val darkTop = { _: Int, y: Int -> if (y in 150..699) light else black }
    check(portrait(darkTop) == saved)
    check(live.area(screen, auto, 0, darkTop) == saved) // nothing found yet
    check(live.area(screen, auto, 500, clear) == wide)
    check(live.area(screen, auto, 1_000, darkTop) == saved) // seen only once
    check(live.area(screen, auto, 1_500, clear) == wide)
    check(live.area(screen, auto, 2_000, clear) == wide)
    for (i in 1..100) check(live.area(screen, auto, 2_000L + i * 500, darkTop) == wide)
    // A clear image always wins, such as after changing the aspect ratio.
    check(live.area(screen, auto, 53_000) { _, y -> if (y in 170..529) light else black } == square)
    check(live.area(screen, auto, 53_500, darkTop) == wide)
    // Don't carry a frame over to another layout, a Manual frame or a later session.
    check(live.area(screen, Framing(saved), 54_000, darkTop) == saved)
    check(live.area(screen, auto, 54_500, darkTop) == saved)
    live = LiveFraming()
    repeat(2) { live.area(screen, auto, 0, clear) }
    check(live.area(screen.copy(rotation = 2), auto, 0, darkTop) == saved)
    repeat(2) { live.area(screen, auto, 0, clear) }
    check(live.area(screen, auto, 30_000, darkTop) == wide)
    check(live.area(screen, auto, 60_001, darkTop) == saved)
    println("Automatic framing and fallback checks passed")
}
