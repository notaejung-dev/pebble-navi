// =============================================================
// GMap - Pebble Time 2(emery, 200x228 컬러)용 구글 지도 시계 앱
// 시계 쪽 프로그램: 폰(PebbleKit JS)이 보내 준 지도 그림을 화면에 그리고,
// 버튼 입력(확대/축소/메뉴)을 폰으로 전달한다.
// =============================================================
#include <pebble.h>

// ----- 화면 크기와 지도 그림 크기 (4비트 = 한 픽셀에 16색 중 하나) -----
#define MAP_W 200
#define MAP_H 228
#define MAP_ROW_BYTES (MAP_W / 2)
#define MAP_BYTES (MAP_ROW_BYTES * MAP_H)
#define MAX_RESULTS 5

// ----- 시계 → 폰 명령 번호 -----
enum {
  CMD_READY = 1,       // 앱 시작 알림
  CMD_ZOOM_IN = 2,     // 확대
  CMD_ZOOM_OUT = 3,    // 축소
  CMD_MY_LOC = 4,      // 내 위치로 이동
  CMD_SEARCH = 5,      // 장소 검색(QUERY에 검색어)
  CMD_PICK = 6,        // 검색 결과 선택(INDEX)
  CMD_ROUTE = 7,       // 선택한 장소까지 길찾기
  CMD_CLEAR_ROUTE = 8, // 경로·목적지 지우기
  CMD_LISTEN_END = 20, // 음성 검색: 말 끝 (폰이 Soniox로 글자 만듦)
  CMD_LISTEN_CANCEL = 21  // 음성 검색: 취소
};

// ----- 폰 → 시계 명령 번호 -----
enum {
  MSG_IMG_START = 101,  // 지도 그림 시작(TOTAL, PALETTE)
  MSG_IMG_CHUNK = 102,  // 지도 그림 조각(OFFSET, DATA)
  MSG_IMG_END = 103,    // 지도 그림 끝 → 화면 갱신
  MSG_STATUS = 104,     // 상태 글자(TEXT)
  MSG_RESULT = 105,     // 검색 결과 한 줄(INDEX, COUNT, NAME, ADDR)
  MSG_STATE = 106,      // 목적지/경로 유무(FLAGS)
  MSG_MIC_STOP = 107,   // 말 끝을 폰이 알아챔 → 마이크 끄기
  MSG_VOICE_RESULT = 108,  // 음성 결과(QUERY = 알아들은 글, TEXT = 오류)
  MSG_VOICE = 109       // Soniox 키 있음(FLAGS 1) / 없음(0)
};

// ----- 화면 요소 -----
static Window *s_map_window;
static Layer *s_map_layer;
static TextLayer *s_status_layer;
static GBitmap *s_map_bitmap;      // 화면에 보이는 지도
static uint8_t *s_rx_buffer;       // 받는 중인 지도(다 받으면 화면용으로 복사)
static GColor s_rx_palette[16];    // 받는 중인 지도의 16색 팔레트
static GColor s_palette[16];       // 화면에 보이는 지도의 팔레트
static bool s_has_map = false;
static AppTimer *s_status_timer;
static char s_status_text[96];

// ----- 메뉴/검색 결과 상태 -----
static Window *s_menu_window;
static MenuLayer *s_menu_layer;
static Window *s_result_window;
static MenuLayer *s_result_layer;
static int s_result_count = 0;
static char s_result_name[MAX_RESULTS][96];   // 한글 1글자=3바이트라 넉넉히
static char s_result_addr[MAX_RESULTS][128];
static bool s_has_dest = false;    // 목적지(선택한 장소)가 있는지
static bool s_has_route = false;   // 경로가 그려져 있는지
static DictationSession *s_dictation;

// ----- 음성 검색 (시계 마이크 → 폰 → Soniox) -----
#define LISTEN_MAX_MS 30000
static bool s_has_voice = false;   // 폰에 Soniox 키가 있는지 (없으면 Pebble 기본 받아쓰기)
static Window *s_listen_window;
static Layer *s_listen_layer;
static bool s_listening = false;   // 지금 듣는 중인지
static bool s_mic_started = false; // 폰이 소리를 받기 시작했는지
static AppTimer *s_listen_timer;
static void finish_listening(void);
static void voice_search(const char *text);

