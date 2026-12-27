#include "preview.h"
#include <string.h>

PreviewBounds preview_fit(const PreviewFrame *frame, int width, int height) {
  if (!frame->width || !frame->height || width <= 0 || height <= 0) return (PreviewBounds){0};
  int w = width, h = height;
  if (!frame->color && frame->width <= width && frame->height <= height) {
    w = frame->width;
    h = frame->height;
  } else if (width * frame->height > height * frame->width) {
    w = (height * frame->width + frame->height / 2) / frame->height;
    if (!w) w = 1;
  } else {
    h = (width * frame->height + frame->width / 2) / frame->width;
    if (!h) h = 1;
  }
  return (PreviewBounds){(width - w) / 2, (height - h) / 2, w, h};
}

// The low seven bits give the run length minus one. A set high bit
// introduces a repeated byte, otherwise the run is copied verbatim.
static bool unpack_runs(uint8_t *dest, size_t remaining, const uint8_t *src, size_t size) {
  while (size > 0) {
    uint8_t control = *src++;
    size--;
    size_t count = (control & 127) + 1;
    if (count > remaining) return false;
    if (control & 128) {
      if (!size) return false;
      memset(dest, *src++, count);
      size--;
    } else {
      if (count > size) return false;
      memcpy(dest, src, count);
      src += count;
      size -= count;
    }
    dest += count;
    remaining -= count;
  }
  return remaining == 0;
}

PreviewStatus preview_decode(PreviewFrame *frame, const uint8_t *data, size_t size, uint8_t token) {
  if (!frame || !data || size < 1) return PREVIEW_INVALID;
  if (data[0] != token) return PREVIEW_STALE;
  if (size < 2) return PREVIEW_INVALID;
  if (data[1] != PREVIEW_OK) {
    return size == 2 && data[1] <= PREVIEW_RETRY ? (PreviewStatus)data[1] : PREVIEW_INVALID;
  }
  if (size < 5 || data[2] > 3) return PREVIEW_INVALID;
  bool color = data[2] & 1;
  bool compressed = data[2] & 2;
  uint8_t width = data[3], height = data[4];
  if (!width || !height || width > 192 || height > 192) return PREVIEW_INVALID;
#ifdef PBL_BW
  if (color || width > 144 || height > 168) return PREVIEW_INVALID;
#endif
  size_t pixels = width * height;
  size_t bytes = color ? (pixels + 1) / 2 : (pixels + 7) / 8;
  if (bytes > sizeof(frame->packed)) return PREVIEW_INVALID;
  data += 5;
  size -= 5;

  if (color) {
    if (size < sizeof(frame->palette)) return PREVIEW_INVALID;
    for (size_t i = 0; i < sizeof(frame->palette); i++) {
      if (data[i] < 0xc0) return PREVIEW_INVALID; // opaque GColor8 only
    }
    memcpy(frame->palette, data, sizeof(frame->palette));
    data += sizeof(frame->palette);
    size -= sizeof(frame->palette);
  }
  if (compressed) {
    if (!unpack_runs(frame->packed, bytes, data, size)) return PREVIEW_INVALID;
  } else {
    if (size != bytes) return PREVIEW_INVALID;
    memcpy(frame->packed, data, bytes);
  }
  frame->width = width;
  frame->height = height;
  frame->color = color;
  return PREVIEW_OK;
}
