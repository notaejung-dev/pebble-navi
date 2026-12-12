// Pebble Time 2용 "길안내" 워치앱
// - 폰 도우미(길안내 도우미 앱)가 네이버지도 길안내 알림을 읽어 보내 주는 안내를 크게 보여 줌
// - 화면: 위 막대(상태) / 방향 그림 / 거리 / 안내 글 / 보조 줄
// - 새 회전 안내가 오면 진동 (도착은 긴 진동)
// - 가운데 버튼: 폰에 현재 안내 다시 요청, 뒤로 버튼: 앱 종료
#include <pebble.h>

// ---- 화면 배치 (emery 200×228) ----
#define TOP_H 24        // 위쪽 막대 높이
#define ICON_Y 28       // 방향 그림 상자 위치
#define ICON_S 92       // 방향 그림 상자 크기
#define DIST_Y 120      // 거리 글 위치
#define MAIN_Y 166      // 안내 글 위치
#define SUB_Y 198       // 보조 줄 위치

// ---- 폰과 주고받는 약속 (폰 도우미 WatchBridge.kt 와 같아야 함) ----
// 시계→폰 CMD: 1=인사(지금 안내 달라)
// 폰→시계 STATE: 0=기다림, 1=안내 중(DIST, MAIN, SUB, DIR, VIBE), 2=안내 끝
enum { CMD_HELLO = 1 };
enum { STATE_WAIT = 0, STATE_GUIDE = 1, STATE_END = 2, STATE_CONNECTING = 9 };
// 방향 번호 (폰 GuideParser.kt 의 DIR_ 와 같음)
enum { DIR_NONE = 0, DIR_LEFT, DIR_RIGHT, DIR_STRAIGHT, DIR_UTURN, DIR_GOAL, DIR_CROSS, DIR_DEST };

static Window *s_win;
static Layer *s_canvas;

static int s_state = STATE_CONNECTING;
static int s_dir = DIR_NONE;
static char s_dist[16] = "";
static char s_main[128] = "";
static char s_sub[128] = "";
static char s_top[40] = "폰 연결 중…";

static AppTimer *s_hello_timer, *s_phone_timer;
static int s_hello_tries;
static bool s_phone_ok;   // 폰 도우미에게서 한 번이라도 답을 받았는지

// 네이버지도 느낌의 초록 (흑백 시계에서는 검정)
#define GREEN PBL_IF_COLOR_ELSE(GColorIslamicGreen, GColorBlack)

// ---------- 방향 그림 ----------

// 세 점으로 채운 삼각형 (화살촉)
static void fill_tri(GContext *ctx, GPoint a, GPoint b, GPoint c) {
  GPoint pts[3] = { a, b, c };
  GPathInfo info = { .num_points = 3, .points = pts };
  GPath *p = gpath_create(&info);
  if (!p) return;
  gpath_draw_filled(ctx, p);
  gpath_destroy(p);
}

// 굵은 선
static void thick(GContext *ctx, GPoint a, GPoint b) {
  graphics_draw_line(ctx, a, b);
}

