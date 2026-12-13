# pebble-navi — Naver Map walking directions on Pebble Time 2

Start **walking directions** in Naver Map on your phone, and your Pebble Time 2 shows turn-by-turn guidance like "Turn left in 200 m" with an arrow, vibrating at every new turn.

> 한국어 설명은 [아래](#pebble-navi--네이버지도-길안내를-pebble-time-2에)에 있습니다.
>
> Unofficial personal project. Not affiliated with or endorsed by Naver. Naver Map works mainly in South Korea, and the helper reads its Korean notification text.

## How it works
- **Phone helper app (`helper/`)**: with notification access, it reads the text of Naver Map (`com.nhn.android.nmap`) navigation notifications, opens the watch app automatically when guidance starts, and sends each instruction to the watch with PebbleKit Android 2.
- **Watch app (`watch/`)**: shows the distance, instruction and a direction arrow; vibrates on each new turn.

## Requirements
- Pebble Time 2 (`emery` platform)
- Android phone with the Pebble app and Naver Map

## Download
Get `NaviHelper.apk` and `Navi.pbw` from [Releases → latest](https://github.com/notaejung-dev/pebble-navi/releases/latest).
Both are built automatically by GitHub Actions.

## Status
Experimental. Issues and pull requests are welcome.

## License
MIT — see [LICENSE](LICENSE).

---

# pebble-navi — 네이버지도 길안내를 Pebble Time 2에

폰에서 네이버지도 **도보 길안내**를 시작하면, 시계에 "200m 앞 좌회전" 같은 안내가 방향 그림과 함께 뜨고 새 회전마다 진동합니다.

## 구성
- `helper/` 폰 도우미 앱 **길안내 도우미** (`dev.notaejung.navihelper`)
  - 알림 접근 권한으로 네이버지도(`com.nhn.android.nmap`) 알림 글자를 읽음
  - 길안내가 시작되면 시계 앱을 자동으로 열고, 안내를 PebbleKit Android 2로 보냄
  - 1단계 시험판: 네이버지도 알림을 모두 기록하고 '기록 보내기'로 공유할 수 있음
- `watch/` 시계 앱 **길안내** (emery, UUID `b84ad66b-72dc-4542-8d0a-6ab2ae65c82f`)
- `fakenmap/` 자동 시험용 가짜 네이버지도 알림 앱 (빌드 컴퓨터 가상 폰에서만)
- `ci/` 가상 폰 시험 스크립트 (서명 열쇠는 GitHub Secrets에 보관)

## 시계↔폰 약속 (messageKeys)
CMD=1 STATE=2 DIST=3 MAIN=4 SUB=5 DIR=6 VIBE=7
- 시계→폰 CMD 1 = 인사(지금 안내 달라)
- 폰→시계 STATE 0=기다림, 1=안내 중, 2=안내 끝
- DIR 0=모름 1=좌 2=우 3=직진 4=유턴 5=도착 6=횡단보도, VIBE 1=진동

## 내려받기
GitHub Actions가 빌드해서 [Releases latest](https://github.com/notaejung-dev/pebble-navi/releases/latest)에 `NaviHelper.apk`, `Navi.pbw`를 올립니다.

## GMap (gmap/)
Google Maps watchapp for Pebble Time 2 (emery): map, zoom, place search, routes, voice search via Soniox.
API keys are not in the app: enter the Google API key (Maps Static, Places (New), Routes) and the Soniox key in the Pebble app → GMap settings. `GMap.pbw` is built by CI and published in the latest release.
