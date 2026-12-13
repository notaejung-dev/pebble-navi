// Pebble Time 2용 "길안내" 워치앱
// - 폰 도우미(길안내 도우미 앱)가 네이버지도 길안내 알림을 읽어 보내 주는 안내를 크게 보여 줌
// - 화면: 위 막대(상태) / 방향 그림 / 거리 / 안내 글 / 보조 줄
// - 새 회전 안내가 오면 진동 (도착은 긴 진동), 길안내 중에는 화면 불을 계속 켜 둠 (나가면 원래대로)
// - 지도 화면: 폰이 보내 주는 네이버 지도 그림(200×228) 위에 안내 막대 + 내 위치 점
// - 길안내가 아닐 때는 지도 둘러보기 (GMap과 같은 사용법): 내 위치·장소 검색(음성)·고른 장소 핀·길찾기
// - 위 버튼: 확대, 아래 버튼: 축소, 가운데 버튼: 메뉴, 뒤로 버튼: 앱 종료
//   메뉴: 내 위치 / 장소 검색 / 검색 결과 보기 / 길찾기(폰에서 네이버지도 도보 길찾기 열기) / 선택 지우기 / 지도↔큰 화살표
// - 장소 검색 음성: 시계 마이크 소리를 폰 쪽 프로그램(src/pkjs)으로 보내 Soniox로 글자로 바꿈
//   (마이크를 못 쓰거나 Soniox 키가 없으면 Pebble 기본 받아쓰기)
#include <pebble.h>

// ---- 화면 배치 (emery 200×228) ----
#define TOP_H 24        // 위쪽 막대 높이
#define ICON_Y 28       // 방향 그림 상자 위치
#define ICON_S 92       // 방향 그림 상자 크기
#define DIST_Y 120      // 거리 글 위치
#define MAIN_Y 166      // 안내 글 위치
#define SUB_Y 198       // 보조 줄 위치

// ---- 폰과 주고받는 약속 (폰 도우미 WatchBridge.kt 와 같아야 함) ----
// 시계→폰 CMD: 1=인사(지금 안내 달라), 3=내 위치 지도, 4=확대, 5=축소, 6=검색(QUERY), 7=결과 고름(INDEX),
//              8=길찾기(고른 장소로 네이버지도 도보 길찾기), 9=고른 장소 지우기
// 폰→시계 STATE: 0=둘러보기(MAIN=제목, SUB=보조), 1=안내 중(DIST, MAIN, SUB, DIR, VIBE), 2=안내 끝
//         TOAST=짧은 안내 글, COUNT·RIDX·RNAME·RADDR=검색 결과, MAPME=지도 가운데가 내 위치인지
enum { CMD_HELLO = 1, CMD_MY_LOCATION = 3, CMD_ZOOM_IN = 4, CMD_ZOOM_OUT = 5, CMD_SEARCH = 6,
       CMD_PICK = 7, CMD_ROUTE = 8, CMD_CLEAR = 9 };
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
static bool s_no_reply;     // 12초가 지나도 폰 도우미 답이 없음
static bool s_phone_ok;   // 폰 도우미에게서 한 번이라도 답을 받았는지

// ---- 지도 그림 ----
#define MAP_W 200
#define MAP_H 228
#define STRIP_H 48           // 지도 화면 위쪽 안내 막대 높이
enum { VIEW_MAP = 0, VIEW_ARROW = 1 };
static int s_view = VIEW_MAP;  // 지도가 있으면 지도 화면부터
static GBitmap *s_map;         // 지도 그림 (8비트 색, 처음 받을 때 만듦)
static bool s_has_map;         // 완성된 지도를 한 번이라도 받았는지
static uint32_t s_img_next;    // 다음에 올 조각의 위치 (안 맞으면 버림)
static uint32_t s_img_pix;     // 지금까지 채운 점 개수
static bool s_img_ok;          // 지금 받는 그림이 정상 진행 중인지
static bool s_img_me;          // 지금 받는 그림의 가운데가 내 위치인지
static bool s_map_me = true;   // 보이는 지도의 가운데가 내 위치인지 (그러면 빨간 점)

// ---- 짧은 안내 글 (화면 아래쪽에 3초) ----
static char s_toast[128];
static AppTimer *s_toast_timer;

// ---- 검색 결과 ----
#define MAX_RESULTS 8
static char s_rname[MAX_RESULTS][96];   // 한글 1글자 = 3바이트
static char s_raddr[MAX_RESULTS][128];
static int s_rcount;                    // 받은 결과 개수
static bool s_has_pick;                 // 장소를 하나 골라 두었는지 (길찾기·지우기 메뉴용)
static Window *s_menu_win, *s_results_win;
static MenuLayer *s_menu_layer, *s_results_layer;
static DictationSession *s_dict;
static int s_last_cmd;                  // 마지막으로 폰에 보낸 명령 (못 보냈을 때 안내용)