// 방향 번호에 맞는 그림을 상자(r) 안에 흰색으로 그림
static void draw_dir(GContext *ctx, GRect r, int dir) {
  int cx = r.origin.x + r.size.w / 2;
  int cy = r.origin.y + r.size.h / 2;
  graphics_context_set_stroke_color(ctx, GColorWhite);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_context_set_stroke_width(ctx, 11);
  switch (dir) {
    case DIR_STRAIGHT:   // 위로 곧게
      thick(ctx, GPoint(cx, cy + 34), GPoint(cx, cy - 14));
      fill_tri(ctx, GPoint(cx, cy - 36), GPoint(cx - 18, cy - 12), GPoint(cx + 18, cy - 12));
      break;
    case DIR_LEFT:       // 올라가다가 왼쪽으로
      thick(ctx, GPoint(cx + 14, cy + 34), GPoint(cx + 14, cy - 4));
      thick(ctx, GPoint(cx + 14, cy - 4), GPoint(cx - 14, cy - 4));
      fill_tri(ctx, GPoint(cx - 36, cy - 4), GPoint(cx - 12, cy - 22), GPoint(cx - 12, cy + 14));
      break;
    case DIR_RIGHT:      // 올라가다가 오른쪽으로
      thick(ctx, GPoint(cx - 14, cy + 34), GPoint(cx - 14, cy - 4));
      thick(ctx, GPoint(cx - 14, cy - 4), GPoint(cx + 14, cy - 4));
      fill_tri(ctx, GPoint(cx + 36, cy - 4), GPoint(cx + 12, cy - 22), GPoint(cx + 12, cy + 14));
      break;
    case DIR_UTURN:      // 올라갔다가 왼쪽으로 꺾어 내려옴
      thick(ctx, GPoint(cx + 18, cy + 34), GPoint(cx + 18, cy - 20));
      thick(ctx, GPoint(cx + 18, cy - 20), GPoint(cx - 18, cy - 20));
      thick(ctx, GPoint(cx - 18, cy - 20), GPoint(cx - 18, cy + 8));
      fill_tri(ctx, GPoint(cx - 18, cy + 32), GPoint(cx - 36, cy + 8), GPoint(cx, cy + 8));
      break;
    case DIR_CROSS:      // 횡단보도 줄무늬
      for (int i = 0; i < 5; i++) {
        graphics_fill_rect(ctx, GRect(cx - 34 + i * 15, cy - 26, 9, 52), 0, GCornerNone);
      }
      break;
    case DIR_GOAL:       // 도착: 과녁
    case DIR_DEST:       // 목적지로 가는 중: 같은 과녁
      graphics_fill_circle(ctx, GPoint(cx, cy), 32);
      graphics_context_set_fill_color(ctx, GREEN);
      graphics_fill_circle(ctx, GPoint(cx, cy), 21);
      graphics_context_set_fill_color(ctx, GColorWhite);
      graphics_fill_circle(ctx, GPoint(cx, cy), 10);
      break;
    default:             // 방향을 모를 때: 동그라미 점
      graphics_fill_circle(ctx, GPoint(cx, cy), 12);
      break;
  }
  graphics_context_set_stroke_width(ctx, 1);
}

// ---------- 그리기 ----------

// 거리 "200m" 를 숫자(크게)와 단위(작게)로 나눠 가운데 정렬해서 그림
static void draw_dist(GContext *ctx, GRect b) {
  if (!s_dist[0]) return;
  char num[16], unit[8];
  int i = 0;
  while (s_dist[i] && ((s_dist[i] >= '0' && s_dist[i] <= '9') || s_dist[i] == '.') && i < 15) i++;
  memcpy(num, s_dist, i); num[i] = '\0';
  snprintf(unit, sizeof(unit), "%s", s_dist + i);
  bool plain = strchr(num, '.') == NULL;   // 소수점이 있으면 큰 숫자 글꼴 대신 기본 굵은 글꼴
  GFont fnum = fonts_get_system_font(plain ? FONT_KEY_BITHAM_42_BOLD : FONT_KEY_GOTHIC_28_BOLD);
  GFont funit = fonts_get_system_font(FONT_KEY_GOTHIC_28_BOLD);
  GSize sn = graphics_text_layout_get_content_size(num, fnum, GRect(0, 0, 200, 60),
                                                   GTextOverflowModeFill, GTextAlignmentLeft);
  GSize su = graphics_text_layout_get_content_size(unit, funit, GRect(0, 0, 80, 40),
                                                   GTextOverflowModeFill, GTextAlignmentLeft);
  int x = (b.size.w - sn.w - su.w - 2) / 2;
  graphics_context_set_text_color(ctx, GColorBlack);
  graphics_draw_text(ctx, num, fnum, GRect(x, DIST_Y + (plain ? -4 : 10), sn.w + 4, 50),
                     GTextOverflowModeFill, GTextAlignmentLeft, NULL);
  graphics_draw_text(ctx, unit, funit, GRect(x + sn.w + 2, DIST_Y + 12, su.w + 4, 34),
                     GTextOverflowModeFill, GTextAlignmentLeft, NULL);
}

