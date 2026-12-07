# Production-readiness audit — release 0.3

Audit of the whole application at commit `daafae5` (release 0.2.39), done before any fix was written.
All fixes go into one consolidated release (0.3.x). No APK was published for individual fixes.

Severity: **Critical**: data loss, security problem or the app can't be used. **High**: crash, a stuck
workflow or a broken core feature. **Medium**: wrong behaviour that has a workaround, or a misleading UI.
**Low**: polish or robustness.

## Modules audited

| Area | Files reviewed | Result |
|---|---|---|
| App shell, navigation, theme, language | `MainActivity`, `AppRoot`, `AppLocale`, `Components`, `Theme` | P, U |
| Channels (dashboard, wizard, workspace) | `ChannelsHome`, `ChannelWizard`, `ChannelWorkspace`, `Channels`, `ChannelRepository`, core `ChannelStore`, `Workspaces` | H, Y |
| Characters 2D/3D | `CharacterStudio`, `ModelViewer`, `CharacterRepository`, core `CharacterLibrary`, `Cutout`, `Model3D` | A, N, W |
| Projects and production queue | `Projects`, `Main` (New video), `work/Production`, core `Orchestrator`, `ProjectFactory` | B, C, D, S, G |
| Script / research / AI | `Studios`, core `story/*`, `research/*`, `llm/LlamaEngine` | F |
| Voice / audio | `VoiceSettings`, `tts/*`, `VoiceCatalog`, sherpa `SherpaTts`, core `narration`, `audio` | I, K |
| Rendering / export | `render/*` (encoder, muxer, probe, canvas), `export/Exporter`, core `render`, `qa` | J, R, T |
| Models and benchmarks | `models/Models`, `Admin`, `device/*` | E |
| Storage, permissions, persistence | `AndroidManifest`, `data/*` (Room, settings), `file_paths.xml`, backup rules | U (no other findings) |
| Security / privacy | network use (`AndroidHttp`), FileProvider scope, backup exclusion, CI secrets | no findings |
| CI / signing | `.github/workflows/build.yml`, `docs/SIGNING.md` | X |

Checked and found correct: FileProvider exposes only `projects/`; app data is excluded from cloud backup;
no API keys exist in the source; research HTTP is opt-in per video; the keystore is only decoded from CI
secrets and never committed; the signing-certificate guard fails the build on a mismatch.

## Issue register

