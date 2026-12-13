// =============================================================
// 키 보관: 구글 API 키·Soniox 키
// Pebble 앱의 GMap 설정 화면에서 넣은 값(폰 안 localStorage)을 먼저 쓰고,
// 없으면 config.js 에 적힌 값을 씀. 키는 앱 파일(.pbw)에 넣지 않아도 됨.
// =============================================================
var config = require('./config');

function stored(name) {
  try { return localStorage.getItem(name) || ''; } catch (e) { return ''; }
}

function fromConfig(v) {
  return v && String(v).indexOf('PUT_YOUR') !== 0 ? String(v) : '';
}

// 붙여 넣을 때 섞이기 쉬운 공백·줄바꿈·보이지 않는 글자 빼기 (키는 영문·숫자·기호만)
function clean(s) {
  return String(s || '').replace(/[^\x21-\x7e]/g, '');
}

module.exports = {
  google: function () { return stored('googleKey') || fromConfig(config.GOOGLE_API_KEY); },
  soniox: function () { return stored('sonioxKey') || fromConfig(config.SONIOX_API_KEY); },
  // 빈 값이면 바꾸지 않음, '-' 하나면 지움
  save: function (googleKey, sonioxKey) {
    [['googleKey', googleKey], ['sonioxKey', sonioxKey]].forEach(function (kv) {
      var v = String(kv[1] || '').trim();
      try {
        if (v === '-') localStorage.removeItem(kv[0]);
        else if (clean(v)) localStorage.setItem(kv[0], clean(v));
      } catch (e) { /* 저장 실패는 무시 */ }
    });
  },
  // 설정 화면에 보여 줄 요약 (키 전체는 보여 주지 않음)
  describe: function (v) { return v ? '저장됨 (…' + v.slice(-4) + ', ' + v.length + '자)' : '없음'; }
};
