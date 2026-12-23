# Changelog — Nova v18.3 Ultra Autopilot Pro

**Version:** `18.3` (`versionCode = 30`)  
**Package:** `com.nova.assistant`

## v18.3 Ultra Autopilot Pro Upgrades
- **Module 1 (`VoiceIntentRepair.kt`, `Contacts.kt`, `ListenService.kt`, `MainActivity.kt`, `Resolver.kt`):**
  - Mid-sentence self-correction detection (`"nahi nahi"`, `"sorry"`, `"mera matlab"`, `"galti se bol diya"`, `"actually"`, `"X nahi, Y"`) keeping only the intended command.
  - Phonetic & Damerau-Levenshtein (`<= 2`) typo repair against installed `AppIndex` labels, `Contacts.listDisplayNames`, and Indian terms (`"askey"` -> `"Ashke"`, `"phoenpe"` -> `"PhonePe"`, `"swigi"` -> `"Swiggy"`, `"soptify"` -> `"Spotify"`, `"naukari"` -> `"Naukri"`, `"yootube"` -> `"YouTube"`, `"whatsap"` -> `"WhatsApp"`, `"insta"` -> `"Instagram"`), with subtle `Fixed: ...` orb bubble badges.
  - Screen-aware deictic detection (`"isko play karo"`, `"yeh wala cart mein add karo"`, `"upar scroll karo"`) attaching the live `UiScreenMapper` snapshot to AI prompts (`GeminiClient.planAutopilot` & `AutopilotPlan.screenContext`).
- **Module 4 (`NovaAccessibility.kt`, `UiScreenMapper.kt`, `ListenService.kt`):**
  - Play Store Smart Install Waiter (`isPlayStoreInstallPending` / `isPlayStoreReadyToOpen`) polling up to 90s during `"Pending..."` / `"Downloading..."` / `"Installing..."` without burning the 45-step budget until `"Open"` appears.
  - Food-delivery `"Replace cart item? -> Yes"` auto-confirm (`findReplaceCartConfirmNodeId`), mid-task voice pause/resume/live course-correction (`injectLiveUserCorrection`), and step-3 keyboard dismiss + Vision fallback recovery.
- **Module 7 (`NovaNotificationListener.kt`, `EditorialHubSheets.kt`):**
  - Strictly 1:1-only WhatsApp Away Auto-Reply & Remote Trigger enforced via 3-signal `detectWhatsAppGroupChat` (`EXTRA_IS_GROUP_CONVERSATION`, `EXTRA_CONVERSATION_TITLE != sender`, and `:` / `messages)` / `@` group formats) with no group override toggle.

## v18.2 Play Store, PhonePe Login & Overlay Fixes
- **`SensitiveActionGuard.kt` (Play Store & Wallet Onboarding Immunity):**
  - Added `STORE_OR_INSTALLER_PACKAGES` (`com.android.vending`, package installers) so Play Store listings mentioning `"PhonePe UPI"`, `"Google Pay: Secure UPI payment"`, or `"Fast UPI Transfers"` stay `SAFE` during app search/install, while still hard-blocking actual Play Store purchase/password gates (`1-tap buy`, `verify it's you`).
  - Tightened `PAYMENT_CONFIRM_SCREEN_PATTERNS` to real checkout signals (`Payment Options`, `Proceed to Pay`, `Total Payable`, `Pay via UPI`, `Select Payment Method`) and separated `WALLET_DASHBOARD_OR_PAY_SIGNALS` (`Scan & Pay`, `Check Balance`, `To Bank/UPI`) from PhonePe login/SIM/OTP onboarding screens.
- **`FloatingOrbService.kt` & `MainActivity.kt`:** Cleared leftover summary cards and floating bubbles cleanly on `Open chat`, `Dismiss`, and `MainActivity.onResume()`.
- **`NovaAccessibility.kt` & `GeminiClient.kt`:** Fixed `typeIntoTarget` hint detection and `ACTION_IME_ENTER` on focused `EditText` nodes, tightened `buildCheckoutSummaryText` price matching, and instructed Autopilot to wait during Play Store `Pending...` / `Downloading...` / `Installing...` states until `Open` appears.

