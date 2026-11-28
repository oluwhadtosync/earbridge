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
- **Private & Local When Possible:** Uses **Gemini Nano** on-device via Android AICore for zero latency, zero cloud cost, and complete offline privacy.
- **Multilingual Power When Needed:** Instantly falls back to **Gemini in the Cloud** for complex and regional languages (Yoruba, Hausa, Igbo, Nigerian Pidgin, Swahili, and more).
- **Audio Feedback Loop Prevention:** Speech recognition automatically mutes when playing audio out loud through the phone speaker to eliminate echo loops.
- **Caption-Only Mode:** An accessibility toggle that mutes speech output and presents large live captions for deaf and hard-of-hearing users.

---

## 2. Hybrid Architecture & Firebase AI Logic

EarBridge is designed around **Firebase AI Logic hybrid inference**:

```
[Speaker Talks]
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
│  Validated Pair (en ↔ ko)? ──► [Gemini Nano On-Device] │
│  Multilingual / Complex Pair? ──► [Gemini in Cloud]    │
│  AICore Quota/Busy? ──► [Auto Cloud Fallback]          │
└────────────────────────────────────────────────────────┘
       │
       ▼
[Android TextToSpeech & AudioRouteMonitor]
  ├── Listen Mode ──► Routed into Private Earbuds
  └── Reply Mode  ──► Forced to Phone Built-in Speaker
```

### Smart Routing Policy Table

| Condition | Selected Model Instance | Routing Reason Shown in Badge | Why |
|---|---|---|---|
| **Device Offline** | `deviceFirstModel` (`PREFER_ON_DEVICE`) | `smart: offline mode (Gemini Nano)` | Continues operating locally without internet |
| **Validated Pair (e.g. en ↔ ko) & Nano Available** | `deviceFirstModel` (`PREFER_ON_DEVICE`) | `smart: validated pair (en ↔ ko · On-Device)` | Lowest latency (300–450ms), zero cloud cost, 100% private |
| **Multilingual Pair (e.g. fr, es, yo, ha, ig)** | `cloudFirstModel` (`PREFER_IN_CLOUD`) | `smart: multilingual cloud engine (<tgt>)` | Maximum translation fidelity across diverse dialects |
| **AICore Quota Exceeded / Busy** | `cloudFirstModel` (`PREFER_IN_CLOUD`) | `smart: AICore battery quota reached → Cloud` | Automatic graceful degradation without crashing |
| **User Override: Prefer Device** | `deviceFirstModel` (`PREFER_ON_DEVICE`) | `policy: user override prefer_device` | Manual developer/judge control |
| **User Override: Prefer Cloud** | `cloudFirstModel` (`PREFER_IN_CLOUD`) | `policy: user override prefer_cloud` | Manual developer/judge control |

Every translated utterance is tagged with an interactive badge displaying the engine used (`On-device · Nano` in green or `Cloud · Gemini` in blue), the latency in milliseconds, and the exact routing reason.

---

## 3. Features

1. **Live Listen Mode:** Continuous hands-free transcription and translation directly into your connected earbuds.
2. **Reply Aloud Mode:** Forces translated voice output through the phone's built-in speaker (`AudioDeviceInfo.TYPE_BUILTIN_SPEAKER`) so the other person hears your answer without you removing your earbuds.
3. **Audio Routing Awareness:** Real-time headset detection (`AudioDeviceCallback`). Warns if no earbuds are connected.
4. **Caption-Only Accessibility:** Instant toggle to disable audio synthesis and show high-contrast large subtitles.
5. **Session History & Cloud Sync:** Saved sessions synced to Cloud Firestore under anonymous auth. Includes copy-to-clipboard, system text sharing, and deletion.
6. **Engine Diagnostics HUD:** Live status of Gemini Nano (`AVAILABLE`, `DOWNLOADABLE`, `DOWNLOADING`, `UNAVAILABLE`), model downloader with progress tracking, Remote Config parameters, and telemetry counters.
7. **Single-Turn Contextual Prompting:** Passes recent dialogue context into single-turn prompts so pronouns and context carry over accurately.

