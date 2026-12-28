package com.jojo.pebbleshutter

private fun PreviewLayout.resolveCrop(saved: List<SavedCrop>) = resolveFraming(saved)?.crop

fun main() {
    val portrait = PreviewLayout(1080, 2400, 0)
    val left = PreviewLayout(2400, 1080, 1)
    val inverted = PreviewLayout(1080, 2400, 2)
    val right = PreviewLayout(2400, 1080, 3)
    val layouts = listOf(portrait, left, inverted, right)
    check(portrait.title == "Portrait · 0°" && portrait.sizeLabel == "1080 × 2400")
    check(left.title == "Landscape · 90°" && right.title == "Landscape · 270°")
    val crops = listOf(
        Crop(0.125f, 0.25f, 0.75f, 0.625f),
        Crop(0.25f, 0.25f, 0.625f, 0.875f),
        Crop(0.25f, 0.375f, 0.875f, 0.75f),
        Crop(0.375f, 0.125f, 0.75f, 0.75f)
    )
    // Check an asymmetric manual crop from every possible starting orientation.
    for ((index, layout) in layouts.withIndex()) {
        val saved = SavedCrop(layout, crops[index])
        check(SavedCrop.decode(saved.encode()) == saved)
        for ((target, current) in layouts.withIndex()) {
            check(current.resolveCrop(listOf(saved)) == crops[target])
        }
    }
    check(SavedCrop.decode("bad") == null)
    check(SavedCrop.decode("1080,2400,0,0,NaN,1,1") == null)
    check(SavedCrop.decode("1080,2400,0,0.8,0.1,0.7,0.8") == null)
    val saved = listOf(SavedCrop(portrait, crops[0]))
    val old = checkNotNull(SavedCrop.decode("1080,2400,0,0.125,0.25,0.75,0.625"))
    check(old == saved.single() && !old.automatic)
    check(SavedCrop.decode(old.encode() + ",unknown") == null)
    val auto = old.copy(automatic = true)
    check(SavedCrop.decode(auto.encode()) == auto)
    check(left.resolveFraming(listOf(auto)) == Framing(crops[1], automatic = true))
    // Saving a fixed override must stop detection, even with identical coordinates.
    val fixed = SavedCrop(left, crops[1])
    val choice = left.resolveFraming(listOf(auto, fixed))!!
    check(choice == Framing(crops[1]))
    check(choice.forImage(left.width, left.height) { _, _ -> error("Fixed frames must not scan pixels") } == crops[1])
    val unfolded = PreviewLayout(1768, 2208, 0)
    check(unfolded.resolveCrop(saved) == null)
    check(unfolded.resolveFraming(listOf(auto)) == null)
    check(left.copy(width = 2380).resolveCrop(saved) == crops[1])
    check(left.copy(rotation = 0).resolveCrop(saved) == null)
    val landscapeOverride = Crop(left = 0.05f, right = 0.8f)
    val calibrated = saved + SavedCrop(left, landscapeOverride) + SavedCrop(unfolded, Crop())
    check(left.resolveCrop(calibrated) == landscapeOverride)
    check(left.copy(width = 2380).resolveCrop(calibrated) == landscapeOverride)
    check(portrait.resolveCrop(calibrated) == crops[0])
    check(unfolded.resolveCrop(calibrated) == Crop())

    // A second rotation overrides the first only in that orientation. In particular,
    // a fixed landscape frame cannot take over an auto default for the other side.
    val override = SavedCrop(left, landscapeOverride)
    val perRotation = listOf(auto, override, SavedCrop(unfolded, Crop()))
    check(left.resolveFraming(perRotation) == Framing(landscapeOverride))
    check(right.resolveFraming(perRotation) == Framing(crops[3], true))
    check(inverted.resolveFraming(perRotation) == Framing(crops[2], true))
    check(right.copy(width = 2380).resolveFraming(perRotation) == Framing(crops[3], true))
    // The first save can itself be in landscape. A foldable's other screen has its own fallback.
    val landscapeFirst = listOf(override, auto, SavedCrop(unfolded, Crop()))
    check(right.resolveFraming(landscapeFirst) == Framing(landscapeOverride.turned(2)))
    check(PreviewLayout(2208, 1768, 3).resolveCrop(landscapeFirst) == Crop())

    // The rules shown under "How layouts are chosen" must match the runtime lookup.
    // 3% is inclusive on both axes. Prefer same rotation even when a rotated crop
    // would fit exactly, then fall back to the rotated one outside that tolerance.
    val slightlySmaller = PreviewLayout(2400, 1000, 1)
    val alternatives = listOf(SavedCrop(PreviewLayout(1030, 2400, 0), crops[0]),
        SavedCrop(slightlySmaller, landscapeOverride))
    check(PreviewLayout(2400, 1030, 1).resolveCrop(alternatives) == landscapeOverride)
    check(PreviewLayout(2400, 1031, 1).resolveCrop(alternatives) == crops[1])
    check(PreviewLayout(2473, 1000, 1).resolveCrop(alternatives) == null)
    val closest = SavedCrop(PreviewLayout(2390, 1020, 1), Crop())
    check(PreviewLayout(2400, 1030, 1).resolveCrop(alternatives + closest) == closest.crop)
    // Saving order must not decide whether the same frame can expand.
    val tie = listOf(SavedCrop(PreviewLayout(1000, 2000, 0), Crop(), automatic = true),
        SavedCrop(PreviewLayout(1010, 2000, 0), crops[0]))
    val middle = PreviewLayout(1000, 2040, 0)
    check(middle.resolveFraming(tie) == Framing(crops[0]))
    check(middle.resolveFraming(tie.reversed()) == Framing(crops[0]))

    check(deviceQuarterTurn(-1, null) == null)
    check(deviceQuarterTurn(358, 3) == 0)
    check(deviceQuarterTurn(42, 0) == 0)
    check(deviceQuarterTurn(46, 1) == 1)
    check(deviceQuarterTurn(-1, 2) == 2)
    check(previewTurns(1, null) == 0)
    for (rotation in 0..3) {
        val physical = deviceQuarterTurn((360 - rotation * 90) % 360, null)
        check(previewTurns(rotation, physical) == 0) // screenshot already upright
        check(previewTurns(0, physical) == (4 - rotation) % 4) // portrait lock
        // Same physical orientation, from every possible raw display rotation.
        // Only the miniature sent to the watch should be turned after cropping.
        val ownFrame = if (rotation == 1) landscapeOverride else crops[rotation]
        for ((displayRotation, raw) in layouts.withIndex()) {
            val turns = previewTurns(displayRotation, physical)
            check(raw.upright(turns) == layouts[rotation])
            check(raw.upright(turns).upright(-turns) == raw)
            check(crops[displayRotation].turned(turns) == crops[rotation])
            check(crops[rotation].turned(-turns) == crops[displayRotation])
            val chosen = checkNotNull(raw.resolveFraming(perRotation, turns))
            check(chosen.automatic == (rotation != 1))
            check(chosen.crop == ownFrame.turned(-turns))
            check(raw.resolveFraming(listOf(auto), turns) == Framing(crops[displayRotation], true))
        }
    }
    // With no sensor reading, the on-screen orientation is the only one available.
    check(portrait.resolveFraming(perRotation, previewTurns(0, null)) == Framing(crops[0], true))
    val expected = listOf(
        intArrayOf(1, 2, 3, 4, 5, 6), intArrayOf(4, 1, 5, 2, 6, 3),
        intArrayOf(6, 5, 4, 3, 2, 1), intArrayOf(3, 6, 2, 5, 1, 4)
    )
    for (turns in 0..3) {
        val pixels = rotatePreview(expected[0].copyOf(), 3, 2, turns)
        check(pixels.contentEquals(expected[turns]))
        val spec = PreviewCodec.frameSpec(3000, 4000, WatchScreen(144, 168, false), true, turns)
        check(spec == if (turns % 2 == 0) PreviewCodec.FrameSpec(126, 168, false)
            else PreviewCodec.FrameSpec(144, 108, false))
    }
    println("Preview layout, saved crop and rotation checks passed")
}
