# Requirements checklist

Legend:
* ✅ implemented and verified on the build host (unit test or end-to-end harness run)
* 🟡 implemented, type-checked, **needs on-device validation**
* ⚠️ partial
* ❌ not done

| § | Requirement | Status | Where / evidence |
|---|---|---|---|
| 1 | Name, premium dark black & gold identity | ✅/🟡 | `ui/theme`, rendered frames, icon |
| 2 | S24 FE target; detect and benchmark real hardware | 🟡 | `DeviceProfiler`, `Benchmarks` (device results pending) |
| 3 | Core pipeline on device, no mandatory cloud | ✅ design / 🟡 device | All inference/render local; network only for research and downloads |
| 3 | Offline production after downloads | ✅ harness | Offline research path + local engines; flagged in outputs |
| 4 | End-to-end automation, structured stage data | ✅ | `PipelineOrchestrator`, 19 stages, JSON artifacts |
| 4 | Optional advanced controls | 🟡 | New Video → advanced |
| 5 | Research providers (filings, courts, regulators, press, academic) | 🟡 | SEC EDGAR + XBRL, CourtListener, Federal Register, GDELT, OpenAlex; parsers unit-tested, live calls not reachable here |
| 5 | Never Wikipedia | ✅ | `SourcePolicy` + test + QC check |
| 6 | Collection, ranking, dedup, claim mapping, contradictions, date/number verification, confidence, categories | ✅ | `ResearchEngine`, `ClaimVerifier`, tests |
| 6 | Research dossier per video | ✅ | `research_dossier.md` |
| 7–8 | Angle analysis, compare alternatives, strongest evidence-supported | ✅ | `StoryEngine.selectAngle` (evidence-weighted) |
| 9 | 5 hooks, different techniques, 6-criteria scoring, select best, no unsupported promises | ✅ | `generateHooks`/`scoreHooks`, test |
| 10 | ~18 min adaptive structure, speaking-rate based length | ✅ | `Pacing`, outline normalisation; acceptance run 18.7 min |
| 11 | Retention framework | ⚠️ | Prompts + structure + lint (question overuse, repetition); no retention-curve model |
| 12 | Script QC, multi-pass rewrite, structured script with sources, timing, music cues | ✅ | `review`, `ScriptLint`, `script.md`, EDL |
| 13 | Bulgarian UI; EN/ES/DE production; native adaptation | ✅ UI strings / ⚠️ quality | Language-aware prompts, normaliser, pacing; quality needs device + native speakers |
| 14 | Local LLM via llama.cpp/GGUF, benchmarked | 🟡 | JNI bridge built and smoke-tested on host; device benchmark pending |
| 15 | Model Manager (list, size, languages, compatibility, install, verify, update, remove, storage, load/unload, approval, licences) | 🟡 | `ModelManager`, `ModelDownloadWorker`, UI. "Update" = reinstall of a newer catalogue entry |
| 16 | Sequential loading, RAM/storage/battery/thermal, pause with explanation, persistence | ✅ logic / 🟡 device | `ModelSlot`, `ResourcePolicy`, `AndroidGovernor` |
| 17 | Local TTS; am_michael 0.95 preference; EN/ES/DE; segmentation; reconstruction; pauses; pronunciation dictionary | ✅ engine / 🟡 voices | `NarrationBuilder` (tested); system TTS; Kokoro/Piper optional build |
| 18 | Natural narration: sentence-aware, punctuation pauses, no false emotion claims | ✅ | pause model, normaliser; no emotion claims |
| 19 | Meaning-driven visual plan with rationale | ✅ | `ScenePlanner` |
| 20 | Visual formats: charts, maps, timelines, documents, text, character, transitions, camera, explainers | ✅ | 15 formats, 6 transitions, 7 camera moves |
| 20 | AI illustrations | ❌ | Interface ready (`ImageGenerator`); no on-device model shipped |
| 21 | Real AI video generation | ❌ (documented) | Not feasible on device for 18 min; strongest alternative implemented; see limitations |
| 22–23 | UNWRITTEN character; studio with versions, approval, poses, expressions, preview, history, reference | ✅ render / 🟡 UI | `CharacterRenderer`, Character Studio. 2D only (no 3D) |
| 24 | Local editor: tracks, timing, transitions, overlays, music, SFX, subtitles, mixing, encoding | ✅ harness / 🟡 device | Compositor + Mixer + MediaCodec/MediaMuxer |
| 25 | Narrative-driven pacing; avoid static/repetitive | ✅ | mood-based beat lengths, variety rules, QA "no overlong shots" |
| 26 | 1080p H.264 MP4, fallback, segmented rendering, checkpoints, verify output | ✅ harness / 🟡 device | `SegmentedRenderer` (+ crash-resume test), 720p fallback |
| 27 | Music, atmosphere, transitions, ducking, normalisation, legal assets | ✅ | Procedural score + SFX, two-pass mixer, −14 LUFS |
| 28 | Thumbnail variants, readability at small size | ✅ | `ThumbnailEngine` (pixel-measured contrast at 168×94) |
| 29 | Titles, description, chapters, keywords, sources, subtitles; user approval; no upload | ✅ | `PackagingEngine`, approval in project screen |
| 30 | Final inspection: black/frozen/clipping/narration/sync/subtitles/assets/corruption/resolution/duration; auto-repair | ✅ | `FinalInspector` + repair in orchestrator |
| 31 | Quality scores from real checks only | ✅ | `QualityReport.areaScores()` |
| 32 | 5 profiles, admin unlimited, quotas (30 default), usage, budget, errors, settings | ✅ logic / 🟡 UI | `UserManager` (tested), Room, Admin/Usage screens |
| 33 | Local-only limitations explained; protected local data | ✅ | UI note, limitations doc, encrypted prefs, no backup |
| 34–35 | Compose UI with dashboard and 14 sections | 🟡 | Type-checked; not run on a device |
| 36 | Topic → Generate → MP4; real progress stages | 🟡 | Stage-based progress, no fake percentages |
| 37 | Robust storage, autosave, never delete without permission | ✅ | `ProjectStore` atomic writes; delete requires confirmation flag |
| 38 | Persistent queue, pause/retry/cancel/recovery, sequential | 🟡 | `ProductionQueue` (WorkManager chain) |
| 39 | Error codes, explanations, logs, recovery, cleanup | ✅ | `ERROR_CODES.md`, `production.log`, Bulgarian explanations |
| 40–41 | Stack choices, security | ✅ | see ARCHITECTURE.md |
| 43 | Phase docs: progress, checklist, limitations, model report | ✅ | `docs/` |
| 44 | Tests: unit, integration (harness), device | ✅ unit (28) + JNI smoke + E2E harness / ❌ device | `TESTING.md` |
| 45 | Complete video acceptance test | ⚠️ | Full 18.7-min MP4 produced and inspected on the build host with an LLM test double and espeak; device run pending |
