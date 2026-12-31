#!/bin/bash
# 스토어 그림에 끼울 앱 화면을 여섯 언어(de es ja pt-BR zh-Hans zh-Hant)로 찍는다(윈도우). 결과: raw/phone, raw/wear. 이어서 python make.py
cd "$(dirname "$0")/../../.."
K="C:/Users/$USERNAME/Documents/Default Project/android-build-tools"
export JAVA_HOME="$K/jdk17" ANDROID_HOME="C:/Users/$USERNAME/AppData/Local/Android/Sdk"
T=promo/store/C/raw/capture_tests
P=phone/src/test/kotlin/dev/kyungmin/watchcoach/phone/ui/StoreLangCaptureTempTest.kt
W=wear/src/test/kotlin/dev/kyungmin/watchcoach/wear/StoreWearLangCaptureTempTest.kt
trap 'rm -f "$P" "$W"' EXIT
cp "$T/StoreLangCaptureTempTest.kt" "$P"; cp "$T/StoreWearLangCaptureTempTest.kt" "$W"
p=(); w=(); for l in De Es Ja Pt Hans Hant; do p+=(--tests "*.StoreLang${l}TempTest"); w+=(--tests "*.StoreWearLang${l}TempTest"); done
"$K/gradle-8.11.1/bin/gradle.bat" --offline --max-workers=3 --continue -q -Proborazzi.test.record=true \
  :phone:testDebugCompose "${p[@]}" :wear:testDebugUnitTest "${w[@]}"
python promo/store/C/fill_body.py
