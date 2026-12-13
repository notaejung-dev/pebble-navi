// =============================================================
// GMap 폰 쪽 프로그램(PebbleKit JS)
// - 폰 GPS로 내 위치 찾기
// - 구글 Static Maps로 지도 그림 받아 시계용 16색으로 바꿔 보내기
// - Places API로 장소 검색, Routes API로 길찾기 경로선 그리기
// =============================================================
var config = require('./config');
var keys = require('./keys');
var listen = require('./listen');
var gif = require('./gif');
var quantize = require('./quantize');
var geo = require('./geo');

var MAP_W = 200;
var MAP_H = 228;
var CHUNK = 2000; // 시계로 한 번에 보내는 바이트 수

// ----- 시계와 같은 명령 번호 -----
var CMD = { READY: 1, ZOOM_IN: 2, ZOOM_OUT: 3, MY_LOC: 4, SEARCH: 5, PICK: 6, ROUTE: 7, CLEAR_ROUTE: 8,
            LISTEN_END: 20, LISTEN_CANCEL: 21 };   // 20·21: 음성 검색(말 끝·취소)
var MSG = { IMG_START: 101, IMG_CHUNK: 102, IMG_END: 103, STATUS: 104, RESULT: 105, STATE: 106,
            MIC_STOP: 107, VOICE_RESULT: 108, VOICE: 109 };   // 107 마이크 꺼, 108 음성 결과(QUERY 또는 TEXT 오류), 109 Soniox 키 있음(FLAGS)

// ----- 지금 지도 상태 -----
var state = {
  center: null,     // [위도, 경도] 화면 가운데
  zoom: config.START_ZOOM,
  me: null,         // [위도, 경도] 내 위치
  results: [],      // 최근 검색 결과
  dest: null,       // { pos: [위도, 경도], name } 선택한 장소
  route: null       // [[위도, 경도], ...] 경로 점들
};

// =============================================================
// 시계로 메시지 보내기: 순서대로 하나씩, 실패하면 3번까지 다시 시도
// =============================================================
var queue = [];
var sending = false;

function sendNext() {
  if (sending || queue.length === 0) {
    return;
  }
  sending = true;
  var item = queue[0];
  Pebble.sendAppMessage(item.msg, function () {
    queue.shift();
    sending = false;
    sendNext();
  }, function () {
    item.tries = (item.tries || 0) + 1;
    if (item.tries >= 3) {
      queue.shift();
    }
    sending = false;
    setTimeout(sendNext, 200);
  });
}

function send(msg) {
  queue.push({ msg: msg });
  sendNext();
}

// 시계 위쪽에 상태 글자 띄우기
function status(text) {
  send({ CMD: MSG.STATUS, TEXT: text });
}

// 목적지/경로가 있는지 시계에 알리기(메뉴 항목에 씀)
function sendState() {
  send({ CMD: MSG.STATE, FLAGS: (state.dest ? 1 : 0) | (state.route ? 2 : 0) });
}

// =============================================================
// 인터넷 요청 도우미
// =============================================================
function request(method, url, headers, body, binary, done) {
  var xhr = new XMLHttpRequest();
  xhr.open(method, url, true);
  if (binary) {
    xhr.responseType = 'arraybuffer';
  }
  for (var h in headers) {
    xhr.setRequestHeader(h, headers[h]);
  }
  xhr.onload = function () {
    done(xhr.status, binary ? xhr.response : xhr.responseText);
  };
  xhr.onerror = function () {
    done(0, null);
  };
  xhr.send(body || null);
}

function hasKey() {
  return !!keys.google();
}

