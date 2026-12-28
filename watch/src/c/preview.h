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
  PREVIEW_STALE,    // Local decoder results, never sent on the wire
  PREVIEW_INVALID
} PreviewStatus;

typedef struct {
  uint8_t width, height;
  bool color;
  uint8_t palette[16];
#ifdef PBL_BW
  uint8_t packed[PBL_DISPLAY_WIDTH * PBL_DISPLAY_HEIGHT / 8]; // one bit per pixel on monochrome watches
#else
  uint8_t packed[7776]; // 108 x 144 at four bits per pixel, or a full screen at one
#endif
} PreviewFrame;

// A frame is valid only on PREVIEW_OK. A stale message leaves it untouched.
PreviewStatus preview_decode(PreviewFrame *frame, const uint8_t *data, size_t size, uint8_t token);

typedef struct {
  int left, top, width, height;
} PreviewBounds;

// Largest centered rectangle that shows the entire frame, with square pixels.
// A 1-bit frame already has the size it takes up on screen, so each dot is drawn once.
PreviewBounds preview_fit(const PreviewFrame *frame, int width, int height);

// Packed pixels run continuously across rows, most significant bits first.
static inline uint8_t preview_pixel(const PreviewFrame *frame, size_t index) {
  if (frame->color) {
    uint8_t pair = frame->packed[index / 2];
    return frame->palette[(index & 1) ? (pair & 15) : (pair >> 4)];
  }
  return (frame->packed[index / 8] & (0x80 >> (index & 7))) ? 0xff : 0xc0;
}
