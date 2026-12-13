// =============================================================
// 시계 마이크 소리 받기 + 말 끝 감지 (폰 쪽, PebbleKit JS)
// 시계가 mic_stream_to_phone 으로 보내는 소리를 모아 두었다가,
// 시계가 "끝"이라고 알려 오면 Soniox로 글자로 바꾼다.
// =============================================================
var soniox = require('./soniox');

var CHUNK_MS = 100;            // 소리 한 조각 ≈ 100ms
var MAX_SEC = 30;              // 검색어는 30초면 충분 (넘으면 끝냄)
var END_SILENCE_CHUNKS = 15;   // 말한 뒤 1.5초 조용하면 끝
var NO_SPEECH_CHUNKS = 80;     // 8초 동안 말소리를 못 느끼면 일단 끝내고 Soniox에 맡김
var SPEECH_MIN = 900;          // 이보다 크면 말소리로 봄 (16비트 소리 세기)
var SILENCE_MAX = 500;         // 이보다 작으면 조용한 것으로 봄
var END_WAIT_MS = 3000;        // 시계가 끝이라고 한 뒤 소리 끝 신호를 기다리는 최대 시간

// 소리 한 조각의 세기 (제곱평균제곱근)
function loudness(s) {
  if (!s.length) return 0;
  var sum = 0;
  for (var k = 0; k < s.length; k++) sum += s[k] * s[k];
  return Math.sqrt(sum / s.length);
}

/**
 * opts.askStop(): 시계에 "마이크 꺼" 보내기 (말 끝을 폰이 먼저 알아챘을 때)
 * opts.onResult(err, text): 글자 변환 결과
 * 돌려주는 것: end(key) — 시계가 "끝(이 키로 바꿔 줘)" 했을 때, cancel() — 취소
 */
function create(opts) {
  var rec = null;

  function stopOnce(r) {
    if (r.stopSent) return;
    r.stopSent = true;
    opts.askStop();
  }

  Pebble.addEventListener('audiostreamstart', function (e) {
    rec = { rate: e.sampleRate || 16000, chunks: [], count: 0, speech: false, silent: 0,
            stopSent: false, streamDone: false, key: null, cancelled: false, done: false };
  });

  Pebble.addEventListener('audiostream', function (e) {
    var r = rec;
    if (!r || r.cancelled || r.streamDone) return;
    var s = new Int16Array(e.data);
    if (r.count * CHUNK_MS < MAX_SEC * 1000) r.chunks.push(s);
    r.count++;
    var level = loudness(s);
    if (level > SPEECH_MIN) { r.speech = true; r.silent = 0; }
    else if (level < SILENCE_MAX) { r.silent++; }
    if (r.speech && r.silent >= END_SILENCE_CHUNKS) stopOnce(r);       // 말 끝
    if (!r.speech && r.count >= NO_SPEECH_CHUNKS) stopOnce(r);         // 말소리를 못 느낌
    if (r.count * CHUNK_MS >= MAX_SEC * 1000) stopOnce(r);             // 최대 길이
  });

  Pebble.addEventListener('audiostreamstop', function () {
    if (!rec) return;
    rec.streamDone = true;
    finish(rec);
  });

  // 소리를 다 받았고 시계도 끝이라고 했으면 → Soniox로
  function finish(r) {
    if (r.done || r.cancelled || !r.key || !r.streamDone) return;
    r.done = true;
    if (rec === r) rec = null;
    if (!r.chunks.length) { opts.onResult('녹음된 소리가 없어요'); return; }
    soniox.transcribe(r.key, r.chunks, r.rate, opts.onResult);
  }

  return {
    end: function (key) {
      var r = rec;
      if (!r) { opts.onResult('소리를 받지 못했어요'); return; }
      if (!key) { r.cancelled = true; rec = null; opts.onResult('Soniox 키가 없어요'); return; }
      r.key = key;
      finish(r);
      // 소리 끝 신호가 늦거나 안 오면 받은 데까지로 진행
      setTimeout(function () { if (!r.done && !r.cancelled) { r.streamDone = true; finish(r); } }, END_WAIT_MS);
    },
    cancel: function () {
      if (rec) rec.cancelled = true;
      rec = null;
    }
  };
}

module.exports = { create: create };