// =============================================================
// 폰으로 명령 보내기
// =============================================================
static void send_cmd(int cmd, const char *query, int index) {
  DictionaryIterator *iter;
  if (app_message_outbox_begin(&iter) != APP_MSG_OK) {
    return;
  }
  dict_write_int32(iter, MESSAGE_KEY_CMD, cmd);
  if (query) {
    dict_write_cstring(iter, MESSAGE_KEY_QUERY, query);
  }
  if (index >= 0) {
    dict_write_int32(iter, MESSAGE_KEY_INDEX, index);
  }
  app_message_outbox_send();
}

// =============================================================
// 상단 상태 글자: 잠깐 보였다가 자동으로 사라짐(0이면 계속 표시)
// =============================================================
static void hide_status(void *data) {
  s_status_timer = NULL;
  layer_set_hidden(text_layer_get_layer(s_status_layer), true);
}

static void show_status(const char *text, uint32_t ms) {
  strncpy(s_status_text, text, sizeof(s_status_text) - 1);
  s_status_text[sizeof(s_status_text) - 1] = '\0';
  text_layer_set_text(s_status_layer, s_status_text);
  layer_set_hidden(text_layer_get_layer(s_status_layer), false);
  if (s_status_timer) {
    app_timer_cancel(s_status_timer);
    s_status_timer = NULL;
  }
  if (ms > 0) {
    s_status_timer = app_timer_register(ms, hide_status, NULL);
  }
}

// =============================================================
// 지도 그리기: 받은 그림이 있으면 그대로, 없으면 안내 글자
// =============================================================
static void map_layer_update(Layer *layer, GContext *ctx) {
  GRect bounds = layer_get_bounds(layer);
  if (s_has_map) {
    graphics_draw_bitmap_in_rect(ctx, s_map_bitmap, GRect(0, 0, MAP_W, MAP_H));
  } else {
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_rect(ctx, bounds, 0, GCornerNone);
    graphics_context_set_text_color(ctx, GColorBlack);
    graphics_draw_text(ctx, "GMap\n폰 연결 기다리는 중...",
                       fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(0, 80, bounds.size.w, 70), GTextOverflowModeWordWrap,
                       GTextAlignmentCenter, NULL);
  }
}

