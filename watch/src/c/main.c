// Shutter Remote: middle takes a photo, Up changes the timer, Down toggles the viewfinder.
#include <pebble.h>
#include "preview.h"

// Same keys as ShutterListenerService.kt
#define KEY_COMMAND 1
#define KEY_RESULT  2
#define KEY_REQUEST 3
#define KEY_FRAME   4
#define KEY_DISPLAY_COLOR 5
#define KEY_DISPLAY_WIDTH 6
#define KEY_DISPLAY_HEIGHT 7

#define CMD_SHOOT   1
#define CMD_PREVIEW 2

#define RES_OK          1
#define RES_NOT_CAMERA  2
#define RES_NO_BUTTON   3
#define RES_SERVICE_OFF 4

#define PERSIST_MODE 1
#define TIMER_SECONDS 3
#define REPLY_TIMEOUT_MS 4000
#define STATUS_SHOW_MS 3500
#define FRAME_INTERVAL_MS 500
#define PREVIEW_RETRY_MS 1000
#define CAMERA_WAIT_MS 10000
#define FRAME_TIMEOUT_MS 4000
#define FRAME_RETRIES 2

static Window *s_window;
static TextLayer *s_title;
static TextLayer *s_big;
static TextLayer *s_status;
static TextLayer *s_hint;
static Layer *s_viewfinder;

static int s_mode;           // 0 = instant, 1 = 3 s timer
static int s_countdown;
static bool s_waiting;       // shutter queued or awaiting result
static AppTimer *s_tick_timer;
static AppTimer *s_reply_timer;
static AppTimer *s_shoot_retry;
static AppTimer *s_status_timer;
static char s_big_buf[12];

static PreviewFrame s_frame;
static bool s_large_inbox;
static bool s_preview;
static uint8_t s_token;
static uint8_t s_retries;
static AppTimer *s_frame_timer;
static AppTimer *s_frame_timeout; // Non-NULL exactly while awaiting a frame.
static AppTimer *s_camera_timer;

static void cancel_timer(AppTimer **timer) {
  if (*timer) app_timer_cancel(*timer);
  *timer = NULL;
}

static void show_mode(void) {
  text_layer_set_font(s_big, fonts_get_system_font(FONT_KEY_GOTHIC_28_BOLD));
  text_layer_set_text(s_big, s_mode == 0 ? "Instant" : "3 s timer");
  layer_mark_dirty(s_viewfinder);
}

static void clear_status_cb(void *data) {
  s_status_timer = NULL;
  text_layer_set_text(s_status, "");
  layer_mark_dirty(s_viewfinder);
}

static void set_status(const char *text, bool autoclear) {
  text_layer_set_text(s_status, text);
  layer_mark_dirty(s_viewfinder);
  cancel_timer(&s_status_timer);
  if (autoclear) s_status_timer = app_timer_register(STATUS_SHOW_MS, clear_status_cb, NULL);
}

static AppMessageResult send_command(uint8_t command) {
  DictionaryIterator *iter;
  AppMessageResult result = app_message_outbox_begin(&iter);
  if (result != APP_MSG_OK) return result;
  dict_write_uint8(iter, KEY_COMMAND, command);
  if (command == CMD_PREVIEW) {
    dict_write_uint8(iter, KEY_REQUEST, s_token);
    dict_write_uint8(iter, KEY_DISPLAY_COLOR, PBL_IF_COLOR_ELSE(1, 0));
    dict_write_uint8(iter, KEY_DISPLAY_WIDTH, PBL_DISPLAY_WIDTH);
    dict_write_uint8(iter, KEY_DISPLAY_HEIGHT, PBL_DISPLAY_HEIGHT);
  }
  return app_message_outbox_send();
}

static void finish_shoot(void) {
  s_waiting = false;
  cancel_timer(&s_reply_timer);
  cancel_timer(&s_shoot_retry);
}

static void fail(const char *text) {
  finish_shoot();
  vibes_double_pulse();
  set_status(text, true);
}

static void reply_timeout_cb(void *data) {
  s_reply_timer = NULL;
  fail("No shutter reply");
}

