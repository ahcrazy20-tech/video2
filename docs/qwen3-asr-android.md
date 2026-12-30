# Qwen3-ASR 0.6B INT8 (experimental Android integration)

- Uses the upstream Sherpa ONNX v2.0.4 static-ORT AAR (pinned length and SHA-256) and official 2026-03-25 Qwen3-ASR 0.6B INT8 model archive.
- Choose a supported *explicit* source language. The upstream result contains no reliable detected language or token timings; Whisper remains the default / automatic-language option.
- Requires the separately pinned existing Silero VAD. The PCM ranges are mapped to the original video, long ranges split near quieter points, and non-silent gaps retained when the detector misses them. These are speech-span timestamps, not word alignments.
- CPU only. Cancel is checked between short inference calls (native decoding cannot be interrupted by this wrapper). Scratch model extraction needs roughly 2.2 GB free beyond the archive; private scratch is removed on close and on the next opening after interruption.
- No iOS, signing or default-model changes. Independent draft until device verification, including long audio seam overlap, silence, language accuracy, same-speaker dialogue, thermal/RAM behaviour, 16 KB page-aligned native libraries, and latency versus Whisper Turbo. Do not merge based on compilation alone.
- 1.7B and QwenCleo are not included: no verified equivalent Android deployment artifact was established here.
- Sources: https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.4 and https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models
