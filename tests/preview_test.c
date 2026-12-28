#include <assert.h>
#include <stdio.h>
#include <string.h>
#include "../watch/src/c/preview.h"

#ifdef PBL_BW
enum { ROW_BYTES = 20, BLACK_BYTE = 0 };
static uint8_t pixels[ROW_BYTES * PBL_DISPLAY_HEIGHT];
static uint8_t pixel(int x, int y) { return pixels[y * ROW_BYTES + x / 8] >> (x % 8) & 1 ? 0xff : 0xc0; }
#else
enum { ROW_BYTES = PBL_DISPLAY_WIDTH, BLACK_BYTE = 0xc0 };
static uint8_t pixels[ROW_BYTES * PBL_DISPLAY_HEIGHT];
static uint8_t pixel(int x, int y) { return pixels[y * ROW_BYTES + x]; }
#endif
static PreviewFrame frame = {.pixels = pixels, .row_bytes = ROW_BYTES};

static void reset(void) {
  frame.width = 0;
  memset(pixels, 0x5a, sizeof(pixels)); // must be cleared by the first picture
}

static void fit_test(void) {
  PreviewBounds portrait = preview_fit(126, 168, 200, 228);
  assert(portrait.left == 14 && portrait.top == 0 && portrait.width == 171 && portrait.height == 228);
  PreviewBounds landscape = preview_fit(168, 126, 200, 228);
  assert(landscape.left == 0 && landscape.top == 39 && landscape.width == 200 && landscape.height == 150);

  // Every source pixel (including the four corners) must have room on screen.
  const int screens[][2] = {{200, 228}, {144, 168}};
  for (int s = 0; s < 2; s++) {
    int width = screens[s][0], height = screens[s][1];
    for (int w = 1; w <= width; w++) {
      for (int h = 1; h <= height; h++) {
        PreviewBounds r = preview_fit(w, h, width, height);
        assert(r.width >= w && r.height >= h);
        assert(r.left >= 0 && r.left + r.width <= width);
        assert(r.top >= 0 && r.top + r.height <= height);
        assert(r.width == width || r.height == height);
        assert((r.width - 1) * w / r.width == w - 1);
        assert((r.height - 1) * h / r.height == h - 1);
        // The phone sends 1-bit pictures at their final size. Each dot must be drawn exactly once.
        if (w == width || h == height) assert(r.width == w && r.height == h);
      }
    }
  }
}

// A strip of tiles over the full width of the watch. LIST is the size of the list of kinds.
enum { W = PBL_DISPLAY_WIDTH, TILES = (W + 7) / 8, TOP = (PBL_DISPLAY_HEIGHT - 3) / 2 };
enum { GROUPS = (TILES + 7) / 8, LIST = 1 + 2 * GROUPS };

