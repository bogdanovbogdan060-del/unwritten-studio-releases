#!/usr/bin/env python3
"""Real Kokoro check, run in CI with the same sherpa-onnx version and native engine the Android app ships.

1. The app's speaker table (core/.../narration/Voices.kt) must equal sherpa-onnx's official id2speaker
   (scripts/kokoro/v1.0/generate_voices_bin.py at the pinned tag).
2. The installed model must contain the files the app requires, and voices.bin must hold exactly that many
   speakers (the app derives the count from the file size the same way).
3. Load the model with the app's exact configuration and synthesise the Voice Settings English preview
   sentence with the default voice am_michael at speed 0.95. Also prove that the voice choice and the speed
   are actually applied (different voice -> different audio, faster speed -> shorter audio).
Writes the preview WAV to the output directory.  Usage: check_kokoro.py MODEL_DIR UPSTREAM_SCRIPT OUT_DIR
"""
import re, sys, wave, pathlib
import numpy as np
import sherpa_onnx

model_dir, upstream, out = map(pathlib.Path, sys.argv[1:4])
root = pathlib.Path(__file__).resolve().parents[2]
out.mkdir(parents=True, exist_ok=True)

# 1. speaker table
kt = (root / "core/src/main/kotlin/studio/unwritten/core/narration/Voices.kt").read_text()
block = kt[kt.index("val SPEAKERS"):kt.index(")", kt.index("val SPEAKERS"))]
app_names = re.findall(r'"([a-z]+_[a-z]+)"', block)
up = dict((int(i), n) for i, n in re.findall(r'(\d+): "([a-z]+_[a-z]+)"', upstream.read_text()))
upstream_names = [up[i] for i in sorted(up)]
assert app_names == upstream_names, f"speaker table differs from upstream:\napp={app_names}\nupstream={upstream_names}"
print(f"OK speaker table: {len(app_names)} speakers identical to upstream; am_michael sid={app_names.index('am_michael')}")

# 2. installed files and speaker count (same rule as KokoroInstalls.inspect)
print("model files:", sorted(p.name for p in model_dir.iterdir()))
for f in ["model.onnx", "voices.bin", "tokens.txt", "lexicon-us-en.txt"]:
    assert (model_dir / f).is_file(), f"missing {f}"
bytes_per_speaker = 510 * 256 * 4
size = (model_dir / "voices.bin").stat().st_size
assert size % bytes_per_speaker == 0 and size // bytes_per_speaker == len(app_names), f"voices.bin holds {size / bytes_per_speaker} speakers"
print(f"OK voices.bin: {size // bytes_per_speaker} speakers")

# 3. synthesis with the app's configuration (SherpaTtsProvider.create)
cfg = sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(
    kokoro=sherpa_onnx.OfflineTtsKokoroModelConfig(model=str(model_dir / "model.onnx"), voices=str(model_dir / "voices.bin"),
        tokens=str(model_dir / "tokens.txt"), lexicon=str(model_dir / "lexicon-us-en.txt")),
    num_threads=2, provider="cpu"))
tts = sherpa_onnx.OfflineTts(cfg)
assert tts.num_speakers == len(app_names), f"engine reports {tts.num_speakers} speakers"
print(f"OK engine: {tts.num_speakers} speakers, {tts.sample_rate} Hz")

vc = (root / "app/src/main/java/studio/unwritten/app/tts/VoiceCatalog.kt").read_text()
sentence = re.search(r'Language\.EN -> "([^"]+)"', vc).group(1)
sid = app_names.index("am_michael")

def synth(sid, speed):
    a = tts.generate(sentence, sid=sid, speed=speed)
    return np.asarray(a.samples, dtype=np.float32), a.sample_rate

x, sr = synth(sid, 0.95)
dur, rms = len(x) / sr, float(np.sqrt(np.mean(x ** 2)))
words = len(sentence.split())
print(f"am_michael @0.95: {dur:.2f} s, rms {rms:.3f}, {words / dur * 60:.0f} words/min")
assert dur > 2.0 and rms > 0.01, "silent or truncated audio"
with wave.open(str(out / "kokoro_am_michael_0.95_preview.wav"), "wb") as w:
    w.setnchannels(1); w.setsampwidth(2); w.setframerate(sr)
    w.writeframes((np.clip(x, -1, 1) * 32767).astype("<i2").tobytes())

fast, _ = synth(sid, 1.2)
assert len(fast) < len(x) * 0.92, f"speed not applied: {len(fast)} vs {len(x)} samples"
print(f"OK speed applied: 1.20 -> {len(fast) / sr:.2f} s vs 0.95 -> {dur:.2f} s")
other, _ = synth(app_names.index("af_heart"), 0.95)
n = min(len(other), len(x))
assert len(other) != len(x) or not np.allclose(other[:n], x[:n], atol=1e-3), "voice selection not applied"
print("OK voice selection applied: af_heart output differs from am_michael")
print("KOKORO CHECK PASSED")