---

## 4. Firebase Products Used

1. **Firebase AI Logic & On-Device SDK (`firebase-ai:18.2.0`, `firebase-ai-ondevice:16.0.0-beta08`):** The primary hybrid engine driving Gemini Nano and Cloud Gemini (`gemini-3.1-flash-lite`).
2. **Firebase App Check (`firebase-appcheck`):** Configured in code with `DebugAppCheckProviderFactory` for debug builds and `PlayIntegrityAppCheckProviderFactory` for release builds.
3. **Firebase Authentication (`firebase-auth`):** Zero-friction Anonymous Authentication on launch with no login wall.
4. **Cloud Firestore (`firebase-firestore`):** Secure persistence of translation sessions and utterance lines with offline caching.
5. **Firebase Remote Config (`firebase-config`):** Dynamic OTA control over:
   - `cloud_model_name` (`gemini-3.1-flash-lite`)
   - `on_device_validated_langs` (`en,ko`)
   - `routing_policy` (`smart`)
   - `translation_prompt_template`
   - `max_context_lines` (`2`)

---

## 5. Supported Devices & Hardware Requirements

- **Cloud Translation:** Any Android phone running Android 8.0 (API 26) or higher.
- **On-Device Gemini Nano:** Pixel 8 series, Pixel 9 series, Samsung Galaxy S24/S25 series, and modern devices supporting Android AICore.
- **Non-AICore Devices:** The app seamlessly detects `UNAVAILABLE` for AICore and transparently operates via Cloud Gemini without any degraded user experience.

---

## 6. Setup & Build Instructions

### Prerequisites
- Android Studio Ladybug / Meerkat or Android SDK 36
- Java 17+
- Android device or emulator with Google Play Services

### Step-by-Step Setup
1. **Clone the repository:**
   ```bash
   git clone https://github.com/tosinsync/earbridge.git
   cd earbridge
   ```
2. **Firebase Project Setup:**
   - Create a project in the [Firebase Console](https://console.firebase.google.com).
   - Add an Android App with package name: `com.tosin.earbridge`.
   - Download `google-services.json` and place it in the `app/` folder.
   - In Firebase Console, enable:
     - **AI Services → AI Logic:** Click Get Started and enable Gemini Developer API.
     - **Authentication:** Enable Anonymous Sign-In.
     - **Firestore Database:** Create database and deploy rules from `firestore.rules`.
     - **Remote Config:** Import `remoteconfig_template.json`.
     - **App Check:** Go to App Check → APIs → Firebase AI Logic → Set to **Unenforced** (ensures judge sideloaded APKs run without requiring individual debug token allowlisting).
3. **Build the APK:**
   ```bash
   ./gradlew assembleDebug
   ```
   The APK will be generated at `app/build/outputs/apk/debug/app-debug.apk`.

---

## 7. Testing Instructions for Judges

1. Sideload `app-debug.apk` onto an Android phone.
2. Launch EarBridge. Onboarding introduces the app and requests microphone permission.
3. Tap the **Engine Status** icon (top right) to view:
   - On-device Gemini Nano status.
   - Remote Config cloud model name.
   - Real-time telemetry counters.
4. On the Home screen:
   - Select **French → English**.
   - Tap **Start Listening** and speak French (or play French speech). Observe the live transcript appearing with the green/blue hybrid badge.
   - Tap the badge chip to see the exact latency and routing reason.
   - Tap **Reply Aloud**, speak English, and notice the output playing aloud via the phone speaker.
   - Tap the caption toggle to test silent caption mode.
5. Open **History** to review the saved session in Firestore.

---

## 8. Hackathon Disclosure

- Built from scratch during the **#BuildHybridAI 2026** hackathon (Nov 11 – Nov 30, 2026).
- Open-source under the **Apache License 2.0**.
