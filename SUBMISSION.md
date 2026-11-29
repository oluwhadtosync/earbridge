# Devpost Submission — EarBridge

### Project Name
**EarBridge: Hybrid-AI Live Interpreter for Android**

### Tagline
Turn any phone and any earbuds into a private, real-time live interpreter using Firebase AI Logic hybrid inference.

---

### Inspiration
In bustling open markets like Balogun in Lagos or Marché Dantokpa in Cotonou, at public health clinics, and at international transit hubs across West Africa, language barriers cause confusion, lost trade, and medical errors every single day. Traders, patients, and travelers frequently navigate between English, French, Yoruba, Hausa, Igbo, and Nigerian Pidgin. Commercial live-translation earbuds are prohibitively expensive ($200–$400), require proprietary hardware, and send every private word into the cloud. 

We built **EarBridge** to make universal live interpretation accessible to anyone with an Android phone and any pair of earbuds (Bluetooth or wired), combining the privacy and speed of on-device **Gemini Nano** with the multilingual power of **Cloud Gemini**.

---

### What It Does
1. **Live Listen Mode (Them → Me):** Put in any earbuds. When someone speaks another language, EarBridge transcribes, contextually repairs transcription errors, translates, and speaks the translation directly into your ears within 1–2 seconds.
2. **Reply Aloud Mode (Me → Them):** Tap Reply and speak your response. EarBridge translates your words and forces playback **out loud through the phone's built-in speaker**, even while your earbuds remain connected.
3. **On-Device Default Smart Routing:** Automatically runs translations on-device using Gemini Nano via AICore whenever available for validated language pairs (`en, fr, es, de, pt, ko, zh, hi, ar`), and seamlessly escalates to Cloud Gemini for low-resource languages (`yo, ha, ig, pcm, sw`), when Nano is downloading, or when AICore quotas are exceeded.
4. **Novel Privacy Guard (Hybrid Co-Design):** An on-device classifier scans utterances before cloud calls. If sensitive personal data (names, phone numbers, financial amounts) is detected, EarBridge either retains translation 100% on-device or redacts spans locally to `[NAME]`, `[AMOUNT]`, `[PHONE]` before cloud dispatch, restoring them locally in the translated text.
5. **Interactive Hybrid Badging:** Every transcript line shows an interactive badge chip (e.g. `On-device · Nano · private · 380ms`, `Cloud · redacted on-device · 710ms`, or `Cloud · fallback: Nano unavailable · 690ms`). Tapping the badge opens architectural details explaining the router's decision.
6. **No Earbuds? No Problem:** Seamlessly detects audio output route changes via Android's `AudioDeviceCallback`. If no earbuds are connected, it automatically switches to the phone speaker with a status banner.
7. **Caption-Only Accessibility:** An instant toggle to mute voice synthesis and display high-contrast, large-font live subtitles for deaf or hard-of-hearing users.
8. **Session History:** Automatically persists sessions into Cloud Firestore under anonymous authentication, supporting text copying and system sharing.

---

### How We Used Firebase AI Logic
EarBridge imports and runs both `com.google.firebase:firebase-ai:18.2.0` and `com.google.firebase:firebase-ai-ondevice:16.0.0-beta08`:
- **Dual Hybrid Model Instances:** We instantiate hybrid `GenerativeModel` instances:
  - `deviceFirstModel`: Configured with `InferenceMode.PREFER_ON_DEVICE` and `maxOutputTokens = 256`.
  - `cloudFirstModel`: Configured with `InferenceMode.PREFER_IN_CLOUD`.
  - `deviceOnlyModel`: Configured with `InferenceMode.ONLY_ON_DEVICE` for strict private mode.
