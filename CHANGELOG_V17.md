# Nova v17.0 Ultra (`versionCode 26`)

## 1. 60fps RecyclerView Chat UI & Rich Markdown (`ChatThreadAdapter.kt`, `MarkdownFormatter.kt`)
- Replaced full `ScrollView` + `LinearLayout.removeAllViews()` rebuilds with `RecyclerView` + `ListAdapter` + `DiffUtil` and partial `PAYLOAD_STREAM_TEXT` streaming updates — eliminating flicker and lag in long conversations.
- Added rich Markdown rendering (`**bold**`, `*italic*`, `` `inline code` ``, headings, clean bullets) and dark styled fenced code block cards with a **1-tap Copy Code** button.
- Added `MarkdownFormatter.stripForSpeech()` so TTS never reads raw markdown symbols (`**`, `` ``` ``, `###`) aloud.

## 2. AI Reliability, Verified Models, Circuit Breaker & Persistent Context (`GeminiClient.kt`, `AiRouter.kt`, `ImageStudioManager.kt`)
- Updated `GeminiClient` default/fallback chain to verified production models (`gemini-2.5-flash-lite` -> `gemini-2.5-flash` -> `gemini-2.5-pro`), removing unverified placeholder 3.x IDs that caused wasted 404 round-trips, and added automatic migration in `Prefs.kt`.
- Added **5-minute Circuit Breaker** in `AiRouter` (`CIRCUIT_FAILURE_THRESHOLD = 3`, `CIRCUIT_COOLDOWN_MS = 5 min`) with `prioritizeHealthyProviders()` so failing providers are automatically skipped to healthy fallbacks.
- Restored persistent AI conversation context from `NovaMemoryDb` on app startup (`lifecycleScope`) and when reopening saved threads from History.

## 3. Shared HTTP/2 Connection-Pooled Networking (`HttpClient.kt`)
- Added `OkHttp 4.12.0` + `kotlinx-coroutines-android` + `androidx.lifecycle:lifecycle-runtime-ktx`.
- Wired `GeminiClient` and `OpenAiCompat` through `HttpClient` (HTTP/2 connection pooling + SSE streaming + instant `Call.cancel()`), cutting first-token latency and preventing leaked connections.

## 4. R8/ProGuard Release Optimization & Keystore Hardening (`app/build.gradle.kts`, `app/proguard-rules.pro`, `SecureVault.kt`)
- Enabled `isMinifyEnabled = true` and `isShrinkResources = true` on `release` builds with safe R8 keep rules for ONNX Runtime, Vosk, JNA, CameraX, OkHttp, Coroutines, and WebView `@JavascriptInterface`.
- Hardened `SecureVault` with automatic Android Keystore alias corruption recovery, `encryptStrict()`, and `isEncryptedValue()` health checks.

## 5. Modular Architecture & Safety Guards (`SensitiveActionGuard.kt`, `CommandIntentRegistry.kt`)
- Extracted chat rendering out of `MainActivity.kt` into `ChatThreadAdapter.kt` and `MarkdownFormatter.kt`.
- Added `SensitiveActionGuard` in `ActionExecutor` to immediately block high-risk OTP/UPI PIN/CVV/bank password/factory reset commands and guard sensitive calls/messages.
- Added modular `CommandIntentRegistry` supporting voice/text power commands (`reset ai circuit`, `ai health`, `enable/disable battery saver`, `enable/disable action guard`).

## 6. Voice UX & Battery Polish (`ListenService.kt`)
- Bounded `WakeLock` duration with screen-off battery saver awareness (`Prefs.screenOffBatterySaver`).
- Lowered earbuds barge-in threshold from 65 chars to 45 chars for faster voice interruption.

## 7. Expanded Automated Test Suite & CI Quality Gate (`NovaV17UnitTests.kt`, `build.yml`)
- Expanded automated unit tests from **18 -> 56** tests (`NovaUnitTests.kt` + `NovaV17UnitTests.kt`).
- Added Android Lint check and APK size reporting to `.github/workflows/build.yml`.