// ---- 음성 검색 (시계 마이크 → 폰 쪽 프로그램 src/pkjs → Soniox) ----
// 시계 → 폰 쪽 프로그램: CMD 20 = 말 끝(SKEY 함께), 21 = 취소  (도우미 앱은 이 번호를 무시)
// 폰 쪽 프로그램 → 시계: CMD 30 = 마이크 꺼(말 끝 감지), 31 = 결과(QUERY 또는 TOAST=오류)
// 도우미 앱 → 시계: SKEY = Soniox 키 (시계에 저장해 두고 말 끝 때 폰 쪽 프로그램에 넘김)
enum { CMD_LISTEN_END = 20, CMD_LISTEN_CANCEL = 21 };
enum { PK_MIC_STOP = 30, PK_RESULT = 31 };
#define PERSIST_SKEY 1
#define LISTEN_MAX_MS 30000             // 최대 30초 듣기
static char s_skey[201];                // Soniox 키 (최대 200자)
static Window *s_listen_win;
static Layer *s_listen_layer;
static bool s_listening;                // 지금 듣는 중인지
static bool s_mic_started;              // 폰이 소리를 받기 시작했는지
static AppTimer *s_listen_timer;
static void finish_listening(void);
static void voice_result(DictionaryIterator *iter);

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

// 방향 번호에 맞는 그림을 상자(r) 안에 흰색으로 그림 (상자 크기에 맞춰 늘이고 줄임, 기준 92)
#define S(v) ((v) * r.size.w / ICON_S)
static void draw_dir(GContext *ctx, GRect r, int dir) {
  int cx = r.origin.x + r.size.w / 2;
  int cy = r.origin.y + r.size.h / 2;
  graphics_context_set_stroke_color(ctx, GColorWhite);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_context_set_stroke_width(ctx, S(11) < 3 ? 3 : S(11));
  switch (dir) {
    case DIR_STRAIGHT:   // 위로 곧게
      thick(ctx, GPoint(cx, cy + S(34)), GPoint(cx, cy - S(14)));
      fill_tri(ctx, GPoint(cx, cy - S(36)), GPoint(cx - S(18), cy - S(12)), GPoint(cx + S(18), cy - S(12)));
      break;
    case DIR_LEFT:       // 올라가다가 왼쪽으로
      thick(ctx, GPoint(cx + S(14), cy + S(34)), GPoint(cx + S(14), cy - S(4)));
      thick(ctx, GPoint(cx + S(14), cy - S(4)), GPoint(cx - S(14), cy - S(4)));
      fill_tri(ctx, GPoint(cx - S(36), cy - S(4)), GPoint(cx - S(12), cy - S(22)), GPoint(cx - S(12), cy + S(14)));
      break;
    case DIR_RIGHT:      // 올라가다가 오른쪽으로
      thick(ctx, GPoint(cx - S(14), cy + S(34)), GPoint(cx - S(14), cy - S(4)));
      thick(ctx, GPoint(cx - S(14), cy - S(4)), GPoint(cx + S(14), cy - S(4)));
      fill_tri(ctx, GPoint(cx + S(36), cy - S(4)), GPoint(cx + S(12), cy - S(22)), GPoint(cx + S(12), cy + S(14)));
      break;
    case DIR_UTURN:      // 올라갔다가 왼쪽으로 꺾어 내려옴
      thick(ctx, GPoint(cx + S(18), cy + S(34)), GPoint(cx + S(18), cy - S(20)));
      thick(ctx, GPoint(cx + S(18), cy - S(20)), GPoint(cx - S(18), cy - S(20)));
      thick(ctx, GPoint(cx - S(18), cy - S(20)), GPoint(cx - S(18), cy + S(8)));
      fill_tri(ctx, GPoint(cx - S(18), cy + S(32)), GPoint(cx - S(36), cy + S(8)), GPoint(cx, cy + S(8)));
      break;
    case DIR_CROSS:      // 횡단보도 줄무늬
      for (int i = 0; i < 5; i++) {
        graphics_fill_rect(ctx, GRect(cx - S(34) + i * S(15), cy - S(26), S(9), S(52)), 0, GCornerNone);
      }
      break;
    case DIR_GOAL:       // 도착: 과녁
    case DIR_DEST:       // 목적지로 가는 중: 같은 과녁
      graphics_fill_circle(ctx, GPoint(cx, cy), S(32));
      graphics_context_set_fill_color(ctx, GREEN);
      graphics_fill_circle(ctx, GPoint(cx, cy), S(21));
      graphics_context_set_fill_color(ctx, GColorWhite);
      graphics_fill_circle(ctx, GPoint(cx, cy), S(10));
      break;
    default:             // 방향을 모를 때: 동그라미 점
      graphics_fill_circle(ctx, GPoint(cx, cy), S(12));
      break;
  }
  graphics_context_set_stroke_width(ctx, 1);
}
#undef S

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

