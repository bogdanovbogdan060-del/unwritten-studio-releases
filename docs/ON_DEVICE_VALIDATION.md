# On-device validation steps (Galaxy S24 FE)

These steps could not be run from the cloud build host. Do them in order and record the results in
`MODEL_COMPATIBILITY.md` and `ACCEPTANCE_TEST_REPORT.md`.

## 1. Build and install
1. On a computer with Android Studio (or via the included GitHub Actions workflow), clone the repository and run
   `./gradlew :core:test :app:assembleRelease`. NDK 27.2 and CMake 3.22.1 are required; Android Studio installs
   them on request.
2. Optional, for Kokoro/Piper voices: run `scripts/fetch_sherpa_onnx.sh`, then build with
   `-Punwritten.sherpa=true`.
3. Install with `adb install app/build/outputs/apk/release/app-release.apk` (debug-key signed for sideloading).

## 2. First run
1. Open the app. The *Администратор* profile is created automatically. In *Администрация*, set a PIN and add up to
   4 more profiles (default quota 30/month).
2. *Настройки*: enter the SEC User-Agent as "Name contact@email". SEC requires this; without it, EDGAR research is
   skipped with a warning.
3. *AI модели*: check the device profile (SoC, RAM, GPU, encoders). Download Qwen3-4B-Instruct-2507 (≈2.5 GB, on
   Wi-Fi) and confirm the status says "SHA-256 matches publisher".
4. Run the benchmarks: LLM tokens/s, 1080p and 720p render. Watch the thermal status.

## 3. Component checks
| Check | How | Pass criterion |
|---|---|---|
| Model loading | Benchmark → LLM | tokens/s shown, no crash, RAM recovered after |
| System TTS | Глас → Preview (EN/ES/DE) | audible, offline (airplane mode) |
| Kokoro (if built) | Voice `kokoro:am_michael`, 0.95 | natural English voice |
| Encoder | Benchmark → Render 1080p | ≥ 30 fps ideal; < 10 fps → use 720p |
| Character | Персонаж → all poses/expressions | design matches the official reference |

## 4. Short production (5 min, online)
*Нов филм* → topic "The collapse of Enron", length 5 min → wait for completion. Check:
* the research dossier has SEC/court/regulatory sources and no Wikipedia;
* the script shows 5 scored hooks, citations and the editorial log;
* the quality report has no critical failures;
* the MP4 in Gallery → Movies/UNWRITTEN plays with narration, music, subtitles and charts.

## 5. Full acceptance (18 min)
Same as step 4 at 18 minutes, with the phone on the charger. Record:
* wall time per stage (in `production.log`);
* thermal pauses (P-RES-001 entries), peak battery drain;
* the final quality report.

Then run it once in **airplane mode** with notes pasted into the project. Offline production should complete and
flag "not live-verified".

## 6. Recovery
During RENDER, swipe the app away or reboot the phone. The job must resume and reuse committed segments (see
`render_checkpoint.json`). The finished MP4 must pass final QC.

## 7. Languages
Produce one short video each in Spanish and German. A native speaker should rate naturalness of the script and the
voice.