## v18.1 Reliability & Live Model Auto-Discovery Fix
- **`GeminiClient.kt` & `Prefs.kt` (Gemini 3.x + Live `ListModels` Auto-Discovery):**
  - Updated `DEFAULT_MODEL` to `"gemini-3.5-flash-lite"` and prioritized `"gemini-3.5-flash-lite"`, `"gemini-3.8-flash"`, `"gemini-3.6-flash"`, `"gemini-3.1-flash-lite"` ahead of legacy `2.5` fallbacks in `FALLBACK_MODELS`.
  - Removed `gemini-3.5-flash-lite`, `gemini-3.6-flash`, `gemini-3.8-flash` from `Prefs.deprecated` so 3.x models work cleanly.
  - Added shared `executeWithModelFallback`, `adaptBodyForModel`, `parseAvailableGenerateModels`, `discoverLiveModels` (`GET /v1beta/models`), and `syncResolvedGeminiModel` so any `HTTP 404` automatically discovers active `generateContent` models for your key, caches & saves the working model, and retries without failing.
- **`UiScreenMapper.kt` & `NovaAccessibility.kt` (Transient Overlay Immunity & Multi-Provider Fallback):**
  - Added `selectBestWindowIndex` to keep active `TYPE_APPLICATION` windows (`Play Store`, etc.) above transient OEM system toasts (`Entered Audio booster`, volume overlays) while preserving real Android permission dialogs.
  - Added a brief settle check on early Autopilot steps before Vision Fallback and upgraded `NovaAccessibility` to fall back across configured `AiRouter` providers (`thinkNextStepAcrossProviders`) with clean error reporting.
- **`HinglishConverter.kt`:** Repaired `"Google play install ..."` STT slips to `"Google Pay install ..."` without altering `"Google Play Store"`.

## What's New in v18.0 Ultra Autopilot

### Module 1: AI-First Natural Speech Understanding & Goal Planner
- Upgraded `Resolver.kt`, `NovaOrchestrator.kt`, `GeminiClient.kt`, and `CommandParser.kt` with structured `AutopilotPlan` (`mode`, `goal`, `targetApp`, `subGoals`, `initialSpeech`).
- Natural, casual, multi-sentence Hindi/Hinglish/English commands (Spotify wedding playlists, Naukri.com profile & job applications, Swiggy food ordering, WhatsApp group creation, Instagram follow/reels comments, Play Store install + login) route cleanly to AI planning instead of failing brittle regex splits (`UltimatePowerHelper.splitChainedCommands` preserves unified autopilot sentences).
- Enhanced `HinglishConverter.kt` Devanagari/STT normalization for Swiggy, Zomato, Blinkit, Zepto, LinkedIn, Play Store, Naukri.com, and PhonePe.
- Kept crisp 1-step local shortcuts (flashlight, timer, alarm, wifi) instantaneous offline.

### Module 2: Indexed Screen Graph (`[n1]`, `[n2]`) + Android 11+ Vision Fallback
- Added `UiScreenMapper.kt` to convert `AccessibilityNodeInfo` hierarchies into compact, prioritized `[n#]` indexed graphs (`MAX_INDEXED_NODES = 65`) with role, label, exact center coordinates `(cx, cy)`, flags (`clickable`, `editable`, `scrollable`, `focused`, `dialog`, `ad_marker`), `packageName`, `screenTitle`, `keyboardVisible`, loading spinner detection, and `"No results found"` detection.
- Enabled `android:canTakeScreenshot="true"`, `flagRetrieveInteractiveWindows`, and `typeWindowContentChanged` in `accessibility_service_config.xml`.
- Added Android 11+ (API 30+) `AccessibilityService.takeScreenshot()` JPEG capture + `GEMINI_VISION` (`AiTaskType.VISION`) 1000x1000 normalized coordinate grid (`UiScreenMapper.normalizedToScreenPx`) fallback when accessibility trees are sparse or stuck.

