#!/bin/bash
# Makes the Play upload key and its signing settings once. Kyungmin runs it and picks the password himself.
set -eu
umask 077
DIR="${WATCHCOACH_KEY_DIR:-$HOME/.watchcoach}"
KEYTOOL="$HOME/Documents/Default Project/안드로이드-에뮬레이터/jdk17/Contents/Home/bin/keytool"
KEY="$DIR/upload.jks"
SETTINGS="$DIR/upload-signing.properties"
if [ -e "$KEY" ] || [ -e "$SETTINGS" ]; then
  echo "이미 만든 열쇠가 있어서 그대로 뒀어: $DIR"
  exit 1
fi
echo "새 비밀번호를 정해서 입력해 (영어·숫자·기호 8자 이상, 화면에는 안 보여)"
IFS= read -rs -p "비밀번호: " PW; echo
IFS= read -rs -p "한 번 더: " AGAIN; echo
[ "$PW" = "$AGAIN" ] || { echo "두 번이 서로 달라. 다시 실행해 줘"; exit 1; }
[ "${#PW}" -ge 8 ] || { echo "8자보다 짧아. 다시 실행해 줘"; exit 1; }
if printf '%s' "$PW" | LC_ALL=C grep -q '[^!-~]'; then echo "한글이나 띄어쓰기는 못 써. 다시 실행해 줘"; exit 1; fi
mkdir -p "$DIR"
PW="$PW" "$KEYTOOL" -genkeypair -keystore "$KEY" -storetype PKCS12 -alias upload -keyalg RSA -keysize 4096 \
  -validity 10000 -dname "CN=WatchCoach" -storepass:env PW -keypass:env PW
ESCAPED="${PW//\\/\\\\}"
printf 'storeFile=%s\nstorePassword=%s\nkeyAlias=upload\nkeyPassword=%s\n' "$KEY" "$ESCAPED" "$ESCAPED" > "$SETTINGS"
echo "다 됐어! 비밀번호와 $KEY 파일은 다른 안전한 곳에도 하나 더 보관해 줘"
