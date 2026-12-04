# Acceptance test report — build host run (2026-12-02)

**Type: end-to-end integration test on the Linux build host — NOT a physical-device test.**
It exercises the production engine, which runs unchanged on Android, with host back-ends:

* **Language model: fixture-replay TEST DOUBLE.** The angles, hooks, outline, chapters, reviews and packaging were
  authored as test data. Claim extraction was deterministic sentence extraction. No local LLM ran, because
  Hugging Face was blocked.
* **Narration:** espeak-ng (robotic; the phone uses system TTS or Kokoro).
* **Research:** offline mode, with research notes compiled from the public record on Enron. SEC, court and press
  endpoints were blocked.
* **Rendering:** Java2D canvas with ffmpeg/libx264 instead of Android Canvas with MediaCodec.

Topic: "The collapse of Enron" · English · target 18 min · 1920×1080 @ 30 fps.

## Acceptance steps (spec §45)
| # | Step | Result |
|---|---|---|
| 1 | Accept topic | ✅ |
| 2 | Research (internet) | ⚠️ offline path only (network blocked); 5 sources from notes, 59 claims, all flagged not live-verified; Wikipedia check passed |
| 3 | Generate five hooks | ✅ 5 techniques, model-judged + deterministic penalties |
| 4 | Select strongest hook | ✅ unexpected-revelation hook |
| 5 | Complete script | ✅ 9 chapters, 2,315 words (+ hook), cited claim IDs |
| 6 | Evaluate & improve | ✅ 2 review passes; chapter 4 rewritten (score 4 → accepted rewrite); lint 74/76 |
| 7 | Narration locally | ✅ 18.6 min track, 139 wpm measured (espeak-ng) |
| 8 | Scene plan | ✅ 128 shots, 11 formats (b-roll, kinetic text, presenter, title cards, big numbers, timeline, document, network, chart, map, quote), each with rationale |
| 9 | Local visual assets | ✅ procedural (no AI image model installed — stated in stage summary) |
| 10 | Real moving sequences | ✅ every shot animated (frozen-video check: longest static 4 s) — motion graphics, not AI video |
| 11 | UNWRITTEN integrated | ✅ 18 presenter scenes (140 s), poses/expressions vary by chapter mood |
| 12 | Subtitles | ✅ 257 cues burned in + SRT/VTT; 0 overlaps, 0 over 2×42 chars, 0 above 22 chars/s |
| 13 | Music & SFX | ✅ 10 procedural score cues, 24 effects; music −21 dB under speech |
| 14 | Assemble | ✅ |
| 15 | Render MP4 locally | ✅ 38 checkpointed 30 s segments, 16–20 fps software encode |
| 16 | Inspect export | ✅ 100/105 checks passed, 0 critical |
| 17 | Save project | ✅ all artifacts in project directory |

## Output (verified independently with ffprobe and ffmpeg ebur128)
* `final.mp4`: **1120.4 s (18 min 40 s)**, H.264 1920×1080 30 fps, AAC 48 kHz stereo, 1.15 GB, **−14.7 LUFS**
  integrated (pipeline meter: −14.6), sample peak −0.55 dBFS.
* QA:
  * 560 sampled frames all decodable; no black sections; longest static run 4 s.
  * 0/37 sampled narration onsets out of sync.
  * Audio and video lengths aligned to 10 ms.
* Thumbnails: 3 variants ranked by measured contrast at 168×94 (best 16.5:1).
* Metadata: 5 titles, description with on-device-production disclosure and offline warning, 10 YouTube chapter
  stamps, keywords. Awaiting user approval.

## Warnings reported (genuine)
* Chapter 5: only 2 of 6 paragraphs cite evidence.
* Chapter 9: 1 sentence repeats earlier material (an intentional callback, flagged anyway).
* 0 confirmed claims and no live verification (offline run).
* Longest shot 20.1 s (above the 16 s guideline).

## Wall time on host (4 vCPU)
* Script stages: <1 s (test double).
* Narration: 32 s.
* Planning, edit and subtitles: <1 s.
* Mix (two-pass, 18.7 min): 66 s.
* Render: 32 min.
* Final QC: 69 s.
* **Total: 34.3 min.**

## What this does NOT prove
* Writing quality of a real local model.
* Narration quality of Kokoro or system voices.
* Android build, MediaCodec throughput, thermal behaviour and memory on the S24 FE.
* Live research.

See `ON_DEVICE_VALIDATION.md`.
