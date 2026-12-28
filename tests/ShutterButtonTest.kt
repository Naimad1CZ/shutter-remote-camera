package com.jojo.pebbleshutter

// 1080 × 2400 at 420 dpi. The shutter is in the middle, between the gallery and the camera switch.
private const val DENSITY = 2.625f

private fun shutter(id: String?, label: String?, x: Int, y: Int, size: Int = 210, landscape: Boolean = false): Boolean {
    val tap = CameraTap("camera", id?.let { "camera:id/$it" }, label, x - size / 2, y - size / 2, x + size / 2, y + size / 2)
    return if (landscape) tap.looksLikeShutter(2400, 1080, DENSITY) else tap.looksLikeShutter(1080, 2400, DENSITY)
}

fun main() {
    // By name, wherever the button is
    check(shutter("shutter_button", "Vyfotit", 540, 2000))
    check(shutter("shutter_button", "Night mode", 200, 300)) // the internal name decides
    check(shutter("take_photo", null, 900, 500))
    check(shutter(null, "Take picture", 540, 2000))
    check(!shutter("camera_switch_button", "Switch to rear camera", 860, 2000))
    check(!shutter("camera_switch_button", null, 540, 2000)) // even in the middle
    check(!shutter(null, "Switch to front camera", 540, 2000))
    check(!shutter("capture_mode_button", null, 540, 2000))
    check(!shutter("thumbnail_button", "Last photo taken", 220, 2000))
    check(!shutter(null, "Last capture", 220, 2000))

    // By place, for translated labels and cameras that don't name their buttons
    check(shutter(null, null, 540, 2000))
    check(shutter("center_button", "Pořídit snímek", 540, 1950))
    check(!shutter(null, "Přepnout na zadní fotoaparát", 860, 2000))
    check(!shutter(null, null, 220, 2000))
    check(!shutter(null, "Portrét", 540, 2200, size = 100)) // a mode tab, too small
    check(!shutter(null, null, 540, 1000)) // the viewfinder
    check(!shutter(null, null, 540, 200))
    // Held sideways, the shutter can be on either side
    check(shutter(null, null, 2000, 540, landscape = true))
    check(shutter(null, null, 400, 540, landscape = true))
    check(!shutter(null, null, 2000, 860, landscape = true))
    check(!shutter(null, null, 1200, 540, landscape = true))
    println("Shutter button checks passed")
}
