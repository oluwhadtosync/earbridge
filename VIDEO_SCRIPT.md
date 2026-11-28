# EarBridge Demo Video Script (≤ 2:50)

**Format:** Real Android device recording + phone camera footage demonstrating live earbuds and speaker interaction.  
**Tone:** Confident, clear, and focused on technological innovation and practical impact.

---

### Segment 1: Hook (0:00 – 0:15)
- **Visual:** Two people facing each other across a table or market stall. The user has earbuds in; the other person speaks French or Yoruba.
- **On-Screen Caption:** *"What if any pair of earbuds could interpret for you live?"*
- **Voiceover:** *"Imagine having a private live interpreter whispering in your ear, wherever you travel, trade, or seek healthcare. Meet EarBridge."*

---

### Segment 2: Listen Mode (Them → Me) (0:15 – 0:45)
- **Visual:** Open EarBridge. Top chip shows *"Galaxy Buds connected"*.
- **Action:** User selects **They speak: French** and **You hear: English**. Taps **Start Listening**.
- **Action:** The other person says in French: *"Bonjour! Pouvez-vous m'indiquer le chemin de la gare?"*
- **Visual:** The live transcript instantly updates: original French appears in subtle gray, English translation appears in bold: *"Hello! Can you show me the way to the station?"*
- **Audio:** We hear the English voiceover playing directly into the earbuds. The user nods in understanding.
- **Badge:** A badge appears on the line: `Cloud · Gemini · 820ms`.

---

### Segment 3: Reply Aloud Mode (Me → Them) (0:45 – 1:10)
- **Visual:** The user wants to respond without taking off their earbuds.
- **Action:** User taps or holds **Reply Aloud** and says in English: *"Yes, turn right at the pharmacy and it's 200 meters ahead."*
- **Audio:** The phone's **built-in external speaker** speaks French out loud: *"Oui, tournez à droite à la pharmacie et c'est à 200 mètres."*
- **Voiceover:** *"With Reply Mode, EarBridge forces audio out of the phone's built-in speaker, even with Bluetooth earbuds connected. The other person hears your answer naturally."*

---

### Segment 4: Hybrid Inference (Key Judging Demonstration) (1:10 – 1:50)
- **Action:** Tap the **Engine Status** icon in the top app bar.
- **Visual:** The **Hybrid Engine Status** screen opens:
  - On-Device Gemini Nano: `AVAILABLE`
  - Active Routing Policy: `Smart`
  - Cloud Model: `gemini-3.1-flash-lite` (from Remote Config)
  - Telemetry Counters: On-device lines vs Cloud lines with latency metrics.
- **Action 1 (On-Device Test):** Switch language pair to **English ↔ Korean**. Speak: *"Where can I find a good restaurant?"*
  - Transcript displays a bright green chip: `On-device · Nano · 390ms`.
  - Tap the chip: dialog opens showing: *"smart: validated pair (en ↔ ko · On-Device Nano) · 0 cloud bytes transferred"*.
- **Action 2 (Multilingual Cloud Escalation):** Switch language to **Yoruba**. Speak: *"Bawo ni gbogbo nkan?"*
  - Transcript displays blue chip: `Cloud · Gemini · 780ms`.
  - Tap chip: *"smart: multilingual cloud engine (yo)"*.
- **Action 3 (Offline Resilience):** Turn on **Airplane Mode** in Android quick settings.
  - Speak in English to Korean. Translation continues running on-device!
  - Badge shows: `Offline · Nano · 410ms`.
- **Voiceover:** *"This is true hybrid AI. On-device Gemini Nano guarantees privacy, instant latency, and offline independence. When complex regional languages are needed, Cloud Gemini takes over smoothly."*

---

### Segment 5: Product & Accessibility (1:50 – 2:15)
- **Visual:** Tap the **Caption-Only** icon.
- **Voiceover:** *"For deaf and hard-of-hearing users, or quiet waiting rooms, Caption Mode mutes speech synthesis and delivers high-contrast real-time captions."*
- **Visual:** Open **History**. Shows previous translation sessions synced to Cloud Firestore under anonymous authentication.
- **Action:** Tap a session, view the full bilingual transcript, tap **Copy All**, and open the Android system Share sheet.

---

### Segment 6: Architecture & Firebase Under the Hood (2:15 – 2:40)
- **Visual:** Animated pipeline diagram:
  - Phone Mic → Android SpeechRecognizer → Firebase AI Logic Dual Model Router → TextToSpeech.
- **Voiceover:** *"Under the hood, EarBridge uses Firebase AI Logic with dual hybrid models, Firebase App Check with Play Integrity, Anonymous Auth for zero-friction access, Cloud Firestore for persistence, and Remote Config for live model tuning."*

---

### Segment 7: Closing (2:40 – 2:50)
- **Visual:** EarBridge app running on phone beside earbuds. GitHub repo link on screen: `github.com/tosinsync/earbridge`.
- **Voiceover:** *"EarBridge: Private when it can be. Powerful when it needs to be. Built for #BuildHybridAI 2026."*
