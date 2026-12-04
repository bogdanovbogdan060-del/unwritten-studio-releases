# Hardware requirements and limits

| Item | Requirement |
|---|---|
| Android | 10 (API 29) or newer, arm64 |
| RAM | 6 GB+ for the default writer (Qwen3 4B Q4_K_M); 3.5 GB for the small fallback model |
| Storage | ≈ 2.5 GB writer model + 0.35 GB Kokoro + ≈ 1–3 GB free per video while rendering |
| Network | Only for downloading models (asked before each download) and optional online research |

- Production runs one video at a time and pauses when the phone is too hot, the battery is low or memory is short.
- Kokoro narrates English only; Spanish and German use the phone's offline Android voices (install them in
  Android Settings → Text-to-speech).
- No paid APIs, no cloud generation or rendering.

## Interface languages
Bulgarian, English, Spanish and German, chosen in Settings → App language (independent of each channel's
video language). Adding a language: create `app/src/main/res/values-<code>/strings.xml` with every key and
add it to `AppLanguage`; `python3 tools/i18n/check_translations.py` (run in CI) reports missing or
untranslated strings.
