# pebble-navi — 네이버지도 길안내를 Pebble Time 2에

폰에서 네이버지도 **도보 길안내**를 시작하면, 시계에 "200m 앞 좌회전" 같은 안내가 방향 그림과 함께 뜨고 새 회전마다 진동합니다.

## 구성
- `helper/` 폰 도우미 앱 **길안내 도우미** (`dev.notaejung.navihelper`)
  - 알림 접근 권한으로 네이버지도(`com.nhn.android.nmap`) 알림 글자를 읽음
  - 길안내가 시작되면 시계 앱을 자동으로 열고, 안내를 PebbleKit Android 2로 보냄
  - 1단계 시험판: 네이버지도 알림을 모두 기록하고 '기록 보내기'로 공유할 수 있음
- `watch/` 시계 앱 **길안내** (emery, UUID `b84ad66b-72dc-4542-8d0a-6ab2ae65c82f`)
- `fakenmap/` 자동 시험용 가짜 네이버지도 알림 앱 (빌드 컴퓨터 가상 폰에서만)
- `ci/` 가상 폰 시험 스크립트, 고정 서명 열쇠

## 시계↔폰 약속 (messageKeys)
CMD=1 STATE=2 DIST=3 MAIN=4 SUB=5 DIR=6 VIBE=7
- 시계→폰 CMD 1 = 인사(지금 안내 달라)
- 폰→시계 STATE 0=기다림, 1=안내 중, 2=안내 끝
- DIR 0=모름 1=좌 2=우 3=직진 4=유턴 5=도착 6=횡단보도, VIBE 1=진동

## 내려받기
GitHub Actions가 빌드해서 [Releases latest](https://github.com/notaejung-dev/pebble-navi/releases/latest)에 `NaviHelper.apk`, `Navi.pbw`를 올립니다.
