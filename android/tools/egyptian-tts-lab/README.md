# Egyptian neural dubbing lab (experimental)

This is a local, non-shipping evaluation of two candidates, not an Android voice engine.
No APK, version, signing, network routing, existing Supertonic engine or user settings are changed.

## Current model audit

The Android OfflineModels catalog contains Whisper small/medium/large-v3/turbo, English Moonshine,
Hy-MT2 1.8B and 7B Q4 GGUF and Firefox translation. Next research targets are Qwen3-ASR 0.6B
(sherpa-onnx Android support), Qwen3-ASR 1.7B, Egyptian QwenCleo, and Hy-MT3 1.8B/7B GGUF.
Validate source-language WER, timestamp accuracy, translation omission/negation, context and
device RAM/thermals before a separate integration; published scores do not establish Gemini parity.

## Two actual local inference routes

- Habibi **specialized EGY** (Apache 2.0 upstream); not the differently licensed Unified model.
  ONNX route is also available and is a candidate for the existing Android ORT runtime.
  Source: https://huggingface.co/SWivid/Habibi-TTS
  ONNX export: https://huggingface.co/OpenVoiceOS/phoonnx-f5tts/tree/main/habibi-tts-egy
- VoiceTut Q8_0 official GGUF (Apache 2.0; ~1.35 GB, includes audio tokenizer per audio.cpp docs).
  Source: https://huggingface.co/mohammedaly22/VoiceTut-TTS-GGUF
  The harness checks the published SHA-256, and records the Habibi GGUF hash for reproducibility.
- Both have documented native audio.cpp CLI routes:
  https://github.com/0xShug0/audio.cpp/blob/main/docs/models/f5_tts.md
  https://github.com/0xShug0/audio.cpp/blob/main/docs/models/omnivoice.md

Build audio.cpp separately using its documented CPU or Vulkan build path with model families
f5_tts and omnivoice. Install its specialized habibi_egy and voicetut_tts_q8_0 model packages
using the documented model manager. Record the runtime revision used. Review the runtime,
weight and reference audio licenses before distributing or bundling anything. This lab
doesn't download or bundle third-party binaries or model weights.

## Test procedure

Use only voice references you own or have permission to use, with exact matching transcripts.
Use at least one male and one female recording, 1–4.8 seconds mono PCM16 WAV each, preferably
24 kHz. The short length avoids the native F5 CPU prompt frame-budget truncation.

Create a local references.json next to the WAVs:
```json
[
  {"id": "m1", "wav": "m1.wav", "transcript": "النص الحقيقي للتسجيل الأول"},
  {"id": "f1", "wav": "f1.wav", "transcript": "النص الحقيقي للتسجيل التاني"}
]
```

```sh
python3 -m unittest discover -s android/tools/egyptian-tts-lab -v
python3 android/tools/egyptian-tts-lab/egyptian_tts_bench.py \
  --cli /path/to/audiocpp_cli \
  --habibi /path/to/models/Habibi-TTS/Specialized/EGY \
  --voicetut /path/to/voicetut-tts-q8_0.gguf \
  --references references.json --backend cpu --threads 4 --out egyptian-results
```

Each model synthesizes the same five original Egyptian test lines at 16 and 32 steps for each
reference. A fresh output directory protects existing files. Each WAV is validated for PCM,
non-silence, length, clipping; report.json records cold process latency/RTF, duration ratio versus
a target slot, and failures (without substituting another voice or model). Listening is still
required; these checks do not establish intelligibility or expressive quality.
Compare the same lines using the current Android Supertonic 3 at its normal settings as baseline.
The CLI launches per take, so cold RTF includes model load cost and is not steady-state Android RTF.
Do not include the voice recordings, results or transcripts in commits.

## Android next gates

1. Pin and hash-check the exact EGY ONNX files; verify actual graph tensor types and NFE.
   Port preprocessing, iterative flow matching and decode with bounded allocations, cancellation,
   and CPU compatibility guard. Respect each model's text normalization (Habibi typically removes
   diacritics; VoiceTut can retain them). Do not share caches or silently substitute voice.
2. Verify a buildable ARM64 Android native runtime for the VoiceTut GGUF, with model and codec
   integrity, stable process boundary and license review. Desktop audio.cpp support is not proof
   of Android support.
3. Expose experimental toggles only when synthesis of a real sample succeeds on a phone.
   Preserve the local WeSpeaker cast mapping, deterministic per-speaker voice assignments,
   consented reference packs, timestamp fitting, progress, cache identity (engine + model revision
   + voice + text + settings) and cancellation. Keep Supertonic as the existing default.
4. Device test: repeated mixed-gender dialogue, no missing/silent lines, compare fit, RTF,
   peak memory, temperature, voice consistency and subjective Egyptian naturalness. Set acceptance
   criteria based on baseline recordings, not parameter counts or desktop claims.

Unit tests exercise CLI argument routing and simulated WAV output/failure handling; real model
inference and mobile integration have not yet been tested.