static void draw_arrow_view(Layer *layer, GContext *ctx) {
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
  else if (s_state == STATE_CONNECTING && s_no_reply) { m = "폰 도우미 응답 없음"; s = "폰에서 길안내 도우미를 열어 보세요"; }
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

// 지도 화면: 지도 그림 + 가운데 내 위치 점 + 위쪽 안내 막대(작은 방향 그림·거리·안내 글)
static void draw_map_view(Layer *layer, GContext *ctx) {
  GRect b = layer_get_bounds(layer);
  graphics_draw_bitmap_in_rect(ctx, s_map, GRect(0, 0, MAP_W, MAP_H));

  // 내 위치 (지도 가운데가 내 위치일 때만): 흰 테두리 빨간 점
  if (s_map_me) {
    GPoint me = GPoint(MAP_W / 2, MAP_H / 2);
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_circle(ctx, me, 8);
    graphics_context_set_fill_color(ctx, PBL_IF_COLOR_ELSE(GColorRed, GColorBlack));
    graphics_fill_circle(ctx, me, 5);
  }

  // 위쪽 안내 막대
  bool guiding = (s_state == STATE_GUIDE);
  graphics_context_set_fill_color(ctx, guiding || s_state == STATE_END ? GREEN : GColorDarkGray);
  graphics_fill_rect(ctx, GRect(0, 0, b.size.w, STRIP_H), 0, GCornerNone);
  int dir = guiding ? s_dir : (s_state == STATE_END ? DIR_GOAL : DIR_NONE);
  draw_dir(ctx, GRect(4, 4, 40, 40), dir);

  const char *l1 = s_dist, *l2 = s_main;
  if (s_state == STATE_WAIT) { l1 = s_main[0] ? s_main : "둘러보기"; l2 = s_sub; }   // 둘러보기: 장소 이름·확대 단계
  else if (s_state == STATE_END) { l1 = "안내 끝"; l2 = ""; }
  else if (s_state == STATE_CONNECTING) { l1 = "폰 연결 중…"; l2 = ""; }
  else if (!l1[0]) { l1 = s_main; l2 = s_sub; }   // 거리가 없으면 안내 글을 위 줄로
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, l1, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                     GRect(50, -4, b.size.w - 54, 28), GTextOverflowModeTrailingEllipsis,
                     GTextAlignmentLeft, NULL);
  graphics_draw_text(ctx, l2, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(50, 22, b.size.w - 54, 22), GTextOverflowModeTrailingEllipsis,
                     GTextAlignmentLeft, NULL);
}

// 짧은 안내 글: 화면 아래쪽 검은 상자에 흰 글씨 (두 줄까지)
static void draw_toast(Layer *layer, GContext *ctx) {
  if (!s_toast[0]) return;
  GRect b = layer_get_bounds(layer);
  GFont f = fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD);
  GRect tr = GRect(10, 0, b.size.w - 20, 48);
  GSize sz = graphics_text_layout_get_content_size(s_toast, f, tr, GTextOverflowModeTrailingEllipsis,
                                                   GTextAlignmentCenter);
  int h = sz.h + 10;
  GRect box = GRect(4, b.size.h - h - 4, b.size.w - 8, h);
  graphics_context_set_fill_color(ctx, GColorBlack);
  graphics_fill_rect(ctx, box, 8, GCornersAll);
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, s_toast, f, GRect(10, box.origin.y + 2, b.size.w - 20, sz.h + 4),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void canvas_update(Layer *layer, GContext *ctx) {
  if (s_view == VIEW_MAP && s_has_map && s_map) draw_map_view(layer, ctx);
  else draw_arrow_view(layer, ctx);
  draw_toast(layer, ctx);
}

static void toast_timer_cb(void *data) {
  s_toast_timer = NULL;
  s_toast[0] = '\0';
  layer_mark_dirty(s_canvas);
}

// 짧은 안내 글 띄우기 (ms 뒤 사라짐)
static void show_toast_for(const char *t, uint32_t ms) {
  snprintf(s_toast, sizeof(s_toast), "%s", t ? t : "");
  if (s_toast_timer) app_timer_cancel(s_toast_timer);
  s_toast_timer = app_timer_register(ms, toast_timer_cb, NULL);
  layer_mark_dirty(s_canvas);
}

// 짧은 안내 글 띄우기 (3초 뒤 사라짐)
static void show_toast(const char *t) {
  show_toast_for(t, 3000);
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
  s_last_cmd = CMD_HELLO;
  app_message_outbox_send();
}

// 폰에 명령 하나 보내기 (검색어·결과 번호가 있으면 함께)
static void send_cmd(int cmd, const char *query, int index) {
  DictionaryIterator *it;
  if (app_message_outbox_begin(&it) != APP_MSG_OK) { show_toast("폰에 못 보냄 (잠시 뒤 다시)"); return; }
  dict_write_uint8(it, MESSAGE_KEY_CMD, cmd);
  if (query) dict_write_cstring(it, MESSAGE_KEY_QUERY, query);
  if (index >= 0) dict_write_uint8(it, MESSAGE_KEY_INDEX, index);
  s_last_cmd = cmd;
  app_message_outbox_send();
}

