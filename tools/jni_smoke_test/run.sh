#!/usr/bin/env bash
# Host-side smoke test of the native LLM bridge (app/src/main/cpp) against the vendored llama.cpp.
# Requires: cmake, ninja, g++, JDK, python3 with numpy, and llama.cpp's gguf-py (GGUF_PY=path).
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd); ROOT=$(cd "$HERE/../.." && pwd); B=${BUILD_DIR:-/tmp/unwritten_llm_build}
cmake -S "$ROOT/app/src/main/cpp" -B "$B" -G Ninja -DCMAKE_BUILD_TYPE=Release >/dev/null && ninja -C "$B" >/dev/null
cd "$HERE" && python3 mkmodel.py && javac -d "$B/classes" studio/unwritten/app/llm/LlamaNative.java JniTest.java
java -Dlib="$B/libunwritten_llm.so" -cp "$B/classes" JniTest