// =============================================================
// 폰에서 온 메시지 처리
// =============================================================
static void inbox_received(DictionaryIterator *iter, void *context) {
  Tuple *t_cmd = dict_find(iter, MESSAGE_KEY_CMD);
  if (!t_cmd) {
    return;
  }
  int cmd = t_cmd->value->int32;

  if (cmd == MSG_IMG_START) {
    // 새 지도 시작: 팔레트(16색) 받아 두기
    Tuple *t_pal = dict_find(iter, MESSAGE_KEY_PALETTE);
    if (t_pal) {
      const uint8_t *pal_bytes = (const uint8_t *)t_pal->value->data;
      for (int i = 0; i < 16 && i < (int)t_pal->length; i++) {
        s_rx_palette[i] = (GColor){ .argb = pal_bytes[i] };
      }
    }
  } else if (cmd == MSG_IMG_CHUNK) {
    // 지도 조각: 받는 버퍼의 OFFSET 위치에 복사
    Tuple *t_off = dict_find(iter, MESSAGE_KEY_OFFSET);
    Tuple *t_data = dict_find(iter, MESSAGE_KEY_DATA);
    if (t_off && t_data) {
      int off = t_off->value->int32;
      int len = t_data->length;
      if (off >= 0 && off + len <= MAP_BYTES) {
        memcpy(s_rx_buffer + off, t_data->value->data, len);
      }
    }
  } else if (cmd == MSG_IMG_END) {
    // 다 받음: 화면용 그림에 한 번에 복사하고 다시 그리기
    uint8_t *dst = gbitmap_get_data(s_map_bitmap);
    int stride = gbitmap_get_bytes_per_row(s_map_bitmap);
    for (int y = 0; y < MAP_H; y++) {
      memcpy(dst + y * stride, s_rx_buffer + y * MAP_ROW_BYTES, MAP_ROW_BYTES);
    }
    memcpy(s_palette, s_rx_palette, sizeof(s_palette));
    s_has_map = true;
    layer_mark_dirty(s_map_layer);
    hide_status(NULL);
  } else if (cmd == MSG_STATUS) {
    // 상태 글자 표시(4초 뒤 사라짐)
    Tuple *t_text = dict_find(iter, MESSAGE_KEY_TEXT);
    if (t_text) {
      show_status(t_text->value->cstring, 4000);
    }
  } else if (cmd == MSG_RESULT) {
    // 검색 결과 한 줄 저장, 다 받으면 결과 목록 다시 그리기
    Tuple *t_idx = dict_find(iter, MESSAGE_KEY_INDEX);
    Tuple *t_cnt = dict_find(iter, MESSAGE_KEY_COUNT);
    Tuple *t_name = dict_find(iter, MESSAGE_KEY_NAME);
    Tuple *t_addr = dict_find(iter, MESSAGE_KEY_ADDR);
    if (t_idx && t_cnt) {
      int idx = t_idx->value->int32;
      s_result_count = t_cnt->value->int32;
      if (s_result_count > MAX_RESULTS) {
        s_result_count = MAX_RESULTS;
      }
      if (idx >= 0 && idx < MAX_RESULTS) {
        strncpy(s_result_name[idx], t_name ? t_name->value->cstring : "", 95);
        s_result_name[idx][95] = '\0';
        strncpy(s_result_addr[idx], t_addr ? t_addr->value->cstring : "", 127);
        s_result_addr[idx][127] = '\0';
      }
      if (s_result_layer) {
        menu_layer_reload_data(s_result_layer);
      }
    }
  } else if (cmd == MSG_VOICE) {
    Tuple *t_flags = dict_find(iter, MESSAGE_KEY_FLAGS);
    s_has_voice = t_flags && t_flags->value->int32 != 0;
  } else if (cmd == MSG_MIC_STOP) {
    finish_listening();
  } else if (cmd == MSG_VOICE_RESULT) {
    // 알아들은 글이 오면 검색, 아니면 오류 글 표시
    Tuple *t_q = dict_find(iter, MESSAGE_KEY_QUERY);
    const char *q = (t_q && t_q->type == TUPLE_CSTRING) ? t_q->value->cstring : NULL;
    if (q && *q) {
      voice_search(q);
    } else {
      Tuple *t_text = dict_find(iter, MESSAGE_KEY_TEXT);
      show_status(t_text && t_text->type == TUPLE_CSTRING ? t_text->value->cstring : "음성 인식 실패", 5000);
    }
  } else if (cmd == MSG_STATE) {
    // 목적지/경로 유무 갱신(메뉴 항목 바꾸는 데 씀)
    Tuple *t_flags = dict_find(iter, MESSAGE_KEY_FLAGS);
    if (t_flags) {
      s_has_dest = (t_flags->value->int32 & 1) != 0;
      s_has_route = (t_flags->value->int32 & 2) != 0;
    }
  }
}

// =============================================================
// 검색 결과 목록 창
// =============================================================
static uint16_t result_num_rows(MenuLayer *ml, uint16_t section, void *ctx) {
  return s_result_count > 0 ? s_result_count : 1;
}

static void result_draw_row(GContext *ctx, const Layer *cell, MenuIndex *idx, void *data) {
  if (s_result_count == 0) {
    menu_cell_basic_draw(ctx, cell, "검색 중...", NULL, NULL);
  } else {
    menu_cell_basic_draw(ctx, cell, s_result_name[idx->row], s_result_addr[idx->row], NULL);
  }
}

static void result_select(MenuLayer *ml, MenuIndex *idx, void *data) {
  if (s_result_count == 0) {
    return;
  }
  // 고른 장소를 폰에 알리고 지도 화면으로 돌아감
  send_cmd(CMD_PICK, NULL, idx->row);
  show_status("장소 불러오는 중...", 0);
  window_stack_pop(true);
}

static void result_window_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  s_result_layer = menu_layer_create(layer_get_bounds(root));
  menu_layer_set_callbacks(s_result_layer, NULL, (MenuLayerCallbacks){
    .get_num_rows = result_num_rows,
    .draw_row = result_draw_row,
    .select_click = result_select,
  });
  menu_layer_set_highlight_colors(s_result_layer, GColorBlue, GColorWhite);
  menu_layer_set_click_config_onto_window(s_result_layer, window);
  layer_add_child(root, menu_layer_get_layer(s_result_layer));
}

static void result_window_unload(Window *window) {
  menu_layer_destroy(s_result_layer);
  s_result_layer = NULL;
}

// =============================================================
// 음성 검색: 말한 내용을 검색어로 폰에 보냄
// =============================================================
// 알아들은 글로 검색: 폰에 검색어를 보내고 결과 창을 띄움
static void voice_search(const char *text) {
  char msg[96];
  snprintf(msg, sizeof(msg), "'%s' 검색 중...", text);
  show_status(msg, 3000);
  s_result_count = 0;
  send_cmd(CMD_SEARCH, text, -1);
  if (!window_stack_contains_window(s_result_window)) window_stack_push(s_result_window, true);
}

