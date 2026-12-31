# Kader Android — experimental local model acceptance

This is a device validation protocol, not a report of model accuracy. Do not merge to main on build success alone.

## Installation

Only use the APK from the integration PR run. Verify CI certificate SHA-256 and size. Back up any critical saved videos/subtitles using the app's existing backup workflow. Install over the existing app **without uninstalling**, only if Android accepts the same signing certificate and version code. If Android rejects an update, stop rather than uninstalling. Open Settings and confirm the build reference. Keep the old model files intact.

All model weights are optional and downloaded on demand. Verify model files, then disconnect network for local tests. Experimental translation and ASR must be manually selected; the default remains Whisper/Hy-MT2. Egyptian TTS is enabled only in an integration build, and defaults to Supertonic.

| Model | Download bytes (decimal) | Initial conservative gate: device total / available RAM |
|---|---:|---:|
| Hy-MT3 1.8B Q4 | 1,348,432,160 | 5 GiB / 2 GiB |
| Hy-MT3 7B Q4 | 5,145,531,232 | 8 GiB / 4.5 GiB |
| Qwen3-ASR 0.6B INT8 | 878,702,423 compressed | 7 GiB / 3 GiB |
| Qwen3-ASR 1.7B Q8 | 2,307,646,482 | 9.5 GiB / 5 GiB |
| Habibi EGY | 1,403,243,375 | 8 GiB / 4 GiB |
| VoiceTut Q8 | 1,350,264,224 | 8 GiB / 4 GiB |

Qwen also uses the 885,098-byte Silero VAD file. Extraction of the 0.6B archive temporarily requires additional storage. These are configured memory gates, **not measured peak memory**, and free RAM and thermal state vary. Start with smaller models. The Qwen timestamp mode is speech-span rather than word-level. Select the source language explicitly. Egyptian engines require an authorised mono PCM16 WAV 1–5 seconds per reference, exact transcript, and a slot for each speaker; use owned/consented reference recordings rather than automatically cloning the video source.

## Real test samples

Use the same two owned or authorised clips for every candidate:
- A: 30–60 seconds single speaker, clear speech in English or Egyptian Arabic, with numbers and named entities, some pauses.
- B: 45–90 seconds two or three distinct speakers including a lower and higher voice register, turns and short overlaps, with background ambience and dialogue. Include Arabic and English samples where possible to measure Egyptian ASR as well as translation into Arabic.

Collect manually verified source transcripts, Arabic reference translations, cue start/end times and speaker labels. Save the original file hash, device model, Android version, app build and model IDs. Run baseline and candidate on the identical media with the same preset; clear only the run-specific cache when making a cold comparison. For translation use the same saved transcript; for dubbing use the same saved translation, so stage-specific quality is isolated. Perform one cold and one warm run; record any crash, failed/skipped cue, fallback or network usage. Do not mark a fallback as successful candidate inference.

| Metric | Measure on A and B | Acceptance target (proposed) |
|---|---|---|
| ASR accuracy | normalized word error rate (WER), named entities, language mistakes | lower WER or equal baseline within 2 percentage points; no hallucinated silence |
| Translation | blind human meaning/fluent Egyptian wording, 1–5; track omissions/numbers | no critical errors and mean not worse than baseline |
| Dubbing | blind naturalness/pronunciation/expressiveness, 1–5 for each speaker | improved naturalness, no silent or wrong voice cues |
| Speaker attribution | correct speaker labels per manually annotated cue | report accuracy, no avoidable voice swaps |
| Timing | manually mark start/end drift, median and P95 absolute ms, overlap count | P95 no worse than baseline, no important words clipped |
| Original leakage | audible original speech while dub is active, count and duration | no intelligible original speech overlapping dubbed words |
| Speed | stage wall time, RTF = time/media duration, cold and warm | report, no stalls or unexplained retries |
| RAM | peak process PSS in MB, app + :tts, minimum free RAM, thermal status | no OOM/native crash or excessive thermal throttling |

Device steps: use local transcription with Whisper first, then each Qwen; choose explicit source language. Translate the same transcript with Hy-MT2 first then each Hy-MT3. Dub the same Egyptian Arabic text with Supertonic first, then Habibi and VoiceTut. Preview one cue, then the complete clip. For B run local speaker analysis and review the cast, import authorised references for required M/F IDs, map slots, preview each speaker, and render. Listen to exported audio and inspect logs for synthesis engine, model, spoken/skipped counts, timing and speed. On completion export logs, result audio or screenshots and measurements. Record baseline and candidate separately rather than treating a successful render as proof of candidate inference.

Test results must be filled from an actual Android device; no synthetic scores are reported here.

## Experimental evidence branch

The device-evidence build adds local-only logs tagged `local-inference`: exact experimental model ID, count of newly generated nonblank outputs (ASR/MT) or successfully returned native synthesis calls (TTS), elapsed milliseconds, sampled PSS in KiB, and TTS output file bytes. A native call returning does not prove the result is audible, aligned, or correct. Sampled PSS is not peak memory; use actual device measurements when available. No text, audio, voice reference, file path, API key or token is written in these new log lines. Cold load can include verification/extraction. Existing old models and their defaults are unchanged.

For an authorised manually verified source transcript and two original-language SRT exports, score word errors offline:

`python3 android/tools/score_device_asr.py reference.srt baseline.srt candidate.srt`

Add `--aligned` only after a human confirms identical ordered cue IDs and segmentation. This tool is **ASR-only**; WER is not a measure of translation meaning or dubbing quality. It emits no text, only counts, hashes and timing measurements. Test the script with `cd android/tools && python3 -m unittest -q test_score_device_asr.py`.
