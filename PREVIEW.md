# Preview design and device tests

## Capture and display

The watch bundle supports four [Pebble hardware platforms](https://github.com/coredevices/sdk-docs/blob/7d48dfb/source/_includes/hardware-platforms.html#L69-L112). The default **Colour when available** setting uses the display type sent by the watch on each request. **Always black & white** forces 1-bit transfers on Time 2 as well.

| Watch | Platform | Screen | Default preview |
| --- | --- | --- | --- |
| Pebble Time 2 | Emery | 200 × 228, 64 colours | All 64 colours |
| Pebble Classic and Steel | Aplite | 144 × 168, monochrome | 1 bit per pixel |
| Pebble 2 | Diorite | 144 × 168, monochrome | 1 bit per pixel |
| Pebble 2 Duo | Flint | 144 × 168, monochrome | 1 bit per pixel |

The Time 2 framebuffer stores one opaque GColor8 byte per pixel. Each red, green and blue component has four levels (0, 85, 170 and 255). Monochrome framebuffers pack eight pixels per byte, least significant bit first.

The [Core Devices phone app](https://github.com/coredevices/mobileapp/blob/e806799/libpebble3/src/commonMain/kotlin/io/rebble/libpebblecommon/metadata/WatchType.kt#L49-L67) lists Emery without Bluetooth Classic. Its [Pebble protocol connection uses BLE](https://github.com/coredevices/PebbleOS/blob/70b6c05/docs/subsystems/pp/transports.md#L1-L21). PebbleKit 2 routes messages through the user's Pebble phone app.

The Android accessibility service reads the viewfinder via [screenshot APIs](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#takeScreenshotOfWindow(int,%20java.util.concurrent.Executor,%20android.accessibilityservice.AccessibilityService.TakeScreenshotCallback)). The device camera remains under the control of its own app. During setup the detector samples across every row and column of the original screenshot before resizing it for the editor. It searches from the centre out for the innermost black separators above and below the scene or on either side. It checks the neighbouring lines for scene content, tolerates icons in the bars and can pick up one-pixel separators. A camera fills its panels with one exact colour, while even a very dark scene has some noise. So the detector looks for that colour first and for anything close to black second. If it finds only one of two edges, it continues to the next common shape (1:1, 4:3 or 16:9) that contains the visible scene. The log shows the frame and how much of each part of the screen was black, but no picture. The user checks the result before saving. Dark scenes and controls overlaid on the picture can still defeat the heuristic.

During setup and live preview, a sampled pixel counts as near-black if its red, green and blue values are all at most 14 out of 255. Ordinary lighting is enough. A very dark scene can blend into a control panel.

### Setup timing

The step 3 test waits four seconds to let the camera open and give the user time to aim. The optional combined test requests a screenshot first. Once the callback arrives, the app checks that the same camera window is still active and presses the shutter once. If Android blocks the screenshot but the same camera is still active, the shutter test can still run. A timeout or early return cancels the pending action.

Step 4 waits four seconds for initial setup. After the first save, **Test preview** and **Add or update layout** each wait 12 seconds. The app checks the camera window every 250 ms. It requests one screenshot once the countdown finishes, the window ID, bounds and rotation have stayed the same for 1.25 seconds and Android's screenshot cooldown has elapsed. It gives up six seconds after the countdown. These checks cannot guarantee that a slow camera has finished drawing its first frame.

After a successful capture, a **Screenshot ready** message appears over the camera for up to 3.5 seconds while the app analyses the image. It passes touches through to the camera. The setup screenshot stays in memory and expires after two continuous minutes away from Shutter Remote. The review and manual editor have no foreground time limit.

**Test preview** uses the live layout selection and border detection on the original screenshot. The result shows the upright crop at phone resolution, without simulating watch colour quantisation or Bluetooth transfer. If no saved layout fits, the test identifies the suggested rectangle as a new setup. No test presses the shutter in step 4. The only paths that update preferences require the user to confirm a new layout or a manual edit.

### Auto and Manual

The first review shows a read-only red frame. **Looks right** opts into Auto for frames that span the full width or height. If both dimensions are inset, the review offers a fixed frame because the detector can only follow one axis. **Adjust** opens the editor. Saving from the editor always selects Manual, even without a drag. **Back** discards edits and restores the suggestion. Layouts saved before 0.7-preview stay Manual.

Auto checks each live screenshot after selecting and rotating the saved frame. It looks for black rows above and below the scene, or black columns on the sides. It samples up to 15 points per candidate line and requires at least 11 of them to have the same exact black, no such line on the inside and evidence of a control panel outside. A single black panel can suffice if the scene reaches the opposite edge. Two thin separators can also work against flat grey controls.

The detected area can move or expand beyond the original frame. Its span must match the saved span or a common camera aspect ratio (1:1, 5:4, 4:3, 3:2, 16:9 or 2:1), within 1% of the cross dimension or two pixels, whichever is larger. If the borders are unclear, for example because the edge of the scene is dark, Auto keeps the last frame it found in two images in a row. If there is none yet, or the preview has been off for 30 seconds, it uses the saved frame. Live detection never rewrites the saved frame. Manual skips the live scan entirely.

### Rotation and saved layouts

The screenshot API supplies pixels but no physical phone angle. The app combines the [display rotation](https://developer.android.com/reference/android/view/Display#getRotation()) and the [orientation listener](https://developer.android.com/reference/android/view/OrientationEventListener) reading to account for camera apps that keep the interface in portrait. It starts listening shortly before a setup or test capture and on live watch requests. It stops four seconds after the last request to track orientation. Without a stable reading the app uses the screenshot as displayed.

Layout dimensions and crop fractions are stored in upright coordinates. Quarter turns exchange width and height. The app maps the selected rectangle back to the original screenshot for the live scan. The watch path rotates only the downscaled crop. The editor and phone test rotate the scaled screenshot together with the frame. The app checks the camera window before and after the capture and again before sending a watch frame.

The first save establishes a default. Additional layouts override it for their own rotations. Exact size and rotation win, followed by the closest compatible size at the same rotation, then the earliest compatible layout rotated to fit. The distance is the larger of the two relative dimension differences. Manual wins a same-rotation distance tie with Auto. Both dimensions must match within 3%. A different screen on a foldable may need a separate calibration.

Editing a layout keeps its place in the saved order. Older versions used an unordered set, so existing layouts keep their previous display order on upgrade, sorted by rotation, width and height. Changing the saved camera or switching to a new Pebble companion requires fresh consent.

### Timing and framing

The watch asks for a new frame at most every 330 ms, with only one outstanding. The phone sets the actual rate. It takes a screenshot every 350 ms by default, or every 500 or 1,000 ms if you choose 2 or 1 updates per second. A slow transfer delays the next request without building up a queue. The watch keeps updating during the three-second countdown, gives the shutter priority when it fires and ignores stale replies. While nothing changes, the phone answers only every two seconds. An unanswered request times out after four seconds. The watch then asks again and leaves the last frame on screen. It stops the preview after three failures in a row. If the camera is unavailable, the watch clears the last frame and checks once per second for up to ten seconds. Press **Down** to cancel at any time.

Android 12 and later reject a second screenshot of the same window within 333 ms, so three updates per second are the limit. The phone spaces screenshots at least 1,050 ms apart on [Android 11](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-11.0.0_r1/core/java/android/accessibilityservice/AccessibilityService.java#L654) and 350 ms apart on [Android 12 and later](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-12.0.0_r1/core/java/android/accessibilityservice/AccessibilityService.java#L688). Actual refresh rate also depends on capture, encoding and Bluetooth transfer time.

The watch fits the whole selected image on screen and centres it on black. A 3∶4 portrait uses 171 × 228 pixels on Time 2 and 126 × 168 on the monochrome models. A 4∶3 landscape uses 200 × 150 and 144 × 108 respectively. Black and white frames are sent at exactly this size, so every dot is one pixel on the watch. Colour frames don’t fit into one message at full size, so the watch enlarges them. Countdown and status messages appear on a small label over the bottom of the picture, which stays in place.

These emulator screenshots show colours roughly as they look on the screen. They use a test image with a white perimeter and four marked corners. All four edges stay visible. During the timer the label covers a small part of the bottom edge.

| Watch | Portrait | Landscape | Countdown |
| --- | --- | --- | --- |
| Time 2 | ![Colour portrait with black sides](docs/border-portrait.png) | ![Colour landscape with black bars above and below](docs/border-landscape.png) | ![Countdown on a label over the colour portrait](docs/countdown.png) |
| 2 Duo | ![Monochrome portrait with black sides](docs/mono-portrait.png) | ![Monochrome landscape with black bars above and below](docs/mono-landscape.png) | ![Countdown on a label over the monochrome portrait](docs/mono-countdown.png) |

## Colours

The Time 2 can show 64 colours. On its reflective screen they look much paler than their nominal values. For example, pure red (255, 0, 0) looks like (227, 84, 98). `WatchColors.kt` contains the look of each colour from the [Pebble tool](https://github.com/coredevices/pebble-tool), which corrects screenshots with it. The phone finds the nominal colour that comes closest after dithering, and applies it to the picture. The table wasn't measured on a Time 2 for this project.

Dithering mixes the 64 colours to imitate the ones in between. The watch does this itself with a regular 4 × 4 pattern at the full resolution of its screen. Error diffusion looks similar, but a small change in the scene would change dots in the rest of the picture. That causes flicker and more traffic.

In black and white the phone darkens the picture a little before dithering, because the eye averages light and not nominal values.

## Frame format

The existing command key 1, shoot value 1, and shutter result key 2 are unchanged. A preview request contains:

| Key | Value |
| --- | --- |
| 1 | 2, the preview command |
| 3 | One-byte token of the request |
| 5 | 1 if the screen has colour, otherwise 0 |
| 6, 7 | Screen width and height in pixels |
| 8 | Token of the request that delivered the picture on screen. Missing if there is none. |

The reply is a byte array under key 4.

| Offset | Meaning |
| --- | --- |
| 0 | Request token |
| 1 | Status. A nonzero status ends the message here. |
| 2 | Bit 0 selects colour, bit 1 announces a list of tile kinds |
| 3, 4 | Width and height of the picture in pixels |
| 5 onward | List of kinds if bit 1 is set, then the data for each tile from left to right and top to bottom |

Status codes 1–6 mean setup required, camera unavailable, screenshot failed, service off, Android too old, and retry. Status 7 means that the picture on the watch is still right.

The picture consists of tiles of 8 × 4 pixels. There are up to four kinds:

| Kind | Colour | Black and white |
| --- | --- | --- |
| 0, keep | Nothing. The tile stays as it is on screen. | Same |
| 1, flat | 2 bytes, one RGB565 colour | 1 byte, two grey levels for 4 × 4 pixels each |
| 2, coarse | Not used | 2 bytes, four grey levels for 4 × 2 pixels each |
| 3, full | 12 bytes. Two RGB565 colours, then 2 bits per pixel for a position between them | 4 bytes, one bit per dot |

The list of kinds starts with one bit for each group of 8 tiles that has changes. Two bits per tile follow for each of those groups. Without a list, all tiles are full. The phone leaves it out if it would make the message larger.

The phone remembers what it sent last. If key 8 in a request names a different picture, a message got lost and the phone sends all tiles. Tiles count as unchanged if they are off by no more than typical camera noise, or if a new version would hardly be better. If no tile changed, the phone doesn't answer. It keeps checking the camera and answers as soon as something changes, or with status 7 after two seconds.

The phone scales the selected area before encoding. It halves the image repeatedly first, so that fine detail is averaged and not skipped. Watches accept up to 8,200 bytes per AppMessage, measured with `app_message_inbox_size_maximum()` on Time 2 and 2 Duo in the emulator. The SDK only guarantees 124.

| Target and mode | Picture | Largest message | Inbox |
| --- | --- | ---: | ---: |
| Time 2, colour | Up to 681 tiles, such as 126 × 168 for 3∶4 | 8,177 B | 8,192 B |
| Time 2, forced monochrome | Exact size on screen, up to 200 × 228 | 5,705 B | 8,192 B |
| Monochrome watch, either setting | Exact size on screen, up to 144 × 168 | 3,029 B | 3,072 B |

## Radio traffic and power

These sizes come from the real encoder with 3∶4 portraits for Time 2. Six sample photos were turned into sequences of ten pictures each, with some noise and flicker added. They exclude dictionary and Bluetooth overhead.

| Scene | Colour, whole picture | Colour, changes | Black and white, whole picture | Black and white, changes |
| --- | ---: | ---: | ---: | ---: |
| Nothing moves | 6,632 B | 8 B | 3,375 B | 2 B |
| Fixed phone, one person moves | 6,705 B | 2,326 B | 3,481 B | 1,270 B |
| Handheld, slight shaking | 6,630 B | 4,454 B | 3,377 B | 2,195 B |
| Panning by 3% per picture | 6,508 B | 5,730 B | 3,331 B | 2,755 B |

The watch draws only the tiles that changed. Counted with Valgrind on x86, a whole colour picture took 1.8 million instructions and the changes for one moving person 0.7 million.

One phone with Android 17 and a Time 2 took these times per update with version 0.18, mostly while panning. The values are medians. No picture got lost.

| Step | 2 per second | 3 per second |
| --- | ---: | ---: |
| Pictures | 130 | 148 |
| Average size | 6.5 kB | 6.4 kB |
| Screenshot | 33–34 ms | 34 ms |
| Scaling and encoding | 32–40 ms | 39 ms |
| Sending until the watch confirms | 200–202 ms | 193 ms |
| Total from screenshot to watch | 269–277 ms | 270 ms |
| Between two pictures | 506–508 ms | 355 ms |

The speed of the connection varies. Updates of about 6.5 kB took 148 ms on one day and about 205 ms on another.

Byte and instruction counts alone cannot determine battery life. The display, radio, CPU, packet retries and active time all contribute. When you leave the camera, stop the preview or close the watch app, the phone logs how many pictures it sent, their size and how long each step took. Sending includes the confirmation from the watch, but not drawing the picture.

## Checks on real devices

### Android setup

- With three-button navigation enabled, scroll to **Troubleshooting** and tap it. Check the review and editor buttons in portrait and landscape. All controls should stay clear of the system bars.
- Try both **Test photo + preview** and **Set up preview** with the camera’s existing settings. Check that the message appears over the camera after four seconds, that you can still tap the camera controls and that only the combined test takes a photo.
- After saving, run **Test preview** in a different rotation or aspect ratio. Check the 12-second delay, compare **Show frame** with the picture on your watch and exit with **Done**. Confirm that the layouts are unchanged. Repeat with **Adjust** and save a separate manual frame. Check that the opposite rotation still uses the default. Try both directions with a camera that locks its interface in portrait.
- Return to the app immediately after capture. Leave the review open for more than two minutes, then tap **Adjust**. Switch away from the editor for under two minutes and check that your edits survive. Leave again for over two minutes and check that the screenshot expires.

### Watch preview

1. With preview off, test instant capture and timer cancellation. Confirm the saved photo in the native camera.
2. Open the camera from the lock screen without unlocking the phone. Check that both the preview and the shutter work.
3. Try a scene in ordinary light with black borders. Choose **Looks right**, then switch between 4:3, 16:9 and square. Check the edges on the watch and cover the lens to check fallback. Repeat with **Adjust** and **Save** or **Update** and verify that the frame stays fixed. Test cancellation, reset and a camera that blocks capture if available.
4. With **Colour when available** selected, switch from Time 2 to a monochrome watch and back. Verify that colour returns automatically. Try **Always black & white** on Time 2. Check framing, lag and shutter response during transfer. Change app, lock the phone and turn preview off. Verify no further images arrive. Check that the watch discards stale images and that a disconnect leaves shutter-only operation usable after reconnecting.
5. Press **Down** with the camera closed. Open it within ten seconds and check that the preview starts. Repeat without opening the camera and check that the watch stops waiting. Move the camera during the countdown and check that the view changes until the shutter fires.
6. Turn the phone in both directions with an asymmetric crop. Check that the viewfinder stays upright with all four edges visible. Try a camera with a portrait-locked interface. Save a separate layout in landscape or on a second screen and verify that the original still works.
7. To see what sending only changes saves, compare the default build against a test build that always passes `before = null` to `PreviewCodec.encode`. Use the same scenes, mode, brightness, charge range, phone distance and received frame count. Record elapsed time, bytes and watch energy per delivered frame using a power monitor if available. Compare equal-duration runs as well, including a preview-off baseline. Repeat to distinguish real differences from battery gauge noise.