static void canvas_update(Layer *layer, GContext *ctx) {
  GRect b = layer_get_bounds(layer);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, b, 0, GCornerNone);

  // 위쪽 막대: "길안내" + 상태
  graphics_context_set_fill_color(ctx, GREEN);
  graphics_fill_rect(ctx, GRect(0, 0, b.size.w, TOP_H), 0, GCornerNone);
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, "길안내", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(6, 0, 70, 22), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  graphics_draw_text(ctx, s_top, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(70, 3, b.size.w - 76, 18), GTextOverflowModeTrailingEllipsis,
                     GTextAlignmentRight, NULL);

  // 방향 그림 상자 (안내 중이 아니면 회색)
  GRect box = GRect((b.size.w - ICON_S) / 2, ICON_Y, ICON_S, ICON_S);
  graphics_context_set_fill_color(ctx, s_state == STATE_GUIDE || s_state == STATE_END
                                       ? GREEN : PBL_IF_COLOR_ELSE(GColorLightGray, GColorBlack));
  graphics_fill_rect(ctx, box, 14, GCornersAll);
  int dir = s_state == STATE_GUIDE ? s_dir : (s_state == STATE_END ? DIR_GOAL : DIR_NONE);
  draw_dir(ctx, box, dir);

  // 거리 (안내 중일 때만)
  if (s_state == STATE_GUIDE) draw_dist(ctx, b);

  // 안내 글·보조 줄
  const char *m = s_main, *s = s_sub;
  if (s_state == STATE_WAIT) { m = "길안내 기다리는 중"; s = "네이버지도에서 시작하세요"; }
  else if (s_state == STATE_END) { m = "안내가 끝났어요"; s = ""; }
  else if (s_state == STATE_CONNECTING) { m = "폰 연결 중…"; s = ""; }
  int main_y = (s_state == STATE_GUIDE && s_dist[0]) ? MAIN_Y : DIST_Y + 14;
  graphics_context_set_text_color(ctx, GColorBlack);
  graphics_draw_text(ctx, m, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                     GRect(4, main_y, b.size.w - 8, 34), GTextOverflowModeTrailingEllipsis,
                     GTextAlignmentCenter, NULL);
  graphics_context_set_text_color(ctx, PBL_IF_COLOR_ELSE(GColorDarkGray, GColorBlack));
  graphics_draw_text(ctx, s, fonts_get_system_font(FONT_KEY_GOTHIC_18),
                     GRect(4, main_y + 32, b.size.w - 8, 24), GTextOverflowModeTrailingEllipsis,
                     GTextAlignmentCenter, NULL);
}

static void set_top(const char *s) {
  snprintf(s_top, sizeof(s_top), "%s", s ? s : "");
  layer_mark_dirty(s_canvas);
}

// ---------- 폰과 통신 ----------

static void send_hello(void) {
  DictionaryIterator *it;
  if (app_message_outbox_begin(&it) != APP_MSG_OK) return;
  dict_write_uint8(it, MESSAGE_KEY_CMD, CMD_HELLO);
  app_message_outbox_send();
}

static void hello_timer_cb(void *data) {
  s_hello_timer = NULL;
  send_hello();
}

static void phone_timer_cb(void *data) {
  s_phone_timer = NULL;
  if (!s_phone_ok) set_top("폰 도우미 응답 없음");
}

// 숫자 값 꺼내기 (폰이 보낸 크기에 상관없이)
static int tuple_int(const Tuple *t) {
  if (!t) return 0;
  switch (t->length) {
    case 1: return t->type == TUPLE_INT ? t->value->int8 : t->value->uint8;
    case 2: return t->type == TUPLE_INT ? t->value->int16 : t->value->uint16;
    default: return t->type == TUPLE_INT ? (int)t->value->int32 : (int)t->value->uint32;
  }
}

// 글 값 꺼내서 복사
static void copy_text(DictionaryIterator *iter, uint32_t key, char *dst, size_t n) {
  Tuple *t = dict_find(iter, key);
  if (t && t->type == TUPLE_CSTRING) snprintf(dst, n, "%s", t->value->cstring);
  else dst[0] = '\0';
}

