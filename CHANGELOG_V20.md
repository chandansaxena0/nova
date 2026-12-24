# Changelog — Nova v20.0 Ultimate

**Version:** `20.0` (`versionCode = 31`)  
**Package:** `com.nova.assistant`

## All 7 Pillars of Nova v20.0 Ultimate

### Pillar 1: Zero-Lag 120fps Performance & Instant Launch
- **Instant Cold Start (`MainActivity.kt`):** Eliminated the 720ms artificial `runSplashSequence()` delay whenever `Prefs.onboardingDone(this)` is true, opening directly into `Screen.HOME`.
- **Zero Main-Thread Blocking (`NovaApp.kt`, `MainActivity.kt`):** Moved `AppIndex.refresh()`, `NovaMemoryDb` recent-history restoration, and optional offline `ModelFiles.ensure()` warmup onto `Dispatchers.IO` coroutines.
- **Lazy Screen Refresh:** Replaced eager `refreshAllUi()` with `refreshActiveScreen(currentScreen)` so only the active screen refreshes.
- **GPU / Battery Saver Animations (`VoiceWaveformView.kt`, `EdgeGlowView.kt`):** Automatically pause frame loops when `visibility != View.VISIBLE`, `windowVisibility != View.VISIBLE`, or `PowerManager.isInteractive == false`.
- **60fps RecyclerView Chat & Naming Integrity (`ChatThreadAdapter.kt`, `MarkdownFormatter.kt`):** Standardized the chat-thread UI model to `ThreadMessage` (keeping `NovaNotificationListener.ChatMessage` conflict-free), with `DiffUtil` `PAYLOAD_STREAM_TEXT` partial updates, dark fenced code cards with 1-tap Copy Code, and `stripForSpeech()`.

### Pillar 2: Bulletproof Wake-Word & Noise-Cancellation Fix (`OpenWakeWordEngine.kt`, `ListenService.kt`, `Prefs.kt`)
- **Raw Clean Mic Default:** Prioritizes `MediaRecorder.AudioSource.MIC` first (switching to `VOICE_RECOGNITION` only if `MIC` delivers zero PCM / stalls).
- **Explicit Noise Cancellation Toggle (`Prefs.noiseCancellationEnabled`):** Defaults to `false` so Android/OEM `NoiseSuppressor` and `AcousticEchoCanceler` stay off and released unless explicitly enabled by the user.
- **Calibrated Human-Voice VAD:** Strictly caps `noiseFloorRms <= 160.0` (never 420.0), updates noise floor only on quiet frames (`rms < 220.0`) after ~1s startup calibration via slow EMA (`0.985 / 0.015`), validates human speech with `isLikelyHumanSpeech` (`rms >= maxOf(95.0, noiseFloorRms * 1.55)` & Zero-Crossing Rate `0.02..0.28`), and enforces a strict silence guard (`speechHangoverFrames == 0` blocks both ONNX neural and Vosk wake triggers).

### Pillar 3: Skydive-Style Live Hands-Free White Cursor & Sub-Second Control
- **Smooth White Pointer Cursor (`VirtualCursorOverlay.kt`):** Full-screen non-touchable transparent overlay drawing a crisp white pointer arrow with dark border/shadow + white tap ripple using 240ms cubic-out `glideAndClick` / `glideAndSwipe`, wired into `FloatingOrbService` and `NovaAccessibility`.
- **Continuous Live Hands-Free Mode (`ListenService.kt`, `NovaState.kt`, `NovaQuickTileService.kt`, `CommandIntentRegistry.kt`):** Toggleable via Floating Orb tap, Quick Tile, Power Hub, or voice (*"Live control on/off karo"*, *"Start hands free mode"*), showing the top `LIVE CONTROL • Listening...` pill (`⏸` / `✕`) for rapid-fire commands without repeating `"Hey Nova"`.
- **Sub-Second `FastScreenCommander.kt` (<350ms local execution):** Handles `scroll` / `scroll again` / `scroll down` / `scroll up`, `home` / `back` / `recents`, `open camera`, `click photo`, `open the photo`, `go to my profile`, fuzzy visible target taps (`play <title>` skipping `Sponsored` ads), and Dual-App chooser primary auto-pick (`detectDualAppPrimaryNode`).

### Pillar 4 & 5: Voice Mistake Auto-Repair, Any-App AI Autopilot, Payment Hard-Stops & OTP Pause/Resume
- Preserves Gemini 3.x-first defaults + live `GET /v1beta/models` (`ListModels`) auto-discovery (`GeminiClient.kt`).
- `VoiceIntentRepair.kt` self-corrections, phonetic/fuzzy Levenshtein (`<= 2`) typo fixes, correction badges, and deictic live-screen context injection.
- `UiScreenMapper.kt` (`[n1]`..`[n65]`, `ad_marker`, transient OEM toast immunity, Play Store 90s install waiter, Swiggy cart replace auto-confirm, Android 11+ `takeScreenshot()` Vision fallback).
- `SensitiveActionGuard.kt` hard-stops on UPI PIN, Payment Options, CVV, Netbanking, passwords, and factory reset while permitting Play Store installs and PhonePe login + 90s `ask_user` OTP pause/resume.

### Pillar 6: Strictly 1:1-Only WhatsApp Auto-Reply & Remote Trigger
- `NovaNotificationListener.detectWhatsAppGroupChat` blocks ALL group chats via `EXTRA_IS_GROUP_CONVERSATION`, `EXTRA_CONVERSATION_TITLE != sender`, and `:` / `messages)` / `@` formats (zero override toggle), with 20s cooldown & max 5 replies/contact/session.

### Pillar 7: Verification & Build
- Added `NovaV20UltimateTests.kt` (42 pure-JVM tests); full suite passes **142/142 tests** (`NovaUnitTests`: 18, `NovaV17UnitTests`: 38, `NovaV18AutopilotTests`: 44, `NovaV20UltimateTests`: 42) and debug APK (`versionCode = 31`, `versionName = "20.0"`) builds cleanly.
