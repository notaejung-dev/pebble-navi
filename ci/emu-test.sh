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
adb logcat -d -s NAVI:I > $OUT/navi.log
adb logcat -d > $OUT/logcat-full.txt
cat $OUT/navi.log
PASS=1
grep -q "GUIDE dist=200m main=좌회전 .*dir=1 new=true" $OUT/navi.log || { echo "FAIL 1: 일반 알림 '200m 앞 좌회전'을 못 읽음"; PASS=0; }
grep -q "GUIDE dist=150m main=좌회전 .*dir=1 new=false" $OUT/navi.log || { echo "FAIL 2: 거리만 바뀐 알림을 새 회전으로 봄"; PASS=0; }
grep -q "GUIDE dist=120m .*dir=2 new=true" $OUT/navi.log || { echo "FAIL 3: 직접 그린 알림(120m 우회전)을 못 읽음"; PASS=0; }
grep -q "GUIDE END" $OUT/navi.log || { echo "FAIL 4: 알림이 사라져도 안내 끝을 모름"; PASS=0; }
if [ $PASS = 1 ]; then echo "PASS: 가짜 네이버지도 알림 4가지 모두 맞게 처리" > $OUT/result.txt
else echo "FAIL: navi.log 확인" > $OUT/result.txt; fi
cat $OUT/result.txt