// 폰에서 안내가 옴
static void inbox_received(DictionaryIterator *iter, void *context) {
  Tuple *st = dict_find(iter, MESSAGE_KEY_STATE);
  if (!st) return;
  s_phone_ok = true;
  s_state = tuple_int(st);
  if (s_state == STATE_GUIDE) {
    copy_text(iter, MESSAGE_KEY_DIST, s_dist, sizeof(s_dist));
    copy_text(iter, MESSAGE_KEY_MAIN, s_main, sizeof(s_main));
    copy_text(iter, MESSAGE_KEY_SUB, s_sub, sizeof(s_sub));
    s_dir = tuple_int(dict_find(iter, MESSAGE_KEY_DIR));
    if (tuple_int(dict_find(iter, MESSAGE_KEY_VIBE))) {
      // 새 회전: 두 번 진동, 도착: 길게 한 번
      if (s_dir == DIR_GOAL) vibes_long_pulse();
      else vibes_double_pulse();
      light_enable_interaction();   // 잠깐 화면 불 켜기
    }
    set_top("안내 중");
  } else if (s_state == STATE_END) {
    set_top("끝");
  } else {
    set_top("준비됨");
  }
  layer_mark_dirty(s_canvas);
}

// 폰에 인사를 못 보냄: 도우미가 아직 연결 전일 수 있어서 2초 뒤 다시 (5번까지)
static void outbox_failed(DictionaryIterator *iter, AppMessageResult reason, void *context) {
  if (s_hello_tries < 5) {
    s_hello_tries++;
    s_hello_timer = app_timer_register(2000, hello_timer_cb, NULL);
  } else {
    set_top("폰에 못 보냄");
  }
}

// ---------- 버튼 ----------

// 가운데 버튼: 지금 안내 다시 받기 (DEMO에서는 예시 화면 넘기기)
#ifdef DEMO
static void demo_show(int i);
static int s_demo_i;
#endif
static void select_click(ClickRecognizerRef r, void *ctx) {
#ifdef DEMO
  demo_show(++s_demo_i);
#else
  s_hello_tries = 0;
  send_hello();
#endif
}

static void click_config(void *ctx) {
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
}

// ---------- 화면 확인용 예시 (빌드 컴퓨터 DEMO 빌드에서만) ----------
#ifdef DEMO
static void demo_show(int i) {
  static const struct { int st, dir; const char *dist, *main, *sub; } d[] = {
    { STATE_GUIDE, DIR_LEFT, "200m", "좌회전", "구미역 방면" },
    { STATE_GUIDE, DIR_RIGHT, "1.2km", "우회전", "원평동 방면" },
    { STATE_GUIDE, DIR_STRAIGHT, "80m", "직진", "" },
    { STATE_GUIDE, DIR_UTURN, "30m", "유턴", "" },
    { STATE_GUIDE, DIR_CROSS, "15m", "횡단보도", "건너서 직진" },
    { STATE_GUIDE, DIR_DEST, "45m", "구미신당초등학교", "목적지까지" },
    { STATE_GUIDE, DIR_GOAL, "", "도착", "구미신당초등학교" },
    { STATE_WAIT, 0, "", "", "" },
  };
  int n = sizeof(d) / sizeof(d[0]);
  i %= n;
  s_state = d[i].st; s_dir = d[i].dir;
  snprintf(s_dist, sizeof(s_dist), "%s", d[i].dist);
  snprintf(s_main, sizeof(s_main), "%s", d[i].main);
  snprintf(s_sub, sizeof(s_sub), "%s", d[i].sub);
  set_top(s_state == STATE_GUIDE ? "안내 중" : "준비됨");
}
#endif

// ---------- 창 ----------

static void win_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_canvas = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_canvas, canvas_update);
  layer_add_child(root, s_canvas);
  window_set_click_config_provider(w, click_config);
}

static void win_unload(Window *w) {
  layer_destroy(s_canvas);
}

static void init(void) {
  app_message_register_inbox_received(inbox_received);
  app_message_register_outbox_failed(outbox_failed);
  app_message_open(512, 64);

  s_win = window_create();
  window_set_window_handlers(s_win, (WindowHandlers){ .load = win_load, .unload = win_unload });
  window_stack_push(s_win, true);

#ifdef DEMO
  demo_show(0);
#else
  s_hello_timer = app_timer_register(400, hello_timer_cb, NULL);
  s_phone_timer = app_timer_register(12000, phone_timer_cb, NULL);
#endif
}

static void deinit(void) {
  window_destroy(s_win);
}

int main(void) {
  init();
  app_event_loop();
  deinit();
}