static void try_shoot(void *data) {
  s_shoot_retry = NULL;
  AppMessageResult result = send_command(CMD_SHOOT);
  if (result == APP_MSG_BUSY) {
    // A preview request may still own the outbox. Retry only an unsent command.
    s_shoot_retry = app_timer_register(75, try_shoot, NULL);
  } else if (result != APP_MSG_OK) {
    fail("Phone disconnected");
  }
}

static void request_frame(void *data);
static void stop_preview(const char *error);

static void next_frame(uint32_t delay_ms) {
  s_frame_timer = app_timer_register(delay_ms, request_frame, NULL);
  if (!s_frame_timer) stop_preview("Preview unavailable");
}

static void send_shoot(void) {
  // The phone drops unfinished frame requests to prioritize the shutter.
  if (s_preview) {
    cancel_timer(&s_frame_timeout);
    cancel_timer(&s_frame_timer);
    next_frame(FRAME_INTERVAL_MS);
  }
  s_waiting = true;
  set_status("Shooting…", false);
  s_reply_timer = app_timer_register(REPLY_TIMEOUT_MS, reply_timeout_cb, NULL);
  try_shoot(NULL);
}

static void stop_preview(const char *error) {
  cancel_timer(&s_frame_timer);
  cancel_timer(&s_frame_timeout);
  cancel_timer(&s_camera_timer);
  s_preview = false;
  memset(&s_frame, 0, sizeof(s_frame));
  layer_set_hidden(s_viewfinder, true);
  if (error && !s_waiting && !s_countdown) set_status(error, true);
}

static void camera_timeout(void *data) {
  s_camera_timer = NULL;
  stop_preview("Open the camera");
}

static void wait_for_camera(void) {
  // Discard the last picture as soon as the camera is no longer visible.
  memset(&s_frame, 0, sizeof(s_frame));
  layer_mark_dirty(s_viewfinder);
  // One deadline for the whole wait, even if a poll is still in flight.
  if (!s_camera_timer) s_camera_timer = app_timer_register(CAMERA_WAIT_MS, camera_timeout, NULL);
  if (s_camera_timer) next_frame(PREVIEW_RETRY_MS);
  else stop_preview("Open the camera");
}

// A lost message or a busy phone is usually over by the next request. Leave the
// last frame in place meanwhile, and give up only after several failures in a row.
static void retry_preview(uint32_t delay_ms, const char *error) {
  cancel_timer(&s_frame_timer);
  cancel_timer(&s_frame_timeout);
  if (++s_retries <= FRAME_RETRIES) next_frame(delay_ms);
  else stop_preview(error);
}

static void frame_timeout(void *data) {
  s_frame_timeout = NULL;
  retry_preview(1, "Preview timed out");
}

// Keep updating during the countdown. The shutter itself takes priority.
static void request_frame(void *data) {
  s_frame_timer = NULL;
  if (s_frame_timeout) return; // A slow frame will restart polling on arrival.
  if (s_waiting) {
    next_frame(FRAME_INTERVAL_MS);
    return;
  }
  s_token++;
  AppMessageResult result = send_command(CMD_PREVIEW);
  if (result == APP_MSG_BUSY) {
    retry_preview(PREVIEW_RETRY_MS, "Preview unavailable");
  } else if (result != APP_MSG_OK) {
    stop_preview("Phone disconnected");
  } else {
    // Measure the interval from the request, independent of wall-clock changes.
    s_frame_timeout = app_timer_register(FRAME_TIMEOUT_MS, frame_timeout, NULL);
    if (s_frame_timeout) next_frame(FRAME_INTERVAL_MS);
    else stop_preview("Preview unavailable");
  }
}

static void receive_frame(const Tuple *tuple) {
  if (!s_frame_timeout || tuple->type != TUPLE_BYTE_ARRAY) return;
  PreviewStatus status = preview_decode(&s_frame, tuple->value->data, tuple->length, s_token);
  if (status == PREVIEW_STALE) return;
  cancel_timer(&s_frame_timeout);
  if (status != PREVIEW_OK) cancel_timer(&s_frame_timer);
  switch (status) {
    case PREVIEW_OK:
      cancel_timer(&s_camera_timer);
      s_retries = 0;
      layer_mark_dirty(s_viewfinder);
      if (!s_frame_timer) next_frame(1); // The interval elapsed during transfer.
      break;
    case PREVIEW_RETRY: retry_preview(PREVIEW_RETRY_MS, "Preview unavailable"); break;
    case PREVIEW_SETUP: stop_preview("Set up preview on phone"); break;
    case PREVIEW_NO_CAMERA: wait_for_camera(); break;
    case PREVIEW_BLOCKED: retry_preview(PREVIEW_RETRY_MS, "Cannot capture preview"); break;
    case PREVIEW_SERVICE_OFF: stop_preview("Turn on phone service"); break;
    case PREVIEW_UNSUPPORTED: stop_preview("Preview needs Android 11+"); break;
    default: stop_preview("Invalid preview"); break;
  }
}