// 인사: 폰 도우미가 답할 때까지 3초마다 다시 보냄 (10번까지).
// 시계가 보낸 인사가 도우미에 닿기 전에 사라지는 경우가 있어서, 보내기 실패가 없어도 다시 보냄
static void hello_timer_cb(void *data) {
  s_hello_timer = NULL;
  if (s_phone_ok) return;            // 이미 답을 받음
  send_hello();
  if (++s_hello_tries < 10) s_hello_timer = app_timer_register(3000, hello_timer_cb, NULL);
}

static void phone_timer_cb(void *data) {
  s_phone_timer = NULL;
  if (!s_phone_ok) {
    set_top("폰 도우미 응답 없음");
    s_no_reply = true;               // 가운데 글도 '응답 없음'으로
    layer_mark_dirty(s_canvas);
  }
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

// 지도 그림 조각 하나 풀기: (개수, 색) 짝을 지도 그림에 차례로 채움
static void image_chunk(DictionaryIterator *iter) {
  Tuple *img = dict_find(iter, MESSAGE_KEY_IMG);
  uint32_t off = (uint32_t)tuple_int(dict_find(iter, MESSAGE_KEY_IMGOFF));
  uint32_t total = (uint32_t)tuple_int(dict_find(iter, MESSAGE_KEY_IMGTOTAL));
  if (!img || img->type != TUPLE_BYTE_ARRAY) return;
  if (!s_map) {
    s_map = gbitmap_create_blank(GSize(MAP_W, MAP_H), GBitmapFormat8Bit);
    if (!s_map) return;   // 메모리 부족: 지도 없이 화살표 화면만
  }
  if (off == 0) {                      // 새 그림 시작
    s_img_next = 0; s_img_pix = 0; s_img_ok = true;
    Tuple *me = dict_find(iter, MESSAGE_KEY_MAPME);
    s_img_me = me ? tuple_int(me) != 0 : true;
  }
  if (!s_img_ok || off != s_img_next) { s_img_ok = false; return; }  // 조각이 빠짐: 다음 그림까지 버림

  uint8_t *data = gbitmap_get_data(s_map);
  int stride = gbitmap_get_bytes_per_row(s_map);
  const uint8_t *p = img->value->data;
  for (int i = 0; i + 1 < img->length; i += 2) {
    int n = p[i];
    uint8_t c = p[i + 1];
    while (n-- > 0 && s_img_pix < MAP_W * MAP_H) {
      int y = s_img_pix / MAP_W, x = s_img_pix % MAP_W;
      data[y * stride + x] = c;
      s_img_pix++;
    }
  }
  s_img_next = off + img->length;
  if (s_img_next >= total) {           // 마지막 조각: 지도 완성
    s_img_ok = false;
    s_has_map = true;
    s_map_me = s_img_me;
    layer_mark_dirty(s_canvas);
  }
}

#ifdef DEMO
static void demo_show(int i);
static void demo_fake_map(void);
static void demo_results(void);
static void demo_pick(int i);
static int s_demo_i;
#endif

// ---------- 검색 결과 목록 창 ----------

static uint16_t res_rows(MenuLayer *m, uint16_t sec, void *ctx) { return s_rcount; }

static int16_t res_cell_h(MenuLayer *m, MenuIndex *idx, void *ctx) { return 52; }

// 결과 한 줄: 위는 장소 이름(굵게), 아래는 "350m · 주소"
static void res_draw(GContext *ctx, const Layer *cell, MenuIndex *idx, void *data) {
  GRect b = layer_get_bounds(cell);
  int i = idx->row;
  graphics_draw_text(ctx, s_rname[i], fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                     GRect(6, -4, b.size.w - 10, 28), GTextOverflowModeTrailingEllipsis,
                     GTextAlignmentLeft, NULL);
  graphics_draw_text(ctx, s_raddr[i], fonts_get_system_font(FONT_KEY_GOTHIC_18),
                     GRect(6, 24, b.size.w - 10, 24), GTextOverflowModeTrailingEllipsis,
                     GTextAlignmentLeft, NULL);
}

// 결과 고름: 폰에 번호를 보내고(그 장소가 지도 가운데에 핀으로 옴) 지도 화면으로 돌아감
static void res_select(MenuLayer *m, MenuIndex *idx, void *ctx) {
#ifdef DEMO
  demo_pick(idx->row);
#else
  send_cmd(CMD_PICK, NULL, idx->row);
  show_toast("지도 불러오는 중…");
#endif
  s_has_pick = true;
  s_view = VIEW_MAP;
  window_stack_remove(s_results_win, true);
}

static void res_win_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_results_layer = menu_layer_create(layer_get_bounds(root));
  menu_layer_set_callbacks(s_results_layer, NULL, (MenuLayerCallbacks){
    .get_num_rows = res_rows, .get_cell_height = res_cell_h,
    .draw_row = res_draw, .select_click = res_select,
  });
  menu_layer_set_highlight_colors(s_results_layer, GREEN, GColorWhite);
  menu_layer_set_click_config_onto_window(s_results_layer, w);
  layer_add_child(root, menu_layer_get_layer(s_results_layer));
}

