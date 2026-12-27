#include <assert.h>
#include <stdio.h>
#include <string.h>
#include "../watch/src/c/preview.h"

static PreviewFrame frame;

static void fit_test(void) {
  frame.color = true;
  frame.width = 108;
  frame.height = 144;
  PreviewBounds portrait = preview_fit(&frame, 200, 228);
  assert(portrait.left == 14 && portrait.top == 0 && portrait.width == 171 && portrait.height == 228);
  PreviewBounds countdown = preview_fit(&frame, 200, 196);
  assert(countdown.left == 26 && countdown.top == 0 && countdown.width == 147 && countdown.height == 196);
  frame.width = 192;
  frame.height = 144;
  PreviewBounds landscape = preview_fit(&frame, 200, 228);
  assert(landscape.left == 0 && landscape.top == 39 && landscape.width == 200 && landscape.height == 150);

  // The decoder caps both dimensions at 192. Even with the footer visible, every
  // source pixel (including the four corners) must have room on Emery.
  for (int w = 1; w <= 192; w++) {
    for (int h = 1; h <= 192; h++) {
      frame.width = w;
      frame.height = h;
      for (int height = 196; height <= 228; height += 32) {
        PreviewBounds r = preview_fit(&frame, 200, height);
        assert(r.width >= w && r.height >= h);
        assert(r.left >= 0 && r.left + r.width <= 200);
        assert(r.top >= 0 && r.top + r.height <= height);
        assert(r.width == 200 || r.height == height);
        assert((r.width - 1) * w / r.width == w - 1);
        assert((r.height - 1) * h / r.height == h - 1);

        // Every 1-bit dot is drawn exactly once, also when there's text below.
        frame.color = false;
        r = preview_fit(&frame, 200, height);
        assert(r.width == w && r.height == h);
        assert(r.left == (200 - w) / 2 && r.top == (height - h) / 2);
        frame.color = true;
      }
    }
  }
  // Too large to fit unscaled, such as below a full 1-bit picture on a small watch.
  frame.color = false;
  frame.width = 126;
  frame.height = 168;
  PreviewBounds small = preview_fit(&frame, 144, 136);
  assert(small.width == 102 && small.height == 136);
}

static void mono_test(void) {
  // Two five-pixel rows, second row starts partway through the first byte.
  uint8_t raw[] = {42, 0, 0, 5, 2, 0x85, 0xc0};
  assert(preview_decode(&frame, raw, sizeof(raw), 42) == PREVIEW_OK);
  assert(!frame.color && frame.width == 5 && frame.height == 2);
  for (size_t i = 0; i < 10; i++) {
    bool white = i == 0 || i == 5 || i >= 7;
    assert(preview_pixel(&frame, i) == (white ? 0xff : 0xc0));
  }
  assert(preview_decode(&frame, raw, sizeof(raw), 41) == PREVIEW_STALE);
  assert(preview_pixel(&frame, 0) == 0xff);
  for (size_t size = 0; size < sizeof(raw); size++)
    assert(preview_decode(&frame, raw, size, 42) == PREVIEW_INVALID);
  raw[3] = 0;
  assert(preview_decode(&frame, raw, sizeof(raw), 42) == PREVIEW_INVALID);
  raw[3] = 193;
  assert(preview_decode(&frame, raw, sizeof(raw), 42) == PREVIEW_INVALID);
  raw[3] = 5;
  raw[2] = 4;
  assert(preview_decode(&frame, raw, sizeof(raw), 42) == PREVIEW_INVALID);
}

