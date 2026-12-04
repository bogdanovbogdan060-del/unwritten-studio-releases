# UNWRITTEN STUDIO

Autonomous, on-device documentary production for Android: **one topic → one complete documentary MP4.**

Research → verification → story angle → 5 scored hooks → full script with citations → editorial QC → local
narration → meaning-driven visual plan → motion graphics + UNWRITTEN presenter → edit → subtitles → original score
and sound design → thumbnail and YouTube packaging → hardware H.264 render → automated final inspection → export.

The interface is in Bulgarian. Videos are produced in English (default), Spanish or German.

## Repository layout
```
core/        Production engine (pure Kotlin, runs on Android and JVM) + unit tests
app/         Android app: Compose UI, Room, WorkManager, llama.cpp JNI (app/src/main/cpp), MediaCodec render
devharness/  Runs the same pipeline on a Linux/macOS host (Java2D, ffmpeg, espeak-ng) for end-to-end testing
tools/       JNI smoke test for the native LLM bridge
scripts/     Optional sherpa-onnx (Kokoro/Piper) fetcher
docs/        Architecture, requirements checklist, progress, limitations, model report, validation, errors, tests
```

## Build
* **Engine tests (any JDK 17+ machine):** `./gradlew :core:test`
* **Android APK** (needs Android SDK 35, NDK 27.2, CMake 3.22.1):
  `./gradlew :app:assembleRelease`, which writes `app/build/outputs/apk/release/`.
  The GitHub Actions workflow in `.github/workflows/build.yml` does this automatically on push.
* **Kokoro/Piper voices (optional):** `scripts/fetch_sherpa_onnx.sh`, then add `-Punwritten.sherpa=true`.
* **Host end-to-end run:**
  ```
  ./gradlew :devharness:installDist
  ./devharness/build/install/devharness/bin/devharness run --topic "The collapse of Enron" \
     --notes devharness/fixtures/enron_notes.txt --fixture devharness/fixtures/enron_fixture.json --out run
  ```
  The harness uses a **fixture-replay test double** for the language model and espeak-ng for speech. It verifies
  the pipeline mechanics, not local-model writing quality.

## Status
Read `docs/KNOWN_LIMITATIONS.md` first. In short: the engine and an 18.7-minute end-to-end render are verified on
the build host. The Android app is written and type-checked but **has not yet been built or run on a phone**,
because the build host could not reach Google's Android SDK servers. `docs/ON_DEVICE_VALIDATION.md` lists the
remaining steps.

## Licences
Code: proprietary to the project owner. Bundled third-party components:
* llama.cpp: MIT
* Inter and Caladea fonts: SIL OFL 1.1

Models are downloaded under their own licences, shown in the Model Manager. The music and sound effects are
synthesised by the app.
