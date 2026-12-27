# Play 스토어판 빌드

`-PstoreBuild=true`를 붙인 빌드만 스토어판이다. 평소 배포(`tools/release.sh`, OTA)는 그대로다.

## 1. 업로드 키 만들기 (본인이 한 번만)

에이전트는 키와 비밀번호를 만들지 않는다. 터미널에서 직접 한 줄 실행하고, 물어보는 비밀번호는 직접 정한다.

```bash
mkdir -p ~/.watchcoach && "$HOME/Documents/Default Project/안드로이드-에뮬레이터/jdk17/Contents/Home/bin/keytool" -genkeypair -v -keystore "$HOME/.watchcoach/upload.jks" -alias upload -keyalg RSA -keysize 4096 -validity 10000
```

`upload.jks`와 비밀번호는 저장소 밖 안전한 곳에 따로 하나 더 보관한다. 저장소에 넣지 않는다.
Play Console에서 Play 앱 서명을 켜면 이 키는 업로드 확인용이고, 잃어버리면 Google에 재설정을 신청한다.

## 2. 설정 파일

`~/.watchcoach/upload-signing.properties` (UTF-8, 따옴표 없이, `~`·`$HOME` 말고 절대 경로):

```properties
storeFile=/Users/<내 계정>/.watchcoach/upload.jks
storePassword=<키 저장소 비밀번호>
keyAlias=upload
keyPassword=<키 비밀번호. 위 명령대로 만들면 저장소 비밀번호와 같다>
```

비밀번호에 `\`가 있으면 `\\`로 쓴다. `chmod 600`으로 본인만 읽게 한다.

파일 위치는 `WATCHCOACH_SIGNING_PROPERTIES`로 바꿀 수 있고, 값은 환경변수
`WATCHCOACH_UPLOAD_STORE_FILE`, `WATCHCOACH_UPLOAD_STORE_PASSWORD`,
`WATCHCOACH_UPLOAD_KEY_ALIAS`, `WATCHCOACH_UPLOAD_KEY_PASSWORD`가 파일보다 앞선다.
하나라도 없으면 스토어 release 빌드는 이유를 말하고 멈춘다. 폰과 워치는 같은 키를 쓴다.

## 3. AAB 만들기

3D 묶음(`phone/src/main/assets/viewer3d/`, git에 없음)이 있는 작업 폴더에서:

```bash
export JAVA_HOME="$HOME/Documents/Default Project/안드로이드-에뮬레이터/jdk17/Contents/Home"
export ANDROID_HOME="$HOME/Documents/Default Project/안드로이드-에뮬레이터/android-sdk"
"$HOME/Documents/Default Project/안드로이드-에뮬레이터/gradle-8.11.1/bin/gradle" --offline -PstoreBuild=true :phone:bundleRelease :wear:bundleRelease
python3 tools/check_store_build.py
```

키 없이 내용만 확인할 때는 `-PunsignedStoreBuild=true`를 더한다. 그 파일은 올릴 수 없다.

결과: `phone/build/outputs/bundle/release/phone-release.aab`, `wear/build/outputs/bundle/release/wear-release.aab`.

## 개발판과 다른 점

- versionCode: 폰 `100000000 + versionCode`, 워치 `200000000 + versionCode`. 올릴 때마다 각 모듈의 `versionCode`를 올린다.
- 자체 업데이트, 설치 권한, 워치 시험용 화면·서비스가 없다.
- 폰 운동 서비스는 `specialUse`다. Play Console의 포그라운드 서비스 신고에 사유와 시연 영상을 낸다.
- release는 R8 축소와 리소스 축소를 쓴다.
- 개발판(디버그 키)과 서명이 달라 덮어 설치할 수 없다. 옮기기 전에 기록 백업이 필요하다.

## 앱 ID

스토어판(`-PstoreBuild=true`)의 앱 ID 는 `app.watchcoach.android` (폰·워치 동일, 첫 업로드 뒤에는 바꿀 수 없음). 개발판은 `dev.kyungmin.kcoach` 그대로라 한 기기에 함께 설치된다.
