// Read Kotlin-encoded messages on stdin, each after its size in two bytes. After each one,
// write the whole screen to stdout as one GColor8 byte per pixel.
#include <assert.h>
#include <stdio.h>
#include "../watch/src/c/preview.h"

#ifdef PBL_BW
#define ROW_BYTES 20
#else
#define ROW_BYTES PBL_DISPLAY_WIDTH
#endif

int main(void) {
  static uint8_t pixels[ROW_BYTES * PBL_DISPLAY_HEIGHT], message[8192];
  PreviewFrame frame = {.pixels = pixels, .row_bytes = ROW_BYTES};
  int high;
  while ((high = getchar()) != EOF) {
    size_t size = high << 8 | getchar();
    assert(size >= 5 && size <= sizeof(message) && fread(message, 1, size, stdin) == size);
    uint8_t token = message[0];
    assert(preview_decode(&frame, message, size, token ^ 1) == PREVIEW_STALE);
    assert(preview_decode(&frame, message, size, token) == PREVIEW_OK);
    assert(frame.color == (bool)(message[2] & 1) && frame.token == token);
    assert(frame.width == message[3] && frame.height == message[4]);
    for (int y = 0; y < PBL_DISPLAY_HEIGHT; y++) {
      for (int x = 0; x < PBL_DISPLAY_WIDTH; x++) {
#ifdef PBL_BW
        putchar(pixels[y * ROW_BYTES + x / 8] >> (x % 8) & 1 ? 0xff : 0xc0);
#else
        putchar(pixels[y * ROW_BYTES + x]);
#endif
      }
    }
  }
  return ferror(stdin) || fflush(stdout) == EOF;
}
