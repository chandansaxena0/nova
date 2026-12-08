# Nova v15.0 Ultra (`versionCode 20`)

## Stitch Editorial UI System & Tactile Motion
- **Exact Stitch Design Tokens (`nova_design_system.md`)**: Strictly light-mode editorial palette (`#F7F5F2` Warm Off-White, `#2C3B31` Deep Forest Green, `#E4E2DF` 1dp Hairlines, `#FEFCF9` AI Response surface, `#1E1E1D` Charcoal user bubble, `#A6634C` Terracotta alerts). Zero purple/indigo/drop shadows/nested cards.
- **Bundled Editorial Fonts**: Native static `Newsreader` (serif) + `Inter` (sans-serif) TrueType weights bundled cleanly in `res/font/`.
- **All 10 Stitch Screens + Smooth Motion**:
  - Screens `01_splash`, `02_onboarding`, `03_assistant_home`, `04_voice_listening`, `05_ai_conversation`, `06_chat_history`, `07_app_settings`, `08_ai_model_selection`, `09_voice_wake_word`, `10_permissions`.
  - Spring Physics (`androidx.dynamicanimation.animation.SpringAnimation`, `0.95x` scale press + haptic feedback) via `EditorialMotion.kt`, horizontal slide+fade screen transitions (`260ms`), gliding `150ms` toggles, and continuous 60fps organic `VoiceWaveformView` (`HOME_BAR`, `RADIAL_LISTENING`, `MINI_ORB`).
  - Optional draggable `FloatingOrbService` mini-orb overlay pill.

## Hybrid AI Engine, Native Claude & Offline LLM
- **7 Cloud Providers + 3-Tier Fallback**: Google Gemini, OpenAI, Groq, Native **Claude (`/v1/messages` + SSE)**, Grok (xAI), OpenRouter, and Custom / Ollama endpoints with AES-256-GCM Keystore encryption.
- **`OfflineModelManager`**: RAM & storage safety check, quantized GGUF download + `GGUF` magic verification, local `llama-server` / Ollama loopback detection (`127.0.0.1:8080` / `:11434`), and deterministic pure-Kotlin zero-internet Extractive Summarizer & Knowledge Q&A fallback.

## 12 Autonomous Specialist Agents & New Engines
- Split into all **12** specialist agents (`MAIN_ASSISTANT`, `PHONE`, `SCREEN_UI`, `VISION`, `RESEARCH`, `STUDY`, `TRAVEL`, `FILE`, `MEMORY`, `ECOSYSTEM`, `COMMUNICATION`, `AUTOMATION`).
- **`ExamSyllabusStore`**: Voice exam countdowns, chapter completion %, and offline Physics/Maths/Chemistry formula lookup.
- **`FocusGuardianHelper`**: Pomodoro DND Focus mode + battery temperature/low-battery guardian alerts.
- **`ExpenseTrackerStore` Budget Alerts**: Monthly & category INR budget thresholds (80% & 100% warnings).
- **`KnowledgeBaseStore`**: Multi-document comparison (`compareVaultDocs`) and 1-tap Doc-to-Flashcards (`generateFlashcardsFromDoc`).
- **`RailRadarHelper` Route Notes**, **`CallerAnnounceReceiver` Missed-Call Callback**, **`WebResearchHelper` Daily News RSS**, and **Notes Auto-Summary + Share**.
