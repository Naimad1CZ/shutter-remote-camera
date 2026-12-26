# Preview design and device tests

## Capture and display

The [Pebble hardware table](https://github.com/coredevices/sdk-docs/blob/7d48dfb/source/_includes/hardware-platforms.html#L69-L112) lists Emery (Time 2) as a 200 × 228 screen with 64 colours. Each red, green and blue component has four levels (0, 85, 170 and 255). Basalt, Chalk and Gabbro also support colour. Aplite, Diorite and Flint have black-and-white screens. This project still targets **Emery only**. The renderer writes opaque GColor8 bytes directly to its rectangular framebuffer.

The [Core Devices phone app](https://github.com/coredevices/mobileapp/blob/e806799/libpebble3/src/commonMain/kotlin/io/rebble/libpebblecommon/metadata/WatchType.kt#L49-L67) lists Emery without Bluetooth Classic. Its [Pebble protocol connection uses BLE](https://github.com/coredevices/PebbleOS/blob/70b6c05/docs/subsystems/pp/transports.md#L1-L21). PebbleKit 2 routes messages through the user's Pebble phone app.

The Android accessibility service reads the viewfinder via [screenshot APIs](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#takeScreenshotOfWindow(int,%20java.util.concurrent.Executor,%20android.accessibilityservice.AccessibilityService.TakeScreenshotCallback)). The device camera remains under the control of its own app. During setup the detector samples lines in from each edge. It allows bright icons inside mostly black bars and looks for a sustained transition into brighter content. A dark scene can look like a border. Only a user-confirmed crop is used.

The watch requests one image at a time and waits 1.2 seconds after receipt before asking again. This bounds traffic and avoids queued frames. Real frame time also includes capture, encoding and BLE transfer. A shutter press takes priority. Stale replies are ignored and a timeout stops requests. The watch fits the whole selected image into 200 × 228 pixels and centres it on black. A 3∶4 portrait uses 171 × 228 pixels and a 4∶3 landscape uses 200 × 150. Countdown and status messages use the bottom bar if there is room. Otherwise the watch temporarily scales the whole image down above the text. No part of it is hidden.

These Pebble Time 2 emulator screenshots use a test image with a white perimeter and four coloured corners. All four edges stay visible, including during the timer.

| Portrait | Landscape | Countdown |
| --- | --- | --- |
| ![Portrait with black sides](docs/border-portrait.png) | ![Landscape with black bars above and below](docs/border-landscape.png) | ![Countdown below the complete portrait](docs/countdown.png) |

## Frame format

The existing command key 1, shoot value 1, and shutter result key 2 are unchanged. A preview request contains command value 2 and a one-byte token under key 3. The reply is a byte array under key 4.

| Offset | Meaning |
| --- | --- |
| 0 | Request token |
| 1 | Status. A nonzero status ends the message here. |
| 2 | Bit 0 selects colour, bit 1 selects run-length encoding |
| 3, 4 | Width and height in pixels |
| 5 onward | For colour only, 16 opaque GColor8 palette entries followed by packed data. Monochrome starts its packed data at byte 5. |

Status codes 1–6 mean setup required, camera unavailable, screenshot failed, service off, Android too old, and retry. Pixels are continuous across rows, high bit or nibble first. A monochrome 1 is white. Colour uses a 16-entry palette chosen from the 64 display colours for each image. The phone applies ordered dithering in both modes.

The colour frame fits within 108 × 144 or 144 × 108 pixels. Monochrome fits within 144 × 192 or 192 × 144. This keeps the largest raw colour message at 7,797 bytes plus 8 dictionary bytes, below the 8,192-byte AppMessage inbox. A single AppMessage still spans multiple BLE packets.

For compression, each control byte encodes a length of 1–128 in the low seven bits plus one. With bit 7 set, repeat the next byte. Otherwise copy that many literal bytes. The watch decodes directly into its packed frame buffer with bounds checks. The palette stays uncompressed.

## Radio traffic and power

Use monochrome first for shorter transfers. Run-length encoding is used only if it saves at least one eighth of the packed pixel data. That cutoff is a starting point for hardware measurements. On complex frames, the phone can skip compression and the watch can copy the packed data directly.

These measurements used the Kotlin encoder with bilinearly resized sample photos on a desktop. Counts include the preview header and palette, excluding dictionary and Bluetooth overhead.

| Sample | Mono raw | Mono transmitted | Colour raw | Colour transmitted |
| --- | ---: | ---: | ---: | ---: |
| Matplotlib grace_hopper.jpg | 3,047 B | 2,192 B | 6,879 B | 5,656 B |
| scikit-learn china.jpg | 3,077 B | 2,090 B | 6,933 B | 5,651 B |
| scikit-learn flower.jpg | 3,077 B | 1,874 B | 6,933 B | 5,331 B |

The savings depend on the scene. The host tests also include noisy inputs where raw packing wins. Byte counts alone cannot determine battery life. The display, radio, CPU, packet retries and active time all contribute.

## Checks on real devices

1. With preview off, test instant capture and timer cancellation. Confirm the saved photo in the native camera.
2. Try a bright scene with dark controls. Verify the proposed crop, manual editing, cancellation, save and reset. Check a camera that blocks capture if available.
3. Start preview in each mode. Check framing, lag and shutter response during transfer. Change app, lock the phone and turn preview off. Verify no further images arrive. Check that the watch discards stale images and that a disconnect leaves shutter-only operation usable after reconnecting.
4. To isolate compression cost, compare the default build against a test build that uses `val payload = packed` in `PreviewCodec.encode`. Use the same scenes, mode, brightness, charge range, phone distance and received frame count. Record elapsed time, bytes and watch energy per delivered frame using a power monitor if available. Compare equal-duration runs as well, including a preview-off baseline. Repeat to distinguish real differences from battery gauge noise.