static void down_click(ClickRecognizerRef rec, void *ctx) {
  if (s_preview) {
    stop_preview(NULL);
    return;
  }
  if (s_waiting) return;
  if (!s_large_inbox) {
    set_status("Preview needs a larger inbox", true);
    return;
  }
  s_preview = true;
  s_retries = 0;
  if (!s_countdown) set_status("", false);
  layer_set_hidden(s_viewfinder, false);
  request_frame(NULL);
}

static void tick_vibe(void) {
  static const uint32_t seg[] = { 40 };
  VibePattern pat = { .durations = seg, .num_segments = 1 };
  vibes_enqueue_custom_pattern(pat);
}

static void tick_cb(void *data) {
  s_tick_timer = NULL;
  if (--s_countdown <= 0) {
    show_mode();
    send_shoot();
    return;
  }
  snprintf(s_big_buf, sizeof(s_big_buf), "%d", s_countdown);
  text_layer_set_text(s_big, s_big_buf);
  layer_mark_dirty(s_viewfinder);
  tick_vibe();
  s_tick_timer = app_timer_register(1000, tick_cb, NULL);
}

static void select_click(ClickRecognizerRef rec, void *ctx) {
  if (s_countdown > 0) {
    cancel_timer(&s_tick_timer);
    s_countdown = 0;
    show_mode();
    set_status("Cancelled", true);
    return;
  }
  if (s_waiting) return;
  if (s_mode == 0) {
    send_shoot();
    return;
  }
  s_countdown = TIMER_SECONDS + 1;
  text_layer_set_font(s_big, fonts_get_system_font(FONT_KEY_BITHAM_42_BOLD));
  set_status("Middle button cancels", false);
  tick_cb(NULL);
}

static void up_click(ClickRecognizerRef rec, void *ctx) {
  if (s_countdown > 0) return;
  s_mode = s_mode == 0 ? 1 : 0;
  persist_write_int(PERSIST_MODE, s_mode);
  show_mode();
  if (s_preview && !s_waiting) set_status(text_layer_get_text(s_big), true);
}

static void click_config(void *ctx) {
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
  window_single_click_subscribe(BUTTON_ID_UP, up_click);
  window_single_click_subscribe(BUTTON_ID_DOWN, down_click);
}

static void inbox_received(DictionaryIterator *iter, void *ctx) {
  Tuple *frame = dict_find(iter, KEY_FRAME);
  if (frame) receive_frame(frame);
  Tuple *t = dict_find(iter, KEY_RESULT);
  if (!s_waiting || s_shoot_retry || !t || (t->type != TUPLE_UINT && t->type != TUPLE_INT)) return;
  int code;
  if (t->length == 1) code = t->value->uint8;
  else if (t->length == 2) code = t->value->uint16;
  else if (t->length == 4) code = t->value->int32;
  else return;

  switch (code) {
    case RES_OK:
      finish_shoot();
      vibes_short_pulse();
      set_status("Done", true);
      break;
    case RES_NOT_CAMERA: fail("Open the camera"); break;
    case RES_NO_BUTTON: fail("Set up the shutter"); break;
    case RES_SERVICE_OFF: fail("Turn on the service"); break;
    default: fail("Shutter failed"); break;
  }
}

static void outbox_failed(DictionaryIterator *iter, AppMessageResult reason, void *ctx) {
  Tuple *request = dict_find(iter, KEY_REQUEST);
  if (request) {
    if (s_frame_timeout && request->value->uint8 == s_token) retry_preview(PREVIEW_RETRY_MS, "Preview failed");
  } else if (s_waiting && !s_shoot_retry) {
    fail("Phone disconnected");
  }
}

