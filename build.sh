#!/usr/bin/env bash
# 现代 Xposed API（libxposed API 102）模块构建：aapt2 -> javac -> d8 -> zip -> zipalign -> apksigner
set -eo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8
cd "$(dirname "$0")"

SDK="${ANDROID_SDK_ROOT:-/usr/lib/android-sdk}"
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
LIBJAR="$PWD/libs/libxposed-api-102.jar"
OUT=build
VER=2.8.2
KS_PATH="${WXEXPORT_KS:-/tmp/build/ks/zaka.jks}"
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/meta/META-INF/xposed"

echo "[1/7] aapt2 编译资源（图标、颜色与主题资源）"
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"

echo "[2/7] aapt2 链接清单与资源（生成 R.java）"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$ANDROID_JAR" --manifest AndroidManifest.xml --java "$OUT/gen" "$OUT/res.zip"

echo "[3/7] 编译模块（compileOnly 依赖 libxposed API 102）"
# 将离线阅读器编入模块，导出时无需访问 APK 资源或额外的 JS 文件。
{
  echo 'package io.github.x0wlx.wxexport;'
  echo 'final class ChatScript { static final String SOURCE ='
  sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' -e 's/^/"/' -e 's/$/\\n" +/' web/chat.js
  echo '""; }'
} > "$OUT/gen/ChatScript.java"
javac -J-Xmx256m -nowarn -encoding UTF-8 -source 11 -target 11 -classpath "$ANDROID_JAR:$LIBJAR" -d "$OUT/classes" $(find src "$OUT/gen" -name '*.java')

echo "[4/7] d8 生成 dex"
java -Xmx256m -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --min-api 26 --lib "$ANDROID_JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

echo "[5/7] 塞进 APK（classes.dex + META-INF/xposed 模块声明）"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q -X "../unsigned.apk" classes.dex)
cp module_meta/module.prop module_meta/java_init.list module_meta/scope.list "$OUT/meta/META-INF/xposed/"
(cd "$OUT/meta" && zip -q -X -r "../unsigned.apk" META-INF)

echo "[6/7] 对齐"
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[7/7] 签名"
if [ ! -f "$KS_PATH" ]; then
  mkdir -p "$(dirname "$KS_PATH")"
  keytool -J-Xmx128m -genkeypair -keystore "$KS_PATH" -storepass zakazaka -keypass zakazaka \
      -alias zaka -keyalg RSA -keysize 2048 -validity 10000 \
      -dname "CN=Zaka, OU=Dev, O=Zaka, L=SH, S=SH, C=CN" >/dev/null 2>&1
fi
java -Xmx256m -jar "$BT/lib/apksigner.jar" sign --ks "$KS_PATH" --ks-pass pass:zakazaka --key-pass pass:zakazaka \
    --out "$OUT/WeChatExport-v$VER.apk" "$OUT/aligned.apk"
java -Xmx256m -jar "$BT/lib/apksigner.jar" verify --verbose "$OUT/WeChatExport-v$VER.apk" && echo "签名 OK"
ls -la "$OUT/WeChatExport-v$VER.apk"
