# Nova Assistant — v18.3 Ultra Autopilot Pro

An AI-first, bilingual (Hindi/Hinglish/English) Android voice assistant and autonomous **any-app phone operator** (`com.nova.assistant`).

## Key Capabilities (v18.0)

- **Live Voice Error & Pronunciation Auto-Repair (`VoiceIntentRepair.kt`):**
  - Resolves mid-sentence self-corrections (*"Rahul ko — nahi nahi, Amit ko"*, *"Pizza nahi, Biryani"*), repairs phonetic/STT typos against installed apps & contacts (`"askey"` → `"Ashke"`, `"swigi"` → `"Swiggy"`), displays subtle `Fixed: ...` correction badges, and attaches live screen context for deictic commands (*"isko play karo"*, *"yeh wala cart mein add karo"*).
- **AI-First Natural Speech Understanding (`Resolver.kt`, `NovaOrchestrator.kt`, `GeminiClient.kt`):**
  - Understands casual, rambling, multi-step Hindi/Hinglish voice requests (Spotify wedding playlists, Naukri.com job applications, Swiggy checkout prep, WhatsApp group creation, Instagram reels commenting, Play Store install + login) via structured `AutopilotPlan` execution.
  - Keeps 1-step offline device commands (flashlight, timer, alarm, Wi-Fi/settings) instant and local.
- **Indexed Screen Graph & Android 11+ Vision Fallback (`UiScreenMapper.kt`):**
  - Converts Accessibility trees into compact, prioritized top-65 `[n1]`, `[n2]` indexed UI nodes with exact center coordinates `(cx, cy)`, `ad_marker` tags, loading signals, and `noResults` hints.
  - Falls back to `AccessibilityService.takeScreenshot()` + `AiTaskType.VISION` 1000x1000 normalized grid tapping when native UI trees are sparse or custom-rendered.
- **Observe -> Think -> Act -> Verify Engine (`NovaAccessibility.kt`):**
  - 45-step autonomous loop supporting `open_app`, `tap_node` (with gesture fallback), `tap_xy`, `type_text` (with clipboard-paste fallback), `scroll`, `back`, `home`, `wait`, `ask_user`, and `done`.
  - Automatically skips YouTube `Skip Ad` overlays, dismisses promo popups, avoids tapping `Sponsored` cards, adapts to unavailable search items, and recovers from repeated screen states.
- **Live Visual Overlay (`FloatingOrbService.kt`, `EdgeGlowView.kt`, `TargetHighlightOverlay.kt`):**
  - Animated screen-edge glow, top `AUTOPILOT` status pill (Mute / Pause / Resume / Instant Stop), draggable orb + live Hinglish narration bubble, `#F59E0B` target highlight rectangle before taps, and rich completion summary cards.
- **Security Hard-Stops & OTP Pause/Resume (`SensitiveActionGuard.kt`):**
  - Enforces strict hard-stops on UPI PINs, CVV, Netbanking/login passwords, factory resets, and payment confirmation screens (`Payment Options` / `Proceed to Pay`).
  - Pauses seamlessly (`ask_user`) for up to 90 seconds on login OTP or user choices via floating voice/text input card and resumes automatically.
- **WhatsApp Automation (`NovaNotificationListener.kt`, `EditorialHubSheets.kt`):**
  - Opt-in **Remote Command Trigger** for trusted contacts (`Self`, configurable names) or command prefixes (`nova:`, `play `, `song `).
  - Opt-in **Away Auto-Reply Mode** with Hinglish AI replies, group-chat ignore, OTP/self/system exclusion, 20-second cooldown, and a 5-reply per-contact session cap.
- **Reliable Foundation, Live Model Discovery & CI:**
  - OkHttp 4.12.0 HTTP/2 pooling (`HttpClient.kt`), 5-minute AI provider circuit breaker (`AiRouter.kt`), Gemini 3.x-first defaults + live `GET /v1beta/models` auto-discovery (`GeminiClient.kt`), DiffUtil chat thread (`ChatThreadAdapter.kt`), R8 release shrinking (`app/proguard-rules.pro`), corrupted Keystore recovery (`SecureVault.kt`), and automated GitHub Actions builds (`.github/workflows/build.yml`).

## Build & Verification

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

- Verified `100` unit tests passing (`NovaUnitTests`: 18, `NovaV17UnitTests`: 38, `NovaV18AutopilotTests`: 44; 0 failures, 0 skipped) and debug APK (`versionCode = 30`, `versionName = "18.3"`) compiled cleanly.
