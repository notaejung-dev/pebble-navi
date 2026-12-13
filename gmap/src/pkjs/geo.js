// =============================================================
// 지도 계산 도우미: 경로선 암호(폴리라인) 풀기/만들기, 화면에 맞는 확대 단계 구하기
// =============================================================

// 구글 '인코딩된 폴리라인' 글자 → [[위도, 경도], ...]
function decodePolyline(str) {
  var points = [];
  var index = 0;
  var lat = 0;
  var lng = 0;
  while (index < str.length) {
    var shift = 0;
    var result = 0;
    var b;
    do {
      b = str.charCodeAt(index++) - 63;
      result |= (b & 0x1f) << shift;
      shift += 5;
    } while (b >= 0x20);
    lat += (result & 1) ? ~(result >> 1) : (result >> 1);
    shift = 0;
    result = 0;
    do {
      b = str.charCodeAt(index++) - 63;
      result |= (b & 0x1f) << shift;
      shift += 5;
    } while (b >= 0x20);
    lng += (result & 1) ? ~(result >> 1) : (result >> 1);
    points.push([lat / 1e5, lng / 1e5]);
  }
  return points;
}

// [[위도, 경도], ...] → 구글 '인코딩된 폴리라인' 글자
function encodePolyline(points) {
  var out = '';
  var prevLat = 0;
  var prevLng = 0;
  function enc(v) {
    v = v < 0 ? ~(v << 1) : (v << 1);
    var s = '';
    while (v >= 0x20) {
      s += String.fromCharCode((0x20 | (v & 0x1f)) + 63);
      v >>= 5;
    }
    return s + String.fromCharCode(v + 63);
  }
  for (var i = 0; i < points.length; i++) {
    var lat = Math.round(points[i][0] * 1e5);
    var lng = Math.round(points[i][1] * 1e5);
    out += enc(lat - prevLat) + enc(lng - prevLng);
    prevLat = lat;
    prevLng = lng;
  }
  return out;
}

// 점이 너무 많아 주소(URL)가 길어지면 점을 솎아 낸다(처음·끝 점은 유지)
function thinPoints(points, maxPoints) {
  if (points.length <= maxPoints) {
    return points;
  }
  var step = (points.length - 1) / (maxPoints - 1);
  var out = [];
  for (var i = 0; i < maxPoints; i++) {
    out.push(points[Math.round(i * step)]);
  }
  return out;
}

// 위도·경도 → 확대 단계 z에서의 세계 픽셀 좌표(웹 메르카토르 방식)
function toWorldPx(lat, lng, z) {
  var size = 256 * Math.pow(2, z);
  var s = Math.sin(lat * Math.PI / 180);
  var x = (lng + 180) / 360 * size;
  var y = (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * size;
  return [x, y];
}

// 점들이 모두 화면(w×h, 여백 margin)에 들어가는 중심과 가장 큰 확대 단계
function fitBounds(points, w, h, margin) {
  var minLat = 90, maxLat = -90, minLng = 180, maxLng = -180;
  for (var i = 0; i < points.length; i++) {
    minLat = Math.min(minLat, points[i][0]);
    maxLat = Math.max(maxLat, points[i][0]);
    minLng = Math.min(minLng, points[i][1]);
    maxLng = Math.max(maxLng, points[i][1]);
  }
  var center = [(minLat + maxLat) / 2, (minLng + maxLng) / 2];
  for (var z = 19; z >= 1; z--) {
    var a = toWorldPx(maxLat, minLng, z);
    var b = toWorldPx(minLat, maxLng, z);
    if (b[0] - a[0] <= w - 2 * margin && b[1] - a[1] <= h - 2 * margin) {
      return { center: center, zoom: z };
    }
  }
  return { center: center, zoom: 1 };
}

// 두 지점 사이 직선 거리(미터)
function distanceM(a, b) {
  var R = 6371000;
  var dLat = (b[0] - a[0]) * Math.PI / 180;
  var dLng = (b[1] - a[1]) * Math.PI / 180;
  var h = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
          Math.cos(a[0] * Math.PI / 180) * Math.cos(b[0] * Math.PI / 180) *
          Math.sin(dLng / 2) * Math.sin(dLng / 2);
  return 2 * R * Math.asin(Math.sqrt(h));
}

module.exports = {
  decodePolyline: decodePolyline,
  encodePolyline: encodePolyline,
  thinPoints: thinPoints,
  fitBounds: fitBounds,
  distanceM: distanceM
};