static void mono_test(void) {
  static uint8_t full[5 + 4 * TILES] = {42, 0, 0, W, 3};
  full[5] = 0x81;
  full[6] = 0x40;
  reset();
  assert(preview_decode(&frame, full, sizeof(full), 42) == PREVIEW_OK);
  assert(!frame.color && frame.width == W && frame.height == 3 && frame.token == 42);
  for (int y = 0; y < PBL_DISPLAY_HEIGHT; y++) {
    for (int x = 0; x < W; x++) {
      bool white = (y == TOP && (x == 0 || x == 7)) || (y == TOP + 1 && x == 1);
      assert(pixel(x, y) == (white ? 0xff : 0xc0));
    }
  }

  // Keep the first tile, then use one of each kind.
  static uint8_t some[5 + LIST + 1 + 2 + 4 * (TILES - 3)] = {43, 0, 2, W, 3, 0xff, 0x1b};
  memset(some + 7, 0xff, sizeof(some) - 7);
  uint8_t *payload = some + 5 + LIST;
  payload[0] = 0xf0; // FLAT: white and black
  payload[1] = 0x0f; // COARSE: black and white over white and black
  payload[2] = 0xf0;
  assert(preview_decode(&frame, some, sizeof(some), 43) == PREVIEW_OK);
  assert(frame.token == 43 && pixel(0, TOP) == 0xff && pixel(1, TOP) == 0xc0);
  for (int y = 0; y < 3; y++) {
    for (int x = 0; x < 4; x++) {
      assert(pixel(8 + x, TOP + y) == 0xff && pixel(12 + x, TOP + y) == 0xc0);
      assert(pixel(16 + x, TOP + y) == (y < 2 ? 0xc0 : 0xff) && pixel(20 + x, TOP + y) == (y < 2 ? 0xff : 0xc0));
    }
    assert(pixel(W - 1, TOP + y) == 0xff);
  }

  // Grey level 7 of 15 must light 7 of the 16 dots in the pattern.
  static uint8_t grey[5 + LIST + TILES] = {44, 0, 2, W, 4, 0xff};
  memset(grey + 6, 0x55, LIST - 1);
  memset(grey + 5 + LIST, 0x77, TILES);
  assert(preview_decode(&frame, grey, sizeof(grey), 44) == PREVIEW_OK);
  int lit = 0;
  for (int i = 0; i < 16; i++) lit += pixel(i % 4, (PBL_DISPLAY_HEIGHT - 4) / 2 + i / 4) == 0xff;
  assert(lit == 7);

  // Nothing may change if a message is invalid.
  static uint8_t before[sizeof(pixels)];
  memcpy(before, pixels, sizeof(pixels));
  for (size_t size = 0; size < sizeof(some); size++)
    assert(preview_decode(&frame, some, size, 43) == PREVIEW_INVALID);
  assert(preview_decode(&frame, some, sizeof(some), 42) == PREVIEW_STALE);
  assert(preview_decode(&frame, some, sizeof(some), 43) == PREVIEW_INVALID); // kept tile of another size
  some[2] = 4;
  assert(preview_decode(&frame, some, sizeof(some), 43) == PREVIEW_INVALID);
  full[3] = 0;
  assert(preview_decode(&frame, full, sizeof(full), 42) == PREVIEW_INVALID);
  full[3] = W + 1;
  assert(preview_decode(&frame, full, sizeof(full), 42) == PREVIEW_INVALID);
  uint8_t small[] = {42, 0, 0, 8, 4, 1, 2, 3, 4}; // dots can't be enlarged
  assert(preview_decode(&frame, small, sizeof(small), 42) == PREVIEW_INVALID);
  assert(!memcmp(before, pixels, sizeof(pixels)) && frame.token == 44);
}

static void color_test(void) {
  // Two tiles, enlarged to the width of the screen: pure red, then black to white.
  uint8_t message[] = {42, 0, 3, 16, 4, 0x80, 0x70, 0, 0xf8, 0x00, 0x00, 0x00, 0xff, 0xff, 0, 0, 0xff, 0xff, 0, 0, 0xff, 0xff};
  reset();
#ifdef PBL_BW
  assert(preview_decode(&frame, message, sizeof(message), 42) == PREVIEW_INVALID);
#else
  assert(preview_decode(&frame, message, sizeof(message), 42) == PREVIEW_OK);
  assert(frame.color && pixel(0, 0) == 0xc0);
  assert(pixel(0, 100) == 0xf0 && pixel(99, 100) == 0xf0);
  assert(pixel(100, 90) == 0xc0 && pixel(199, 101) == 0xff);
  message[6] = 0xb0; // there is no COARSE kind for colour
  assert(preview_decode(&frame, message, sizeof(message), 42) == PREVIEW_INVALID);
  message[6] = 0x30;
  message[0] = 43;
  memmove(message + 8, message + 10, 12);
  message[8] = message[9] = 0xff; // red stays, the other tile gets lighter
  assert(preview_decode(&frame, message, sizeof(message) - 2, 43) == PREVIEW_OK);
  assert(pixel(0, 100) == 0xf0 && pixel(100, 90) == 0xff);
  message[3] = 15; // same tiles, but another size
  assert(preview_decode(&frame, message, sizeof(message) - 2, 43) == PREVIEW_INVALID);
#endif
}

static void status_test(void) {
  uint8_t error[] = {42, 1, 0};
  frame.width = 1;
  for (; error[1] <= 7; error[1]++) {
    assert(preview_decode(&frame, error, 2, 42) == error[1]);
    assert(preview_decode(&frame, error, 2, 41) == PREVIEW_STALE);
    assert(preview_decode(&frame, error, 3, 42) == PREVIEW_INVALID);
  }
  assert(preview_decode(&frame, error, 2, 42) == PREVIEW_INVALID);
  frame.width = 0;
  error[1] = PREVIEW_UNCHANGED; // but there is no picture
  assert(preview_decode(&frame, error, 2, 42) == PREVIEW_INVALID);
}

int main(void) {
  fit_test();
  mono_test();
  color_test();
  status_test();
  puts("Preview decoder tests passed");
  return 0;
}