// Pebble 기본 받아쓰기 결과
static void dictation_cb(DictationSession *session, DictationSessionStatus status,
                         char *transcription, void *context) {
  if (status != DictationSessionStatusSuccess || !transcription) {
    show_status("음성 입력 실패", 3000);
    return;
  }
  voice_search(transcription);
}

// Pebble 기본 받아쓰기 (Soniox 키가 없거나 마이크 스트리밍을 못 쓸 때)
static void start_dictation(void) {
  if (!s_dictation) {
    s_dictation = dictation_session_create(128, dictation_cb, NULL);
  }
  if (!s_dictation) {
    show_status("음성 입력을 쓸 수 없음", 3000);
    return;
  }
  dictation_session_start(s_dictation);
}

// 마이크 끄기 (켜져 있을 때만)
static void mic_off(void) {
  if (s_listen_timer) { app_timer_cancel(s_listen_timer); s_listen_timer = NULL; }
#if defined(PBL_MICROPHONE) && !defined(PBL_SDK_FROZEN)
  if (mic_stream_to_phone_is_active()) mic_stream_to_phone_stop();
#endif
}

// 말 끝: 마이크를 끄고 폰에 "이 소리로 글자를 만들어 줘"
static void finish_listening(void) {
  if (!s_listening) return;
  s_listening = false;
  mic_off();
  if (window_stack_contains_window(s_listen_window)) window_stack_remove(s_listen_window, true);
  send_cmd(CMD_LISTEN_END, NULL, -1);
  show_status("알아듣는 중...", 20000);
}

// 듣기 취소 (왼쪽 버튼)
static void cancel_listening(void) {
  if (!s_listening) return;
  s_listening = false;
  mic_off();
  send_cmd(CMD_LISTEN_CANCEL, NULL, -1);
}

static void listen_timeout(void *ctx) {
  s_listen_timer = NULL;
  finish_listening();
}

// "듣는 중" 화면: 원(폰이 소리를 받기 시작하면 파랗게 채움) + 안내 글
static void listen_draw(Layer *layer, GContext *ctx) {
  GRect b = layer_get_unobstructed_bounds(layer);
  int cx = b.size.w / 2;
  int top = b.origin.y + b.size.h / 2 - 70;
  graphics_context_set_stroke_color(ctx, GColorBlack);
  graphics_context_set_stroke_width(ctx, 3);
  graphics_draw_circle(ctx, GPoint(cx, top + 22), 18);
  if (s_mic_started) {
    graphics_context_set_fill_color(ctx, PBL_IF_COLOR_ELSE(GColorBlueMoon, GColorBlack));
    graphics_fill_circle(ctx, GPoint(cx, top + 22), 10);
  }
  graphics_context_set_text_color(ctx, GColorBlack);
  graphics_draw_text(ctx, "듣는 중...", fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                     GRect(0, top + 46, b.size.w, 30), GTextOverflowModeTrailingEllipsis,
                     GTextAlignmentCenter, NULL);
  graphics_context_set_text_color(ctx, PBL_IF_COLOR_ELSE(GColorDarkGray, GColorBlack));
  graphics_draw_text(ctx, "찾을 장소를 말하세요", fonts_get_system_font(FONT_KEY_GOTHIC_18),
                     GRect(0, top + 76, b.size.w, 24), GTextOverflowModeTrailingEllipsis,
                     GTextAlignmentCenter, NULL);
  graphics_draw_text(ctx, "가운데: 끝 · 왼쪽: 취소", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(0, top + 104, b.size.w, 20), GTextOverflowModeTrailingEllipsis,
                     GTextAlignmentCenter, NULL);
}

static void listen_select_click(ClickRecognizerRef r, void *ctx) { finish_listening(); }
static void listen_back_click(ClickRecognizerRef r, void *ctx) {
  cancel_listening();
  window_stack_remove(s_listen_window, true);
}
static void listen_click_config(void *ctx) {
  window_single_click_subscribe(BUTTON_ID_SELECT, listen_select_click);
  window_single_click_subscribe(BUTTON_ID_BACK, listen_back_click);
}
static void listen_window_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_listen_layer = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_listen_layer, listen_draw);
  layer_add_child(root, s_listen_layer);
  window_set_click_config_provider(w, listen_click_config);
}
static void listen_window_unload(Window *w) {
  layer_destroy(s_listen_layer);
  s_listen_layer = NULL;
}