static void inbox_dropped(AppMessageResult reason, void *ctx) {
  if (!s_frame_timeout) return;
  if (reason & APP_MSG_BUFFER_OVERFLOW) {
    stop_preview(PBL_IF_COLOR_ELSE("Frame too large. Try B&W", "Frame too large"));
  } else {
    retry_preview(PREVIEW_RETRY_MS, "Preview unavailable");
  }
}

static void connection_changed(bool connected) {
  if (connected) return;
  if (s_preview) stop_preview("Phone disconnected");
  if (s_waiting) fail("Phone disconnected");
}

// Copy the picture into the framebuffer. This runs for every frame, so it works out
// the columns only once and repeats finished rows, instead of dividing for each pixel.
static void draw_frame(GContext *ctx, PreviewBounds rect) {
  GPoint origin = layer_get_frame(window_get_root_layer(s_window)).origin;
  if (origin.x || origin.y) return; // Window is transitioning off screen.
  GBitmap *fb = graphics_capture_frame_buffer(ctx);
  if (!fb) return;
  uint8_t columns[PBL_DISPLAY_WIDTH]; // source column for each column on screen
  int dx = rect.width > 1 ? rect.width - 1 : 1, dy = rect.height > 1 ? rect.height - 1 : 1;
  for (int x = 0; x < rect.width; x++) columns[x] = (x * (s_frame.width - 1) + dx / 2) / dx;
#ifndef PBL_BW
  int previous = -1;
  uint8_t *previous_row = NULL;
#endif
  for (int y = 0; y < rect.height; y++) {
    uint8_t *row = gbitmap_get_data_row_info(fb, rect.top + y).data;
    int source = (y * (s_frame.height - 1) + dy / 2) / dy;
    size_t start = source * s_frame.width;
#ifdef PBL_BW
    // Pebble's 1-bit framebuffer is LSB first. The layer was cleared to black.
    for (int x = 0; x < rect.width; x++) {
      int column = rect.left + x;
      if (preview_pixel(&s_frame, start + columns[x]) == 0xff) row[column / 8] |= 1u << (column % 8);
    }
#else
    row += rect.left;
    if (source == previous) {
      memcpy(row, previous_row, rect.width);
    } else {
      for (int x = 0; x < rect.width; x++) row[x] = preview_pixel(&s_frame, start + columns[x]);
    }
    previous = source;
    previous_row = row;
#endif
  }
  graphics_release_frame_buffer(ctx, fb);
}

// Text on a small black label over the bottom of the picture, which stays in place.
static void draw_label(GContext *ctx, const char *text, GColor color, int width, int height) {
  const int side = 6;
  // System fonts leave a gap above the letters. Raise the text so that the label fits tightly around it.
  int label = 25, raise = 5;
  GFont font = fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD);
  GRect box = GRect(0, 0, 2 * width, 40);
  int w = graphics_text_layout_get_content_size(text, font, box, GTextOverflowModeWordWrap, GTextAlignmentLeft).w;
  if (w + 2 * side > width) {
    label = 20;
    raise = 3;
    font = fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD);
    w = graphics_text_layout_get_content_size(text, font, box, GTextOverflowModeWordWrap, GTextAlignmentLeft).w;
  }
  int top = height - label;
  graphics_fill_rect(ctx, GRect((width - w) / 2 - side, top, w + 2 * side, label), 5, GCornersTop);
  graphics_context_set_text_color(ctx, color);
  graphics_draw_text(ctx, text, font, GRect(0, top - raise, width, label + raise), GTextOverflowModeTrailingEllipsis,
                     GTextAlignmentCenter, NULL);
}

static void viewfinder_update(Layer *layer, GContext *ctx) {
  GRect b = layer_get_bounds(layer);
  int width = b.size.w, height = b.size.h;
  graphics_context_set_fill_color(ctx, GColorBlack);
  graphics_fill_rect(ctx, b, 0, GCornerNone);
  if (s_frame.width) {
    draw_frame(ctx, preview_fit(&s_frame, width, height));
  } else {
    graphics_context_set_text_color(ctx, GColorWhite);
    graphics_draw_text(ctx, "Waiting for camera", fonts_get_system_font(FONT_KEY_GOTHIC_18),
                       GRect(0, height / 2 - 12, width, 24), GTextOverflowModeWordWrap,
                       GTextAlignmentCenter, NULL);
  }
  const char *status = text_layer_get_text(s_status);
  if (s_countdown) {
    draw_label(ctx, text_layer_get_text(s_big), PBL_IF_COLOR_ELSE(GColorOrange, GColorWhite), width, height);
  } else if (status && *status) {
    draw_label(ctx, status, GColorWhite, width, height);
  }
}

