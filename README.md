# NOVA v16.0 Ultra — Next-Gen Autonomous Android AI Assistant

Production-grade **Autonomous Android AI Assistant** built on the **Nova Editorial System** (`Newsreader` + `Inter`, Light `#F7F5F2` + Deep Forest Dark `#121613`, `1px` hairlines) and tactile Spring Physics (`0.95x`), featuring a multi-step **Autonomous Agent Orchestrator**, **Web Agent**, **AI Image Studio**, **AI Video Studio**, **Document Generator (PDF/DOCX/XLSX/PPTX/TXT/MD)**, **Coding & GitHub Agent**, **RailRadar Live Train API**, and offline dual-stage **Wake Word Engine**.

## Automated APK Builds & Direct GitHub Releases
Every push to `main` automatically runs [`.github/workflows/build.yml`](.github/workflows/build.yml):
1. Bundles & validates ONNX wake models and the offline Vosk `en-in` voice pack.
2. Runs `:app:testDebugUnitTest`.
3. Builds `app-debug.apk` and signed `app-release.apk` (via `SIGNING_KEY`, `KEY_STORE_PASSWORD`, `ALIAS`, `KEY_PASSWORD` secrets).
4. Uploads workflow artifacts AND publishes directly to **GitHub Releases** (`latest` rolling release + `v16.0-build.<run_number>`).

## Features & Agents
- **Main Orchestrator & Agent Activity UI**: Multi-step cross-agent planning, loop detection, execution caps (`MAX_AUTONOMOUS_STEPS = 8`), cancellation, error recovery, and live step trace (`NovaOrchestrator`, `NovaState`).
- **Autonomous Web Agent (`WebAgentActivity`)**: Interactive WebView + JS DOM automation (open, search, click, scroll, form fill, file upload/download, visual screenshot inspection, isolated cookies, and confirmation gates before publish/purchase/delete/send).
- **AI Image Studio (`ImageStudioActivity`, `ImageStudioManager`)**: Text-to-image, editing, presets (Realistic, Logo, Thumbnail, Poster, Banner), variations, local enhancement, smart border-flood background removal, gallery export, share, and Image→Web upload chaining.
- **AI Video Studio (`VideoStudioActivity`, `VideoStudioManager`)**: Video script writer, `.srt`/`.vtt` subtitles, on-device H.264 short reel `.mp4` builder (`MediaCodec` + `MediaMuxer`), and cloud Text/Image-to-Video integration (Veo / custom endpoint with honest credential status).
- **Deep Research & Document Studio (`WebResearchHelper`, `DocumentGenerator`)**: Multi-website comparison, source-verified vs uncertain labeling, and creation/preview/sharing of **PDF, DOCX, XLSX, PPTX, TXT, MD**.
- **Coding Agent & GitHub (`CodingAgentHelper`)**: Code generation, explanation, debugging, static syntax/JSON/secret verifier, and encrypted GitHub REST API integration.
- **Voice, Wake-Word, RailRadar & Phone Automation**: Offline ONNX + Vosk wake word, Hindi/English/Hinglish streaming TTS, continuous conversation mode, configurable speech listen timeout (6s/10s/15s/20s), Accessibility UI automation with consent, Smart TV ADB remote, Study/Viva/Flashcards, FTS5 Knowledge Vault, and **RailRadar Live Train API** directly in Settings & Services Hub.

## API Keys (All Optional & Encrypted in Android Keystore)
Configure inside **Settings** or **Power Hubs** (no keys are hardcoded or committed):
- **Chat / Reasoning / Vision**: Gemini, OpenAI, Groq, Claude (Anthropic), Grok (xAI), OpenRouter, or Custom/Ollama URL.
- **Image Studio**: Uses OpenAI (`gpt-image-1` / `dall-e-3`), Gemini Image Gen / Imagen, Custom `/images/generations`, or optional HuggingFace Inference key (`hf_...`).
- **Video Studio**: Optional Custom Video REST endpoint + key (or Veo-enabled Gemini key).
- **RailRadar Live Train API**: Optional RailRadar API key + Base URL (`https://railradar.in/api/v1`) directly in **Settings -> RailRadar Live Train API**.
- **GitHub Coding Agent**: Optional GitHub PAT + `owner/repo` inside **Power Hubs -> Coding Agent & GitHub**.