#if defined(PBL_MICROPHONE) && !defined(PBL_SDK_FROZEN)
// 폰이 소리를 받기 시작함
static void mic_started(void *ctx) {
  s_mic_started = true;
  if (s_listen_layer) layer_mark_dirty(s_listen_layer);
}

// 마이크가 멈춤: 처음부터 거절(권한 없음 등)이면 기본 받아쓰기로, 듣던 중이면 거기까지로
static void mic_stopped(MicStreamStopReason reason, void *ctx) {
  if (!s_listening) return;
  if (!s_mic_started) {
    s_listening = false;
    if (s_listen_timer) { app_timer_cancel(s_listen_timer); s_listen_timer = NULL; }
    if (window_stack_contains_window(s_listen_window)) window_stack_remove(s_listen_window, false);
    start_dictation();
    return;
  }
  finish_listening();
}
#endif

// 메뉴의 "장소 검색": Soniox 키가 있으면 시계 마이크 → Soniox, 아니면 Pebble 받아쓰기
static void start_search(void) {
#if defined(PBL_MICROPHONE) && !defined(PBL_SDK_FROZEN)
  if (!s_has_voice) { start_dictation(); return; }
  s_mic_started = false;
  MicStreamStartResult r = mic_stream_to_phone_start((MicStreamHandlers){
    .started = mic_started,
    .stopped = mic_stopped,
  }, NULL);
  if (r != MicStreamStartOk) { start_dictation(); return; }
  s_listening = true;
  window_stack_push(s_listen_window, true);
  s_listen_timer = app_timer_register(LISTEN_MAX_MS, listen_timeout, NULL);
#else
  start_dictation();
#endif
}

// =============================================================
// 기능 메뉴 창: 내 위치 / 장소 검색 / 길찾기 / 경로 지우기
// =============================================================
typedef enum { ITEM_MY_LOC, ITEM_SEARCH, ITEM_ROUTE, ITEM_CLEAR } MenuItemId;
static MenuItemId s_items[4];
static int s_item_count = 0;

// 지금 상태에 맞게 메뉴 항목 목록 만들기
static void build_menu_items(void) {
  s_item_count = 0;
  s_items[s_item_count++] = ITEM_MY_LOC;
  s_items[s_item_count++] = ITEM_SEARCH;
  if (s_has_dest) {
    s_items[s_item_count++] = ITEM_ROUTE;
  }
  if (s_has_dest || s_has_route) {
    s_items[s_item_count++] = ITEM_CLEAR;
  }
}

static uint16_t menu_num_rows(MenuLayer *ml, uint16_t section, void *ctx) {
  return s_item_count;
}

static void menu_draw_row(GContext *ctx, const Layer *cell, MenuIndex *idx, void *data) {
  switch (s_items[idx->row]) {
    case ITEM_MY_LOC: menu_cell_basic_draw(ctx, cell, "내 위치", NULL, NULL); break;
    case ITEM_SEARCH: menu_cell_basic_draw(ctx, cell, "장소 검색", "음성으로 말하기", NULL); break;
    case ITEM_ROUTE:  menu_cell_basic_draw(ctx, cell, "길찾기", "내 위치에서 출발", NULL); break;
    case ITEM_CLEAR:  menu_cell_basic_draw(ctx, cell, "경로 지우기", NULL, NULL); break;
  }
}

static void menu_select(MenuLayer *ml, MenuIndex *idx, void *data) {
  MenuItemId item = s_items[idx->row];
  window_stack_pop(false);  // 메뉴 닫고 지도 화면으로
  switch (item) {
    case ITEM_MY_LOC:
      send_cmd(CMD_MY_LOC, NULL, -1);
      show_status("내 위치 찾는 중...", 0);
      break;
    case ITEM_SEARCH:
      start_search();
      break;
    case ITEM_ROUTE:
      send_cmd(CMD_ROUTE, NULL, -1);
      show_status("길 찾는 중...", 0);
      break;
    case ITEM_CLEAR:
      send_cmd(CMD_CLEAR_ROUTE, NULL, -1);
      show_status("지우는 중...", 0);
      break;
  }
}