static TextLayer *make_layer(Layer *root, GRect r, const char *font, GTextAlignment align) {
  TextLayer *l = text_layer_create(r);
  text_layer_set_background_color(l, GColorClear);
  text_layer_set_text_color(l, GColorWhite);
  text_layer_set_font(l, fonts_get_system_font(font));
  text_layer_set_text_alignment(l, align);
  text_layer_set_overflow_mode(l, GTextOverflowModeWordWrap);
  layer_add_child(root, text_layer_get_layer(l));
  return l;
}

static void window_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  GRect b = layer_get_bounds(root);
  int width = b.size.w;
  int h = b.size.h;

  window_set_background_color(w, GColorBlack);

  s_title = make_layer(root, GRect(0, PBL_IF_BW_ELSE(0, 6), width, 30), PBL_IF_BW_ELSE(FONT_KEY_GOTHIC_18_BOLD, FONT_KEY_GOTHIC_24_BOLD), GTextAlignmentCenter);
  text_layer_set_text_color(s_title, PBL_IF_COLOR_ELSE(GColorOrange, GColorWhite));
  text_layer_set_text(s_title, "Shutter Remote");

  s_big = make_layer(root, GRect(0, PBL_IF_BW_ELSE(22, h / 2 - 46), width, 52), FONT_KEY_GOTHIC_28_BOLD, GTextAlignmentCenter);
  s_status = make_layer(root, GRect(4, PBL_IF_BW_ELSE(73, h / 2 + 8), width - 8, 41), FONT_KEY_GOTHIC_18, GTextAlignmentCenter);

  s_hint = make_layer(root, GRect(4, h - 54, width - 8, 52), FONT_KEY_GOTHIC_14, GTextAlignmentCenter);
  text_layer_set_text_color(s_hint, PBL_IF_COLOR_ELSE(GColorLightGray, GColorWhite));
  text_layer_set_text(s_hint, "Up: mode\nMiddle: take photo\nDown: toggle preview");

  s_viewfinder = layer_create(b);
  layer_set_update_proc(s_viewfinder, viewfinder_update);
  layer_set_hidden(s_viewfinder, true);
  layer_add_child(root, s_viewfinder);
  show_mode();
}

static void window_unload(Window *w) {
  connection_service_unsubscribe();
  app_message_deregister_callbacks();
  cancel_timer(&s_frame_timer);
  cancel_timer(&s_frame_timeout);
  cancel_timer(&s_camera_timer);
  cancel_timer(&s_tick_timer);
  cancel_timer(&s_status_timer);
  finish_shoot();
  layer_destroy(s_viewfinder);
  text_layer_destroy(s_title);
  text_layer_destroy(s_big);
  text_layer_destroy(s_status);
  text_layer_destroy(s_hint);
}

int main(void) {
  if (persist_exists(PERSIST_MODE)) s_mode = persist_read_int(PERSIST_MODE) ? 1 : 0;
  s_token = (uint8_t)time(NULL);

  app_message_register_inbox_received(inbox_received);
  app_message_register_inbox_dropped(inbox_dropped);
  app_message_register_outbox_failed(outbox_failed);
  // Pebble allows up to 8200 bytes per message. A 1-bit frame that fills a smaller watch needs under 3072.
  s_large_inbox = app_message_open(PBL_IF_COLOR_ELSE(8192, 3072), 64) == APP_MSG_OK;
  if (!s_large_inbox) app_message_open(64, 64); // Preserve shutter-only operation.

  s_window = window_create();
  window_set_click_config_provider(s_window, click_config);
  window_set_window_handlers(s_window, (WindowHandlers) {
    .load = window_load,
    .unload = window_unload,
  });
  window_stack_push(s_window, true);
  connection_service_subscribe((ConnectionHandlers){.pebble_app_connection_handler = connection_changed});

  app_event_loop();
  window_destroy(s_window);
}
