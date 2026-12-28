#include "preview.h"
#include <string.h>

enum { TILE_WIDTH = 8, TILE_HEIGHT = 4 };
enum { FLAG_COLOR = 1, FLAG_KINDS = 2 }; // without a list of kinds, every tile is a FULL one
enum { MAX_TILES = ((PBL_DISPLAY_WIDTH + 7) / 8) * ((PBL_DISPLAY_HEIGHT + 3) / 4) };
enum { KEEP = 0, FLAT = 1, COARSE = 2, FULL = 3 };

// Payload bytes for each kind of tile
static const uint8_t COLOR_BYTES[] = {0, 2, 0, 12};
static const uint8_t MONO_BYTES[] = {0, 1, 2, 4};

// Regular 4 x 4 dither pattern, in pixels of the screen. PreviewCodec.kt uses the same one.
static const uint8_t DITHER[4][4] = {{0, 8, 2, 10}, {12, 4, 14, 6}, {3, 11, 1, 9}, {15, 7, 13, 5}};

PreviewBounds preview_fit(int picture_width, int picture_height, int width, int height) {
  if (picture_width <= 0 || picture_height <= 0 || width <= 0 || height <= 0) return (PreviewBounds){0};
  int w = width, h = height;
  if (width * picture_height > height * picture_width) {
    w = (height * picture_width + picture_height / 2) / picture_height;
    if (!w) w = 1;
  } else {
    h = (width * picture_height + picture_width / 2) / picture_width;
    if (!h) h = 1;
  }
  return (PreviewBounds){(width - w) / 2, (height - h) / 2, w, h};
}

#ifndef PBL_BW
// (2 * threshold + 1) * 85 / 32 for each threshold in the dither pattern, repeated for red, green and blue
#define RGB(value) ((value) * 0x10101)
static const uint32_t STEPS[4][4] = {
  {RGB(2), RGB(45), RGB(13), RGB(55)},
  {RGB(66), RGB(23), RGB(77), RGB(34)},
  {RGB(18), RGB(61), RGB(7), RGB(50)},
  {RGB(82), RGB(39), RGB(71), RGB(29)},
};

// Two RGB565 colours and two evenly spaced ones between them. Each pixel of the tile picks one.
static void draw_color(PreviewFrame *frame, PreviewBounds area, PreviewBounds tile, const uint8_t *data, bool flat,
                       const uint8_t *columns, const uint8_t *rows) {
  int ends[2][3];
  for (int i = 0; i < 2; i++) {
    int c = flat ? data[0] << 8 | data[1] : data[2 * i] << 8 | data[2 * i + 1];
    ends[i][0] = ((c >> 11) * 510 + 31) / 62;
    ends[i][1] = ((c >> 5 & 63) * 510 + 63) / 126;
    ends[i][2] = ((c & 31) * 510 + 31) / 62;
  }
  // The screen has four levels per channel, 85 apart. A pixel gets the next higher one if the remainder
  // plus a step of the pattern reaches 85. This runs for every pixel, so it handles all channels in one
  // addition: 43 more makes the top bit of each byte the answer.
  uint8_t base[4];
  uint32_t rest[4];
  for (int i = 0; i < (flat ? 1 : 4); i++) {
    base[i] = 0xc0;
    rest[i] = 0;
    for (int channel = 0; channel < 3; channel++) {
      int value = (ends[0][channel] * (3 - i) + ends[1][channel] * i + 1) / 3;
      base[i] += value / 85 << (4 - 2 * channel);
      rest[i] = rest[i] << 8 | (value % 85 + 43);
    }
  }
  int right = tile.left + tile.width;
  for (int y = tile.top; y < tile.top + tile.height; y++) {
    uint8_t *out = frame->pixels + (area.top + y) * frame->row_bytes + area.left;
    const uint32_t *steps = STEPS[y % 4];
    const uint8_t *indices = data + 4 + 2 * (rows[y] % TILE_HEIGHT);
    unsigned line = flat ? 0 : indices[0] << 8 | indices[1];
    for (int x = tile.left; x < right; x++) {
      if (flat && x >= tile.left + 4) {
        out[x] = out[x - 4]; // the pattern repeats
        continue;
      }
      int i = line >> (14 - 2 * (columns[x] % TILE_WIDTH)) & 3;
      uint32_t sum = rest[i] + steps[x % 4];
      out[x] = base[i] + ((sum >> 19 & 16) | (sum >> 13 & 4) | (sum >> 7 & 1));
    }
  }
}
#endif

// FLAT and COARSE tiles hold 4-bit grey levels for halves of 4 x 4 pixels or quarters of 4 x 2.
// FULL tiles hold every dot.
static void draw_mono(PreviewFrame *frame, PreviewBounds area, PreviewBounds tile, const uint8_t *data, int kind) {
  for (int y = 0; y < tile.height; y++) {
    uint8_t *row = frame->pixels + (area.top + tile.top + y) * frame->row_bytes;
    const uint8_t *dither = DITHER[(tile.top + y) % 4];
    int levels = data[kind == COARSE ? y / 2 : 0];
    for (int x = 0; x < tile.width; x++) {
      int column = area.left + tile.left + x;
      bool white = kind == FULL ? data[y] << x & 0x80
                                : 17 * (x < 4 ? levels >> 4 : levels & 15) >= 16 * dither[(tile.left + x) % 4] + 8;
#ifdef PBL_BW
      uint8_t bit = 1 << (column % 8);
      row[column / 8] = white ? row[column / 8] | bit : row[column / 8] & ~bit;
#else
      row[column] = white ? 0xff : 0xc0;
#endif
    }
  }
}

