// =============================================================
// GIF 해독기: 구글 Static Maps가 보낸 GIF 그림을 픽셀(RGB)로 푼다.
// 폰 쪽 JS에는 그림 해독 기능이 없어서 직접 만든 것.
// =============================================================

// GIF의 LZW 압축을 풀어 색 번호 배열로 만든다
function lzwDecode(minCodeSize, data, pixelCount) {
  var out = new Uint8Array(pixelCount);
  var clearCode = 1 << minCodeSize;
  var endCode = clearCode + 1;
  var codeSize = minCodeSize + 1;
  var nextCode = endCode + 1;
  // 사전: 각 코드가 가리키는 (앞 코드, 마지막 글자, 길이)
  var prefix = new Int32Array(4096);
  var suffix = new Uint8Array(4096);
  var length = new Int32Array(4096);
  var i;
  for (i = 0; i < clearCode; i++) {
    prefix[i] = -1;
    suffix[i] = i;
    length[i] = 1;
  }
  var outPos = 0;
  var prev = -1;
  var bitBuf = 0;
  var bitCnt = 0;
  var pos = 0;
  var stack = new Uint8Array(4096);

  while (outPos < pixelCount) {
    // 비트 묶음에서 코드 하나 읽기
    while (bitCnt < codeSize) {
      if (pos >= data.length) {
        return out;
      }
      bitBuf |= data[pos++] << bitCnt;
      bitCnt += 8;
    }
    var code = bitBuf & ((1 << codeSize) - 1);
    bitBuf >>= codeSize;
    bitCnt -= codeSize;

    if (code === clearCode) {
      // 사전 초기화
      codeSize = minCodeSize + 1;
      nextCode = endCode + 1;
      prev = -1;
      continue;
    }
    if (code === endCode) {
      break;
    }

    var cur = code;
    var firstChar;
    if (prev === -1) {
      out[outPos++] = suffix[code];
      prev = code;
      continue;
    }
    if (code >= nextCode) {
      // 아직 사전에 없는 코드(KwKwK 경우)
      cur = prev;
    }
    // 코드를 거꾸로 따라가며 글자 모으기
    var sp = 0;
    var c = cur;
    while (c >= clearCode) {
      stack[sp++] = suffix[c];
      c = prefix[c];
    }
    stack[sp++] = suffix[c];
    firstChar = suffix[c];
    while (sp > 0 && outPos < pixelCount) {
      out[outPos++] = stack[--sp];
    }
    if (code >= nextCode && outPos < pixelCount) {
      out[outPos++] = firstChar;
    }
    // 사전에 새 항목 추가
    if (nextCode < 4096) {
      prefix[nextCode] = prev;
      suffix[nextCode] = firstChar;
      length[nextCode] = length[prev] + 1;
      nextCode++;
      if (nextCode === (1 << codeSize) && codeSize < 12) {
        codeSize++;
      }
    }
    prev = code;
  }
  return out;
}

// GIF 파일(바이트 배열)을 {width, height, rgb} 로 바꾼다 (첫 장면만)
function decodeGif(bytes) {
  var p = 0;
  function u16() {
    var v = bytes[p] | (bytes[p + 1] << 8);
    p += 2;
    return v;
  }
  var sig = String.fromCharCode(bytes[0], bytes[1], bytes[2]);
  if (sig !== 'GIF') {
    throw new Error('Not a GIF');
  }
  p = 6;
  var width = u16();
  var height = u16();
  var flags = bytes[p++];
  p += 2; // 배경색 번호, 비율
  var globalPalette = null;
  if (flags & 0x80) {
    var gSize = 3 * (1 << ((flags & 7) + 1));
    globalPalette = bytes.subarray(p, p + gSize);
    p += gSize;
  }
  while (p < bytes.length) {
    var block = bytes[p++];
    if (block === 0x21) {
      // 확장 블록은 건너뜀
      p++;
      while (bytes[p] !== 0) {
        p += bytes[p] + 1;
      }
      p++;
    } else if (block === 0x2c) {
      // 그림 블록
      var ix = u16();
      var iy = u16();
      var iw = u16();
      var ih = u16();
      var iflags = bytes[p++];
      var palette = globalPalette;
      if (iflags & 0x80) {
        var lSize = 3 * (1 << ((iflags & 7) + 1));
        palette = bytes.subarray(p, p + lSize);
        p += lSize;
      }
      var interlaced = (iflags & 0x40) !== 0;
      var minCode = bytes[p++];
      // 데이터 조각들을 하나로 이어 붙이기
      var chunks = [];
      var total = 0;
      while (bytes[p] !== 0) {
        var n = bytes[p];
        chunks.push(bytes.subarray(p + 1, p + 1 + n));
        total += n;
        p += n + 1;
      }
      var data = new Uint8Array(total);
      var o = 0;
      for (var k = 0; k < chunks.length; k++) {
        data.set(chunks[k], o);
        o += chunks[k].length;
      }
      var idx = lzwDecode(minCode, data, iw * ih);
      // 줄 순서 정리(인터레이스 GIF 대비)
      var rowOrder = [];
      if (interlaced) {
        var passes = [[0, 8], [4, 8], [2, 4], [1, 2]];
        for (var ps = 0; ps < 4; ps++) {
          for (var r = passes[ps][0]; r < ih; r += passes[ps][1]) {
            rowOrder.push(r);
          }
        }
      } else {
        for (var r2 = 0; r2 < ih; r2++) {
          rowOrder.push(r2);
        }
      }
      // 색 번호 → RGB
      var rgb = new Uint8Array(width * height * 3);
      for (var row = 0; row < ih; row++) {
        var y = iy + rowOrder[row];
        for (var x = 0; x < iw; x++) {
          var ci = idx[row * iw + x] * 3;
          var di = ((y * width) + ix + x) * 3;
          rgb[di] = palette[ci];
          rgb[di + 1] = palette[ci + 1];
          rgb[di + 2] = palette[ci + 2];
        }
      }
      return { width: width, height: height, rgb: rgb };
    } else {
      break;
    }
  }
  throw new Error('No image in GIF');
}

module.exports = { decodeGif: decodeGif };
