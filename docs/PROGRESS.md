# Development progress

| Phase | Scope | State |
|---|---|---|
| 1 Architecture & foundation | Gradle multi-module, core engine interfaces, project store, error model | Done |
| 2 Android UI & storage | Compose UI (Bulgarian, 14 sections), Room, settings, profile gate | Written + type-checked; not run on device |
| 3 Local AI inference | llama.cpp vendored, JNI bridge, engine, model manager, downloads with SHA-256 | Bridge host-tested with a GGUF model; device pending |
| 4 Research & scriptwriting | Providers, verification, angles, 5 hooks, outline, chapters, editorial QC | Done (unit tests + harness with LLM test double) |
| 5 Narration | Sentence-level builder, cache/resume, normaliser, pronunciation, system TTS, sherpa-onnx option | Engine done; device voices pending |
| 6 Visual production | Scene planner, 15 formats, compositor, transitions, camera | Done (frames inspected) |
| 7 Character | Vector UNWRITTEN, poses/expressions/framings, versions/approval | Done (2D) |
| 8 Editing & rendering | EDL, segmented checkpointed renderer, MediaCodec/MediaMuxer, harness x264 | Done on host; device pending |
| 9 Sound & thumbnails | Procedural score, SFX, two-pass mixer, thumbnails with pixel readability | Done |
| 10 Users & administration | 5 profiles, quotas, PIN, usage/budget, admin UI | Logic tested; UI pending device |
| 11 QA & recovery | Final inspector, auto-repair, stage resume, render resume | Done (crash-resume test + harness) |
| 12 E2E testing & optimisation | Acceptance run on host; device acceptance | Host done; device pending |

See `ACCEPTANCE_TEST_REPORT.md` for the end-to-end run, and `ON_DEVICE_VALIDATION.md` for what remains.