static void menu_window_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  build_menu_items();
  s_menu_layer = menu_layer_create(layer_get_bounds(root));
  menu_layer_set_callbacks(s_menu_layer, NULL, (MenuLayerCallbacks){
    .get_num_rows = menu_num_rows,
    .draw_row = menu_draw_row,
    .select_click = menu_select,
  });
  menu_layer_set_highlight_colors(s_menu_layer, GColorBlue, GColorWhite);
  menu_layer_set_click_config_onto_window(s_menu_layer, window);
  layer_add_child(root, menu_layer_get_layer(s_menu_layer));
}

static void menu_window_unload(Window *window) {
  menu_layer_destroy(s_menu_layer);
  s_menu_layer = NULL;
}

// =============================================================
// 지도 화면 버튼: 위=확대, 아래=축소, 가운데=메뉴
// =============================================================
static void up_click(ClickRecognizerRef rec, void *ctx) {
  send_cmd(CMD_ZOOM_IN, NULL, -1);
  show_status("확대...", 0);
}

static void down_click(ClickRecognizerRef rec, void *ctx) {
  send_cmd(CMD_ZOOM_OUT, NULL, -1);
  show_status("축소...", 0);
}

static void select_click(ClickRecognizerRef rec, void *ctx) {
  window_stack_push(s_menu_window, true);
}

static void map_click_config(void *ctx) {
  window_single_click_subscribe(BUTTON_ID_UP, up_click);
  window_single_click_subscribe(BUTTON_ID_DOWN, down_click);
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
}

// =============================================================
// 지도 창 만들기/없애기
// =============================================================
static void map_window_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  GRect bounds = layer_get_bounds(root);

  s_map_layer = layer_create(bounds);
  layer_set_update_proc(s_map_layer, map_layer_update);
  layer_add_child(root, s_map_layer);

  // 위쪽 상태 글자(검은 바탕 흰 글씨)
  s_status_layer = text_layer_create(GRect(0, 0, bounds.size.w, 30));
  text_layer_set_background_color(s_status_layer, GColorBlack);
  text_layer_set_text_color(s_status_layer, GColorWhite);
  text_layer_set_font(s_status_layer, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD));
  text_layer_set_text_alignment(s_status_layer, GTextAlignmentCenter);
  text_layer_set_overflow_mode(s_status_layer, GTextOverflowModeTrailingEllipsis);
  layer_add_child(root, text_layer_get_layer(s_status_layer));
  show_status("연결 중...", 0);
}

static void map_window_unload(Window *window) {
  text_layer_destroy(s_status_layer);
  layer_destroy(s_map_layer);
}

// =============================================================
// 앱 시작/종료
// =============================================================
static void init(void) {
  // 지도 그림(4비트 16색)과 받는 버퍼 준비
  s_map_bitmap = gbitmap_create_blank(GSize(MAP_W, MAP_H), GBitmapFormat4BitPalette);
  gbitmap_set_palette(s_map_bitmap, s_palette, false);
  s_rx_buffer = malloc(MAP_BYTES);

  s_map_window = window_create();
  window_set_click_config_provider(s_map_window, map_click_config);
  window_set_window_handlers(s_map_window, (WindowHandlers){
    .load = map_window_load,
    .unload = map_window_unload,
  });

  s_menu_window = window_create();
  window_set_window_handlers(s_menu_window, (WindowHandlers){
    .load = menu_window_load,
    .unload = menu_window_unload,
  });

  s_listen_window = window_create();
  window_set_window_handlers(s_listen_window, (WindowHandlers){
    .load = listen_window_load,
    .unload = listen_window_unload,
  });

  s_result_window = window_create();
  window_set_window_handlers(s_result_window, (WindowHandlers){
    .load = result_window_load,
    .unload = result_window_unload,
  });

  // 폰과 통신 시작(받는 쪽은 가능한 최대 크기)
  app_message_register_inbox_received(inbox_received);
  app_message_open(app_message_inbox_size_maximum(), 512);

  window_stack_push(s_map_window, true);
  send_cmd(CMD_READY, NULL, -1);
}

static void deinit(void) {
  mic_off();
  window_destroy(s_listen_window);
  if (s_dictation) {
    dictation_session_destroy(s_dictation);
  }
  window_destroy(s_result_window);
  window_destroy(s_menu_window);
  window_destroy(s_map_window);
  gbitmap_destroy(s_map_bitmap);
  free(s_rx_buffer);
}

int main(void) {
  init();
  app_event_loop();
  deinit();
}
