# Nova Assistant — v21.0 Apex

A flagship, zero-obstruction, 120fps AI-first bilingual (Hindi/Hinglish/English) Android voice assistant and autonomous **any-app phone operator** (`com.nova.assistant`).

## Highlights (v21.0 Apex)

- **Flagship Edge-to-Edge Editorial UI (`MainActivity.kt`, `activity_main.xml`, `themes.xml`, `values-night/colors.xml`):**
  - True edge-to-edge (`WindowCompat.setDecorFitsSystemWindows(window, false)`) with `WindowInsetsCompat` safety across status bar, display cutout, navigation gesture bar, and IME keyboard.
  - Pure AMOLED Dark (`#0B0E0C` + `#1E2420` 1dp hairlines) alongside Warm Editorial Light (`#F7F5F2` + `#E4E2DF`), 16dp/20dp spacing rhythm, Home quick-actions strip (`Live Control`, `AI Health`, `Playbooks`, `Voice & Wake`), smooth composer Send morph animation, and `0.96x` tactile spring press physics (`EditorialMotion.kt`).
  - Instant cold launch straight to Home after onboarding, IO-thread warmup (`NovaApp.kt`), lazy per-screen refreshes, and 60fps `DiffUtil` Markdown chat (`ChatThreadAdapter.kt` using `ThreadMessage`).
- **Zero-Obstruction Stealth Automation Overlay (`StealthOverlayPolicy.kt`, `FloatingOrbService.kt`, `EdgeGlowView.kt`, `VirtualCursorOverlay.kt`):**
  - Completely removes floating live commentary bubble cards and top status bar banners (`AUTOPILOT` / `LIVE CONTROL` pills) so 100% of underlying apps stay unobstructed.
  - Renders ONLY an ultra-thin `3dp` animated outer border (`EdgeGlowView`), a white pointer cursor (`VirtualCursorOverlay`) that smoothly fades out after `600ms` idle, a tiny `28dp` corner Stop dot (`✕`), and instant **Hardware Volume-Down** emergency stop (`NovaAccessibility.onKeyEvent`).
  - Shows compact bottom dialogs strictly for **OTP input** (`ask_user`) or **UPI / Payment Hard-Stop** (`PAYMENT_HARD_STOP`).
- **Learned Playbook Cache — 0-Token Instant Replay (`PlaybookCacheStore.kt`, `NovaMemoryDb.kt`):**
  - Records verified multi-step task sequences in SQLite (`playbooks` table) and replays similar goals (`similarity >= 0.82`) locally using the White Pointer Cursor with zero cloud LLM tokens.
  - Self-healing fallback verifies expected target nodes/viewIds before every step and seamlessly hands off mid-run to live AI Autopilot + Vision if an app UI changed.
- **Natural Neural TTS Engine (`NeuralTtsEngine.kt`, `ListenService.kt`, `Prefs.kt`):**
  - Supports offline System Android TTS (default) as well as OpenAI `/v1/audio/speech`, ElevenLabs, and custom Neural TTS endpoints with Keystore-encrypted keys (`SecureVault.kt`), strict `2.5s` latency fallback to Android TTS, markdown speech stripping, and automatic media playback mute.
- **App Health Telemetry & Core Reliability (`AppHealthTracker.kt`, `NovaDiagnostics.kt`, `NovaApp.kt`):**
  - Tracks per-package Accessibility success/failure counts in SQLite (`app_health` table) and automatically escalates apps with 3+ consecutive Accessibility failures to Android 11+ **Vision-first** (`takeScreenshot`) mode until Accessibility recovers.
  - Global `UncaughtExceptionHandler` sanitized crash logger, `isAttachedToWindow` WindowManager safety guards, and preserved v20 fixes (clean `MIC` audio source, opt-in Noise Cancellation OFF by default, `<= 160` VAD noise floor, `VoiceIntentRepair`, `FastScreenCommander`, strictly 1:1 WhatsApp auto-reply).

## Verification

- **Unit Tests (`:app:testDebugUnitTest`)**: **173/173 passed** (`NovaUnitTests`: 18, `NovaV17UnitTests`: 38, `NovaV18AutopilotTests`: 44, `NovaV20UltimateTests`: 42, `NovaV21ApexTests`: 31; 0 skipped, 0 failures).
- **APK Build (`:app:assembleDebug`)**: `versionCode = 32`, `versionName = "21.0"`, compiled cleanly with zero errors (`59M` `app-debug.apk`).
