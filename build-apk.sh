#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
: "${SDK:?Set ANDROID_SDK_ROOT to your Android SDK}"
NDK=${ANDROID_NDK_HOME:-$SDK/ndk/27.2.12479018}
TOOLS=${ANDROID_BUILD_TOOLS:-$SDK/build-tools/35.0.0}
JAR=$SDK/platforms/android-35/android.jar
case "$(uname -s)" in
  Linux) HOST=linux-x86_64 ;;
  Darwin) HOST=darwin-x86_64 ;;
  *) echo 'Run this script on Linux or macOS.' >&2; exit 1 ;;
esac
CC=$NDK/toolchains/llvm/prebuilt/$HOST/bin
OUT=$PWD/build/android
mkdir -p "$OUT"
WORK=$(mktemp -d "$OUT/tmp.XXXXXXXX")
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/classes" "$WORK/res/drawable" "$WORK/lib/arm64-v8a" "$WORK/lib/x86_64"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC/aarch64-linux-android24-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$CC/x86_64-linux-android24-clang"
export CARGO_TARGET_DIR=${CARGO_TARGET_DIR:-$PWD/target}
for target in aarch64-linux-android x86_64-linux-android; do
  RUSTFLAGS='-C link-arg=-Wl,-z,max-page-size=16384' cargo build --locked --release --target "$target"
done
cp "$CARGO_TARGET_DIR"/aarch64-linux-android/release/liboutliner.so "$WORK/lib/arm64-v8a/"
cp "$CARGO_TARGET_DIR"/x86_64-linux-android/release/liboutliner.so "$WORK/lib/x86_64/"
cp launcher.xml "$WORK/res/drawable/"
"$TOOLS/aapt2" compile --dir "$WORK/res" -o "$WORK/res.zip"
"$TOOLS/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -o "$WORK/unsigned.apk" "$WORK/res.zip"
javac -encoding UTF-8 --release 8 -classpath "$JAR" -d "$WORK/classes" MainActivity.java
jar cf "$WORK/classes.jar" -C "$WORK/classes" .
"$TOOLS/d8" --release --min-api 24 --lib "$JAR" --output "$WORK" "$WORK/classes.jar"
(cd "$WORK" && zip -q -0 unsigned.apk classes.dex lib/arm64-v8a/liboutliner.so lib/x86_64/liboutliner.so)
"$TOOLS/zipalign" -P 16 -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
KEYSTORE=${OUTLINER_DEBUG_KEYSTORE:-$HOME/.android/debug.keystore}
if [[ ! -f "$KEYSTORE" ]]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias androiddebugkey -dname 'CN=Android Debug,O=Android,C=US' -keyalg RSA -keysize 2048 -validity 10000
fi
APK="$OUT/outliner-rust-debug.apk"
"$TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-key-alias androiddebugkey --ks-pass pass:android \
  --key-pass pass:android --out "$WORK/signed.apk" "$WORK/aligned.apk"
"$TOOLS/apksigner" verify --verbose "$WORK/signed.apk"
mv -f "$WORK/signed.apk" "$APK"
printf 'Built %s\n' "$APK"
