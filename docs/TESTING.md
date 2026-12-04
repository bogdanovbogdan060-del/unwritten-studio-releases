# Tests

| Kind | What | How | Result in this delivery |
|---|---|---|---|
| Unit (JVM) | 28 tests: sentence splitting, number normalisation (EN/ES/DE), SimHash dedup, tagged-output parsing, source policy (Wikipedia blocked), SEC submissions/XBRL/GDELT parsers, claim grounding/merging/contradictions, offline research, 5-hook generation & penalties, citation extraction, unsupported-figure removal, pacing, EBU R128 loudness (1 kHz reference), WAV round-trip, resampler, limiter ceiling, mixer loudness & ducking, music determinism, all SFX audible, narration timing & cache resume, normaliser per language, scene plan continuity/variety/sourced numbers, subtitle constraints, quotas/admin/5-profile limit/PIN, segmented render crash-resume | `./gradlew :core:test` | **28/28 pass** |
| Native integration (host) | llama.cpp JNI: load, missing-model error, chat template, tokenisation, sampling with UTF-8-safe streaming callback, greedy decoding, stats, free | `tools/jni_smoke_test/run.sh` (tiny random-weight GGUF) | **Pass** |
| Type-check (Android) | Platform layer vs Android framework; full app incl. Compose UI | `./gradlew :androidcheck:compileKotlin :uicheck:compileKotlin -PandroidAll=<android-all.jar>` | **Pass** (8 real errors found and fixed) |
| End-to-end (host) | Full 19-stage production of an ~18-minute documentary to MP4 with final inspection | devharness (see README) | See `ACCEPTANCE_TEST_REPORT.md` |
| Emulator | — | — | **Not executed** (no KVM / no SDK on build host) |
| Physical device | — | `ON_DEVICE_VALIDATION.md` | **Not executed** |