### Module 3: Observe -> Think -> Act -> Verify Autopilot Engine
- Upgraded `NovaAccessibility.kt` into a 45-step `Observe -> Think -> Act -> Verify` state machine with structured JSON actions (`open_app`, `tap_node`, `tap_xy`, `type_text`, `scroll`, `back`, `home`, `wait`, `ask_user`, `done`).
- Added `dispatchGesture` tap fallback when `ACTION_CLICK` returns false, clipboard-paste fallback when `ACTION_SET_TEXT` is ignored, and dynamic settle waits with natural Hinglish loading narration.
- Added Sponsored/Ad & Popup immunity (`isVideoSkipAdLabel`, `shouldAutoDismissOverlay`, `isSystemPermissionAllow`, blocking taps on `ad_marker` cards) and unavailable-item pivot + Vision/scroll/back stuck recovery.

### Module 4: Live Visual Overlay
- Added `TargetHighlightOverlay.kt` to flash an amber (`#F59E0B`) glowing rounded rectangle + ripple around target elements right before taps/typing.
- Upgraded `FloatingOrbService.kt` with top `AUTOPILOT` control pill (step progress, Mute voice toggle, Pause/Resume, instant Stop), animated `EdgeGlowView.kt`, live Hinglish status bubble + non-blocking TTS progress, and a rich completion Summary Card with **Open chat**.

### Module 5: Human-in-the-Loop OTP Pause/Resume & Hard Security Stop
- Upgraded `SensitiveActionGuard.kt` with `evaluateAutopilotScreen`, `isHardBlockedGoal`, and `shouldMaskInputInLogs`:
  - Hard-stops immediately on UPI PIN, NPCI PIN pad, bank apps, netbanking/login passwords, Card CVV, payment confirmations (`Payment Options`, `Proceed to Pay`, `Total Payable`), and Factory Reset.
  - Allows PhonePe/wallet login/onboarding flows and checkout cart preparation up to the Payment Options screen.
- Added interactive 90-second `ask_user` pause/resume in `NovaAccessibility.kt` and `FloatingOrbService.kt` with floating text + microphone OTP/choice prompt card.

### Module 6: WhatsApp Remote Trigger & Away Auto-Reply Mode
- Upgraded `NovaNotificationListener.kt`, `Prefs.kt`, `EditorialHubSheets.kt`, `CommandIntentRegistry.kt`, `ListenService.kt`, and `MainActivity.kt`:
  - **WhatsApp Remote Command Trigger** (default OFF): dispatches commands from configured trusted contacts (`"Tony Stark"`, `"Self"`) or trigger prefixes (`"nova:"`, `"play "`, `"song "`) into `Resolver` -> `NovaAccessibility`.
  - **WhatsApp Away Auto-Reply Mode** (default OFF): AI Hinglish replies via `sendInlineReply`, with strict 1:1 filtering (group-ignore by default), self/system/OTP exclusion, loop-marker protection, 20-second per-contact cooldown (`AWAY_COOLDOWN_MS = 20_000L`), and max 5 replies per contact per session (`MAX_AWAY_REPLIES_PER_CONTACT = 5`).
  - Voice toggles via `CommandIntentRegistry` (*"Away mode on karo"*, *"WhatsApp remote trigger chalu karo"*) and Power Hub configuration sheet.

### Module 7 & 8: v17+ Foundation Integrity, CI & Verification
- Preserved OkHttp 4.12.0 `HttpClient.kt`, `AiRouter.kt` 5-min circuit breaker, `GeminiClient.kt` 2.5 models, `ChatThreadAdapter.kt` + `MarkdownFormatter.kt`, R8 release shrinking (`app/proguard-rules.pro`), and `SecureVault.kt`.
- Updated `app/build.gradle.kts` to `versionCode = 30`, `versionName = "18.3"` and updated `.github/workflows/build.yml` for v18.3 builds & releases.
- Added `NovaV18AutopilotTests.kt` (44 pure-JVM unit tests); full unit test suite passes (100/100 tests across `NovaUnitTests`, `NovaV17UnitTests`, and `NovaV18AutopilotTests`) and debug APK compiles cleanly.