| ID | Sev | Location | Problem and root cause | Fix | Verified by |
|---|---|---|---|---|---|
| A | **High** | `core/character/Model3D.kt` `ModelFiles.inspect` | Any non-GLB file (PNG/JPEG sheet, FBX, OBJ, ZIP) is read as text and parsed as glTF JSON, giving "The model's JSON is invalid". Reported by the user with a three-view sheet. Non-ModelException parse errors also escaped as raw exceptions and left the `model.new` staging folder behind. | Sniff the file signature first; coded errors (`not_model_image`, `unsupported_fbx`, …) with localized, actionable messages that point image users to the new 3D-from-images workflow. All inspection errors are wrapped, and staging is always cleaned up. | `CharacterLibraryTest.modelImportRejectsPicturesAndOtherFormatsWithSpecificCodes` (PNG, renamed PNG, JPEG, WebP, FBX, OBJ, ZIP, bad JSON, wrong JSON shape); device `CharacterDeviceTest.pictureGivenToModelImporterGetsAClearErrorAndNothingChanges` |
| W | **High** | Character Studio (3D) | There was no workflow to make a 3D character from reference images; the only path was the file importer. | New on-device **3D from reference images** workflow, kept separate from file import: upload a three-view sheet (auto-split) or separate front/side/back images → silhouette-hull reconstruction → textured GLB draft → preview in the 3D viewer → the user approves it explicitly. An existing model is never replaced until the user approves. See "3D: what is real" below. | `ThreeViewModelerTest` (5 tests: mesh, proportions, outward normals, front-only labelling, sheet split), `CharacterLibraryTest.threeDFromReferenceImagesIsADraftUntilApproved`, device `CharacterDeviceTest.threeDFromReferenceImagesBuildsATexturedModelOnTheDevice`, UI `AppUiTest.characterThreeDWorkflows` |
| B | **High** | `work/Production.kt` `ProductionQueue.pause/cancel` | Jobs are one WorkManager chain (`APPEND_OR_REPLACE`). Cancelling or pausing one job cancels every job after it in the chain, but their DB rows stayed `QUEUED`. Queued videos never started until the app was restarted. | After a pause or cancel, re-enqueue every job still marked QUEUED whose work request is finished (`reconcile()`); same logic as restart recovery. | Code review. Not automated: a test needs a controllable long-running WorkManager job. |
| S | **High** | `ProductionWorker.doWork` | An unexpected exception (outside the orchestrator) returned `Result.failure`, which fails every dependent job in the chain. On Android 12+ a refused foreground-service start could also crash the worker. | The worker catches all non-cancellation errors, records them as a FAILED job with an error entry, and returns success so the chain continues. A refused foreground start is logged and the work continues. | Code review (same reason as B). |
| C | Medium | `ProductionWorker` catch, `PipelineOrchestrator.run` catch | On cancel, the worker's `CancellationException` handler overwrote `CANCELLED` with `PAUSED` (job row), and the orchestrator overwrote the project status the same way. Cancelled videos showed as paused. | Only a RUNNING job becomes PAUSED; the orchestrator re-reads the stored status and keeps CANCELLED. | `CancellationTest` (2 tests; the cancel test fails without the fix) |
| D | **High** | `Projects.kt` ProjectDetail delete | Deletion ran in the screen's coroutine scope, and `back()` was called immediately, which disposes that scope. The delete could be cut off halfway, leaving a partial project. | Run the delete on the application scope (`graph.appScope`). Navigate back only after it completes. | Code review. |
| P | **High** | `ui/Components.kt` `launchUi`, plus 20 call sites | Button actions launched coroutines with no exception handler. Any I/O or validation error (for example, a blank character name, a full disk or an unreadable image) crashed the app. | `launchUi` installs a handler that sends the error, localized where it has a code, to a global snackbar in `AppRoot`. All screen `scope.launch` calls that do I/O use it. | Type-check of all call sites. The UI tests exercise the paths. |
| E | Medium | `Admin.kt` model benchmark / render benchmark | Render benchmark: no error handling (crash if the encoder rejects 1080p) and the busy flag stuck on. LLM benchmark: failures silently swallowed. | Wrapped. The error message is shown on screen, and busy is always reset. (LLM load already runs on its own thread; verified.) | Code review |
| F | Medium | `Studios.kt` Visual studio preview | Preview drew the built-in legacy presenter instead of the active channel's character. | The preview uses the project's own presenter (`Presenters.of(project.settings)`), with the project's subtitle and branding settings, exactly as rendered. | Code review |
| G | Medium | `Projects.kt` VideoLibrary Open/Share | `startActivity` was not guarded. The app crashes when no video player is installed. | `runCatching`, with a snackbar message if no app can open it. | Code review |
| H | Medium | `ChannelWizard.kt` finish | If the logo or banner import failed after the channel was created, the user saw an error, pressed Create again and got a duplicate channel. | Remember the created channel id. On retry, update instead of creating again. Image failures are reported without losing the channel. | Code review. `AppUiTest.wizardDuplicateAndVoiceList` covers the normal path. |
| I | Medium | `models/Models.kt` catalogue (Piper DE/ES) | Piper voices could be downloaded (70–120 MB) but no screen offers them as a voice: a download that did nothing. | Removed from the downloadable catalogue until the Piper engine is validated. Documented in KNOWN_LIMITATIONS. Kokoro remains the voice engine. | Code review |
| K | Low | `VoiceSettings.kt` pronunciation editor | Saving pronunciation entries gave no feedback. | Shows "Saved". | Code review |
| J | Low | `export/Exporter.kt` | A failed copy left a pending (invisible) MediaStore row. | The row is deleted on failure. | code review |
| R | Medium | `render/MediaCodecEncoder.kt` `drain(true)` | Waiting for end-of-stream looped forever if the encoder never emitted EOS (seen on some vendor encoders). The render hung with no error. | Bounded wait (10 s without output → error `E-RND-…`). The pipeline then retries at 720p. | Code review. The two-channel harness and benchmarks exercise the normal path. |
| T | Low | `SurfaceEncoder` init | If `configure` failed twice, the codec and muxer were leaked. | Release both on constructor failure. | code review |
| N | Low | Character errors | Character and 3D errors were raw English in every language. | `CharacterException(code)` mapped to string resources in BG/EN/ES/DE. | `tools/i18n/check_translations.py`, `LocaleDeviceTest.allStringsExistInEveryLanguage`, `CharacterDeviceTest` |
| U | Low | `MainActivity.onCreate` | The notification permission was requested again on every activity re-creation (including after a language change). | Request only on first creation (`savedInstanceState == null`) and when not granted. | code review |
| Y | **Critical** | Channels (product architecture): `ChannelRepository`, `CharacterLibrary`, `Projects`, `CharacterStudio`, `Channels`, `ChannelWizard`, `ChannelWorkspace`, strings | Reported by the user. Channels must be internal workspaces, but the app presented them as **YouTube channels** ("My YouTube Channels", "Create YouTube Channel", an optional YouTube URL, an "Open on YouTube" button), which suggests an external account. No OAuth or account code existed. The data was not separated: the character library was global, a character could be the default of several channels, Projects and Queue showed all channels at once ("All channels" filter), and another channel's project could be opened and deleted. | All YouTube and account wording removed (4 languages). The wizard states that a channel is a local workspace and needs no account. The URL field and the YouTube button are removed. Every character has an owner channel (`ownerChannelId`). Library, Projects, Queue, New video and the studios show only the active channel. Switching is done from the bar at the top and persists. Another channel's project or character opens a "Switch to …" notice instead. The repository refuses to assign another channel's character, and `ProjectFactory` refuses to use one. Duplicating copies the character. Deleting a channel keeps its projects and characters (moved to the active channel). Non-destructive, idempotent migration (`Workspaces.separate`): shared characters are copied per channel, and unowned projects and characters get an owner. See `docs/CHANNELS.md`. | Core `CharacterLibraryTest.channelsAreSeparateWorkspacesForCharactersAndProjects`; device `ChannelWorkspaceDeviceTest` (separation, cross-channel refusal, persistence across restart, duplicate, delete without loss, migration of shared characters and old projects run twice, no account permissions or sign-in libraries); UI `AppUiTest.channelWorkspacesAreSeparate` (switching at the top changes projects, characters and New video; restart keeps the channel), `wizardDuplicateAndVoiceList` (no YouTube or account step) |
| Z | **High** | Character Studio (3D from images): `CharacterStudio` | Found by the emulator UI test. A character created with **3D from images** opened the studio on the whole 2D workflow (reference images, create draft, drafts, versions); the 3D-from-images section and its **Generate 3D model** button came only after all of that, far down a long screen. After adding pictures, nothing brought Generate into view, so the 3D workflow was hard to find and complete (the automated test could not reach the button in several runs). | A 3D character now opens on its 3D sections (current model, 3D from images, import), with the 2D sections after them. A 2D character keeps its previous order. When pictures for the 3D model are added, the Generate button is scrolled into view; a newly generated draft (with its Preview and Use buttons) is scrolled into view, since it appears below the button; when a model is set or replaced, its "Current 3D model" card is scrolled into view, also after returning from the viewer. The busy indicator has a test tag. | UI `AppUiTest.characterThreeDWorkflows` (create, sheet split, Generate via the accessibility click action with the node state refreshed, preview in the viewer, confirm, model shown as generated from images); `characterStudioAnd3dViewer` (Open 3D viewer and Use this view activated by tag: text lookups missed nodes while the accessibility tree reported null children) |
| X | Medium | `.github/workflows/build.yml` | Every push on every branch produced a signed APK artifact, which encourages one APK per fix. | Branch and PR runs build and verify the signed APK but publish nothing. On `main` a new `release` job publishes the APK only after the emulator device and UI tests pass. Version is now `0.3.<run>`. | CI run on `release/0.3` (no APK artifact) and the merge to main (one artifact, published after device tests) |

