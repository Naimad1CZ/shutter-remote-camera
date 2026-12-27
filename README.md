<p align="center"><img src="store/icon-large-144.png" width="144" alt="Shutter Remote"></p>

# Shutter Remote with camera preview

Use a **Pebble Time 2**, **Pebble Classic or Steel**, **Pebble 2** or **Pebble 2 Duo** to frame a shot and press the shutter in your usual Android camera app. The camera app still takes, processes and saves the photo. The watch receives a small copy of the viewfinder for framing.

This development branch adds optional preview to [Jojo's Shutter Remote](https://github.com/jojo-pebble/shutter-remote). Install both apps from this branch. The upstream 1.1 release only supports shutter control.

## Get started

1. Install the Android debug APK built from this branch. Shutter control works on Android 8 or later. Preview requires Android 11 or later and a camera app that allows screenshots.
2. Open [shutter-remote.pbw](watch/shutter-remote.pbw) with the Pebble phone app. Allow the Android companion to communicate with your watch if prompted.
3. In **Shutter Remote** on the phone, enable its accessibility service. Teach it the camera's shutter button and try a test photo. If Android disables the switch for a sideloaded app, review the app's permissions before choosing **Allow restricted settings** in Android's app info menu.
4. To use the shutter alone, leave step 4 off. For a live viewfinder, follow the preview setup below.

The development builds share the original Android package name and watch UUID. Android rejects an update signed with another key. If you choose to uninstall the old phone app to test a different build, its setup will be lost. Installing the watch build replaces the original watch app.

## Set up the viewfinder

Step 4 defaults to **Colour when available**. The phone sends a 16-colour preview to Pebble Time 2 and a 1-bit preview to black-and-white watches. Switching watches leaves your preference unchanged. Choose **Always black & white** for smaller transfers on Time 2.

**Upgrading from 0.4-preview or earlier?** Your current crop still works in the original orientation. Repeat step 4 once to enable automatic crop rotation. Earlier builds did not save the screen dimensions or rotation. If black and white was selected in an earlier build, choose **Colour when available** to switch to automatic selection.

1. In step 4, tap **Open camera and capture preview**. Point the phone at a bright, detailed scene and leave the camera open for four seconds.
2. Return to Shutter Remote within two minutes. Check that the suggested red rectangle includes **all four corners of the scene**. Dark parts of the scene can be mistaken for camera controls. Drag edges or corners to resize it, drag inside it to move it, or tap **Full image** to start over. If the scene is black even though the controls are visible, cancel. Your camera may block capture.
3. Check the camera and Pebble app package names, then tap **Save & enable**. Reopen the camera and keep the phone awake and unlocked.
4. Press **Down** on the watch. If the camera is closed, you have 10 seconds to open it. Press **Down** again to stop waiting. The whole selected area fits on the screen. Black bars at the sides or above and below preserve the framing.

### Rotating the phone

The saved rectangle follows the display when you rotate the phone. For cameras that lock the screen in portrait, the phone uses its orientation sensor when available to turn the picture on the watch. If the phone is lying flat or sensor readings are unavailable, check the orientation on the watch.

If the controls move differently or you use another screen on a foldable, **repeat step 4 in that layout**. You can save several rectangles. Shutter Remote picks the matching one automatically. Saving again at the same screenshot size and display rotation replaces that rectangle, including when you change the camera's aspect ratio.

## Watch controls

| Watch button | Action |
| --- | --- |
| Up | Switch between instant and a three-second timer |
| Middle | Press the shutter, start a countdown or cancel a running countdown |
| Down | Show or hide the preview |

Preview starts off. When enabled it keeps updating through the countdown, pauses for the shutter and resumes after the reply. The watch targets two frames per second. Bluetooth speed and capture time can reduce this rate. Android 11 allows about one screenshot per second. A short vibration acknowledges a shutter press. A double vibration indicates a problem. The phone cannot verify that the camera saved the file.

## Privacy and troubleshooting

- On Android 14 and later, Shutter Remote requests a screenshot of the camera window. Android 11–13 capture the whole display. The app checks for the saved camera and rejects other visible app windows, but notifications and overlays can still appear inside the selected area.
- The setup image stays in memory. Shutter Remote saves the crop coordinates, screenshot dimensions, display rotation, camera and Pebble app names and colour preference. It sends cropped images via the Pebble phone app only in response to watch requests. A camera's built-in photo review or menus could appear inside the crop.
- Press **Down** again or close the watch app to stop requesting frames. In step 4, **Turn off and forget preview** revokes consent and clears all saved layouts. Changing the saved camera also clears them.
- Repeat setup after switching Pebble phone apps. If capture is blocked or the watch cannot receive large messages, shutter control remains available. Try black and white if colour transfers are slow.

## Build and test

- **Phone** • Open the project in Android Studio or use JDK 25, Gradle 9.6.0 and Android SDK 37.0. Run `gradle :app:assembleDebug :app:lintDebug`. The APK is in `app/build/outputs/apk/debug/`.
- **Watch** • Run `pebble build` inside `watch/` with the Pebble SDK (tested with 4.44). Install `watch/build/watch.pbw` with the phone app or use `pebble install --cloudpebble watch/build/watch.pbw` from the repository root.
- **Host checks** • With Kotlin CLI, Java and a C11 compiler available, run `./tests/run.sh`. This checks black-bar detection, layout selection, crop and pixel rotation, malformed packets and real Kotlin encoder output against the watch's C decoder.

See [Preview design and device tests](PREVIEW.md) for the frame format, compression results and battery test procedure.
