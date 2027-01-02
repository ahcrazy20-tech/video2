# Android native feasibility gate (Habibi EGY + VoiceTut)

Separate from the app's sourceSets. Uses the same audio.cpp C ABI and CPU backend for both model families (Habibi and OmniVoice/VoiceTut). Pinned upstream source: 75530533603eacd70e2402625d17bda7fe15d1f3. The GitHub Actions workflow cross-compiles the JNI bridge with Android NDK 27 and checks its exported symbols and 16 KiB page compatibility; it neither publishes an APK nor modifies signing.

This is a native build experiment, not a finished dubbing provider. It requires a verified on-device model bundle and consented 1–5 second reference PCM with matching text. VoiceTut gets Egyptian language tag arz. Habibi uses its specialized EGY model and reference. Both produce the same PCM WAV contract; no silent model fallback. Do not use foreign video speech as an automatic voice-clone reference.

Next gates: resolve model packaging/pins and license notices; run the isolated library with real weights on an Android arm64 device; measure memory, warm RTF and speech quality; use a stable authorized male/female/multiple-voice reference bank; integrate isolated :tts process and speaker-to-reference mapping, with distinct cache identity and existing Supertonic preserved. Only then enable in dubbing UI.
