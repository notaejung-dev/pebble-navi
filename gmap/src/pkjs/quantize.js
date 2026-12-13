// =============================================================
// 색 줄이기: 지도 그림(RGB)을 시계용 16색(4비트) 그림으로 바꾼다.
// 페블 컬러 화면은 64색(빨강·초록·파랑 각 4단계)만 낼 수 있다.
// =============================================================

// 0~255 값을 페블의 4단계(0,1,2,3) 중 가장 가까운 것으로
function level(v) {
  return Math.round(v / 85);
}

// 페블 색 번호(0~63) → 시계가 쓰는 1바이트 색(맨 앞 2비트는 불투명 표시)
function pebbleColorByte(c64) {
  return 0xC0 | c64;
}

// 두 페블 색(0~63) 사이의 거리(색 차이)
function dist(a, b) {
  var dr = ((a >> 4) & 3) - ((b >> 4) & 3);
  var dg = ((a >> 2) & 3) - ((b >> 2) & 3);
  var db = (a & 3) - (b & 3);
  return dr * dr * 3 + dg * dg * 4 + db * db * 2;
}

// RGB 그림 → { palette: 16바이트, data: 줄당 width/2 바이트의 4비트 그림 }
function toPebble4Bit(rgb, width, height) {
  var n = width * height;
  var c64 = new Uint8Array(n);
  var counts = new Int32Array(64);
  var i;
  // 1) 픽셀마다 가장 가까운 페블 64색으로 바꾸고 빈도 세기
  for (i = 0; i < n; i++) {
    var c = (level(rgb[i * 3]) << 4) | (level(rgb[i * 3 + 1]) << 2) | level(rgb[i * 3 + 2]);
    c64[i] = c;
    counts[c]++;
  }
  // 2) 가장 많이 쓰인 색 16개를 팔레트로 고르기
  var order = [];
  for (i = 0; i < 64; i++) {
    if (counts[i] > 0) {
      order.push(i);
    }
  }
  order.sort(function (a, b) { return counts[b] - counts[a]; });
  var pal = order.slice(0, 16);
  while (pal.length < 16) {
    pal.push(pal.length ? pal[0] : 63);
  }
  // 3) 64색 각각을 팔레트 16색 중 가장 가까운 번호로 연결
  var map = new Uint8Array(64);
  for (i = 0; i < 64; i++) {
    var best = 0;
    var bestD = 1e9;
    for (var j = 0; j < 16; j++) {
      var d = dist(i, pal[j]);
      if (d < bestD) {
        bestD = d;
        best = j;
      }
    }
    map[i] = best;
  }
  // 4) 두 픽셀을 한 바이트로 묶기(왼쪽 픽셀이 위쪽 4비트)
  var rowBytes = width / 2;
  var data = new Uint8Array(rowBytes * height);
  for (var y = 0; y < height; y++) {
    for (var x = 0; x < width; x += 2) {
      var a = map[c64[y * width + x]];
      var b = map[c64[y * width + x + 1]];
      data[y * rowBytes + x / 2] = (a << 4) | b;
    }
  }
  var palette = new Uint8Array(16);
  for (i = 0; i < 16; i++) {
    palette[i] = pebbleColorByte(pal[i]);
  }
  return { palette: palette, data: data };
}

module.exports = { toPebble4Bit: toPebble4Bit };
