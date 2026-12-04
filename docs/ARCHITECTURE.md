# UNWRITTEN STUDIO — Architecture

## Starting point

The original Empire Files desktop source was not available: the workspace was empty and no GitHub repositories
were linked to the account. The system was rebuilt from the specification. Documented preferences that were
carried over: Kokoro voice `am_michael` at speed 0.95, the UNWRITTEN character description, the five-user model
(30 videos/month default, unlimited admin), and the no-Wikipedia sourcing rule.

## Modules

| Module | Platform | Purpose |
|---|---|---|
| `core` | pure Kotlin/JVM (runs on Android unchanged) | The production engine: research, verification, story/hooks/script, QC, narration assembly, audio DSP, scene planning, motion graphics, character, compositor, subtitles, edit decisions, segmented render, final QA, thumbnails, packaging, users/quotas, pipeline orchestrator. |
| `app` | Android (Kotlin, Compose, NDK) | UI (Bulgarian), Room, WorkManager queue, llama.cpp JNI, TTS engines, MediaCodec/MediaMuxer render, device profiling and resource governor, model manager, MediaStore export. |
| `devharness` | JVM desktop | Runs the identical `core` pipeline with host back-ends (Java2D canvas, ffmpeg/x264, espeak-ng, fixture-replay LLM) to verify end-to-end production without a phone. |
| `androidcheck`, `uicheck` | JVM (verification only) | Type-check the Android code against the real Android framework (Robolectric `android-all`) and Compose Desktop when the Android SDK/Google Maven are unavailable. |

The key design decision: **all production logic lives in `core` behind small platform interfaces**
(`LlmEngine`, `TtsEngine`, `Canvas2D`, `EncoderFactory`, `Muxer`, `MediaProbe`, `Rasterizer`, `HttpClient`,
`ResourceGovernor`, `ModelSlot`, `UserRepository`, `Exporter`). The phone and the harness run the same code,
so everything except the platform adapters is tested off-device.

## Pipeline (19 stages, `core/pipeline/Orchestrator.kt`)

```
TOPIC_ANALYSIS → RESEARCH → SOURCE_VERIFICATION → STORY_DEVELOPMENT → HOOK_GENERATION → SCRIPT_GENERATION
→ SCRIPT_QC (+ packaging copy, visual ideas; LLM unloaded) → NARRATION (TTS loaded/unloaded)
→ VISUAL_PLANNING → VISUAL_PRODUCTION → CHARACTER_ANIMATION → VIDEO_EDITING → SUBTITLES → SOUND_DESIGN
→ THUMBNAIL → METADATA → RENDER (segmented, checkpointed) → FINAL_QC (auto-repair once) → EXPORT
```

* Every stage reads and writes JSON artifacts in `files/projects/<id>/` (`ProjectStore`, atomic writes).
  `project.json` records per-stage status, attempts, errors and summaries. A killed process resumes at the first
  stage that is not DONE. Narration resumes per sentence through a content-addressed cache. Rendering resumes
  per 30-second segment through `render_checkpoint.json`.
* Errors are `ProductionError(code, stage, message, recoverable, technical)` (see `ERROR_CODES.md`).
  Recoverable errors are retried up to 3 times with back-off, after releasing models to recover memory.
* Before each stage, `ResourcePolicy` checks thermal status, battery, free RAM (model size + 900 MB for LLM
  stages) and storage. Heavy stages **pause** (re-checking every 30 s) instead of crashing; storage shortfall
  fails with an explanation.
* Models are loaded **sequentially**: the LLM is resident only for the text stages, and the TTS only for narration.
  The renderer uses the hardware encoder and the GPU canvas, with no ML model resident.

## Storytelling engine (`core/story`)

1. **Angle selection.** The model proposes 3 angles with evidence IDs and a self-score. The final score blends the
   self-score (45%) with an evidence score (55%) computed from supporting-claim count and confidence. An angle
   without evidence scores 0, so the film never promises a revelation it cannot substantiate.
2. **Hooks.** 5 hooks, each with a different technique, are generated one call at a time (small models do better
   with one job per call). A judge call scores them on six criteria. Deterministic penalties cover greetings and
   filler, length outside the first 30 seconds, and figures not present in the evidence (−10). The best hook is
   selected.
3. **Structure.** An adaptive outline with chapter count derived from the word budget. The word budget is
   minutes × language words-per-minute × voice speed, reduced when evidence is thin (`Pacing.evidenceAdjustedWords`).
4. **Chapters** are written one per call with the outline, a rolling summary and a per-chapter evidence slice.
   `[C#]` citations are kept as data and stripped from speech.
5. **QC loop.** Deterministic lint covers: ungrounded numbers (critical), clichés, sentence length, question
   overuse, repeated openings, cross-chapter repetition, unattributed allegations, citation density, duration and
   hook length. An LLM editorial review scores each chapter and checks whether the central question is resolved.
   Weak chapters are rewritten and the rewrite is accepted only if it has no more critical issues. A final
   deterministic pass removes any sentence still containing an unsupported figure.

## Research engine (`core/research`)

The providers are SEC EDGAR (company tickers, submissions, XBRL company facts → real financial data series,
full-text search), CourtListener, Federal Register, GDELT (filtered to an allow-list of reputable outlets) and
OpenAlex. `SourcePolicy` blocks Wikipedia and its mirrors, classifies sources into the specified priority tiers,
and canonicalises URLs.