PreviewStatus preview_decode(PreviewFrame *frame, const uint8_t *data, size_t size, uint8_t token) {
  if (!frame || !frame->pixels || !data || size < 1) return PREVIEW_INVALID;
  if (data[0] != token) return PREVIEW_STALE;
  if (size < 2) return PREVIEW_INVALID;
  if (data[1] != PREVIEW_OK) {
    if (size != 2 || data[1] > PREVIEW_UNCHANGED) return PREVIEW_INVALID;
    if (data[1] == PREVIEW_UNCHANGED && !frame->width) return PREVIEW_INVALID;
    return (PreviewStatus)data[1];
  }
  if (size < 5 || data[2] > 3) return PREVIEW_INVALID;
  bool color = data[2] & FLAG_COLOR;
  int width = data[3], height = data[4];
  if (!width || !height || width > PBL_DISPLAY_WIDTH || height > PBL_DISPLAY_HEIGHT) return PREVIEW_INVALID;
#ifdef PBL_BW
  if (color) return PREVIEW_INVALID;
#endif
  PreviewBounds area = preview_fit(width, height, PBL_DISPLAY_WIDTH, PBL_DISPLAY_HEIGHT);
  // Dots only make sense at their own size.
  if (!color && (area.width != width || area.height != height)) return PREVIEW_INVALID;
  bool same_size = frame->width == width && frame->height == height && frame->color == color;
  int across = (width + TILE_WIDTH - 1) / TILE_WIDTH, down = (height + TILE_HEIGHT - 1) / TILE_HEIGHT;
  int tiles = across * down;
  const uint8_t *payload = data + 5, *end = data + size;
  const uint8_t *bytes = color ? COLOR_BYTES : MONO_BYTES;

  // Check the whole message first, so that an invalid one can't leave half a picture.
  static uint8_t kinds[MAX_TILES];
  memset(kinds, data[2] & FLAG_KINDS ? KEEP : FULL, tiles);
  if (data[2] & FLAG_KINDS) {
    // One bit for each group of 8 tiles with changes, then two bits for each tile in those groups
    const uint8_t *overview = payload;
    int groups = (tiles + 7) / 8;
    if (end - payload < (groups + 7) / 8) return PREVIEW_INVALID;
    payload += (groups + 7) / 8;
    for (int group = 0; group < groups; group++) {
      if (!(overview[group / 8] << (group % 8) & 0x80)) continue;
      if (end - payload < 2) return PREVIEW_INVALID;
      for (int i = 0; i < 8 && group * 8 + i < tiles; i++) kinds[group * 8 + i] = payload[i / 4] >> (6 - 2 * (i % 4)) & 3;
      payload += 2;
    }
  }
  int expected = 0;
  for (int i = 0; i < tiles; i++) {
    if ((kinds[i] == KEEP && !same_size) || (kinds[i] == COARSE && color)) return PREVIEW_INVALID;
    expected += bytes[kinds[i]];
  }
  if (expected != end - payload) return PREVIEW_INVALID;

  if (!same_size) {
#ifdef PBL_BW
    memset(frame->pixels, 0, frame->row_bytes * PBL_DISPLAY_HEIGHT);
#else
    memset(frame->pixels, 0xc0, frame->row_bytes * PBL_DISPLAY_HEIGHT);
#endif
  }
  // Source column and row for each pixel on screen, including both edges
  uint8_t columns[PBL_DISPLAY_WIDTH], rows[PBL_DISPLAY_HEIGHT];
  int dx = area.width > 1 ? area.width - 1 : 1, dy = area.height > 1 ? area.height - 1 : 1;
  for (int x = 0; x < area.width; x++) columns[x] = (x * (width - 1) + dx / 2) / dx;
  for (int y = 0; y < area.height; y++) rows[y] = (y * (height - 1) + dy / 2) / dy;

  PreviewBounds tile = {0};
  for (int i = 0, ty = 0; ty < down; ty++, tile.top += tile.height) {
    tile.height = 0;
    while (tile.top + tile.height < area.height && rows[tile.top + tile.height] / TILE_HEIGHT == ty) tile.height++;
    tile.left = 0;
    for (int tx = 0; tx < across; tx++, i++, tile.left += tile.width) {
      tile.width = 0;
      while (tile.left + tile.width < area.width && columns[tile.left + tile.width] / TILE_WIDTH == tx) tile.width++;
      int kind = kinds[i];
      if (kind == KEEP) continue;
#ifndef PBL_BW
      if (color) draw_color(frame, area, tile, payload, kind == FLAT, columns, rows);
      else
#endif
      draw_mono(frame, area, tile, payload, kind);
      payload += bytes[kind];
    }
  }
  frame->width = width;
  frame->height = height;
  frame->color = color;
  frame->token = token;
  return PREVIEW_OK;
}