// =============================================================
// 지도 그림 주소 만들기(색은 작은 컬러 화면에서 잘 보이게 진하게 조정)
// =============================================================
function buildMapUrl() {
  var c = state.center;
  var parts = [
    'center=' + c[0].toFixed(6) + ',' + c[1].toFixed(6),
    'zoom=' + state.zoom,
    'size=' + MAP_W + 'x' + MAP_H,
    'scale=1',
    'format=gif',
    'language=' + config.MAP_LANGUAGE,
    // 지도 색 스타일: 바탕 흰색, 길 회색, 큰길 주황, 물 파랑, 공원 초록, 글자 검정
    'style=feature:landscape|color:0xffffff',
    'style=feature:poi|visibility:off',
    'style=feature:poi.park|visibility:on|element:geometry|color:0xaaffaa',
    'style=feature:road|element:geometry|color:0xaaaaaa',
    'style=feature:road.arterial|element:geometry|color:0x555555',
    'style=feature:road.highway|element:geometry|color:0xffaa55',
    'style=feature:water|color:0x55aaff',
    'style=feature:transit.line|element:geometry|color:0xaa55aa',
    'style=element:labels.text.fill|color:0x000000',
    'style=element:labels.text.stroke|color:0xffffff',
    'style=element:labels.icon|visibility:off'
  ];
  // 경로선(빨강, 굵게)
  if (state.route) {
    var pts = state.route;
    var enc = geo.encodePolyline(pts);
    // 주소가 너무 길면 점을 줄인다
    var maxPts = 400;
    while (enc.length > 6000 && maxPts > 20) {
      enc = geo.encodePolyline(geo.thinPoints(pts, maxPts));
      maxPts = Math.floor(maxPts / 2);
    }
    parts.push('path=color:0xff0000ff|weight:5|enc:' + enc);
  }
  // 목적지 표시(빨간 핀)
  if (state.dest) {
    parts.push('markers=color:red|' + state.dest.pos[0].toFixed(6) + ',' + state.dest.pos[1].toFixed(6));
  }
  // 내 위치 표시(파란 점)
  if (state.me) {
    parts.push('markers=size:small|color:blue|' + state.me[0].toFixed(6) + ',' + state.me[1].toFixed(6));
  }
  parts.push('key=' + keys.google());
  return 'https://maps.googleapis.com/maps/api/staticmap?' +
    parts.map(function (p) {
      var i = p.indexOf('=');
      return p.substring(0, i + 1) + encodeURIComponent(p.substring(i + 1));
    }).join('&');
}

// =============================================================
// 지도 그림 받아서 시계로 보내기
// =============================================================
var renderSeq = 0;

function renderMap(afterText) {
  if (!hasKey()) {
    status('Pebble 앱 GMap 설정에서 구글 키를 넣어 주세요');
    return;
  }
  if (!state.center) {
    status('아직 위치를 모름');
    return;
  }
  var mySeq = ++renderSeq;
  request('GET', buildMapUrl(), {}, null, true, function (code, buf) {
    if (mySeq !== renderSeq) {
      return; // 그 사이 새 요청이 있었으면 이 그림은 버림
    }
    if (code !== 200 || !buf) {
      status('지도 오류 ' + code);
      return;
    }
    try {
      var img = gif.decodeGif(new Uint8Array(buf));
      var q = quantize.toPebble4Bit(img.rgb, img.width, img.height);
      sendImage(q);
      if (afterText) {
        status(afterText); // 그림을 보낸 뒤에 안내 글자(경로 시간·거리) 표시
      }
    } catch (e) {
      status('지도 변환 오류');
      console.log('decode error: ' + e);
    }
  });
}

// 16색 그림을 조각내어 시계로 전송
function sendImage(q) {
  send({ CMD: MSG.IMG_START, TOTAL: q.data.length, PALETTE: Array.prototype.slice.call(q.palette) });
  for (var off = 0; off < q.data.length; off += CHUNK) {
    var part = q.data.subarray(off, Math.min(off + CHUNK, q.data.length));
    send({ CMD: MSG.IMG_CHUNK, OFFSET: off, DATA: Array.prototype.slice.call(part) });
  }
  send({ CMD: MSG.IMG_END });
}

// =============================================================
// 내 위치 찾기(폰 GPS)
// =============================================================
function locate(done) {
  navigator.geolocation.getCurrentPosition(function (pos) {
    state.me = [pos.coords.latitude, pos.coords.longitude];
    done(true);
  }, function (err) {
    console.log('location error: ' + err.message);
    done(false);
  }, { enableHighAccuracy: true, timeout: 15000, maximumAge: 30000 });
}

function goMyLocation() {
  locate(function (ok) {
    if (!ok) {
      status('위치 찾기 실패');
      if (state.center) {
        renderMap();
      }
      return;
    }
    state.center = state.me;
    state.zoom = config.START_ZOOM;
    renderMap();
  });
}