Pages are deduplicated with SimHash. Claims are extracted per source by the LLM and then verified
deterministically:

* Numbers and dates must appear in the source text, otherwise the claim is marked UNVERIFIED.
* Hedge words map a claim to ALLEGATION or ESTIMATE.
* Corroborating claims from independent sources are merged.
* CONFIRMED requires a high-tier source or two independent sources.
* Contradictions are claims about the same subject and year with figures that differ.

User notes are accepted as offline material, and `DATA:` lines become chart series. Offline runs are flagged in
the dossier, the script QC and the video description.

## Visual engine (`core/visual`, `core/character`)

`ScenePlanner` groups sentences into beats; tension cuts faster and somber chapters linger. Each beat's format is
chosen from what the narration actually says and the evidence behind it:

| Narration contains | Visual format |
|---|---|
| Real data series | Bar or line chart |
| Sourced money or percentage figure | Big number with source label |
| Two contrasted figures | Comparison |
| A dated event | Timeline |
| Places | Animated map |
| A cited primary document | Document close-up highlighting the real excerpt |
| A verbatim quote with a named speaker | Quote card |
| Three or more entities | Network |
| A strong short line | Kinetic typography |
| A presenter beat (≤12% of runtime) | UNWRITTEN presenter |
| Anything else | Procedural animated b-roll |

Rhythm rules prevent repetition. Kinetic text is capped at 20% of shots, so the film is not a still-image
slideshow. Every scene records its rationale.

The `Compositor` adds camera moves, six transition types, vignette, film grain, a watermark and burned-in
subtitles. It is stateless per frame, so any frame can be re-rendered for checkpoint recovery.

The presenter (`CharacterRenderer`) is a versioned vector reconstruction of the documented design. It has
5 poses, 5 expressions, 3 framings, blinking, breathing, cape sway and eye glow driven by narration timing.

## Audio (`core/audio`)

* Narration is built sentence by sentence with precise pauses, resampled to 48 kHz and measured with an
  EBU R128 meter.
* Music is synthesised on the device from mood-specific harmony, giving original and licence-free cues. Each
  chapter gets its own cue with crossfades. Sound effects are also synthesised.
* `Mixer` makes two passes. The first measures loudness. The second applies a sidechain ducking envelope from
  narration timing, keeps music at −21 dB under speech and −13 dB in gaps, normalises to −14 LUFS, and
  limits peaks to −1 dBFS with a look-ahead limiter.
* Processing is streamed in 0.1 s blocks, so an 18-minute mix never sits in RAM.

## Android specifics (`app`)

* **LLM:** llama.cpp vendored from the `llama-cpp-python` 0.3.16 source package (CPU backend), built by
  CMake/NDK for arm64 with `armv8.2-a+dotprod+fp16`. JNI passes UTF-8 bytes, streams tokens UTF-8-safely,
  applies the model's chat template, and reports prompt/completion token counts and timing. The bridge is
  smoke-tested on the host (`tools/jni_smoke_test`).
* **TTS:**
  * Android system TTS is always available (offline voices for en/es/de).
  * Kokoro and Piper run through sherpa-onnx as an optional build (`scripts/fetch_sherpa_onnx.sh`,
    `-Punwritten.sherpa=true`).
* **Video:** the hardware H.264 encoder draws through `Surface.lockHardwareCanvas()`, so frames go GPU → encoder
  with no CPU readback. Timestamps are rewritten from the frame counter.
* **Muxing:** `MediaMuxer` joins the segments without re-encoding and adds AAC 192 kbps audio.
* **Fallbacks:** a 1080p → 720p fallback applies if the encoder lacks support or a 1080p render fails.
* **QA:** final QA decodes the export with `MediaMetadataRetriever` (frames) and `MediaCodec` (audio).
* **Queue:** a single WorkManager chain processes jobs strictly one at a time as a foreground job
  (`dataSync` before Android 15, `mediaProcessing` from Android 15). Jobs survive process death, and jobs are
  re-queued after restart.
* **Storage:** Room holds users, usage, jobs, models, errors and benchmarks. Project content lives in files.
* **Security:**
  * App-private storage; backups and device transfer are disabled.
  * Credentials are in EncryptedSharedPreferences; profile PINs use PBKDF2 (120k iterations).
  * Model downloads use HTTPS from allow-listed hosts only and are checked against the publisher's SHA-256 from
    the Hugging Face API, with GGUF magic validation.
  * Archives are extracted with path-traversal protection.
  * There are no executable downloads, and research responses are size-capped.

## Why these choices

* **Software rendering through the Canvas API, not FFmpeg on Android.** ffmpeg-kit was retired in 2025.
  MediaCodec is the maintained, hardware-accelerated path on every Android device, needs no extra native
  binaries, and is royalty-safe.
* **Procedural motion graphics instead of on-device video diffusion.** Video diffusion models (e.g. 1–14B
  parameter text-to-video) do not fit the memory and thermal budget of a phone for 18 minutes of footage, and the
  S24 FE's Exynos 2400e lacks the Qualcomm QNN stack that mobile diffusion demos rely on. The engine renders real
  animation instead: charts, maps, documents, typography, b-roll and character. The `ImageGenerator` interface is
  ready for an on-device still-image model once one is benchmarked; stills are always labelled as stills.
* **Tagged-line LLM output instead of JSON.** Small local models break JSON often; line tags parse robustly and
  retry cleanly.
* **One model call per task.** This keeps prompts within a 4–8K context and makes failures local and retryable.
