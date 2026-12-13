// =============================================================
// 설정
// 키는 Pebble 앱 → GMap 설정(톱니바퀴) 화면에서 넣는 것을 권장 (폰 안에만 저장).
// 아래에 직접 적어도 되지만, 그러면 앱 파일(.pbw)에 키가 들어가니 남에게 주면 안 됨.
// - GOOGLE_API_KEY: Maps Static API, Places API (New), Routes API 세 가지를 켜 둔 키
// - SONIOX_API_KEY: 장소 검색 음성 인식용 (없으면 Pebble 기본 받아쓰기)
// =============================================================
module.exports = {
  GOOGLE_API_KEY: 'PUT_YOUR_API_KEY_HERE',
  SONIOX_API_KEY: 'PUT_YOUR_SONIOX_KEY_HERE',
  START_ZOOM: 16,       // 처음 확대 단계(숫자가 클수록 자세함, 1~20)
  MAP_LANGUAGE: 'ko'    // 지도 그림 속 글자 언어
};