// =============================================================
// 장소 검색(Places API New - Text Search)
// =============================================================
function search(query) {
  if (!hasKey()) {
    status('Pebble 앱 GMap 설정에서 구글 키를 넣어 주세요');
    return;
  }
  var body = { textQuery: query, languageCode: 'ko', pageSize: 5 };
  var near = state.me || state.center;
  if (near) {
    body.locationBias = { circle: { center: { latitude: near[0], longitude: near[1] }, radius: 50000 } };
  }
  request('POST', 'https://places.googleapis.com/v1/places:searchText', {
    'Content-Type': 'application/json',
    'X-Goog-Api-Key': keys.google(),
    'X-Goog-FieldMask': 'places.displayName,places.formattedAddress,places.location'
  }, JSON.stringify(body), false, function (code, text) {
    var places = [];
    try {
      places = (JSON.parse(text).places) || [];
    } catch (e) {
      places = [];
    }
    if (code !== 200 || places.length === 0) {
      state.results = [];
      send({ CMD: MSG.RESULT, INDEX: 0, COUNT: 1, NAME: code === 200 ? '검색 결과 없음' : '검색 오류 ' + code, ADDR: query.substring(0, 30) });
      return;
    }
    state.results = places.slice(0, 5).map(function (p) {
      return {
        name: (p.displayName && p.displayName.text) || '?',
        addr: p.formattedAddress || '',
        pos: [p.location.latitude, p.location.longitude]
      };
    });
    state.results.forEach(function (r, i) {
      send({ CMD: MSG.RESULT, INDEX: i, COUNT: state.results.length, NAME: r.name.substring(0, 30), ADDR: r.addr.substring(0, 40) });
    });
  });
}

// 검색 결과 하나를 골랐을 때: 그 장소를 지도 가운데에 핀으로
function pick(index) {
  var r = state.results[index];
  if (!r) {
    status('장소 없음');
    return;
  }
  state.dest = { pos: r.pos, name: r.name };
  state.route = null;
  state.center = r.pos;
  state.zoom = config.START_ZOOM;
  sendState();
  renderMap();
}

// =============================================================
// 길찾기(Routes API): 내 위치 → 고른 장소, 경로선을 지도에 그림
// 한국에서는 구글이 도보·자동차 길찾기를 막아 두어 대중교통으로 넘어갈 수 있음
// =============================================================
function routeModes(from, to) {
  var d = geo.distanceM(from, to);
  return d < 2000 ? ['WALK', 'TRANSIT', 'DRIVE'] : ['TRANSIT', 'DRIVE', 'WALK'];
}

function modeLabel(m) {
  return { WALK: '도보', TRANSIT: '대중교통', DRIVE: '자동차' }[m] || m;
}

function tryRoute(from, to, modes, i) {
  if (i >= modes.length) {
    status('경로를 찾지 못함');
    renderMap();
    return;
  }
  var mode = modes[i];
  var body = {
    origin: { location: { latLng: { latitude: from[0], longitude: from[1] } } },
    destination: { location: { latLng: { latitude: to[0], longitude: to[1] } } },
    travelMode: mode,
    languageCode: 'ko',
    units: 'METRIC'
  };
  request('POST', 'https://routes.googleapis.com/directions/v2:computeRoutes', {
    'Content-Type': 'application/json',
    'X-Goog-Api-Key': keys.google(),
    'X-Goog-FieldMask': 'routes.duration,routes.distanceMeters,routes.polyline.encodedPolyline'
  }, JSON.stringify(body), false, function (code, text) {
    var route = null;
    try {
      var j = JSON.parse(text);
      route = j.routes && j.routes[0];
    } catch (e) {
      route = null;
    }
    if (code !== 200 || !route || !route.polyline) {
      console.log(mode + ' route failed: ' + code);
      tryRoute(from, to, modes, i + 1); // 다음 이동 수단으로 다시 시도
      return;
    }
    state.route = geo.decodePolyline(route.polyline.encodedPolyline);
    // 경로 전체가 화면에 들어오게 중심·확대 단계 맞추기
    var fit = geo.fitBounds(state.route.concat([from, to]), MAP_W, MAP_H, 14);
    state.center = fit.center;
    state.zoom = fit.zoom;
    var mins = Math.round(parseInt(route.duration, 10) / 60);
    var dist = route.distanceMeters >= 1000 ?
      (route.distanceMeters / 1000).toFixed(1) + 'km' : route.distanceMeters + 'm';
    sendState();
    renderMap(modeLabel(mode) + ' ' + mins + '분 · ' + dist);
  });
}

function findRoute() {
  if (!state.dest) {
    status('먼저 장소를 고르세요');
    return;
  }
  locate(function (ok) {
    if (!ok || !state.me) {
      status('위치 찾기 실패');
      return;
    }
    tryRoute(state.me, state.dest.pos, routeModes(state.me, state.dest.pos), 0);
  });
}