static void res_win_unload(Window *w) {
  menu_layer_destroy(s_results_layer);
  s_results_layer = NULL;
}

// 결과 창 보이기 (이미 떠 있으면 내용만 새로)
static void show_results(void) {
  if (!s_results_win) {
    s_results_win = window_create();
    window_set_window_handlers(s_results_win, (WindowHandlers){ .load = res_win_load, .unload = res_win_unload });
  }
  if (window_stack_contains_window(s_results_win)) {
    if (s_results_layer) menu_layer_reload_data(s_results_layer);
  } else {
    window_stack_push(s_results_win, true);
  }
}

// 폰에서 검색 결과가 하나씩 옴: 마지막 것이 오면 목록 창을 띄움
static void results_received(DictionaryIterator *iter, int count) {
  if (count <= 0) { s_rcount = 0; show_toast("검색 결과가 없어요"); return; }
  int i = tuple_int(dict_find(iter, MESSAGE_KEY_RIDX));
  if (i < 0 || i >= MAX_RESULTS) return;
  copy_text(iter, MESSAGE_KEY_RNAME, s_rname[i], sizeof(s_rname[i]));
  copy_text(iter, MESSAGE_KEY_RADDR, s_raddr[i], sizeof(s_raddr[i]));
  if (i == count - 1 || i == MAX_RESULTS - 1) {
    s_rcount = count < MAX_RESULTS ? count : MAX_RESULTS;
    s_toast[0] = '\0';
    show_results();
  }
}

// 폰에서 안내·지도가 옴
static void inbox_received(DictionaryIterator *iter, void *context) {
  // 도우미 앱이 보낸 Soniox 키: 시계에 저장
  Tuple *sk = dict_find(iter, MESSAGE_KEY_SKEY);
  if (sk && sk->type == TUPLE_CSTRING) {
    s_phone_ok = true;
    snprintf(s_skey, sizeof(s_skey), "%s", sk->value->cstring);
    if (s_skey[0]) persist_write_string(PERSIST_SKEY, s_skey);
    else persist_delete(PERSIST_SKEY);
    return;
  }
  // 폰 쪽 프로그램(음성 검색)이 보낸 것
  Tuple *cmd = dict_find(iter, MESSAGE_KEY_CMD);
  if (cmd) {
    int c = tuple_int(cmd);
    if (c == PK_MIC_STOP) finish_listening();
    else if (c == PK_RESULT) voice_result(iter);
    return;
  }
  if (dict_find(iter, MESSAGE_KEY_IMG)) { s_phone_ok = true; image_chunk(iter); return; }
  Tuple *toast = dict_find(iter, MESSAGE_KEY_TOAST);
  if (toast && toast->type == TUPLE_CSTRING) { s_phone_ok = true; show_toast(toast->value->cstring); return; }
  Tuple *cnt = dict_find(iter, MESSAGE_KEY_COUNT);
  if (cnt) { s_phone_ok = true; results_received(iter, tuple_int(cnt)); return; }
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
    light_enable(true);    // 길안내 중에는 화면 불을 계속 켜 둠
  } else if (s_state == STATE_END) {
    set_top("끝");
    light_enable(false);   // 안내 끝: 불을 원래대로(자동으로 꺼짐)
  } else {
    // 둘러보기: 위쪽 막대 글 (장소 이름·확대 단계)
    copy_text(iter, MESSAGE_KEY_DIST, s_dist, sizeof(s_dist));
    copy_text(iter, MESSAGE_KEY_MAIN, s_main, sizeof(s_main));
    copy_text(iter, MESSAGE_KEY_SUB, s_sub, sizeof(s_sub));
    set_top("준비됨");
    light_enable(false);
  }
  layer_mark_dirty(s_canvas);
}

// 폰에 못 보냄: 인사가 아니면 짧은 안내, 인사를 10번 다 못 보냈으면 위쪽에 표시
static void outbox_failed(DictionaryIterator *iter, AppMessageResult reason, void *context) {
  if (s_last_cmd != CMD_HELLO) { show_toast("폰 도우미에 못 보냄"); return; }
  if (s_hello_tries >= 10) set_top("폰에 못 보냄");   // 인사 다시 보내기는 hello_timer_cb 가 함
}

// ---------- 메뉴 창 (가운데 버튼) ----------

