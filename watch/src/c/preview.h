#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

typedef enum {
  PREVIEW_OK = 0,
  PREVIEW_SETUP = 1,
  PREVIEW_NO_CAMERA = 2,
  PREVIEW_BLOCKED = 3,
  PREVIEW_SERVICE_OFF = 4,
  PREVIEW_UNSUPPORTED = 5,
  PREVIEW_RETRY = 6,
  PREVIEW_UNCHANGED = 7,
  PREVIEW_STALE,    // Local decoder results, never sent on the wire
  PREVIEW_INVALID
} PreviewStatus;

typedef struct {
  int left, top, width, height;
} PreviewBounds;

// The picture as shown on screen, in the format of the watch's framebuffer: one
// opaque GColor8 byte per pixel, or one bit per pixel (LSB first) on monochrome watches.
typedef struct {
  uint8_t *pixels;       // room for the whole screen, provided by the app
  size_t row_bytes;
  uint8_t width, height; // size of the picture as sent, or 0 if there is none
  bool color;
  uint8_t token;         // request that delivered the picture
} PreviewFrame;

// Draw the tiles in the message. The picture changes only on PREVIEW_OK.
PreviewStatus preview_decode(PreviewFrame *frame, const uint8_t *data, size_t size, uint8_t token);

// Largest centered rectangle that shows the entire picture, with square pixels.
// A 1-bit picture already has the size it takes up on screen, so each dot is drawn once.
PreviewBounds preview_fit(int picture_width, int picture_height, int width, int height);
