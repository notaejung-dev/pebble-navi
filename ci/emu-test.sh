#!/bin/bash
# 가상 안드로이드 폰(안드로이드 12)에서 자동 시험:
# 가짜 네이버지도(패키지 이름만 같음)가 길안내 알림을 띄우면 → 도우미가 글자를 읽어 안내로 해석하는지 확인
# (가상 폰에는 Pebble 앱·시계가 없으므로 시계 전송은 '연결 안 됨'이 정상)
set -x
OUT=ci-result
mkdir -p $OUT
adb wait-for-device
adb install -r helper/build/outputs/apk/debug/helper-debug.apk
adb install -r fakenmap/build/outputs/apk/debug/fakenmap-debug.apk
# 알림 접근 권한을 명령으로 켬 (실제 폰에서는 태정님이 설정 화면에서 켬)
adb shell cmd notification allow_listener dev.notaejung.navihelper/dev.notaejung.navihelper.NaviListener
adb shell am start -n dev.notaejung.navihelper/.MainActivity
sleep 6
adb logcat -c
# 1) 일반 글 알림: "200m 앞 좌회전"
adb shell am start -n com.nhn.android.nmap/dev.notaejung.fakenmap.FakeActivity --es cmd plain
sleep 4
# 2) 같은 알림이 거리만 바뀜: "150m 앞 좌회전" (새 회전 아님 → new=false 여야 함)
adb shell am start -n com.nhn.android.nmap/dev.notaejung.fakenmap.FakeActivity --es cmd plain --es title "'150m 앞 좌회전'"
sleep 4
# 3) 직접 그린 알림: 120m / 우회전 (새 회전 → new=true)
adb shell am start -n com.nhn.android.nmap/dev.notaejung.fakenmap.FakeActivity --es cmd custom
sleep 4
adb shell am start -n dev.notaejung.navihelper/.MainActivity
sleep 3
adb exec-out screencap -p > $OUT/1-guiding.png
# 4) 알림 지움 → 안내 끝
adb shell am start -n com.nhn.android.nmap/dev.notaejung.fakenmap.FakeActivity --es cmd cancel
sleep 4
adb shell am start -n dev.notaejung.navihelper/.MainActivity
sleep 3
adb exec-out screencap -p > $OUT/2-ended.png
# 5) 실제 네이버지도 기록과 같은 모양: 시작 → 오른쪽 방향 8m → 6m → 목적지 45m → 종료 → 알림 사라짐
nv() { adb shell am start -n com.nhn.android.nmap/dev.notaejung.fakenmap.FakeActivity --es cmd naver --es title "'$1'" --es text "'$2'"; sleep 3; }
nv "길안내를 시작합니다." "구미신당초등학교까지 이동"
nv "오른쪽 방향" "8m 남음"
nv "오른쪽 방향" "6m 남음"
nv "구미신당초등학교" "45m 남음"
adb shell am start -n dev.notaejung.navihelper/.MainActivity
sleep 3
adb exec-out screencap -p > $OUT/3-naver-dest.png
nv "길안내를 종료합니다." "구미신당초등학교 주변 도착"
adb shell am start -n com.nhn.android.nmap/dev.notaejung.fakenmap.FakeActivity --es cmd cancel
sleep 4
# 6) 지도 그림 바꾸기 시험: 가짜 지도 → 64색 → 묶기 → 풀기가 똑같이 돌아오는지 (실제 네이버 지도는 키가 있어야 해서 실기에서)
adb shell am start -n dev.notaejung.navihelper/.MainActivity --es auto maptest
sleep 4
adb shell input swipe 160 560 160 120 300
sleep 1
adb shell input swipe 160 560 160 120 300
sleep 2
adb exec-out screencap -p > $OUT/4-map-settings.png
# 7) 검색 답 풀기·네이버지도 도보 길찾기 주소 시험 (실제 검색은 키가 있어야 해서 실기에서)
adb shell am start -n dev.notaejung.navihelper/.MainActivity --es auto searchtest
sleep 3
adb logcat -d -s NAVI:I > $OUT/navi.log
adb logcat -d > $OUT/logcat-full.txt
cat $OUT/navi.log
PASS=1
grep -q "GUIDE dist=200m main=좌회전 .*dir=1 new=true" $OUT/navi.log || { echo "FAIL 1: 일반 알림 '200m 앞 좌회전'을 못 읽음"; PASS=0; }
grep -q "GUIDE dist=150m main=좌회전 .*dir=1 new=false" $OUT/navi.log || { echo "FAIL 2: 거리만 바뀐 알림을 새 회전으로 봄"; PASS=0; }
grep -q "GUIDE dist=120m .*dir=2 new=true" $OUT/navi.log || { echo "FAIL 3: 직접 그린 알림(120m 우회전)을 못 읽음"; PASS=0; }
grep -q "GUIDE END" $OUT/navi.log || { echo "FAIL 4: 알림이 사라져도 안내 끝을 모름"; PASS=0; }
grep -q "GUIDE dist= main=길안내 시작 sub=구미신당초등학교까지 이동 dir=0 new=true" $OUT/navi.log || { echo "FAIL 5: 네이버 시작 알림"; PASS=0; }
grep -q "GUIDE dist=8m main=오른쪽 방향 sub= dir=2 new=true" $OUT/navi.log || { echo "FAIL 6: 네이버 '오른쪽 방향 8m 남음'"; PASS=0; }
grep -q "GUIDE dist=6m main=오른쪽 방향 sub= dir=2 new=false" $OUT/navi.log || { echo "FAIL 7: 거리만 바뀐 네이버 알림"; PASS=0; }
grep -q "GUIDE dist=45m main=구미신당초등학교 sub=목적지까지 dir=7 new=true" $OUT/navi.log || { echo "FAIL 8: 목적지까지 남은 거리"; PASS=0; }
grep -q "GUIDE dist= main=도착 sub=구미신당초등학교 dir=5 new=true" $OUT/navi.log || { echo "FAIL 9: 네이버 종료(도착) 알림"; PASS=0; }
[ "$(grep -c 'GUIDE END' $OUT/navi.log)" -ge 2 ] || { echo "FAIL 10: 네이버 알림이 사라져도 안내 끝을 모름"; PASS=0; }
grep -q "MAPTEST ok .*even=true" $OUT/navi.log || { echo "FAIL 11: 지도 그림 바꾸기·묶기·풀기"; PASS=0; }
grep -q "SEARCHTEST ok n=2" $OUT/navi.log || { echo "FAIL 12: 검색 답 풀기·길찾기 주소"; PASS=0; }
if [ $PASS = 1 ]; then echo "PASS: 12가지 모두 통과 (네이버 알림 + 지도 그림 + 검색 답·길찾기 주소)" > $OUT/result.txt
else echo "FAIL: navi.log 확인" > $OUT/result.txt; fi
cat $OUT/result.txt