enum { MI_MYLOC, MI_SEARCH, MI_RESULTS, MI_ROUTE, MI_CLEAR, MI_VIEW };
static int s_mi[8];        // 지금 메뉴에 보이는 항목들 (상황에 따라 다름)
static int s_mi_count;

// 지금 상황에 맞는 메뉴 항목 고르기
static void build_menu(void) {
  s_mi_count = 0;
  s_mi[s_mi_count++] = MI_MYLOC;
  s_mi[s_mi_count++] = MI_SEARCH;
  if (s_rcount > 0) s_mi[s_mi_count++] = MI_RESULTS;
  if (s_has_pick) { s_mi[s_mi_count++] = MI_ROUTE; s_mi[s_mi_count++] = MI_CLEAR; }
  if (s_state == STATE_GUIDE) s_mi[s_mi_count++] = MI_VIEW;
}

static uint16_t menu_rows(MenuLayer *m, uint16_t sec, void *ctx) { return s_mi_count; }

static void menu_draw(GContext *ctx, const Layer *cell, MenuIndex *idx, void *data) {
  const char *t = "", *sub = NULL;
  switch (s_mi[idx->row]) {
    case MI_MYLOC:   t = "내 위치"; sub = "지도 가운데를 내 위치로"; break;
    case MI_SEARCH:  t = "장소 검색"; sub = "음성으로 말하기"; break;
    case MI_RESULTS: t = "검색 결과 보기"; sub = NULL; break;
    case MI_ROUTE:   t = "길찾기"; sub = "폰에서 네이버지도 도보"; break;
    case MI_CLEAR:   t = "선택 지우기"; sub = "핀·목적지 지우기"; break;
    case MI_VIEW:    t = s_view == VIEW_MAP ? "큰 화살표 보기" : "지도 보기"; sub = "길안내 화면 바꾸기"; break;
  }
  menu_cell_basic_draw(ctx, cell, t, sub, NULL);
}

// 알아들은 글로 폰 도우미에 검색을 부탁
static void search_text(const char *text) {
  char msg[128];
  snprintf(msg, sizeof(msg), "'%s' 검색 중…", text);
  show_toast(msg);
#ifdef DEMO
  demo_results();
#else
  send_cmd(CMD_SEARCH, text, -1);
#endif
}

// Pebble 기본 받아쓰기 결과
static void dict_cb(DictationSession *ses, DictationSessionStatus st, char *text, void *ctx) {
  if (st == DictationSessionStatusSuccess && text && text[0]) {
    search_text(text);
  } else if (st != DictationSessionStatusFailureTranscriptionRejected) {
    show_toast("음성 입력 실패");
  }
}

// Pebble 기본 받아쓰기 (마이크 스트리밍을 못 쓸 때)
static void start_dictation(void) {
  if (!s_dict) s_dict = dictation_session_create(256, dict_cb, NULL);
  if (!s_dict) { show_toast("음성 입력을 쓸 수 없어요"); return; }
  dictation_session_enable_confirmation(s_dict, true);   // 알아들은 글을 보여 주고 확인
  dictation_session_start(s_dict);
}

// Soniox 결과: 글이 오면 검색, 오류면 안내
static void voice_result(DictionaryIterator *iter) {
  Tuple *q = dict_find(iter, MESSAGE_KEY_QUERY);
  const char *qs = (q && q->type == TUPLE_CSTRING) ? q->value->cstring : NULL;
  if (qs && *qs) { search_text(qs); return; }
  Tuple *t = dict_find(iter, MESSAGE_KEY_TOAST);
  show_toast(t && t->type == TUPLE_CSTRING ? t->value->cstring : "음성 인식 실패");
}

// 마이크 끄기 (켜져 있을 때만)
static void mic_off(void) {
  if (s_listen_timer) { app_timer_cancel(s_listen_timer); s_listen_timer = NULL; }
#if defined(PBL_MICROPHONE) && !defined(PBL_SDK_FROZEN)
  if (mic_stream_to_phone_is_active()) mic_stream_to_phone_stop();
#endif
}

// 폰 쪽 프로그램에 짧은 명령 보내기 (Soniox 키 함께)
static bool send_listen_cmd(int cmd) {
  DictionaryIterator *it;
  if (app_message_outbox_begin(&it) != APP_MSG_OK) return false;
  dict_write_uint8(it, MESSAGE_KEY_CMD, cmd);
  if (cmd == CMD_LISTEN_END) dict_write_cstring(it, MESSAGE_KEY_SKEY, s_skey);
  s_last_cmd = cmd;
  return app_message_outbox_send() == APP_MSG_OK;
}

