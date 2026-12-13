// =============================================================
// 길안내 시계 앱의 폰 쪽 프로그램 (PebbleKit JS)
// 하는 일은 하나: "장소 검색" 때 시계 마이크 소리를 Soniox로 글자로 바꿔 시계에 돌려줌.
// (지도·안내·검색은 지금처럼 길안내 도우미 앱이 맡음. 시계는 받은 글로 도우미에게 검색을 부탁함)
//
// 시계 → 여기: CMD 20 = 말 끝(SKEY = Soniox 키), CMD 21 = 취소
// 여기 → 시계: CMD 30 = 마이크 꺼(말 끝을 폰이 먼저 알아챔), CMD 31 = 결과(QUERY = 알아들은 글, 또는 TOAST = 오류)
// (CMD 1·3~9 는 도우미 앱용이라 여기서는 무시)
// =============================================================
var listen = require('./listen');

var CMD_LISTEN_END = 20;
var CMD_LISTEN_CANCEL = 21;
var CMD_MIC_STOP = 30;
var CMD_RESULT = 31;

// 시계로 보내기 (실패하면 한 번 더)
function send(msg, tries) {
  Pebble.sendAppMessage(msg, function () {}, function () {
    if ((tries || 0) < 2) setTimeout(function () { send(msg, (tries || 0) + 1); }, 300);
  });
}

var mic = listen.create({
  askStop: function () { send({ CMD: CMD_MIC_STOP }); },
  onResult: function (err, text) {
    if (err) send({ CMD: CMD_RESULT, TOAST: err });
    else send({ CMD: CMD_RESULT, QUERY: text.substring(0, 80) });
  }
});

Pebble.addEventListener('ready', function () {
  console.log('길안내 폰 쪽 준비됨 (Soniox 음성 검색)');
});

Pebble.addEventListener('appmessage', function (e) {
  var p = e.payload || {};
  if (p.CMD === CMD_LISTEN_END) mic.end(p.SKEY || '');
  else if (p.CMD === CMD_LISTEN_CANCEL) mic.cancel();
});
