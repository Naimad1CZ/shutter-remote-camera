# Preview design and device tests

## Capture and display

The watch bundle supports four [Pebble hardware platforms](https://github.com/coredevices/sdk-docs/blob/7d48dfb/source/_includes/hardware-platforms.html#L69-L112). The default **Colour when available** setting uses the display type sent by the watch on each request. **Always black & white** forces 1-bit transfers on Time 2 as well.

| Watch | Platform | Screen | Default preview |
| --- | --- | --- | --- |
| Pebble Time 2 | Emery | 200 × 228, 64 colours | 16 colours per frame |
| Pebble Classic and Steel | Aplite | 144 × 168, monochrome | 1 bit per pixel |
| Pebble 2 | Diorite | 144 × 168, monochrome | 1 bit per pixel |
| Pebble 2 Duo | Flint | 144 × 168, monochrome | 1 bit per pixel |

The Time 2 framebuffer stores one opaque GColor8 byte per pixel. Each red, green and blue component has four levels (0, 85, 170 and 255). Monochrome framebuffers pack eight pixels per byte, least significant bit first.

The [Core Devices phone app](https://github.com/coredevices/mobileapp/blob/e806799/libpebble3/src/commonMain/kotlin/io/rebble/libpebblecommon/metadata/WatchType.kt#L49-L67) lists Emery without Bluetooth Classic. Its [Pebble protocol connection uses BLE](https://github.com/coredevices/PebbleOS/blob/70b6c05/docs/subsystems/pp/transports.md#L1-L21). PebbleKit 2 routes messages through the user's Pebble phone app.

The Android accessibility service reads the viewfinder via [screenshot APIs](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#takeScreenshotOfWindow(int,%20java.util.concurrent.Executor,%20android.accessibilityservice.AccessibilityService.TakeScreenshotCallback)). The device camera remains under the control of its own app. During setup the detector samples across every row and column of the original screenshot before resizing it for the editor. It searches from the centre out for the innermost black separators above and below the scene or on either side. It checks the neighbouring lines for scene content, tolerates icons in the bars and can pick up one-pixel separators. The user checks the result before saving. Dark scenes and controls overlaid on the picture can still defeat the heuristic.

During setup and live preview, a sampled pixel counts as near-black if its red, green and blue values are all at most 14 out of 255. Ordinary lighting is enough. A very dark scene can blend into a control panel.

### Setup timing

The step 3 test waits four seconds to let the camera open and give the user time to aim. The optional combined test requests a screenshot first. Once the callback arrives, the app checks that the same camera window is still active and presses the shutter once. If Android blocks the screenshot but the same camera is still active, the shutter test can still run. A timeout or early return cancels the pending action.

Step 4 gives the user the same four seconds to choose an aspect ratio. During that time the app checks the saved camera window every 250 ms. It requests one screenshot once the four seconds have passed, the window ID, bounds and rotation have stayed the same for 1.25 seconds and Android's screenshot cooldown has elapsed. The app gives up after ten seconds. These checks cannot guarantee that a slow camera has finished drawing its first frame.

After a successful capture, a **Screenshot ready** message appears over the camera for up to 3.5 seconds while the app analyses the image. It passes touches through to the camera. The setup screenshot stays in memory and expires after two continuous minutes away from Shutter Remote. The review and manual editor have no foreground time limit.

### Auto and Fixed

The first review shows a read-only red frame. **Looks right** opts into Auto for frames that span the full width or height. If both dimensions are inset, the review offers a fixed frame because the detector can only follow one axis. **Adjust** opens the editor. Saving from the editor always selects Fixed, even without a drag. **Back** discards edits and restores the suggestion. Layouts saved before 0.7-preview stay Fixed.

Auto checks each live screenshot after selecting and rotating the saved frame. It looks for black rows above and below the scene, or black columns on the sides. It samples up to 15 points per candidate line and requires uniform black or near-black pixels, visible content on the inside and evidence of a control panel outside. A single black panel can suffice if the scene reaches the opposite edge. Two thin separators can also work against flat grey controls.

The detected area can move or expand beyond the original frame. Its span must match the saved span or a common camera aspect ratio (1:1, 5:4, 4:3, 3:2, 16:9 or 2:1), within 1% of the cross dimension or two pixels, whichever is larger. For dark scenes, missing borders or other uncertain results, Auto uses the saved frame for that image. Live detection never rewrites the saved frame. Fixed skips the live scan entirely.

### Rotation and saved layouts

Each confirmed rectangle is stored as fractions of the screenshot, together with the original pixel dimensions and the camera's [display rotation](https://developer.android.com/reference/android/view/Display#getRotation()). The screenshot API supplies pixels but no physical phone angle. The app checks the camera window, bounds and display rotation before and after the capture and again before sending a frame.

An exact layout match takes priority, followed by the closest size at the same rotation, then the closest rotated size. The distance is the larger of the two relative dimension differences. Fixed wins a tie with Auto. For a different rotation, the phone maps the rectangle using [Android's coordinate transform](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-15.0.0_r1/core/java/android/util/RotationUtils.java#L100-L145). A quarter turn exchanges width and height and moves the crop's offset to the corresponding edge. The app tolerates a 3% change on each axis for differences in system bars. Larger changes, such as a foldable opening onto another screen, need their own calibration. Repeating setup replaces the rectangle and mode for that size and rotation only. Changing the saved camera or switching to a new Pebble companion requires fresh consent.

Some cameras leave the interface in portrait as the phone turns. An [orientation listener](https://developer.android.com/reference/android/view/OrientationEventListener) tracks the physical angle during preview and stops four seconds after the last capture request. Only the small image sent to the watch is turned, accounting for the rotation already applied by Android. With no stable sensor reading yet, the app uses the screenshot as displayed. Auto still checks the borders. Their position helps locate the viewfinder, but cannot reliably distinguish left from right or identify an upside-down scene.

### Timing and framing

The watch targets a 500 ms interval between requests with only one outstanding frame. A slow transfer delays the next request without building up a queue. The watch keeps updating during the three-second countdown, gives the shutter priority when it fires and ignores stale replies. An unanswered request times out after eight seconds. If the camera is unavailable, the watch clears the last frame and checks once per second for up to ten seconds. Press **Down** to cancel at any time.

The phone spaces screenshots at least 1,050 ms apart on [Android 11](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-11.0.0_r1/core/java/android/accessibilityservice/AccessibilityService.java#L654) and 350 ms apart on [Android 12 and later](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-12.0.0_r1/core/java/android/accessibilityservice/AccessibilityService.java#L688). Actual refresh rate also depends on capture, encoding and Bluetooth transfer time.

The watch fits the whole selected image on screen and centres it on black. A 3∶4 portrait uses 171 × 228 pixels on Time 2 and 126 × 168 on the monochrome models. A 4∶3 landscape uses 200 × 150 and 144 × 108 respectively. Countdown and status messages use the bottom bar if there is room. Otherwise the watch temporarily scales the whole image down above the text. No part of it is hidden.

These emulator screenshots use a test image with a white perimeter and four marked corners. All four edges stay visible, including during the timer.

| Watch | Portrait | Landscape | Countdown |
| --- | --- | --- | --- |
| Time 2 | ![Colour portrait with black sides](docs/border-portrait.png) | ![Colour landscape with black bars above and below](docs/border-landscape.png) | ![Countdown below the complete colour portrait](docs/countdown.png) |
| 2 Duo | ![Monochrome portrait with black sides](docs/mono-portrait.png) | ![Monochrome landscape with black bars above and below](docs/mono-landscape.png) | ![Countdown below the complete monochrome portrait](docs/mono-countdown.png) |

## Frame format

The existing command key 1, shoot value 1, and shutter result key 2 are unchanged. A preview request contains command value 2, a one-byte token under key 3 and an unsigned byte under key 5 indicating the display type (0 for monochrome, 1 for colour). The phone treats a missing key 5 as colour for compatibility with the Time 2-only v1.2 watch app. The reply is a byte array under key 4.

| Offset | Meaning |
| --- | --- |
| 0 | Request token |
| 1 | Status. A nonzero status ends the message here. |
| 2 | Bit 0 selects colour, bit 1 selects run-length encoding |
| 3, 4 | Width and height in pixels |
| 5 onward | For colour only, 16 opaque GColor8 palette entries followed by packed data. Monochrome starts its packed data at byte 5. |

Status codes 1–6 mean setup required, camera unavailable, screenshot failed, service off, Android too old, and retry. Pixels are continuous across rows, high bit or nibble first. A monochrome 1 is white. Colour uses a 16-entry palette chosen from the 64 display colours for each image. The phone applies ordered dithering in both modes.

The phone scales the selected area to fit the following bounds before encoding. The largest raw frames fit into a single AppMessage even with 8 bytes of dictionary overhead. Each AppMessage may span multiple Bluetooth packets.

| Target and mode | Maximum bounds | Largest raw frame | Inbox |
| --- | --- | ---: | ---: |
| Time 2, colour | 108 × 144 or 144 × 108 | 7,797 B | 8,192 B |
| Time 2, forced monochrome | 144 × 192 or 192 × 144 | 3,461 B | 8,192 B |
| Monochrome watch, either setting | 144 × 168 | 3,029 B | 3,072 B |

For compression, each control byte encodes a length of 1–128 in the low seven bits plus one. With bit 7 set, repeat the next byte. Otherwise copy that many literal bytes. The watch decodes directly into its packed frame buffer with bounds checks. The palette stays uncompressed.

## Radio traffic and power

The phone uses run-length encoding only if it saves at least one eighth of the packed pixel data. That cutoff is a starting point for hardware measurements. On complex frames, the phone can skip compression and the watch can copy the packed data directly.

These Time 2 measurements used the Kotlin encoder with bilinearly resized sample photos on a desktop. Counts include the preview header and palette, excluding dictionary and Bluetooth overhead.

| Sample | Mono raw | Mono transmitted | Colour raw | Colour transmitted |
| --- | ---: | ---: | ---: | ---: |
| Matplotlib grace_hopper.jpg | 3,047 B | 2,192 B | 6,879 B | 5,656 B |
| scikit-learn china.jpg | 3,077 B | 2,090 B | 6,933 B | 5,651 B |
| scikit-learn flower.jpg | 3,077 B | 1,874 B | 6,933 B | 5,331 B |

The savings depend on the scene. The host tests also include noisy inputs where raw packing wins. Byte counts alone cannot determine battery life. The display, radio, CPU, packet retries and active time all contribute.

## Checks on real devices

### Android setup

- With three-button navigation enabled, scroll to **Troubleshooting** and tap it. Check the review and editor buttons in portrait and landscape. All controls should stay clear of the system bars.
- Try both **Test photo + preview** and **Set up preview**. Change the aspect ratio within four seconds. Check that the message appears over the camera, that you can still tap the camera controls and that only the combined test takes a photo.
- Return to the app immediately after capture. Leave the review open for more than two minutes, then tap **Adjust**. Switch away from the editor for under two minutes and check that your edits survive. Leave again for over two minutes and check that the screenshot expires.

### Watch preview

1. With preview off, test instant capture and timer cancellation. Confirm the saved photo in the native camera.
2. Try a scene in ordinary light with black borders. Choose **Looks right**, then switch between 4:3, 16:9 and square. Check the edges on the watch and cover the lens to check fallback. Repeat with **Adjust** and **Save** or **Update** and verify that the frame stays fixed. Test cancellation, reset and a camera that blocks capture if available.
3. With **Colour when available** selected, switch from Time 2 to a monochrome watch and back. Verify that colour returns automatically. Try **Always black & white** on Time 2. Check framing, lag and shutter response during transfer. Change app, lock the phone and turn preview off. Verify no further images arrive. Check that the watch discards stale images and that a disconnect leaves shutter-only operation usable after reconnecting.
4. Press **Down** with the camera closed. Open it within ten seconds and check that the preview starts. Repeat without opening the camera and check that the watch stops waiting. Move the camera during the countdown and check that the view changes until the shutter fires.
5. Turn the phone in both directions with an asymmetric crop. Check that the viewfinder stays upright with all four edges visible. Try a camera with a portrait-locked interface. Save a separate layout in landscape or on a second screen and verify that the original still works.
6. To isolate compression cost, compare the default build against a test build that uses `val payload = packed` in `PreviewCodec.encode`. Use the same scenes, mode, brightness, charge range, phone distance and received frame count. Record elapsed time, bytes and watch energy per delivered frame using a power monitor if available. Compare equal-duration runs as well, including a preview-off baseline. Repeat to distinguish real differences from battery gauge noise.
