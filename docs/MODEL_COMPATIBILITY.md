# Model compatibility and benchmark report

## Target device
Samsung Galaxy S24 FE (SM-S721x). The app does not assume specifications: `DeviceProfiler` reads model, SoC
(`Build.SOC_MODEL`), RAM, per-core max frequency, GPU renderer (EGL), Vulkan support, H.264/HEVC encoders and
1080p capability, and free storage. It derives the LLM context size and thread count from these values. Published
specifications (Exynos 2400e, 8 GB RAM) are **unverified until the profiler runs on the phone**.

## Catalogue (verified publishers, licences checked)
| Model | Role | Format | Size | Licence | Languages | Min RAM |
|---|---|---|---|---|---|---|
| Qwen3-4B-Instruct-2507 Q4_K_M (unsloth) | default writer | GGUF | ≈2.5 GB | Apache-2.0 | EN/ES/DE (+ many) | 6 GB |
| Llama-3.2-3B-Instruct Q4_K_M (bartowski) | alt. writer | GGUF | ≈2.0 GB | Llama 3.2 Community | EN/DE/ES official | 5 GB |
| Qwen3-1.7B Q4_K_M (unsloth) | low-memory fallback | GGUF | ≈1.1 GB | Apache-2.0 | multilingual | 3.5 GB |
| Kokoro multi-lang v1.0 (sherpa-onnx) | EN narration (`am_michael`, 0.95) | ONNX | ≈350 MB | Apache-2.0 | EN | 1.5 GB |
| Piper de_DE thorsten-high (sherpa-onnx) | DE narration | ONNX | ≈120 MB | see card | DE | 0.8 GB |
| Piper es_ES davefx-medium (sherpa-onnx) | ES narration | ONNX | ≈70 MB | see card | ES | 0.8 GB |
| Android system TTS | fallback, all languages | platform | — | platform | per installed voices | — |

### Memory budget (calculation, not measurement)
Qwen3-4B Q4_K_M: weights ≈2.5 GB (mmap). The KV cache at a 6,144-token context (36 layers × 8 KV heads × 128 dims ×
2 (K,V) × 2 bytes) ≈ 0.9 GB. Total ≈ 3.5 GB resident, which fits an 8 GB phone if no other heavy model is loaded.
The pipeline guarantees that, and checks free RAM ≥ model size + 900 MB before each LLM stage.

## Measured results
### Build host (x86-64, 4 vCPU, no GPU) — harness, software encoder
Measured during the acceptance run (see `ACCEPTANCE_TEST_REPORT.md`):
* Composition at 1920×1080 with Java2D + libx264 `veryfast`: about 16–20 fps sustained.
* espeak-ng narration of ~2,400 words: about 30 s.
* Two-pass mix of 18.7 minutes: about 65 s.

These numbers say nothing about the phone.

### Galaxy S24 FE — **pending (not executed)**
Run in *AI Models → Benchmarks* on the device. Each result records value, battery before/after, thermal status
before/after and free RAM, and is stored in the `benchmarks` table:
* LLM tokens/s for each installed GGUF (160-token generation)
* TTS real-time factor (system TTS, Kokoro)
* Render + hardware H.264 encode fps at 1080p and 720p (10 s of real UNWRITTEN graphics)

Fill this table from the device:

| Test | Result | Thermal | Notes |
|---|---|---|---|
| Qwen3-4B tokens/s | — | — | |
| Llama-3.2-3B tokens/s | — | — | |
| Kokoro RTF | — | — | |
| Render 1080p fps | — | — | |
| Render 720p fps | — | — | |

## Candidates evaluated and rejected
* **Video diffusion** (text/image-to-video): rejected for on-device use; see `KNOWN_LIMITATIONS.md`.
* **Desktop-class LLMs (7B+)**: at Q4 they need ≥4.5 GB of weights plus KV cache and would compete with the OS on
  8 GB RAM. Revisit if the device measures more free memory.
* **NNAPI / QNN acceleration**: NNAPI is deprecated (Android 15), and QNN is Snapdragon-only. A Vulkan backend for
  llama.cpp is a future benchmark item for the Xclipse GPU.
