# Changelog — Nova v21.0 Apex

**Version:** `21.0` (`versionCode = 32`)  
**Package:** `com.nova.assistant`

## All 6 Modules of Nova v21.0 Apex

### Module 1: Flagship UI/UX Redesign & Edge-to-Edge Polish
- **True Edge-to-Edge & Inset Safety (`MainActivity.kt`, `activity_main.xml`, `themes.xml`):** Enabled `WindowCompat.setDecorFitsSystemWindows(window, false)`, transparent system bar styling, `WindowInsetsControllerCompat` appearance adaptation, and safe `ViewCompat.setOnApplyWindowInsetsListener` padding for system bars, display cutouts, navigation gesture bars, and IME keyboard across all screens.
- **AMOLED Dark `#0B0E0C` + Editorial Light `#F7F5F2` (`values-night/colors.xml`, `values/colors.xml`):** Pure AMOLED `#0B0E0C` background with `#1E2420` 1dp dark hairlines alongside `#F7F5F2` warm paper light mode and `#E4E2DF` hairlines.
- **Home Quick-Actions Strip, Neural Voice Row & Composer Morph (`activity_main.xml`, `EditorialMotion.kt`):** Added 48dp touch-target quick actions (`Live Control`, `AI Health`, `Playbooks`, `Voice & Wake`), added Settings `Neural Voice (TTS)` row, refined `0.96x` spring press feedback + composer send morph animation, while keeping instant launch after onboarding and `ThreadMessage` `RecyclerView` streaming.

### Module 2: Zero-Obstruction Stealth Automation Overlay
- **Removed Blocking Overlays (`FloatingOrbService.kt`, `StealthOverlayPolicy.kt`):** Eliminated floating live commentary bubble cards (`postBubble` logs silently to step telemetry only) and completely removed top-of-screen `AUTOPILOT` / `LIVE CONTROL` banners so underlying apps stay 100% unobstructed.
- **Minimal Stealth Feedback (`EdgeGlowView.kt`, `VirtualCursorOverlay.kt`, `NovaAccessibility.kt`):** Narrowed `EdgeGlowView` to an ultra-thin `3dp` outer perimeter aura, added smooth `600ms` idle fade-out on `VirtualCursorOverlay`, added a tiny `28dp` bottom-right corner Stop dot (`✕`) + instant Hardware **Volume-Down** emergency stop (`onKeyEvent`), and restricted pop-up dialogs strictly to **OTP Input** (`ask_user`) or **UPI/Payment Hard-Stop** (`PAYMENT_HARD_STOP`).

### Module 3: Learned Playbook Cache — 0-Token Instant Replay
- **SQLite Playbook Engine (`PlaybookCacheStore.kt`, `NovaMemoryDb.kt`):** Added `playbooks` table (`DB_VERSION = 4`), Hinglish filler normalization, fuzzy similarity matching (`>= 0.82`), and 0-token local replay with `VirtualCursorOverlay` animation.
- **Self-Healing Fallback (`NovaAccessibility.kt`):** Verifies target node/viewId presence before each step; on UI changes, seamlessly hands off mid-run to live AI + Vision and updates the cached playbook upon success. Added a **Playbooks** management sheet in `EditorialHubSheets.kt`.

### Module 4: Natural Neural TTS Voice Engine
- **Neural Cloud + Offline Fallback (`NeuralTtsEngine.kt`, `ListenService.kt`, `Prefs.kt`):** Added configurable Neural TTS backends (`System Android TTS`, `OpenAI /v1/audio/speech`, `ElevenLabs`, `Custom URL`) with Keystore-encrypted API keys over pooled `HttpClient`, strict `2.5s` timeout fallback to on-device Android `TextToSpeech`, markdown stripping, and automatic mute during active YouTube/Spotify playback.

### Module 5: App Health Telemetry, Crash Guard & Core Reliability
- **Per-App Reliability (`AppHealthTracker.kt`, `NovaMemoryDb.kt`):** Added `app_health` SQLite table; automatically promotes apps with 3+ consecutive Accessibility step failures to Android 11+ **Vision-first** (`takeScreenshot`) mode and resets automatically once Accessibility recovers.
- **Global Crash Logger & Overlay Safety (`NovaApp.kt`, `NovaDiagnostics.kt`, `FloatingOrbService.kt`):** Installed global sanitized `UncaughtExceptionHandler` diagnostics and `isAttachedToWindow` + `runCatching` guards around all `WindowManager` operations, while preserving v20 wake/VAD, `VoiceIntentRepair`, `FastScreenCommander`, Gemini 3.x + `ListModels`, and strict 1:1 WhatsApp auto-reply fixes.

### Module 6: Verification, Tests & CI
- Added `NovaV21ApexTests.kt` (31 pure-JVM unit tests); all **173/173** unit tests pass (`NovaUnitTests`: 18, `NovaV17UnitTests`: 38, `NovaV18AutopilotTests`: 44, `NovaV20UltimateTests`: 42, `NovaV21ApexTests`: 31) and debug APK (`versionCode = 32`, `versionName = "21.0"`, `59M`) builds cleanly. Updated `.github/workflows/build.yml`, `README.md`, and `FEATURE_STATUS.md`.
