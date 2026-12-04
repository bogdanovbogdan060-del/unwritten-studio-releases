#!/usr/bin/env bash
# Fetches the official sherpa-onnx Android runtime (Kokoro / Piper TTS) into app/libs/sherpa-onnx.
# Then build with:  ./gradlew :app:assembleRelease -Punwritten.sherpa=true
# VERIFY the release name for the chosen version at https://github.com/k2-fsa/sherpa-onnx/releases
set -euo pipefail
VER=${SHERPA_VERSION:-2.0.3}
ROOT=$(cd "$(dirname "$0")/.." && pwd); OUT="$ROOT/app/libs/sherpa-onnx"
mkdir -p "$OUT/kotlin/com/k2fsa/sherpa/onnx" "$OUT/jniLibs"
TMP=$(mktemp -d)
curl -fL "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$VER/sherpa-onnx-v$VER-android.tar.bz2" -o "$TMP/android.tar.bz2"
tar xjf "$TMP/android.tar.bz2" -C "$TMP"
# ABIs to bundle (phones: arm64-v8a; emulator tests also need x86_64): SHERPA_ABIS="arm64-v8a x86_64"
for ABI in ${SHERPA_ABIS:-arm64-v8a}; do
  SRC=$(find "$TMP" -type d -name "$ABI" | head -1)
  [ -n "$SRC" ] || { echo "sherpa-onnx $VER has no $ABI libraries" >&2; exit 1; }
  cp -r "$SRC" "$OUT/jniLibs/"
done
curl -fL "https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v$VER/sherpa-onnx/kotlin-api/Tts.kt" -o "$OUT/kotlin/com/k2fsa/sherpa/onnx/Tts.kt"
echo "sherpa-onnx $VER installed to $OUT (licence: Apache-2.0)."
