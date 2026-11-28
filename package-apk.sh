#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_JAR:?}" "${BUILD_TOOLS:?}" "${LLVM_STRIP:?}" "${DEPS:?}" "${NATIVE_DIR:?}" "${APK_OUTPUT:?}" "${BUNDLED_MODELS:?}"
signing_dir=${APK_SIGNING_DIR:-/workspace/shared/.smolchat-offline-signing}
[[ -f "$signing_dir/release.p12" && -f "$signing_dir/password" && -f "$signing_dir/certificate.sha256" ]]
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
mkdir -p "$stage"/{java,apk,assets,payload/assets/models}
cp -R assets/. "$stage/assets/"
unzip -oq "$DEPS/pdf.aar" 'assets/*' -d "$stage"
javac --release 8 -cp "$ANDROID_JAR:$DEPS/ocr/classes.jar:$DEPS/pdf/classes.jar" \
    -d "$stage/java" src/dev/smolchat/*.java
jar cf "$stage/app.jar" -C "$stage/java" .
"$BUILD_TOOLS/d8" --release --min-api 28 --lib "$ANDROID_JAR" --output "$stage/apk" \
    "$stage/app.jar" "$DEPS/ocr/classes.jar" "$DEPS/pdf/classes.jar" "$DEPS"/bc/*.jar
"$BUILD_TOOLS/aapt2" compile --dir res -o "$stage/res.zip"
"$BUILD_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest AndroidManifest.xml -A "$stage/assets" \
    -o "$stage/base.apk" "$stage/res.zip"
for abi in arm64-v8a x86_64; do
    mkdir -p "$stage/apk/lib/$abi"
    cp "$DEPS/ocr-libs/jni/$abi/"*.so "$stage/apk/lib/$abi/"
    "$LLVM_STRIP" --strip-unneeded "$NATIVE_DIR-$abi/libsmolchat.so" -o "$stage/apk/lib/$abi/libsmolchat.so"
done
(
    cd "$stage/apk"
    zip -q -9 "$stage/base.apk" classes*.dex
    zip -q -6 -r "$stage/base.apk" lib
)
(
    cd "$stage/payload"
    for model in smollm2-360m-q4.gguf smolvlm-256m-q5_1.gguf smolvlm-projector-q8.gguf; do
        test -f "$BUNDLED_MODELS/$model"
        ln -s "$BUNDLED_MODELS/$model" "assets/models/$model"
        zip_models+=("assets/models/$model")
    done
    zip -q -0 "$stage/base.apk" "${zip_models[@]}"
)
"$BUILD_TOOLS/zipalign" -P 16 -f 4 "$stage/base.apk" "$stage/aligned.apk"
rm "$stage/base.apk"
"$BUILD_TOOLS/apksigner" sign --ks "$signing_dir/release.p12" --ks-key-alias smolchat-offline-release \
    --ks-pass "file:$signing_dir/password" --v4-signing-enabled false --out "$stage/signed.apk" "$stage/aligned.apk"
"$BUILD_TOOLS/zipalign" -c -P 16 4 "$stage/signed.apk"
actual=$("$BUILD_TOOLS/apksigner" verify --print-certs "$stage/signed.apk" |
    awk '/certificate SHA-256 digest/ {print $NF}')
[[ "$actual" == "$(cat "$signing_dir/certificate.sha256")" ]]
mv "$stage/signed.apk" "$APK_OUTPUT"
