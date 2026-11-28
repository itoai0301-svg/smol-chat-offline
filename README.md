# Smol Chat Offline

Smol Chat is an Android app for local text chat, photo questions, document attachments, OCR, and phone tools. It uses SmolLM2-360M-Instruct for chat and SmolVLM-256M-Instruct for images. Connections, device readings, and model inference stay on the phone.

The current source is **1.1 Tool Test**. SmolLM2 selects battery, storage, or network when it recognizes a related question. The app shows the raw Android result next to the model's interpretation. In the offline-network test, SmolLM2 could still incorrectly say that browsing was available. The Phone tools menu also provides direct Android readings. This version targets Android 14 and supports 64-bit Android 9 and later.

## Build on Linux

Install JDK 17, Android SDK platform 35, Build Tools 35.0.0, NDK r28c, CMake 3.22 or later, Ninja, Python 3, and the command-line ZIP tools. Check out llama.cpp at tag `b6440` and point `LLAMA_SOURCE` to that checkout.

Build the JNI libraries for both Android architectures:

```bash
for abi in arm64-v8a x86_64; do
  cmake -S native -B "${NATIVE_DIR}-${abi}" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-28 \
    -DANDROID_STL=c++_static -DLLAMA_SOURCE="$LLAMA_SOURCE"
  cmake --build "${NATIVE_DIR}-${abi}" --target smolchat
done
```

Set `NATIVE_DIR` to an absolute build directory prefix and `ANDROID_NDK` to the r28c installation. Prepare the Java and OCR dependencies in an absolute `DEPS` directory:

- Tesseract4Android 4.9.0 AAR from JitPack under `com/github/adaptech-cz/Tesseract4Android/tesseract4android`. Extract its `classes.jar` to `ocr/classes.jar` and its `jni/` directory to `ocr-libs/jni/`.
- `com.tom-roush:pdfbox-android:2.0.27.0` as `pdf.aar`, with its `classes.jar` also extracted to `pdf/classes.jar`.
- Bouncy Castle `bcprov-jdk15to18`, `bcpkix-jdk15to18`, and `bcutil-jdk15to18`, all version 1.72, in `bc/`.

Set `BUNDLED_MODELS` to an absolute directory holding `smollm2-360m-q4.gguf`, `smolvlm-256m-q5_1.gguf`, and `smolvlm-projector-q8.gguf`. The app verifies them against the hashes in [ModelFiles.java](src/dev/smolchat/ModelFiles.java). Upstream model revisions and the vision quantization are recorded in [bundled-models.txt](assets/licenses/bundled-models.txt).

Set `ANDROID_JAR` to the API 35 `android.jar`, `BUILD_TOOLS` to the Build Tools directory, `LLVM_STRIP` to the NDK's `llvm-strip`, and `APK_OUTPUT` to an absolute output filename. Set `APK_SIGNING_DIR` to a private directory outside the checkout that contains `release.p12`, `password`, and `certificate.sha256`. The script expects the keystore alias `smolchat-offline-release` and the signing certificate's SHA-256 as plain hex. An update to an installed Smol Chat Offline release requires the original signing key and a higher version code.

Run `./package-apk.sh` with those variables exported. It packages the models, aligns the APK, signs it, and checks the release certificate.

## Example-memory experiment

The [12-case results](evaluation/example-memory/results.json) compare the current prompt with the same prompt plus [worked tool-result examples](evaluation/example-memory/examples.json). With the same recorded or synthetic Android reading and sampling seed in both runs, fully correct answers increased from **7/12** to **11/12**. The remaining partial answer omitted that charging was paused. This experiment ran on the build machine. Its examples are research material and are separate from the app's current answer prompt.
