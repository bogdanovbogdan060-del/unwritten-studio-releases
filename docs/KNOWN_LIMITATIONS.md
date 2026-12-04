# Known limitations (honest status)

## Build environment for this delivery
* The cloud build host had no access to Google's servers: `dl.google.com` and Google Maven were blocked by the
  network policy, and the request to allow them was declined. Therefore **no APK was built and nothing ran on an
  Android device or emulator** (the host also has no KVM). The Android module was verified by:
  * a type-check of the full module against Robolectric's `android-all` framework jar and Compose Desktop
    (`androidcheck`, `uicheck`) — this found and fixed 8 compile errors;
  * a host build and smoke test of the llama.cpp JNI bridge against the exact vendored llama.cpp.

  Room KSP code generation, resource linking (AAPT2), R8 and NDK cross-compilation still have to run in a real
  Android build (CI workflow included).
* GitHub and Hugging Face were also blocked, so **no real GGUF language model and no Kokoro voice could be
  executed here**. The end-to-end acceptance run used:
  * a *fixture-replay test double* for the language model — the responses were authored as test data;
  * `espeak-ng` for narration, which is robotic.

  Script *quality* from a local model is therefore not yet demonstrated; it must be validated on the phone.
* Live research endpoints (SEC, CourtListener, GDELT, Federal Register, OpenAlex) were unreachable. Parsers are
  unit-tested with captured response shapes. The acceptance run used the offline path (user notes), and
  every claim was correctly flagged as not live-verified.

## Product limitations by design
* **No on-device AI video diffusion.** 18 minutes of generated footage is not feasible on a phone's
  memory/thermal budget. The visuals are real-time-rendered motion graphics, charts, maps, documents, kinetic type,
  animated procedural b-roll and an animated vector presenter. AI stills can be added through the
  `ImageGenerator` interface; none is shipped yet because none was benchmarked on the Exynos 2400e.
* **The presenter is a 2D vector reconstruction** of the documented design. The original reference image
  (`assets/channels/unwriten/character/unwriten_official_reference.jpg`) was not available. A reference can be
  attached in Character Studio, but it is shown for comparison and is not used to generate the character.
* **No lip-sync.** The character has no mouth by design; the eye glow follows narration timing.
* **Emotional voice control is not claimed.** Kokoro, Piper and system TTS offer voice and speed; emphasis comes
  only from punctuation-aware pauses.
* **Subtitle timing is per sentence**, distributed within the sentence by character count, because the TTS
  engines do not return word alignments. Cues never overlap and stay within 2×42 characters.
* **Narration voices.** English uses Kokoro v1.0 (sherpa-onnx 2.0.3, bundled in the APK since the Voice Settings
  change). The default is `am_michael` at 0.95. The voice list comes from the installed `voices.bin` (54 speakers) and
  is checked in CI against sherpa-onnx's official speaker table. In sherpa-onnx 2.x, Kokoro phonemises text only
  through the lexicons shipped with the model (English and Chinese), so **Spanish and German use the Android system
  voice** (offline voice data must be installed on the phone). Choosing Kokoro for ES/DE is refused with a clear
  error; the app never substitutes another voice. Piper voices are not offered: their sherpa-onnx 2.x configuration
  has not been validated. They are no longer offered for download either (before 0.3 they could be downloaded
  without any use); an earlier download stays listed so it can be removed.
* **3D from reference images is geometric, not AI.** The on-device reconstruction (silhouette hull + projected
  textures) is a real 3D mesh, but it can't recover hollows that no silhouette shows. Hidden areas take the
  nearest view's colours, and the mesh is not rigged. Its quality depends on clean, aligned, equal-height
  orthographic views on a plain background. Neural image-to-3D would need a GPU server or several GB of
  weights, so it isn't included.
* **Multi-user quotas are local to one device.** There is no server, so profiles and counts on different phones
  are independent and cannot be verified externally. A user with root access could alter local data. PINs deter
  casual access between family/team members; they are not strong authentication.
* **Kokoro on Android** is compiled into the APK and its synthesis is verified in CI on Linux, using the same
  sherpa-onnx 2.0.3 engine, the real model and the app's configuration. Playback and narration on the phone itself
  have not been tested yet.
* **Model catalogue hashes.** For GGUF files the publisher's SHA-256 is fetched from the Hugging Face API at
  download time. For sherpa-onnx tarballs no hash is published, so the hash is recorded on first install
  (trust-on-first-use over HTTPS from the official GitHub release).
* **Research coverage** is strongest for US-listed companies (SEC XBRL gives real financial series). Non-US
  filings and paywalled journalism are only available as titles/snippets unless the user supplies text.
* **Thumbnail evaluation** measures contrast on actual pixels at full size and at 168×94. It does not predict
  click-through.