// =============================================================
// 시계에서 온 명령 처리
// =============================================================
Pebble.addEventListener('appmessage', function (e) {
  var p = e.payload;
  var cmd = p.CMD;
  if (cmd === CMD.ZOOM_IN) {
    state.zoom = Math.min(20, state.zoom + 1);
    renderMap();
  } else if (cmd === CMD.ZOOM_OUT) {
    state.zoom = Math.max(3, state.zoom - 1);
    renderMap();
  } else if (cmd === CMD.MY_LOC) {
    goMyLocation();
  } else if (cmd === CMD.SEARCH) {
    search(p.QUERY || '');
  } else if (cmd === CMD.PICK) {
    pick(p.INDEX);
  } else if (cmd === CMD.ROUTE) {
    findRoute();
  } else if (cmd === CMD.LISTEN_END) {
    mic.end(keys.soniox());
  } else if (cmd === CMD.LISTEN_CANCEL) {
    mic.cancel();
  } else if (cmd === CMD.CLEAR_ROUTE) {
    state.route = null;
    state.dest = null;
    if (state.me) {
      state.center = state.me;
    }
    sendState();
    renderMap();
  }
});

// =============================================================
// 음성 검색 (시계 마이크 → Soniox): 결과 글을 시계에 보내면 시계가 검색을 부탁함
// =============================================================
var mic = listen.create({
  askStop: function () { send({ CMD: MSG.MIC_STOP }); },
  onResult: function (err, text) {
    if (err) send({ CMD: MSG.VOICE_RESULT, TEXT: err.substring(0, 60) });
    else send({ CMD: MSG.VOICE_RESULT, QUERY: text.substring(0, 60) });
  }
});

// 시계에 Soniox 키가 있는지 알림 (없으면 시계가 Pebble 기본 받아쓰기를 씀)
function sendVoiceFlag() {
  send({ CMD: MSG.VOICE, FLAGS: keys.soniox() ? 1 : 0 });
}

// =============================================================
// Pebble 앱의 GMap 설정 화면: 구글 키·Soniox 키 넣기 (폰 안에만 저장)
// =============================================================
function settingsPage() {
  function esc(t) { return String(t).replace(/&/g, '&amp;').replace(/</g, '&lt;'); }
  var html = '<!DOCTYPE html><html><head><meta charset="utf-8">' +
    '<meta name="viewport" content="width=device-width,initial-scale=1">' +
    '<style>body{font-family:sans-serif;padding:16px;font-size:16px}input{width:100%;font-size:16px;padding:8px;box-sizing:border-box;margin:4px 0 2px}' +
    'small{color:#666}button{width:100%;font-size:18px;padding:12px;margin-top:18px;background:#1a73e8;color:#fff;border:0;border-radius:8px}h3{margin:18px 0 2px}</style></head><body>' +
    '<h2>GMap 설정</h2><p><small>키는 이 폰 안에만 저장돼요. 칸을 비워 두면 지금 키를 그대로 두고, - 하나를 넣으면 지워요.</small></p>' +
    '<h3>구글 API 키</h3><small>지금: ' + esc(keys.describe(keys.google())) + '</small>' +
    '<input id="g" type="password" autocomplete="off" placeholder="Maps Static·Places·Routes API 키">' +
    '<h3>Soniox 키 (음성 검색)</h3><small>지금: ' + esc(keys.describe(keys.soniox())) + '</small>' +
    '<input id="s" type="password" autocomplete="off" placeholder="비워 두면 Pebble 기본 받아쓰기">' +
    '<button onclick="var r={g:document.getElementById(\'g\').value,s:document.getElementById(\'s\').value};' +
    'location.href=\'pebblejs://close#\'+encodeURIComponent(JSON.stringify(r));">저장</button></body></html>';
  return 'data:text/html;charset=utf-8,' + encodeURIComponent(html);
}

Pebble.addEventListener('showConfiguration', function () {
  Pebble.openURL(settingsPage());
});

Pebble.addEventListener('webviewclosed', function (e) {
  if (!e || !e.response) return;
  var r;
  try { r = JSON.parse(decodeURIComponent(e.response)); } catch (err) {
    try { r = JSON.parse(e.response); } catch (err2) { return; }
  }
  keys.save(r.g, r.s);
  sendVoiceFlag();
  status('설정 저장됨');
  if (hasKey()) goMyLocation();
});

// 앱이 켜지면 내 위치부터 지도를 띄운다
Pebble.addEventListener('ready', function () {
  sendVoiceFlag();
  if (!hasKey()) {
    status('Pebble 앱 GMap 설정에서 구글 키를 넣어 주세요');
    return;
  }
  status('내 위치 찾는 중...');
  goMyLocation();
});