// 말 끝: 마이크를 끄고 폰 쪽 프로그램에 "이 소리로 글자를 만들어 줘"
static void finish_listening(void) {
  if (!s_listening) return;
  s_listening = false;
  mic_off();
  if (s_listen_win && window_stack_contains_window(s_listen_win)) window_stack_remove(s_listen_win, true);
  if (send_listen_cmd(CMD_LISTEN_END)) show_toast_for("알아듣는 중…", 20000);
  else show_toast("폰에 못 보냄 (잠시 뒤 다시)");
}

// 듣기 취소 (뒤로 버튼)
static void cancel_listening(void) {
  if (!s_listening) return;
  s_listening = false;
  mic_off();
  send_listen_cmd(CMD_LISTEN_CANCEL);
}

static void listen_timeout(void *ctx) {
  s_listen_timer = NULL;
  finish_listening();   // 최대 시간이 지나면 거기까지로
}

// "듣는 중" 화면: 원(폰이 소리를 받기 시작하면 초록으로 채움) + 안내 글
static void listen_draw(Layer *layer, GContext *ctx) {
  GRect b = layer_get_unobstructed_bounds(layer);
  int cx = b.size.w / 2;
  int top = b.origin.y + b.size.h / 2 - 70;
  graphics_context_set_stroke_color(ctx, GColorBlack);
  graphics_context_set_stroke_width(ctx, 3);
  graphics_draw_circle(ctx, GPoint(cx, top + 22), 18);
  if (s_mic_started) {
    graphics_context_set_fill_color(ctx, GREEN);
    graphics_fill_circle(ctx, GPoint(cx, top + 22), 10);
  }
  graphics_context_set_text_color(ctx, GColorBlack);
  graphics_draw_text(ctx, "듣는 중…", fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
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
  window_stack_remove(s_listen_win, true);
}
static void listen_click_config(void *ctx) {
  window_single_click_subscribe(BUTTON_ID_SELECT, listen_select_click);
  window_single_click_subscribe(BUTTON_ID_BACK, listen_back_click);
}

static void listen_win_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_listen_layer = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_listen_layer, listen_draw);
  layer_add_child(root, s_listen_layer);
  window_set_click_config_provider(w, listen_click_config);
}
static void listen_win_unload(Window *w) {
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
    if (s_listen_win && window_stack_contains_window(s_listen_win)) window_stack_remove(s_listen_win, false);
    start_dictation();
    return;
  }
  finish_listening();
}
#endif

// 메뉴의 "장소 검색"
static void start_search(void) {
#ifdef DEMO
  demo_results();   // 에뮬레이터에는 마이크가 없어서 예시 결과로
  return;
#endif
#if defined(PBL_MICROPHONE) && !defined(PBL_SDK_FROZEN)
  if (!s_skey[0]) { start_dictation(); return; }   // Soniox 키가 아직 없음
  s_mic_started = false;
  MicStreamStartResult r = mic_stream_to_phone_start((MicStreamHandlers){
    .started = mic_started,
    .stopped = mic_stopped,
  }, NULL);
  if (r != MicStreamStartOk) { start_dictation(); return; }
  s_listening = true;
  if (!s_listen_win) {
    s_listen_win = window_create();
    window_set_window_handlers(s_listen_win, (WindowHandlers){ .load = listen_win_load, .unload = listen_win_unload });
  }
  window_stack_push(s_listen_win, true);
  s_listen_timer = app_timer_register(LISTEN_MAX_MS, listen_timeout, NULL);
#else
  start_dictation();
#endif
}

static void menu_select(MenuLayer *m, MenuIndex *idx, void *ctx) {
  int item = s_mi[idx->row];
  window_stack_remove(s_menu_win, false);   // 메뉴는 닫고
  switch (item) {
    case MI_MYLOC:   send_cmd(CMD_MY_LOCATION, NULL, -1); show_toast("내 위치 찾는 중…"); s_view = VIEW_MAP; break;
    case MI_SEARCH:  start_search(); break;
    case MI_RESULTS: show_results(); break;
    case MI_ROUTE:   send_cmd(CMD_ROUTE, NULL, -1); show_toast("폰에서 길찾기 여는 중…"); break;
    case MI_CLEAR:   send_cmd(CMD_CLEAR, NULL, -1); s_has_pick = false; break;
    case MI_VIEW:    s_view = (s_view == VIEW_MAP) ? VIEW_ARROW : VIEW_MAP; layer_mark_dirty(s_canvas); break;
  }
}

static void menu_win_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_menu_layer = menu_layer_create(layer_get_bounds(root));
  menu_layer_set_callbacks(s_menu_layer, NULL, (MenuLayerCallbacks){
    .get_num_rows = menu_rows, .draw_row = menu_draw, .select_click = menu_select,
  });
  menu_layer_set_highlight_colors(s_menu_layer, GREEN, GColorWhite);
  menu_layer_set_click_config_onto_window(s_menu_layer, w);
  layer_add_child(root, menu_layer_get_layer(s_menu_layer));
}

static void menu_win_unload(Window *w) {
  menu_layer_destroy(s_menu_layer);
  s_menu_layer = NULL;
}

