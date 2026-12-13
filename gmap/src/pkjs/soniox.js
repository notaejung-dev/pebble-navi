// =============================================================
// Soniox 음성 인식 (폰 쪽, PebbleKit JS)
// 시계 마이크에서 받은 소리(16비트 PCM)를 WAV로 묶어 Soniox에 올리고 글자로 받아 온다.
// 순서: 파일 올리기 → 글자 변환 요청 → 끝날 때까지 확인 → 결과 받기 → Soniox 서버에서 지우기
// =============================================================
var BASE = 'https://api.soniox.com';
var MODEL = 'stt-async-v6';
var POLL_MS = 600;        // 변환이 끝났는지 확인하는 간격
var WAIT_MAX_MS = 40000;  // 이보다 오래 걸리면 포기

// ----- 16비트 모노 PCM 조각들을 WAV 파일(바이트) 하나로 묶기 -----
function makeWav(chunks, sampleRate) {
  var total = 0;
  chunks.forEach(function (c) { total += c.length; });
  var dataBytes = total * 2;
  var buf = new Uint8Array(44 + dataBytes);
  var dv = new DataView(buf.buffer);
  function str(off, s) { for (var k = 0; k < s.length; k++) buf[off + k] = s.charCodeAt(k); }
  str(0, 'RIFF'); dv.setUint32(4, 36 + dataBytes, true); str(8, 'WAVE');
  str(12, 'fmt '); dv.setUint32(16, 16, true); dv.setUint16(20, 1, true); dv.setUint16(22, 1, true);
  dv.setUint32(24, sampleRate, true); dv.setUint32(28, sampleRate * 2, true);
  dv.setUint16(32, 2, true); dv.setUint16(34, 16, true);
  str(36, 'data'); dv.setUint32(40, dataBytes, true);
  var off = 44;
  chunks.forEach(function (c) {
    for (var k = 0; k < c.length; k++) { dv.setInt16(off, c[k], true); off += 2; }
  });
  return buf;
}

// ----- 파일 올리기용 multipart 본문: 'file' 칸 하나에 WAV 바이트 -----
function multipart(wav) {
  var boundary = '----pebblenavi' + Date.now();
  var head = '--' + boundary + '\r\n' +
    'Content-Disposition: form-data; name="file"; filename="watch.wav"\r\n' +
    'Content-Type: audio/wav\r\n\r\n';
  var tail = '\r\n--' + boundary + '--\r\n';
  var body = new Uint8Array(head.length + wav.length + tail.length);
  var i;
  for (i = 0; i < head.length; i++) body[i] = head.charCodeAt(i);   // 머리글은 영문만이라 1글자=1바이트
  body.set(wav, head.length);
  for (i = 0; i < tail.length; i++) body[head.length + wav.length + i] = tail.charCodeAt(i);
  return { body: body.buffer, type: 'multipart/form-data; boundary=' + boundary };
}

// ----- 인터넷 요청 하나 (JSON 답을 풀어서 돌려줌) -----
function call(method, path, key, body, isJson, done) {
  var xhr = new XMLHttpRequest();
  xhr.open(method, BASE + path, true);
  xhr.setRequestHeader('Authorization', 'Bearer ' + key);
  if (isJson) xhr.setRequestHeader('Content-Type', isJson === true ? 'application/json' : isJson);
  xhr.timeout = 20000;
  xhr.onload = function () {
    var data = null;
    try { data = xhr.responseText ? JSON.parse(xhr.responseText) : null; } catch (e) { data = null; }
    if (xhr.status >= 300) console.log('Soniox ' + method + ' ' + path + ' -> ' + xhr.status + ' ' + String(xhr.responseText || '(내용 없음)').substring(0, 120));
    done(xhr.status, data);
  };
  xhr.onerror = function () { done(0, null); };
  xhr.ontimeout = function () { done(0, null); };
  xhr.send(body);
}

// 알기 쉬운 오류 글 (시계에 짧게 보여 줌)
// keyLen: 시계가 넘긴 키 길이 (잘렸거나 다른 글자가 섞였는지 보려고)
function errText(code, data, keyLen) {
  if (code === 0) return '인터넷 연결 안 됨';
  if (code === 401) {
    var why = String((data && (data.error_message || data.message)) || '');
    if (/missing/i.test(why)) return 'Soniox에 키가 안 전달됨 (401, 키 ' + keyLen + '자)';
    return 'Soniox가 키를 거부 (401, 키 ' + keyLen + '자)';
  }
  // Pebble 앱이 접속을 막으면 내용 없는 403이 옴 (Soniox가 보내는 오류는 JSON 내용이 있음)
  if (code === 403 && !data) return 'Pebble 앱이 막음: 길안내 앱 인터넷 권한 허용 필요';
  if (code === 401 || code === 403) return 'Soniox 키 오류 (' + code + ')';
  if (code === 402 || code === 429) return 'Soniox 사용 한도 초과';
  var m = data && (data.error_message || data.message);
  var v = data && data.validation_errors && data.validation_errors[0];
  if (v) m = (v.location || '') + ' ' + (v.message || '');   // 어느 칸이 왜 틀렸는지
  return 'Soniox 오류 ' + code + (m ? ': ' + String(m).substring(0, 50) : '');
}

