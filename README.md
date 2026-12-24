# Nova Assistant — v20.0 Ultimate

A lag-free, 120fps AI-first bilingual (Hindi/Hinglish/English) Android voice assistant and autonomous **any-app phone operator** (`com.nova.assistant`).

## Highlights (v20.0 Ultimate)

- **Zero-Lag Core & Instant Launch (`NovaApp.kt`, `MainActivity.kt`, `ChatThreadAdapter.kt`):**
  - Instant cold launch straight to Home after onboarding, IO-thread `AppIndex` / `NovaMemoryDb` / offline Vosk warmup, lazy per-screen refreshes, automatic animator pause when hidden or screen-off (`VoiceWaveformView.kt`, `EdgeGlowView.kt`), and 60fps `DiffUtil` Markdown chat (`ThreadMessage`) with dark Copy Code cards.
- **Bulletproof Wake-Word & Raw Mic VAD (`OpenWakeWordEngine.kt`, `Prefs.kt`):**
  - Defaults to clean `AudioSource.MIC` (automatic fallback to `VOICE_RECOGNITION`), keeps Android `NoiseSuppressor` and `AcousticEchoCanceler` **OFF by default**, caps `noiseFloorRms <= 160.0` on quiet frames only, verifies human speech with SNR + Zero-Crossing Rate (`0.02..0.28`), and blocks silent false triggers (`speechHangoverFrames == 0`).
- **Live Hands-Free White Cursor & Sub-Second Control (`VirtualCursorOverlay.kt`, `FastScreenCommander.kt`, `FloatingOrbService.kt`):**
  - Crisp 240ms cubic-out animated white pointer arrow with tap ripple, Continuous **Live Control** mode (via Floating Orb, Quick Tile, or voice *"Live control on karo"*), and `<350ms` local `FastScreenCommander` (`scroll`, `scroll again`, `home`, `back`, `recents`, `open camera`, `click photo`, `open the photo`, `go to my profile`, visible item taps, dual-app primary chooser).
- **Voice Repair & Resilient Any-App Autopilot (`VoiceIntentRepair.kt`, `UiScreenMapper.kt`, `NovaAccessibility.kt`, `GeminiClient.kt`):**
  - Mid-sentence self-correction & phonetic/fuzzy STT repair with subtle orb badges, Gemini 3.x + live `GET /v1beta/models` auto-discovery, `[n1]`–`[n65]` Indexed Screen Graph + Android 11+ `takeScreenshot()` Vision fallback, 90s Play Store install waiter, Sponsored/Ad immunity, and mid-task voice steering.
- **Hard Security Stops & Strictly 1:1 WhatsApp Automation (`SensitiveActionGuard.kt`, `NovaNotificationListener.kt`):**
  - Hard security stops on UPI PIN, Payment Options, CVV, Netbanking, passwords, and factory reset alongside 90s `ask_user` OTP pause/resume.
  - WhatsApp Away Auto-Reply is strictly 1:1-only (blocked across ALL group notification signals) with 20s anti-loop cooldown and max 5 replies/contact/session.

## Verification

- **Unit Tests (`:app:testDebugUnitTest`)**: **142/142 passed** (`NovaUnitTests`: 18, `NovaV17UnitTests`: 38, `NovaV18AutopilotTests`: 44, `NovaV20UltimateTests`: 42; 0 skipped, 0 failures).
- **APK Build (`:app:assembleDebug`)**: `versionCode = 31`, `versionName = "20.0"`, compiled cleanly with zero errors.