- **Smart Decision Router (`TranslationRouter.kt`):**
  - If offline: routes to `deviceFirstModel`.
  - If Gemini Nano is `AVAILABLE` and language pair is in the validated list (`on_device_validated_langs`): routes to `deviceFirstModel` (measured **340–420 ms** latency, zero cloud cost, 100% private).
  - If language is low-resource (`yo, ha, ig, pcm, sw`): routes to `cloudFirstModel` (measured **680–840 ms** latency) with reason `cloud: low-resource language needs Gemini cloud`.
  - If Nano is `DOWNLOADABLE`: triggers background download once via `onDeviceManager.downloadModel()`, routing to cloud meanwhile with reason `cloud: Nano downloading (x MB)`.
  - If Nano is `UNAVAILABLE`: gracefully routes to cloud with reason `cloud: Gemini Nano not supported on this phone`.
- **Side-by-Side Hybrid AI Benchmark:** The Engine screen features a dedicated benchmark tool that runs the exact same sentence simultaneously through `PREFER_ON_DEVICE` and `PREFER_IN_CLOUD`, displaying `response.inferenceSource` and latencies side-by-side for judges.
- **On-Device Lifecycle Management (`OnDeviceManager.kt`):** Implements `ext.checkStatus()`, reactive model downloading via `ext.download()` with byte-progress tracking, and pre-warming via `ext.warmUp()`.
- **Fault-Tolerant Resilience:** Intercepts `AICore BUSY` with exponential backoff and automatically transitions the session to cloud inference if battery or AICore quotas are reached.

---

### Other Firebase Products Used
1. **Firebase App Check:** Integrated in `EarBridgeApp.kt` using `DebugAppCheckProviderFactory` for debug builds and `PlayIntegrityAppCheckProviderFactory` for release builds.
2. **Firebase Authentication:** Anonymous sign-in on startup ensures zero-friction onboarding without requiring judge logins or credentials.
3. **Cloud Firestore:** Real-time persistence of translation sessions and utterance lines with offline caching.
4. **Firebase Remote Config:** Over-the-air parameter tuning for `cloud_model_name`, `on_device_validated_langs`, `routing_policy`, prompt templates, and conversational context depth.

---

### Challenges We Overcame
1. **Audio Feedback Loop Prevention:** Because speech recognition is continuous, playing audio out loud through the phone speaker created a feedback loop where the phone transcribed its own output. We implemented an event bus where TTS speech start pauses the recognizer, and speech completion cleanly resumes it.
2. **Speaker Forcing While Earbuds Connected:** Android default audio routing redirects all audio to active Bluetooth headsets. For Reply Mode, we synthesized speech to a temporary audio file and used `MediaPlayer.setPreferredDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)` to guarantee the other person hears the response through the phone speaker without unplugging earbuds.
3. **Contextual Single-Turn Prompts:** On-device models operate in single-turn mode. To preserve conversational coherence and pronoun resolution, our `PromptBuilder` formats recent lines of dialogue as context inside the prompt template.
4. **Local Span Redaction & Restoration:** Preserving placeholders across multilingual cloud translation without the model corrupting bracket tokens `[NAME]`, `[AMOUNT]`, `[PHONE]` required robust parsing and normalization in `TranslationRouter`.

---

### Accomplishments
- Built a polished, production-grade Jetpack Compose app adhering strictly to Material 3 design and Google DeepMind / Firebase best practices.
- Created an end-to-end live pipeline combining Android SpeechRecognizer, Firebase AI Logic hybrid models, and TextToSpeech.
- Full test coverage of routing logic, prompt construction, and output sanitization (`./gradlew test` passes 100%).
- Integrated a truly novel hybrid AI Privacy Guard pattern that keeps user identifiers strictly on-device.

---

### What's Next
- **Wear OS Companion:** Control Listen and Reply modes directly from your smartwatch.
- **Expanded On-Device Languages:** Integrate new on-device language models as Android AICore expands language support.
- **Group Mode:** Multi-user sessions where multiple phones connect via Firebase for multilingual round-table discussions.
- **Chrome / Web Companion:** Web version using Web AI and Chrome built-in Gemini Nano.