// 응답의 validation_errors 에 모델 칸 오류가 있는지
function badModel(data) {
  var v = (data && data.validation_errors) || [];
  for (var i = 0; i < v.length; i++) if (/model/i.test(String(v[i].location || ''))) return true;
  return false;
}

// Soniox가 쓸 수 있다고 알려 주는 모델 중 파일용(async) 모델 하나 고르기 (가장 뒤 버전)
function pickAsyncModel(key, done) {
  call('GET', '/v1/models', key, null, false, function (code, data) {
    var ids = ((data && data.models) || []).map(function (m) { return m.id; })
      .filter(function (id) { return /^stt-async/.test(id); }).sort();
    done(code >= 200 && code < 300 && ids.length ? ids[ids.length - 1] : null);
  });
}

// 글자 변환 요청: 처음엔 언어 힌트(한국어·영어) 포함 → 400이면 힌트 없이 → 그래도 모델 오류면 다른 모델로
function createTranscription(key, fileId, done) {
  function post(model, hints, cb) {
    var body = { model: model, file_id: fileId };
    if (hints) body.language_hints = ['ko', 'en'];
    call('POST', '/v1/transcriptions', key, JSON.stringify(body), true, cb);
  }
  post(MODEL, true, function (c1, r1) {
    if (c1 !== 400) { done(c1, r1); return; }
    console.log('Soniox 변환 요청 400 → 언어 힌트 없이 다시');
    post(MODEL, false, function (c2, r2) {
      if (c2 !== 400 || !(badModel(r1) || badModel(r2))) { done(c2, r2); return; }
      pickAsyncModel(key, function (m) {
        if (!m || m === MODEL) { done(c2, r2); return; }
        console.log('Soniox 모델 바꿔서 다시: ' + m);
        MODEL = m;   // 이번 앱 실행 동안은 이 모델 사용
        post(m, true, done);
      });
    });
  });
}

/**
 * 소리를 글자로 바꾸기.
 * - key: Soniox API 키
 * - chunks: Int16Array 조각 목록, sampleRate: 보통 16000
 * - done(오류 글 또는 null, 알아들은 글)
 */
function transcribe(key, chunks, sampleRate, done) {
  var wav = makeWav(chunks, sampleRate);
  var fileId = null;
  var trId = null;
  var finished = false;

  // 끝낼 때: Soniox 서버에 남은 녹음·결과를 지우고(실패해도 무시) 결과를 알림
  function finish(err, text) {
    if (finished) return;
    finished = true;
    if (trId) call('DELETE', '/v1/transcriptions/' + trId, key, null, false, function () {});
    if (fileId) call('DELETE', '/v1/files/' + fileId, key, null, false, function () {});
    done(err, text);
  }

  // 1. 파일 올리기 (multipart 본문을 직접 바이트로 만듦 — Pebble 앱 안에서 FormData가 파일을 못 싣는 경우 대비)
  var mp = multipart(wav);
  call('POST', '/v1/files', key, mp.body, mp.type, function (code, f) {
    if (code < 200 || code >= 300 || !f || !f.id) { finish('[올리기] ' + errText(code, f, key.length)); return; }
    fileId = f.id;

    // 2. 글자 변환 요청 (한국어·영어)
    // 400이면 스스로 다시 시도: ① 언어 힌트 빼고 ② 모델이 틀렸다면 쓸 수 있는 파일용 모델로
    createTranscription(key, fileId, function (code2, tr) {
      if (code2 < 200 || code2 >= 300 || !tr || !tr.id) { finish('[변환 요청] ' + errText(code2, tr, key.length)); return; }
      trId = tr.id;
      var until = Date.now() + WAIT_MAX_MS;

      // 3. 끝날 때까지 확인
      function poll() {
        call('GET', '/v1/transcriptions/' + trId, key, null, false, function (code3, st) {
          if (code3 < 200 || code3 >= 300 || !st) { finish('[확인] ' + errText(code3, st, key.length)); return; }
          if (st.status === 'error') { finish('음성 인식 실패'); return; }
          if (st.status !== 'completed') {
            if (Date.now() > until) { finish('음성 인식이 너무 오래 걸려요'); return; }
            setTimeout(poll, POLL_MS);
            return;
          }
          // 4. 결과 글 받기
          call('GET', '/v1/transcriptions/' + trId + '/transcript', key, null, false, function (code4, out) {
            if (code4 < 200 || code4 >= 300 || !out) { finish('[결과] ' + errText(code4, out, key.length)); return; }
            var text = out.text || '';
            if (!text && out.tokens) text = out.tokens.map(function (t) { return t.text; }).join('');
            text = text.replace(/\s+/g, ' ').trim();
            if (!text) { finish('말을 알아듣지 못했어요'); return; }
            finish(null, text);
          });
        });
      }
      setTimeout(poll, POLL_MS);
    });
  });
}

module.exports = { transcribe: transcribe, makeWav: makeWav };
