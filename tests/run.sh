#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

for test in preview_test preview_interop; do
    cc -std=c11 -Wall -Wextra -Werror "tests/$test.c" watch/src/c/preview.c -o "$tmp/$test"
done
"$tmp/preview_test"

src=app/src/main/java/com/jojo/pebbleshutter
kotlinc "$src/Crop.kt" "$src/PreviewCodec.kt" tests/CropTest.kt tests/PreviewCodecTest.kt \
    -include-runtime -d "$tmp/tests.jar"
java -cp "$tmp/tests.jar" com.jojo.pebbleshutter.CropTestKt
java -cp "$tmp/tests.jar" com.jojo.pebbleshutter.PreviewCodecTestKt "$tmp/preview_interop"
