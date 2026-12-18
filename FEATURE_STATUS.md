# Nova Assistant — Feature Status (v18.1 Ultra Autopilot)

**Package:** `com.nova.assistant` | **Version:** `18.1` (`versionCode = 28`)

| Module | Feature Area | Status | Key Files |
| :--- | :--- | :--- | :--- |
| **1** | AI-First Hinglish Speech & `AutopilotPlan` | **Implemented & Tested** | `Resolver.kt`, `NovaOrchestrator.kt`, `GeminiClient.kt`, `HinglishConverter.kt` |
| **2** | Indexed Screen Graph (`[n#]`) + Vision Fallback | **Implemented & Tested** | `UiScreenMapper.kt`, `accessibility_service_config.xml` |
| **3** | 45-Step `Observe -> Think -> Act -> Verify` Engine | **Implemented & Tested** | `NovaAccessibility.kt`, `ActionExecutor.kt` |
| **4** | Live Overlay (Glow, Top Pill, Highlight Box, Summary) | **Implemented & Built** | `FloatingOrbService.kt`, `EdgeGlowView.kt`, `TargetHighlightOverlay.kt` |
| **5** | Security Hard-Stops & `ask_user` OTP Pause/Resume | **Implemented & Tested** | `SensitiveActionGuard.kt`, `NovaAccessibility.kt`, `FloatingOrbService.kt` |
| **6** | WhatsApp Remote Trigger & Away Auto-Reply Mode | **Implemented & Tested** | `NovaNotificationListener.kt`, `Prefs.kt`, `EditorialHubSheets.kt`, `CommandIntentRegistry.kt` |
| **7** | v17+ Foundation & Live `ListModels` Auto-Discovery | **Preserved & Verified** | `GeminiClient.kt`, `HttpClient.kt`, `AiRouter.kt`, `SecureVault.kt`, `.github/workflows/build.yml` |
| **8** | Pure-JVM Unit Tests & Debug APK Build | **Verified (89/89 Pass)** | `NovaUnitTests.kt` (18), `NovaV17UnitTests.kt` (38), `NovaV18AutopilotTests.kt` (33) |
