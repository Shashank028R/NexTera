<div align="center">

# NexTera

**Privacy-first, full-duplex Android voice agent & multi-app automation assistant.**

Talk naturally over Gemini Live, automate real Android tasks through a deterministic safety gate, search and edit local PDFs/files, generate images and speech, and keep full control with voice/tap approvals and an instant `STOP` kill switch.

![Platform](https://img.shields.io/badge/Android-14%2B%20(API%2034%E2%80%9336)-000000?style=flat-square&logo=android&logoColor=white)
![Language](https://img.shields.io/badge/Kotlin-2.1.0-000000?style=flat-square&logo=kotlin&logoColor=white)
![UI](https://img.shields.io/badge/Jetpack%20Compose-Material%203-000000?style=flat-square&logo=jetpackcompose&logoColor=white)
![Version](https://img.shields.io/badge/Version-0.1.0-222222?style=flat-square)

</div>

---

## Highlights

- **Real-time Full-Duplex Voice** — Bidirectional audio over Gemini Live WebSocket (`16 kHz` mic in / `24 kHz` speaker out) with hardware Acoustic Echo Cancellation, non-blocking queued playback, instant local barge-in interruption, and a `1.5 s` false-interruption resume window.
- **Auto-start Voice Toggle** — Choose in **Settings → Voice** whether Live Voice activates automatically when you open NexTera (only when unlocked, API key saved, and mic permitted) or waits until you tap **Start Voice**.
- **Deterministic Safety Gate** — Enforced in Kotlin code before every action executes: blocks banking/UPI/password-manager apps, credential fields, and payments; requires explicit approval for calls, messages, file shares, deletes, resets, and permissions; keeps `STOP` reachable at all times.
- **End-to-End Multi-App Workflows** — Plans and verifies tasks across apps (e.g., find a local file → attach/share to an app → wait for upload → type prompt → ask final approval → send → verify). Never treats `"Opened <app>"` as completion.
- **Floating Frosted Orb & Unified Bubble** — Draggable monochrome orb that morphs smoothly into a single surface for Voice, Chat, Files, Screen Share, Research, and inline Call/Message approvals — collapsing back into the orb on outside tap without cancelling running tasks.
- **On-Device Tools Suite** — Fast local actions, local PDF editor with true pixel-level redaction, local form filling (profile values never leave your device), consent-gated file summaries, Voice Studio (TTS), Image Generation, Deep Web Research, Routines, Reminders, and History Recall.

---

## Features

### Voice & System Integration
| Feature | What it does |
| --- | --- |
| **Live Voice (`gemini-3.8-live`)** | Real-time voice conversations in English, Hindi, or Hinglish with session resumption, proactive `GoAway` reconnects, and idle timeout. |
| **Smart Interruption & Resume** | Dedicated playback queue thread (`WRITE_NON_BLOCKING`) with reply generation IDs to drop late chunks, dual echo-guarded local barge-in, `1.5 s` pause window to resume after noise (or continue cut-off replies without repeating), `"continue"` support when unsure, and hard `"stop"` that never resumes. |
| **Audio-Focus-Safe Approvals** | Requests transient exclusive audio focus before voice-eligible approval readouts to pause background media; falls back to tap-only approval if media won't pause, then releases focus. |
| **Single-Use Request Deduplication** | Deterministic short SHA-256 request IDs suppress duplicate/retried approvals for pending, running, or same-turn completed actions while allowing deliberate resends in later turns. One unclear reply asks once more with a fresh `20 s` window, then cancels. |
| **Default Digital Assistant** | Implements `VoiceInteractionService`, `VoiceInteractionSessionService`, `RecognitionService`, and `ACTION_ASSIST`. No wake word; mic stays off until invoked. Requires unlock on the lock screen. |
| **Quick Settings Tile** | One-tap monochrome tile (`Off` / `Connecting` / `On`) to start or stop Live Voice from anywhere. |
| **Screen Share & Vision** | Live `MediaProjection` streaming and on-demand screenshots to guide you or visually locate/highlight controls. |

### Phone Automation & Fast Actions
- **Fast Actions Layer (zero planner calls)** — Direct Android APIs & intents for alarms, timers, flashlight/torch, volume, media controls, brightness, Do Not Disturb, Wi-Fi/Bluetooth panels, SMS composer, notification quick replies, WhatsApp deep links, and Instagram DM links.
- **Multi-Step Accessibility Agent** — Reads structured screen nodes, taps, types, scrolls, highlights settings without tapping, and recovers through wait → scroll → back → direct share intent → screenshot → replan.
- **Smart Request Refining** — Local rules detect ambiguous commands, resolve existing chats (WhatsApp/Instagram/others) including close spellings, ask one short clarifying question, and optionally save local chat aliases.
- **WhatsApp Group & Contact Matching** — Skips avatar `ImageView` nodes so taps hit the chat title/row instead of profile photos.
- **Direct Calling** — Resolves contacts locally and dials (with optional speakerphone flag) after explicit single-use Allow/Deny approval.
- **Notifications Reader & Quick Reply** — Reads non-protected notifications, opens matching notification `contentIntent`s, and supports `RemoteInput` replies. Banking/UPI/password apps and OTP/PIN messages are filtered out automatically.

### Productivity, Files & Media
- **Local File Search, Open, Share & Summaries** — Metadata-only search across PDF, DOCX, TXT, and images; direct viewer launch; generic `ACTION_SEND` sharing via `FileProvider` with approval; consent-gated cited summaries (`[filename | Page N]`) with temp files wiped immediately in `finally`.
- **On-Device PDF Editor** — Merge, split, delete/reorder/rotate pages, add text, highlight, fill AcroForm fields, insert signatures, visual text replacement, true pixel-level redaction (strips metadata), and optional consent-gated **Rebuild with AI**. Never overwrites originals.
- **Safe Form Filling** — Triggered only when you say `"fill this form"`. Reads visible fields, matches locally against your encrypted profile and opt-in saved answers (never sent to AI), verifies entries (text, dropdown, date, radio), checks attachment type/size limits, blocks passwords/OTPs/PINs/CVV/cards, leaves consent checkboxes to you, and never presses Submit/Apply/Pay.
- **Voice Studio (TTS)** — Converts scripts into playable & downloadable WAV files using Gemini prebuilt voices (`gemini-3.8-flash-tts`, fallback `gemini-3.8-flash-lite-tts`) with sentence-end splitting, progress, cancel, retry-failed-only, and cached previews. No voice cloning.
- **Image Generation** — Shared client, settings, and quota counter powering both **Tools → Create → Images** and inline **Chat** generation/editing via Cloudflare Workers AI or Gemini Nano Banana. Saves to Gallery only when you tap **Save to Gallery**.
- **Deep Web Research** — Read-only multi-site research with Google Search grounding, clickable source citations, and `.md` / `.pdf` export (falls back to Chrome search when unavailable on free tier).
- **Routines & Reminders** — Exact whole-command trigger matching for reusable routines (edit/delete/run) plus local scheduled notification reminders.
- **History Recall & Custom Instructions** — Read-only local search (`search_history`) over past chats, voice transcripts, and task history (passwords/OTPs excluded; toggle off or clear anytime), plus user-only custom instructions that can never override the safety gate.

### Model Routing & Providers
- **Auto Model Selection** — Simple commands run locally with zero model call; light queries use `gemini-3.5-flash-lite`; complex/planning tasks use `gemini-3.8-flash`; voice stays on `gemini-3.8-live`.
- **Multi-Provider Key Manager** — Supports Gemini (required), OpenAI (optional), and Cloudflare Workers AI (optional image generation), with explicit confirmation before switching to a paid provider and a live quota/request counter on Home.

---

## Safety & Privacy Architecture

NexTera enforces its safety guarantees **deterministically in code** — prompts, web pages, files, notifications, and screen content are treated strictly as untrusted data and can never bypass these rules:

- **Hard-blocked apps & fields:** Banking, UPI, brokerage, password managers, authenticator apps, PIN/OTP/password fields, custom numeric PIN keypads, and payment/purchase buttons (`Pay`, `Buy`, `UPI`, prices).
- **Tap-only approval:** Delete, uninstall, reset, sign-out, permission grants, security/privacy settings, and local file content extraction (per file, per task).
- **Voice-or-tap approval:** Calls, messages, and file sharing — accepted only from the live microphone *after* the full readout completes, while unlocked, with single-use fingerprint-bound tokens and `20 s` expiry.
- **Protected local data:** API keys and optional profile details are stored with Android Keystore encryption, excluded from backups (`allowBackup="false"`), and profile values are never added to AI prompts, logs, or network calls.
- **First-launch transparency:** Animated orb intro → mandatory Privacy Policy acceptance → Setup Guide. Temp extracted files and temp TTS audio are wiped on exit and app restart.
- **Content-free telemetry logs:** Timing logs record only short SHA-256 IDs, durations, byte counts, and states — never phone numbers, names, messages, transcripts, or keys.

---

## Tech Stack

| Layer | Technologies & Versions |
| --- | --- |
| **Language & Build** | Kotlin `2.1.0`, Android Gradle Plugin `8.8.1`, KSP `2.1.0-1.0.29`, Java 17, R8 minification & resource shrinking |
| **Target Platform** | Android 14+ (`minSdk = 34`, `compileSdk = 36`, `targetSdk = 36`) |
| **UI & Design** | Jetpack Compose (BOM `2024.12.01`), Material 3, edge-to-edge monochrome black-and-white theme, custom animated particle background, glossy `FluidOrbView`, `VoiceWaveformView`, reduced-motion support |
| **State & Concurrency** | AndroidX Lifecycle / ViewModel (`2.8.7`), Activity Compose (`1.9.3`), Kotlin Coroutines (`1.9.0`), `StateFlow` / `SharedFlow` |
| **Networking & Serialization** | OkHttp `4.12.0` (WebSocket + REST), Kotlinx Serialization JSON `1.6.3` |
| **Local Storage** | Room `2.6.1` (chat/history DB), Android Keystore encryption, `SharedPreferences`, app-private ephemeral temp stores |
| **Documents & Audio** | `pdfbox-android` `2.0.27.0` (on-device PDF editing/redaction), `AudioRecord` (`16 kHz` PCM + AEC/NS), `AudioTrack` (`24 kHz` non-blocking queued playback), `AudioFocusRequest`, WAV encoder |
| **Android System Services** | `AccessibilityService`, `VoiceInteractionService`, `VoiceInteractionSessionService`, `RecognitionService`, `TileService`, `NotificationListenerService`, `MediaProjection`, `FileProvider`, `ForegroundService` (`microphone` & `mediaProjection`) |
| **Testing** | JUnit `4.13.2`, `kotlinx-coroutines-test` `1.9.0`, OkHttp `MockWebServer` `4.12.0` |

---

## Architecture Overview

```text
app/src/main/java/com/sarthi/app/
├── access/          # AccessibilityService, ActionExecutor, screen reading & contact lookup
├── agent/           # TaskRunner, SubtaskPlanner, recovery ladder & task history
├── capabilities/    # Single source of truth feature registry & in-app page navigator
├── chat/            # Room database, ChatViewModel, ChatScreen & context builder
├── data/            # Encrypted API key store, custom instructions, knowledge store
├── extras/          # Routines (exact whole-command matching), reminders & share intent helper
├── fastactions/     # Zero-planner local actions (alarms, torch, media, deep links, quick reply)
├── files/           # Metadata-only local file index, extractor, SAF helper & temp cleanup
├── formfill/        # Local-only form analyzer, safe field matcher & verification runner
├── gemini/          # Gemini Live WebSocket client, REST client, image clients & quota counter
├── history/         # Read-only local History Recall search & preferences
├── notifications/   # NotificationListenerService & safe contentIntent opener
├── onboarding/      # Orb intro, Privacy Policy gate & Setup Guide
├── pdf/             # On-device PDF editor, AcroForm filler, signature & true redaction
├── profile/         # Keystore-encrypted optional local profile (isolated from AI/network)
├── providers/       # AutoModelRouter, Gemini/OpenAI/Cloudflare provider & key manager
├── research/        # Grounded multi-question web research & .md/.pdf export
├── safety/          # SafetyGate, VoiceApprovalController, ApprovalDeduplicator, SafetyOverlayManager
├── tts/             # Voice Studio TTS client, sentence splitter & WAV audio helper
├── ui/              # Home, Live Voice, Tools, Images, History, Settings & visual components
└── voice/           # VoiceSessionManager, LiveAudioEngine, PlaybackQueueBuffer, InterruptionController,
                     # VoiceInteractionService, TileService, ScreenShareService & VoicePreferences
```

---

## Getting Started

### Prerequisites
- Android Studio (with JDK 17, Android SDK 36, and `platform-tools` / `adb`)
- An **Android 14+ (API 34+)** device (USB debugging enabled)
- A **Gemini API key** from Google AI Studio (required) — entered inside the app, never committed to code
- Optional: **OpenAI API key** and/or **Cloudflare Workers AI** credentials (for image generation)

### Build, Test & Install
```bash
# Run JVM unit tests (208+ tests)
./gradlew testDebugUnitTest --no-daemon

# Build debug APK
./gradlew assembleDebug --no-daemon

# Build release APK (R8 minified; signs automatically when keystore.properties or NEXTERA_* env vars exist)
./gradlew assembleRelease --no-daemon

# Install on connected phone
adb install -r app/build/outputs/apk/release/app-release.apk
```

### Release Signing (optional)
Create `keystore.properties` in the project root (kept **outside** git):
```properties
storeFile=/path/to/your-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```
Or provide `NEXTERA_STORE_FILE`, `NEXTERA_STORE_PASSWORD`, `NEXTERA_KEY_ALIAS`, and `NEXTERA_KEY_PASSWORD` as environment variables.

### First-Time Device Setup
1. Open NexTera → complete the orb intro and accept the Privacy Policy.
2. Add your **Gemini API key** in **Settings → AI & keys** (and tap **Test**).
3. Enable permissions as needed:
   - **Microphone & Notifications** (for Live Voice, `STOP` notification, and reminders)
   - **Accessibility Service** (if greyed out on sideloaded builds: *Settings → Apps → NexTera → ⋮ → Allow restricted settings*)
   - **Notification Access** (optional — read & quick-reply to notifications)
   - **Contacts & Phone** (optional — direct calling)
   - **All files access or picked folder** (optional — local file search, open, share, and summaries)
4. Optional:
   - **Settings → Voice → Auto-start voice on open** to toggle automatic voice activation on launch.
   - **Settings → Voice → Set as default assistant** & **Add Quick Settings tile**.

---

## Permissions Summary

| Permission | Purpose |
| --- | --- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Calls to user-configured Gemini, OpenAI, Cloudflare, and search endpoints |
| `RECORD_AUDIO`, `FOREGROUND_SERVICE_MICROPHONE` | Full-duplex Live Voice (no wake word; mic stays off until started) |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` | Optional live screen sharing during voice sessions |
| `POST_NOTIFICATIONS` | Foreground voice controls, `STOP` action, and local reminders |
| `READ_CONTACTS`, `CALL_PHONE` | Optional local contact resolution & approved phone calls |
| `SET_ALARM`, `WRITE_SETTINGS`, `ACCESS_NOTIFICATION_POLICY`, `BLUETOOTH_CONNECT` | Optional Fast Actions (alarms, timers, brightness, DND, Bluetooth) |
| `MANAGE_EXTERNAL_STORAGE` | Optional local file search (a folder-picker alternative is also supported) |

---

## Privacy Note

- Free-tier Gemini API usage has rate limits (see Google AI Studio), and Google may use submitted prompts/audio to improve its products according to its terms.
- Test without sensitive personal content on screen.
- NexTera never includes `SEND_SMS`, never bundles developer API keys, and never uploads your local encrypted profile to any model.

---

## Developer

**Shashank Kumar** — Developer & Owner of NexTera  
Full Stack Developer | MERN | Python | AI/ML | DSA · Muzaffarpur, Bihar, India

- Email: `shashankmuz3@gmail.com`
- Repository: [github.com/Shashank028R/NexTera](https://github.com/Shashank028R/NexTera)
- Issues: [GitHub Issues](https://github.com/Shashank028R/NexTera/issues)
- Profiles: [GitHub](https://github.com/Shashank028R) · [LinkedIn](https://linkedin.com/in/Shashank-Kumar) · [LeetCode](https://leetcode.com/u/Shashank028R)
