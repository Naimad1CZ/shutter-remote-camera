// Read one Kotlin-encoded message on stdin, return GColor8 pixels on stdout.
#include <assert.h>
#include <stdio.h>
#include "../watch/src/c/preview.h"

int main(void) {
  PreviewFrame frame;
  uint8_t message[8192];
  size_t size = fread(message, 1, sizeof(message), stdin);
  assert(feof(stdin) && !ferror(stdin) && size >= 5);
  uint8_t token = message[0];
  assert(preview_decode(&frame, message, size, token ^ 1) == PREVIEW_STALE);
  assert(preview_decode(&frame, message, size, token) == PREVIEW_OK);
  assert(frame.color == (bool)(message[2] & 1));
  assert(frame.width == message[3] && frame.height == message[4]);
  for (size_t i = 0; i < (size_t)frame.width * frame.height; i++) {
    if (putchar(preview_pixel(&frame, i)) == EOF) return 1;
  }
  return fflush(stdout) == EOF;
}
