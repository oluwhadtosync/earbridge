# EarBridge: Hybrid-AI Live Interpreter for Android

> **Turn any Android phone and any earbuds into a private, real-time speech interpreter. Powered by Firebase AI Logic hybrid inference (Gemini Nano on-device + Gemini in the cloud).**

[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android_26%2B-green.svg)](https://developer.android.com)
[![Firebase AI Logic](https://img.shields.io/badge/Firebase-AI_Logic_Hybrid-orange.svg)](https://firebase.google.com/docs/ai-logic/hybrid/android/get-started)
[![Hackathon](https://img.shields.io/badge/%23BuildHybridAI-2026_Entry-purple.svg)](https://firebasehybridaihackathon.devpost.com/)

---

## 1. Overview & Pitch

**EarBridge** solves language barriers in face-to-face conversations across bustling markets, clinics, travel checkpoints, and multilingual cities. 

Put in any earbuds (Bluetooth or wired). When someone speaks to you in French, Yoruba, Spanish, or Hausa, the phone microphone captures their speech, translates it in real time, and speaks the translation privately into your ears within 1–2 seconds. When you want to answer, tap **Reply Aloud** and speak your response: EarBridge translates your words and outputs them **out loud through the phone's built-in speaker**, even while your earbuds remain connected.

### Key Highlights
- **Zero Special Hardware:** Works with any standard Bluetooth or wired earbuds, or directly on the phone speaker.
- **On-Device by Default:** Uses **Gemini Nano** on-device via Android AICore for zero latency, zero cloud cost, and complete offline privacy.
- **Multilingual Cloud Power:** Seamlessly falls back to **Gemini in the Cloud** (`gemini-3.1-flash-lite`) for regional and low-resource languages (Yoruba, Hausa, Igbo, Nigerian Pidgin, Swahili).
- **Novel Privacy Guard:** Automatically scans utterances on-device before cloud calls. If sensitive personal data (names, phone numbers, financial amounts) is detected, EarBridge either keeps translation 100% on-device or redacts spans to `[NAME]`, `[AMOUNT]`, `[PHONE]` before sending to cloud, restoring them locally upon return.
- **Speech Repair & Skip Filter:** Automatically contextually repairs speech recognition transcription slips and discards accidental background noise tokens (`<SKIP>`).
- **Audio Feedback Loop Prevention:** Speech recognition automatically pauses when playing audio out loud through the phone speaker to eliminate echo loops.
- **Caption-Only Mode:** An accessibility toggle that mutes speech output and presents large live captions for deaf and hard-of-hearing users.

---

## 2. Hybrid Architecture & Decision Table

EarBridge implements the core promise of **Firebase AI Logic hybrid inference** (`com.google.firebase:firebase-ai:18.2.0` and `com.google.firebase:firebase-ai-ondevice:16.0.0-beta08`):

```
[Speaker Speaks]
       │
       ▼
[Phone Built-in Mic]
       │
       ▼
[Android SpeechRecognizer] (Continuous on-device ASR)
       │
       ▼
┌────────────────────────────────────────────────────────┐
│           TranslationRouter (Firebase AI Logic)        │
│                                                        │
│  Is Offline? ──► [PREFER_ON_DEVICE: Gemini Nano]       │
│  Nano AVAILABLE & Validated Pair? ──► [Gemini Nano]    │
│  Low-Resource (yo, ha, ig, pcm, sw)? ──► [Cloud Gemini]│
│  Nano DOWNLOADABLE? ──► [Auto-Download + Cloud Bridge] │
│  Nano UNAVAILABLE? ──► [Cloud Gemini Fallback]         │
│  Privacy Guard Sensitive? ──► [Local Redact / Device]  │
└────────────────────────────────────────────────────────┘
       │
       ▼
[Android TextToSpeech & AudioRouteMonitor]
  ├── Listen Mode ──► Routed into Private Earbuds
  └── Reply Mode  ──► Forced to Phone Built-in Speaker
```

### Hybrid Design Decision Table (Matching Code)

| Condition | Selected Model / Route | Reason Badge Displayed | Architectural Logic |
|---|---|---|---|
| **Nano AVAILABLE & Validated Pair** | `deviceFirst` (`PREFER_ON_DEVICE`) | `On-device · Nano · private · {ms}ms` | On-device default. Sub-400ms latency, zero cloud cost, complete local privacy. |
| **Low-Resource Language (`yo, ha, ig, pcm, sw`)** | `cloudFirst` (`PREFER_IN_CLOUD`) | `Cloud · low-resource language · {ms}ms` | Regional African languages and dialects require Cloud Gemini's massive multilingual model. |
| **Nano DOWNLOADABLE** | `cloudFirst` (`PREFER_IN_CLOUD`) | `Cloud · fallback: Nano downloading ({MB} MB) · {ms}ms` | Kicks off `onDeviceManager.downloadModel()` in background once; serves user seamlessly via Cloud meanwhile. |
| **Nano UNAVAILABLE** | `cloudFirst` (`PREFER_IN_CLOUD`) | `Cloud · fallback: Nano unavailable · {ms}ms` | Non-AICore hardware or unsupported architecture automatically falls back to Cloud Gemini without error. |
| **Unsupported Language on Device** | `cloudFirst` (`PREFER_IN_CLOUD`) | `Cloud · fallback: language not on-device · {ms}ms` | Language not in validated on-device list routes to Cloud Gemini. |
| **Privacy Guard: Sensitive + Local Pair** | `deviceOnly` (`ONLY_ON_DEVICE`) | `On-device · kept private · {ms}ms` | Sensitive personal data detected: forced 100% on-device inference; never transmitted to network. |
| **Privacy Guard: Sensitive + Cloud Lang** | `cloudFirst` (`PREFER_IN_CLOUD`) | `Cloud · redacted on-device · {ms}ms` | Spans redacted locally to `[NAME]`, `[AMOUNT]`, `[PHONE]`; translated in cloud; restored locally on device. |
| **Device Offline (Nano Available)** | `deviceFirst` (`PREFER_ON_DEVICE`) | `Offline · Nano · {ms}ms` | Uninterrupted offline translation without internet. |
| **Device Offline (Nano Unavailable)** | Error | Friendly Error Notice | Clear instruction informing the user that internet is required on non-Nano devices. |
| **AICore Quota Exceeded / Busy** | `cloudFirst` (`PREFER_IN_CLOUD`) | `Cloud · fallback: recovered · {ms}ms` | Automatic graceful recovery if AICore battery or compute limits are reached. |

---

## 3. Supported Devices & Compatibility

- **On-Device Gemini Nano (AICore):**
  - Google Pixel 9, Pixel 9 Pro, Pixel 9 Pro XL, Pixel 9 Pro Fold
  - Google Pixel 8, Pixel 8 Pro, Pixel 8a
  - Samsung Galaxy S25 / S24 series, Z Fold6, Z Flip6
  - Any device running Android 14+ with AICore service enabled
- **Cloud Fallback Mode (Full Functionality):**
  - Any Android smartphone or tablet running **Android 8.0 (API 26)** or higher with Google Play Services.
  - Automatically activates when Gemini Nano is not present on the hardware.

---

## 4. Run It Yourself (Step-by-Step Setup)

### Quick Start (Pre-Built APK)
- Download the debug build: [`app-debug.apk`](app/build/outputs/apk/debug/app-debug.apk)
- Or build it directly using Gradle:
  ```bash
  ./gradlew assembleDebug
  ```

### Full Setup from Source
1. **Clone the repository:**
   ```bash
   git clone https://github.com/tosinsync/earbridge.git
   cd earbridge
   ```
2. **Firebase Project Configuration:**
   - Create a project in [Firebase Console](https://console.firebase.google.com).
   - Add an Android App with package name: `com.tosin.earbridge`.
   - Download `google-services.json` and save it to `app/google-services.json`.
3. **Enable Firebase Services:**
   - **AI Services → AI Logic:** Enable Gemini Developer API.
   - **Build → App Check:** Under APIs, locate **Firebase AI Logic** and ensure enforcement is set to **Unenforced** (recommended for judging verification so sideloaded debug APKs run smoothly without manual debug token registration).
   - **Build → Authentication:** Enable **Anonymous** sign-in provider.
   - **Build → Cloud Firestore:** Create database (default) and deploy rules from [`firestore.rules`](firestore.rules).
   - **Engage → Remote Config:** Set defaults matching `app/src/main/res/xml/remote_config_defaults.xml`.
4. **Compile & Run:**
   ```bash
   ./gradlew test
   ./gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

---

## 5. Testing Guide for Judges

1. **Launch EarBridge:**
   - The onboarding screen welcomes you and requests audio permission.
   - Anonymous Firebase authentication completes automatically.
2. **Inspect Engine Status (Top Right HUD):**
   - Tap the Engine icon in the top app bar.
   - View live Gemini Nano status (`AVAILABLE`, `DOWNLOADABLE`, or `UNAVAILABLE`).
   - Check the **Privacy Guard Status** card showing real-time counters: `Kept on device`, `Redacted`, and `Cloud`.
   - Tap **Run Hybrid Test (Side-by-Side)**: This sends a live prompt simultaneously to `PREFER_ON_DEVICE` and `PREFER_IN_CLOUD`, outputting the exact `inferenceSource` and latencies side-by-side for judging verification!
3. **Live Interpretation Test:**
   - On the Home screen, select **French → English**.
   - Tap **Start** and speak French (or play a sample).
   - Observe the live transcript appearing with the interactive hybrid chip (e.g. `On-device · Nano · private · 380ms` or `Cloud · Gemini · 720ms`).
   - Tap any badge chip to open the **Hybrid Inference Details** dialog showing latency, engine, and router rationale.
4. **Privacy Guard Test:**
   - Ensure the **Privacy Guard** switch is ON (default).
   - Say: *"Please call John at +2348012345678 and pay 5000 naira."*
   - For cloud languages (e.g. Yoruba), observe the badge: `Cloud · redacted on-device`.
   - Verify on the Engine screen that the `Redacted` counter incremented.
5. **Reply Aloud Test:**
   - Tap **Reply aloud**, speak in English.
   - Audio will play out loud through the phone's external speaker so the counterparty can hear your translated reply.
6. **Accessibility & History:**
   - Toggle Caption Mode (CC icon) for silent visual subtitles.
   - Tap History to review and copy past bilingual session transcripts synced to Cloud Firestore.

---

## 6. License

This project is licensed under the **Apache License, Version 2.0**. See the [LICENSE](LICENSE) file for details.
