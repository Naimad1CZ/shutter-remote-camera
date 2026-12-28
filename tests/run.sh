#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

for test in preview_test preview_interop; do
    cc -std=c11 -Wall -Wextra -Werror -DPBL_DISPLAY_WIDTH=200 -DPBL_DISPLAY_HEIGHT=228 \
        "tests/$test.c" watch/src/c/preview.c -o "$tmp/$test"
    cc -std=c11 -Wall -Wextra -Werror -DPBL_BW -DPBL_DISPLAY_WIDTH=144 -DPBL_DISPLAY_HEIGHT=168 \
        "tests/$test.c" watch/src/c/preview.c -o "$tmp/${test}_bw"
done
"$tmp/preview_test"
"$tmp/preview_test_bw"

src=app/src/main/java/com/jojo/pebbleshutter
kotlinc "$src/ShutterButton.kt" "$src/Crop.kt" "$src/AdaptiveCrop.kt" "$src/PreviewLayout.kt" "$src/WatchColors.kt" "$src/PreviewCodec.kt" \
    tests/ShutterButtonTest.kt tests/CropTest.kt tests/AdaptiveCropTest.kt tests/PreviewLayoutTest.kt tests/PreviewCodecTest.kt \
    -include-runtime -d "$tmp/tests.jar"
java -cp "$tmp/tests.jar" com.jojo.pebbleshutter.ShutterButtonTestKt
java -cp "$tmp/tests.jar" com.jojo.pebbleshutter.CropTestKt
java -cp "$tmp/tests.jar" com.jojo.pebbleshutter.AdaptiveCropTestKt
java -cp "$tmp/tests.jar" com.jojo.pebbleshutter.PreviewLayoutTestKt
java -cp "$tmp/tests.jar" com.jojo.pebbleshutter.PreviewCodecTestKt "$tmp/preview_interop" "$tmp/preview_interop_bw"
