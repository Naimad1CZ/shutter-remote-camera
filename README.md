<p align="center"><img src="store/icon-large-144.png" width="144" alt="Shutter Remote"></p>

# Shutter Remote with camera preview

Use a **Pebble Time 2**, **Pebble Classic or Steel**, **Pebble 2** or **Pebble 2 Duo** to frame a shot and press the shutter in your usual Android camera app. The camera app still takes, processes and saves the photo. The watch receives a small copy of the viewfinder for framing.

This development branch adds optional preview to [Jojo's Shutter Remote](https://github.com/jojo-pebble/shutter-remote). Install both apps from this branch. The upstream 1.1 release only supports shutter control.

## Get started

1. Install the Android debug APK built from this branch. Shutter control works on Android 8 or later. Preview requires Android 11 or later and a camera app that allows screenshots.
2. Open [shutter-remote.pbw](watch/shutter-remote.pbw) with the Pebble phone app. Allow the Android companion to communicate with your watch if prompted.
3. In **Shutter Remote** on the phone, enable its accessibility service. If Android disables the switch for a sideloaded app, review the app's permissions before choosing **Allow restricted settings** in Android's app info menu.
4. In step 2 of the app, tap **Open camera** and press the shutter once. This takes a photo and teaches Shutter Remote which button to press. You're ready to use the shutter from your watch.

The development builds share the original Android package name and watch UUID. Android rejects an update signed with another key. If you choose to uninstall the old phone app to test a different build, its setup will be lost. Installing the watch build replaces the original watch app.

## Optional test and watch preview

You can set up preview in the same visit as the test photo, or skip the photo entirely.

| What you want | What to tap | What happens |
| --- | --- | --- |
| Test the shutter | Step 3 → **Take test photo** | You have four seconds to aim. The app presses the shutter without requesting a screenshot. |
| Test and set up preview together | Step 3 → **Also set up watch preview** → **Test photo + preview** | After four seconds, the app takes one screenshot just before pressing the shutter. This avoids capturing the camera's photo review. |
| Set up preview without a photo | Step 4 → **Set up preview** or **Add or update layout** | The app takes one screenshot after four seconds. It may wait a little longer if the camera is still opening or rotating. |

### Check the red frame

1. Shutter Remote takes a screenshot after four seconds. You can use that time to aim. Avoid very dark scenes. After the buzz or the **Screenshot ready** message, return to Shutter Remote within two minutes. You can take your time once the frame is on screen.
2. Check that the automatically detected frame includes exactly just the full scene. If the scene is missing, tap **Cancel**. Your camera may block screenshots.
3. Choose how to frame the watch preview. **Auto and Fixed both rotate with the screen.** Your camera still takes the original photo.
   - **Looks right** accepts the suggestion. **Auto** uses clear black borders to follow changes in aspect ratio. If the borders are unclear, it uses the saved frame. If the frame spans neither the full width nor the full height of the screenshot, the screen explains that the area will stay fixed.
   - **Adjust** lets you drag the edges or corners to resize, drag inside to move, or choose **Full image**. Tap **Save** or **Update** to keep a **Fixed** area, even if you leave the suggestion unchanged. **Back** restores the suggestion.
4. Keep the phone unlocked with the camera open. Press **Down** on your watch. If the camera is closed, you have 10 seconds to open it. Press **Down** again to stop waiting. Black bars preserve the entire selected area.

### Which layout will the watch use?

Start with one layout. Once you’ve saved it, you can test **Auto** by turning your phone or changing the camera’s aspect ratio while watching the preview on your Pebble. If the whole scene still fits, you’re all set.

If the frame no longer fits, use **Add or update layout** in step 4 with the camera in that position. Each diagram shows a saved frame in orange. You can save one frame per screenshot size and screen rotation. For example, if those stay the same, saving a **Fixed** frame for 16:9 replaces your 4:3 frame. **Auto** can handle both with one layout when it detects the black borders.

The phone first looks for the same screenshot size and display rotation. Next it tries the closest size at that rotation. Finally it tries rotating another saved layout to fit. Width and height must each match within 3%. If nothing fits, set up a layout for the new screen.

Some cameras keep the interface in portrait when turned sideways. The phone uses its orientation sensor when available to turn the picture on the watch. If the phone is lying flat or the sensor is unavailable, check the orientation on the watch.

**Upgrading from before 0.7-preview?** Older layouts stay Fixed. To enable Auto for one of them, open step 4, tap **Add or update layout** and choose **Looks right** when the suggested frame fits. If your last setup was in 0.4-preview or earlier, use **Set up preview** to enable rotation.

Under **Preview settings**, **Colour when available** sends 16 colours to Pebble Time 2 and a 1-bit preview to monochrome watches. Select **Always black & white** for smaller transfers on Time 2.

## Watch controls

| Watch button | Action |
| --- | --- |
| Up | Switch between instant and a three-second timer |
| Middle | Press the shutter, start a countdown or cancel a running countdown |
| Down | Show or hide the preview |

Preview starts off. When enabled it keeps updating through the countdown, pauses for the shutter and resumes after the reply. The watch targets two frames per second. Bluetooth speed and capture time can reduce this rate. Android 11 allows about one screenshot per second. A short vibration acknowledges a shutter press. A double vibration indicates a problem. The phone cannot verify that the camera saved the file.

## Privacy and troubleshooting

- On Android 14 and later, Shutter Remote requests a screenshot of the camera window. Android 11–13 capture the whole display. The app checks for the saved camera and rejects other visible app windows, but notifications and overlays can still appear inside the selected area.
- The setup image stays in memory. Shutter Remote saves the frame coordinates, Auto or Fixed mode, screenshot dimensions, display rotation, camera and Pebble app names and colour preference. It sends previews via the Pebble phone app only in response to watch requests. A camera's built-in photo review or menus could appear in the preview. Choose **Adjust** and save a Fixed area to limit which part of the screen can appear.
- Press **Down** again or close the watch app to stop requesting frames. In step 4, **Preview settings → Turn off preview and forget layouts** revokes consent and clears all saved layouts. Changing the saved camera also clears them.
- Repeat setup after switching Pebble phone apps. If capture is blocked or the watch cannot receive large messages, shutter control remains available. Try black and white if colour transfers are slow.

## Build and test

- **Phone** • Open the project in Android Studio or use JDK 25, Gradle 9.6.0 and Android SDK 37.0. Run `gradle :app:assembleDebug :app:lintDebug`. The APK is in `app/build/outputs/apk/debug/`.
- **Watch** • Run `pebble build` inside `watch/` with the Pebble SDK (tested with 4.44). Install `watch/build/watch.pbw` with the phone app or use `pebble install --cloudpebble watch/build/watch.pbw` from the repository root.
- **Host checks** • With Kotlin CLI, Java and a C11 compiler available, run `./tests/run.sh`. This checks black-bar detection, layout selection, crop and pixel rotation, malformed packets and real Kotlin encoder output against the watch's C decoder.

See [Preview design and device tests](PREVIEW.md) for the frame format, compression results and battery test procedure.