Not a defect (checked): resuming a CANCELLED job is intended (the user can restart it, and completed
stages are kept); the library 3D import already removed a newly created character when the import failed.

## 3D: what is real

* **Import 3D model** (GLB/glTF/VRM): validates the file and stores it byte-for-byte. It is never used
  for images.
* **3D from reference images**: genuine on-device geometric reconstruction (shape-from-silhouette / visual
  hull), not AI.
  1. Separate the views (an automatic split of a three-view sheet, or separate uploads). The user assigns
     front/side/back.
  2. Remove the backdrop. The silhouettes are aligned head-to-feet.
  3. Carve a voxel volume with the front and side silhouettes (the visual hull). With only a front view,
     depth is estimated by inflating the silhouette, and the result says so.
  4. Extract a smooth surface mesh (Surface Nets) and texture it by projecting the user's own front, back
     and side pixels, unaltered, onto it.
  5. Write a standard GLB. It is validated by the same importer and shown in the Filament viewer.
* **What it does not do**: it does not invent hidden detail. Concavities invisible in silhouettes (for
  example, the nose relief or the gap between an arm and the body when they overlap in both views) are not
  reconstructed. Regions not visible in any view take the nearest view's colours. The mesh is not rigged
  for animation. A neural image-to-3D model (TripoSR, InstantMesh, TRELLIS class) would need a GPU server
  or several GB of model weights, so it isn't included, under the "no cloud generation, no silent
  multi-GB downloads" rule.