static void open_menu(void) {
  build_menu();
  if (!s_menu_win) {
    s_menu_win = window_create();
    window_set_window_handlers(s_menu_win, (WindowHandlers){ .load = menu_win_load, .unload = menu_win_unload });
  }
  window_stack_push(s_menu_win, true);
}

// ---------- 지도 화면 버튼 ----------

// 가운데 버튼: 메뉴
static void select_click(ClickRecognizerRef r, void *ctx) {
  open_menu();
}

// 위 버튼: 확대 (DEMO에서는 예시 화면 넘기기)
static void up_click(ClickRecognizerRef r, void *ctx) {
#ifdef DEMO
  demo_show(++s_demo_i);
#else
  send_cmd(CMD_ZOOM_IN, NULL, -1);
  show_toast("확대…");
#endif
}

// 아래 버튼: 축소 (DEMO에서는 큰 화살표 ↔ 지도)
static void down_click(ClickRecognizerRef r, void *ctx) {
#ifdef DEMO
  s_view = (s_view == VIEW_MAP) ? VIEW_ARROW : VIEW_MAP;
  layer_mark_dirty(s_canvas);
#else
  send_cmd(CMD_ZOOM_OUT, NULL, -1);
  show_toast("축소…");
#endif
}

static void click_config(void *ctx) {
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
  window_single_click_subscribe(BUTTON_ID_UP, up_click);
  window_single_click_subscribe(BUTTON_ID_DOWN, down_click);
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

// 예시 검색 결과 (DEMO)
static void demo_results(void) {
  static const char *n[] = { "금오산케이블카", "금오산도립공원", "금오산 대혜폭포" };
  static const char *a[] = { "1.2km · 구미시 금오산로 419", "1.4km · 구미시 남통동 산33", "2.0km · 구미시 남통동" };
  for (int i = 0; i < 3; i++) {
    snprintf(s_rname[i], sizeof(s_rname[i]), "%s", n[i]);
    snprintf(s_raddr[i], sizeof(s_raddr[i]), "%s", a[i]);
  }
  s_rcount = 3;
  s_toast[0] = '\0';
  show_results();
}

// 예시 결과 고름 (DEMO): 가운데가 고른 장소인 지도 + 막대 글
static void demo_pick(int i) {
  s_state = STATE_WAIT;
  s_map_me = false;
  snprintf(s_main, sizeof(s_main), "%s", s_rname[i]);
  snprintf(s_sub, sizeof(s_sub), "1.2km · 확대 14");
  layer_mark_dirty(s_canvas);
}

// 화면 확인용 가짜 지도: 베이지 바탕, 흰 도로, 초록 공원, 파란 물 (실제 지도는 폰이 보냄)
static void demo_fake_map(void) {
  s_map = gbitmap_create_blank(GSize(MAP_W, MAP_H), GBitmapFormat8Bit);
  if (!s_map) return;
  uint8_t *d = gbitmap_get_data(s_map);
  int stride = gbitmap_get_bytes_per_row(s_map);
  for (int y = 0; y < MAP_H; y++) for (int x = 0; x < MAP_W; x++) {
    uint8_t c = GColorWhite.argb;
    bool road = (x % 70 > 60) || (y % 80 > 70) || ((x + y) % 150 < 8);
    if (!road) c = (x > 120 && y > 150) ? GColorMintGreen.argb
                 : (x < 50 && y < 60) ? GColorCeleste.argb
                 : GColorPastelYellow.argb;
    d[y * stride + x] = c;
  }
  s_has_map = true;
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
  // 받는 칸: 지도 조각(2000바이트)+머리 부분이 들어가게
  app_message_open(2200, 300);   // 보내는 칸: 검색어(한글 최대 약 80자)
  if (persist_exists(PERSIST_SKEY)) persist_read_string(PERSIST_SKEY, s_skey, sizeof(s_skey));

  s_win = window_create();
  window_set_window_handlers(s_win, (WindowHandlers){ .load = win_load, .unload = win_unload });
  window_stack_push(s_win, true);

#ifdef DEMO
  demo_fake_map();
  demo_show(0);
#else
  s_hello_timer = app_timer_register(400, hello_timer_cb, NULL);
  s_phone_timer = app_timer_register(12000, phone_timer_cb, NULL);
#endif
}

static void deinit(void) {
  light_enable(false);   // 왼쪽(뒤로) 버튼으로 나가거나 앱이 닫힐 때: 불을 원래대로
  mic_off();
  if (s_listen_win) window_destroy(s_listen_win);
  window_destroy(s_win);
  if (s_menu_win) window_destroy(s_menu_win);
  if (s_results_win) window_destroy(s_results_win);
  if (s_dict) dictation_session_destroy(s_dict);
  if (s_map) gbitmap_destroy(s_map);
}

int main(void) {
  init();
  app_event_loop();
  deinit();
}