static void color_test(void) {
#ifdef PBL_BW
  // A tiny colour image could fit in memory but must still be rejected.
  uint8_t color[22] = {42, 0, 1, 1, 1};
  memset(color + 5, 0xff, 16);
  assert(preview_decode(&frame, color, sizeof(color), 42) == PREVIEW_INVALID);
  uint8_t oversized[27] = {42, 0, 0, 145, 1};
  assert(preview_decode(&frame, oversized, 24, 42) == PREVIEW_INVALID);
  oversized[3] = 1;
  oversized[4] = 169;
  assert(preview_decode(&frame, oversized, 27, 42) == PREVIEW_INVALID);
#else
  uint8_t raw[5 + 16 + 7776] = {42, 0, 1, 108, 144};
  for (size_t i = 0; i < 16; i++) raw[5 + i] = 0xc0 + i;
  raw[21] = 0x12;
  raw[22] = 0xf0;
  raw[sizeof(raw) - 1] = 0xf5;
  assert(preview_decode(&frame, raw, sizeof(raw), 42) == PREVIEW_OK);
  assert(frame.color && frame.width == 108 && frame.height == 144);
  assert(preview_pixel(&frame, 108 * 144 - 1) == 0xc5);
  raw[3]++; // greater than maximum packed buffer
  assert(preview_decode(&frame, raw, sizeof(raw), 42) == PREVIEW_INVALID);

  raw[3] = 3;
  raw[4] = 1;
  assert(preview_decode(&frame, raw, 23, 42) == PREVIEW_OK);
  assert(preview_pixel(&frame, 0) == 0xc1);
  assert(preview_pixel(&frame, 1) == 0xc2);
  assert(preview_pixel(&frame, 2) == 0xcf);
  for (size_t size = 0; size < 23; size++)
    assert(preview_decode(&frame, raw, size, 42) == PREVIEW_INVALID);
  assert(preview_decode(&frame, raw, 24, 42) == PREVIEW_INVALID);
  raw[2] = 3;
  raw[21] = 0x81;
  raw[22] = 0x12;
  assert(preview_decode(&frame, raw, 23, 42) == PREVIEW_OK);
  assert(preview_pixel(&frame, 2) == 0xc1);
  raw[20] = 0; // transparent palette entry
  assert(preview_decode(&frame, raw, 23, 42) == PREVIEW_INVALID);
#endif
}

static void run_test(void) {
  uint8_t runs[] = {42, 0, 2, 8, 131, 0xff, 0xab, 1, 0xcd, 0xef, 0x80, 0x55};
  assert(preview_decode(&frame, runs, sizeof(runs), 42) == PREVIEW_OK);
  for (size_t i = 0; i < 128; i++) assert(frame.packed[i] == 0xab);
  assert(frame.packed[128] == 0xcd && frame.packed[129] == 0xef && frame.packed[130] == 0x55);
  for (size_t size = 0; size < sizeof(runs); size++)
    assert(preview_decode(&frame, runs, size, 42) == PREVIEW_INVALID);
  runs[4] = 130; // trailing data
  assert(preview_decode(&frame, runs, sizeof(runs), 42) == PREVIEW_INVALID);
  runs[4] = 132; // incomplete output
  assert(preview_decode(&frame, runs, sizeof(runs), 42) == PREVIEW_INVALID);
  runs[4] = 1; // repeated run too long
  assert(preview_decode(&frame, runs, sizeof(runs), 42) == PREVIEW_INVALID);
  runs[5] = 0x7f; // literal run too long
  assert(preview_decode(&frame, runs, sizeof(runs), 42) == PREVIEW_INVALID);
}

static void status_test(void) {
  uint8_t error[] = {42, 1, 0};
  for (; error[1] <= 6; error[1]++) {
    assert(preview_decode(&frame, error, 2, 42) == error[1]);
    assert(preview_decode(&frame, error, 2, 41) == PREVIEW_STALE);
    assert(preview_decode(&frame, error, 3, 42) == PREVIEW_INVALID);
  }
  assert(preview_decode(&frame, error, 2, 42) == PREVIEW_INVALID);
}

int main(void) {
  fit_test();
  mono_test();
  color_test();
  run_test();
  status_test();
  puts("Preview decoder tests passed");
  return 0;
}
