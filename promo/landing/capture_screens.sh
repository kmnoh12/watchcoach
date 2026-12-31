#!/bin/bash
# 홍보 페이지에 끼울 앱 화면을 8개 언어로 찍는다(윈도우). 결과: work/landing/cap/<언어>/. 이어서 python promo/landing/screens.py
cd "$(dirname "$0")/../.."
K="C:/Users/$USERNAME/Documents/Default Project/android-build-tools"
export JAVA_HOME="$K/jdk17" ANDROID_HOME="C:/Users/$USERNAME/AppData/Local/Android/Sdk"
D=phone/src/test/kotlin/dev/kyungmin/watchcoach/phone/ui/LandingCaptureTempTest.kt
trap 'rm -f "$D"' EXIT
cp promo/landing/capture_tests/LandingCaptureTempTest.kt "$D"
pick=(); for l in ${*:-Ko En Ja Es De Pt Hans Hant}; do pick+=(--tests "*.Landing${l}TempTest"); done
"$K/gradle-8.11.1/bin/gradle.bat" --offline --max-workers=3 -q -Proborazzi.test.record=true :phone:testDebugCompose "${pick[@]}"
