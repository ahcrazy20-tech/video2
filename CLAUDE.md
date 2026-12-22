# CLAUDE.md — kader / Video2 (Android app + iOS twin)

Read this first. Open only the files you need; do not scan the whole repo.
The user (AHMED) writes Egyptian Arabic: reply in Arabic.

## Standing rules (from the user)
- Work on ONE PR at a time, built on the latest `main`. Never run parallel PRs touching the same code.
- Merge each PR after CI is green, without asking again. Final APK is published by the main build.
- Never shrink the APK (no R8/minify). Keep the signing key as is. Keep the iOS code (`Video2/`, `Video2.xcodeproj`).
- Dubbing: no voice cloning. Male speakers get male voices, female get female. Never dub with a single voice unless it is the last resort.
- Gemini free tier is tiny (about 10 TTS lines/day and 3/min per key per model); the user has 5 keys in 3 projects. Respect rotation/quota code.
- Every PR appends ONE line to the changelog below (number + title + one short note).
- Code is only compiled by CI (no local Android SDK in cloud sessions). Watch for `internal` visibility errors on public functions.

## Where things live
Android root: `android/app/src/main/java/com/ahcrazy/video2/` (paths below are relative to it). Tests: `android/app/src/test/java/com/ahcrazy/video2/`.
- Transcription: `data/GeminiTranscriber.kt`, `data/offline/OfflinePipeline.kt` (local Whisper, `transcribeOnly`), `data/AudioExtractor.kt`, `data/AudioTranscode.kt`, `data/EmotionTagger.kt` (SenseVoice tone).
- Translation: `data/TranslationManager.kt`, `core/net/TranslateClient` in `ProviderClients.kt`, `data/GeminiTranslateRouter.kt`, `core/net/TranslationCache.kt`, `core/util/TranslationContext.kt`, `Glossary.kt`, `SeriesMemory.kt`, `LearnedEdits.kt`, `data/GeminiVision.kt` (scene brief), `data/OnScreenText.kt`, `QualityScore.kt`.
- Background dub job registry: `data/dubbing/DubBackground.kt` (jobs by video id, progress flow); the dub itself is still started from `ui/dubbing/DubbingSheet.kt`.
- Headless dub / night queue: `data/dubbing/HeadlessDub.kt` (copy of the sheet's Gemini flow without UI; keep in sync), `NightDub.kt` (WorkManager). Self-test: `data/SelfTest.kt`. Series autopilot: `core/dubbing/AutopilotPlan.kt` (pure pick), `data/dubbing/AutopilotWorker.kt`.
- On-device speakers: `core/dubbing/Fbank.kt`, `SpeakerCluster.kt`, `data/dubbing/SpeakerModel.kt` (download) and `SpeakerDiarizer.kt` (writes analysis.json notes, used by sheet + HeadlessDub).
- Dub script + meaning check: `core/dubbing/DubScript.kt`, `data/dubbing/DubScriptPass.kt` (runs before `DubShorten`).
- Dubbing core: `core/dubbing/` (plan, fit, review/director, quota planner, series voices, cinematic fx, pitch gender, speaker unify); engines/orchestration in `data/dubbing/` (`GeminiDubApi`, `GeminiDubSession`, `DubRender`, `DubExport`, `DubResume`, `DubShorten`, `Azure*`, `EdgeTtsEngine`, `GroqDubEngine`, `GoogleCloudTts`, `CinematicAnalysis`).
- TTS providers: Gemini (`GeminiDubApi`, `GeminiTtsScheduler`), Azure (`AzureDubEngine`, `AzureCharCounter` 480k/month then Edge), Edge (`EdgeTtsEngine`), Groq Orpheus (`GroqDubEngine`, needs terms accepted), Google Cloud, Android system TTS (`AndroidDubEngine`).
- Key rotation / quota: `data/dubbing/GeminiKeyPool.kt`, `GeminiKeyMeta.kt`, `GeminiDubRouting.kt`, `core/dubbing/QuotaPlanner.kt`, `QuotaMode.kt`, `core/net/UsageLedger.kt`, `UsageReport.kt`, `data/UsageReportReceiver.kt`.
- Cinematic fx: `core/dubbing/CinematicFx.kt`, `data/dubbing/CinematicAnalysis.kt` (applied in `DubRender`). Music/effects separation: `data/separation/`.
- Player: `ui/player/` (`CarMediaService` = Android Auto browse/play, `PlayerScreen`, `OutputProfile` loudness, `DubDucking`, `AssistantSheet` = video chat assistant, `PlaybackService`).
- Library/home: `ui/library/` (`LibraryScreen`, `HomeLive` strip, `SubtitleTracksSheet`), `data/LibraryStore.kt`, `data/backup/`, `data/JobNotifier.kt`.
- Downloads/HLS: `data/DownloadManager.kt`, `Hls.kt`, `HlsAudioJoin.kt` (joins HLS folders for analysis/export), `ui/browser/`, `ui/downloads/`.
- Settings: `data/AppSettings.kt`, `ui/settings/` (keys in `ApiKeysScreen`, `UsageScreen`). Updater: `data/AppUpdater.kt`, `ui/UpdatePrompt.kt`. Crash reports (opt-in, needs user's service account): `data/CrashReports.kt`.
- UI for dubbing/translate: `ui/dubbing/`, `ui/translate/`.
- iOS twin: `Video2/`, README.md describes it.

## CI and build gotchas
- Workflow `.github/workflows/build-android.yml`: unit tests, then debug APK; on main it publishes release tag `android-vNNN` (about 10 min after merge). `build.yml` builds the iOS IPA.
- Robolectric artifact download flakes in CI (infra): rerun failed jobs, do not skip tests: `gh api -X POST repos/ahcrazy20-tech/video2/actions/runs/{run_id}/rerun-failed-jobs`.
- Unit tests touching `org.json` or `android.content.Intent` need `@RunWith(RobolectricTestRunner::class)` + `@Config(sdk=[34])`; prefer plain strings to avoid Robolectric.
- `sumOf` on Int lambdas can be ambiguous: annotate the type.
- `PipelineSmokeTest` is the end-to-end CI test with fakes.
- Each CI run is about 8–12 min; re-run only what failed.

## Changelog (newest first, one line per PR)
- #185 Speakers found on the phone (optional 26 MB WeSpeaker model in Settings; lines grouped by voice + pitch gender, saved as dubbing notes so a dub uploads no audio and spends no Gemini requests for speakers) + the library on Android Auto / media browsers (`CarMediaService`); untested on a phone or a car screen
- #184 On-screen text burned in place (Gemini gives each text's box, saved beside the on-screen track as .pos.json, one overlay per spot) + the knowledge backup also keeps dubbing options and speed/quota choices; untested on a phone
- #183 Series autopilot (Settings switch): new episodes of a show you already dubbed are translated and dubbed overnight (charging + Wi-Fi, app closed) with the last Gemini dub options; does not download; untested on a phone
- #182 Night dubbing with the app closed: headless Gemini dub (`HeadlessDub`, options saved from the last Gemini dub) run by WorkManager (`NightDub`) while charging on Wi-Fi, button on the dubbing control screen + self-test report in Settings; untested on a phone
- #181 Mouth sync: the dub voice is slowed/sped (max 15%/10%) to end where the actor's voice ends (cinematic switch) + a caption colour for each speaker in the player (from saved dubbing notes, tool in the player menu); untested by ear
- #180 Dubbing script: translation rewritten as spoken lines before the voices (numbers in words, sized per slot) + meaning check that repairs lines whose meaning drifted; both switchable in Settings, text requests only; untested by ear
- #179 Offline dubbing voices (Supertonic 3, optional ~400 MB download in Settings): 5 male + 5 female, gender matched, laugh/sigh kept; backup engine of the Gemini dub (before or after Edge); untested on a phone
- #178 Live Arabic captions over other apps (sound capture + Groq, floating box; untested on a phone) + follow show pages/YouTube lists and get a new-episode notification (Settings)
- #177 Burned export can add the translated on-screen text at the top + tapping the "dub finished" notification plays the video
- #176 Player: sound-only mode (video not decoded) + optional auto-play of the next episode in the same folder
- #175 Dictionaries & memory backup/restore (one JSON file, Drive via picker) + burned-subtitle export with the dubbed voice and three text sizes
- #174 Automatic review after a Gemini dub: lines no engine could speak are retried once after a minute (only those cost requests)
- #173 Usage screen forecast: about how many minutes of dub the remaining voice quota covers today and on a full day
- #172 Overnight mode for "dub all": each video of the queue starts only while charging on Wi-Fi (checkbox on the dubbing control screen; app stays open)
- #171 Dubbing runs in the background for real: the dub job lives in an app-level scope (DubBackground), closing the sheet or leaving the app no longer stops it, reopening shows its progress, a stop notification when it fails
- #170 Gemini models refreshed from Google's current docs (2.5 models dropped: 404 "no longer available to new users"; chain 3.8-flash, 3.5-flash-lite, 3.6-flash, 3.1-flash-lite, 3-flash-preview) + a 404 rests that model on every key for 12 h
- #169 Fix translation parking every key after ~15% (Google's normal 429 text mentions "billing", which parked the whole key until reset; only real billing/spend-cap errors do now) + "Reset counters and unpark all" also clears parked keys held in memory
- #168 Real Chromecast cast from the player: dubbed videos are exported with the dub and served from the phone over Wi-Fi (Cast SDK, untested on a TV)
- #167 Dub watchdog: while a dub runs a quiet alarm checks it; if Android killed the app a notification offers to carry on (tap resumes by itself)
- #166 Name the speakers of a video in the voice-cast review (labels only, voices unchanged)
- #165 Auto-sync captions: compares speech in the first 10 min of audio with caption times and sets the timing (button in caption settings)
- #164 Dub the whole series: one button on the dubbing control screen runs every unfinished video one after another (Gemini)
- #163 Review cards: save the current caption line from the player, spaced-repetition review (Leitner boxes)
- #162 Skip intro/recap: save an A-B part once per show, a Skip button appears at the same place in other episodes
- #161 Player: optional word-by-word caption highlight (estimated from cue time and word length)
- #160 Player sound mixer: sliders for dub voice, original under the dub and separated music (saved)
- #159 Short dub lines (<=40 chars) are shared between episodes (same voice/tone/words): no new TTS request; storage screen now reads the real dub-progress folder
- #158 Dubbing leaves sung (♪) lines and [sound] captions with the original sound: no TTS, no quota spent
- #157 Storage: free space, saved dub progress and translation cache shown separately; "Purge temp" no longer wipes dub progress; clear dub progress with confirm
- #156 Glossary: import from a text file (merged by word) and export/share the list
- #155 Pronunciation list for dubbing: "word = spelling" applied to every voice (Gemini and backups), whole words only
- #154 Tap the "quota is back" reminder and the waiting dub carries on by itself from the last saved line
- #153 Fix translation stuck at 95%: proofreading pass shows progress, can be stopped, gives up after a short wait or on quota, runs once (saved on resume)
- #152 Translation: per-minute 429s no longer park keys for long, all-rested lanes wait up to 35 min; when Gemini runs out the job pauses and the card offers Resume (wait for Gemini) or Continue with Groq
- #151 Fix translation: Gemini quota exhaustion no longer spills to MyMemory (job pauses, progress kept); Resume right after Stop now works
- #150 Settings and pickers redesign: bottom-sheet pickers, animated groups, search with empty state, status chips, haptics
- #149 Three new themes (Rose, Amber, Slate): 12 total
- #148 Usage screen: today's voice capacity card (projects x 4 speech models x 10)
- #147 Quota saving 5: text-only speaker/tone guess tries Groq/others before Gemini; (dub analysis from stored notes already existed)
- #146 Quota saving 4: TTS batches up to 12 lines/1100 chars (was 8/800); identical takes were already reused per video
- #145 Quota saving 3: Gemini translation batches 50 lines (was 20), review batches 80 (was 40)
- #144 Quota saving 2: round-robin over Gemini keys, lite-first for text analysis, 6 parallel analysis parts
- #143 Quota saving 1: no TTS probes before the reset for daily limits; wasted-request count on usage screen
- #141 Show on TV via system screen cast (mirroring only; real Chromecast needs muxed dubbed export) + PipelineSmokeTest
- #140 Daily per-key Gemini usage report (8 PM notification)
- #139 Translation cache (disk) so same lines are never translated twice
- #138 Loudness presets for dub voice (auto/headphones/phone/tv)
- #137 Cap cinematic fx strength with measured limits
- #136 Fix finished dub shown as paused
- #135 Long-video analysis split across keys in parallel
- #134 Scene brief and on-screen text on HLS videos
- #133 Opt-in crash reports (needs user's Firestore service account)
- #132 Per-show voice memory (SeriesVoices)
- #131 Director judges tone of hardest lines
- #130 Home strip with live progress + rich finished notifications
- #129 Cinematic dubbing: reverb, mic distance, lip-sync nudge, whisper/shout
- #128 Translate on-screen text
- #127 Scene-aware translation from video frames
- #126 Automatic subtitle quality score
- #125 Learn from subtitle edits
- #124 Dubbing director: auto-redo bad lines
- #123 Quota planner: important speakers keep Gemini
- #122 Auto voice casting by sound trait
- #121 Fix dubbing on downloaded HLS videos
- #120 Per-series memory for names/terms
- #119 Azure monthly counter + caption templates
- #118 Backup voices follow analysed tone
- #117 Per-stage engines (local transcribe, cloud translate)
- #116 Dubbing review studio: hear/redo one line
- #115 Fix HLS transcription (join folders)
- #114 Optional SenseVoice emotion tone
- #113 Unified Gemini key pool and quota parking
- #112 Save YouTube captions with the video
- #111 Dub one video in several languages
- #110 Export dubbed video with separated music/effects
- #109 Auto-shorten lines that cannot fit
- #108 Lifecycle-aware UI, diagnostics log, update hash check
- #107 Wait-or-switch on quota, one voice per speaker, durable checkpoint
- #106 Clean providers, multi-key rotation, grouped key settings
- #105 Visible subtitle capture, more sources
- #104 Media3 audio conversion fallback
- #103 Subtitle tracks sheet (edit/export/translate)
- #102 Capture page subtitle tracks
- #100 Pitch-based gender confirmation
- #99 Export dubbed audio/video and bilingual SRT
- #98 Share Gemini rest times across stages
- #97 Azure neural voices as first fallback
- Earlier: #42–#95 built the app base (browser, downloads, library, offline Whisper, translation, dubbing, in-app update). History may also be on branch `arena/kadr-smart-assistant`.
