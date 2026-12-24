# Nova Assistant — Feature Status (v20.0 Ultimate)

**Package:** `com.nova.assistant` | **Version:** `20.0` (`versionCode = 31`)

| Pillar | Feature Area | Status | Key Files |
| :--- | :--- | :--- | :--- |
| **1** | 120fps Core, Instant Launch, Lazy UI, `ThreadMessage` | **Implemented & Tested** | `NovaApp.kt`, `MainActivity.kt`, `VoiceWaveformView.kt`, `EdgeGlowView.kt`, `ChatThreadAdapter.kt`, `MarkdownFormatter.kt` |
| **2** | Raw MIC Default, `NoiseSuppressor`/`AEC` Off, `<= 160` VAD | **Implemented & Tested** | `OpenWakeWordEngine.kt`, `ListenService.kt`, `Prefs.kt` |
| **3** | White `VirtualCursorOverlay`, `FastScreenCommander`, Live Control | **Implemented & Tested** | `VirtualCursorOverlay.kt`, `FastScreenCommander.kt`, `FloatingOrbService.kt`, `NovaQuickTileService.kt` |
| **4** | `VoiceIntentRepair`, `[n#]` Screen Graph, Vision, 45-Step Engine | **Implemented & Tested** | `VoiceIntentRepair.kt`, `UiScreenMapper.kt`, `NovaAccessibility.kt`, `Resolver.kt`, `GeminiClient.kt` |
| **5** | Hard Payment Stops & 90s `ask_user` OTP Pause/Resume | **Implemented & Tested** | `SensitiveActionGuard.kt`, `NovaAccessibility.kt`, `FloatingOrbService.kt` |
| **6** | Strictly 1:1 WhatsApp Auto-Reply & Trusted Remote Trigger | **Implemented & Tested** | `NovaNotificationListener.kt`, `Prefs.kt`, `EditorialHubSheets.kt` |
| **7** | Unit Tests, ProGuard/R8, CI Build & Releases | **Verified (142/142 Pass)** | `NovaV20UltimateTests.kt` (42), `NovaV18AutopilotTests.kt` (44), `NovaV17UnitTests.kt` (38), `NovaUnitTests.kt` (18), `.github/workflows/build.yml` |
