# NexTera Privacy Policy (Draft — Not Legal Advice)

- **Version:** 1
- **Status:** Draft generated from source code — 2026-12-27
- **App:** NexTera `0.1.0` (`versionCode 1`), Android 14+ (API 34+)
- **Developer:** Shashank Kumar (`shashankmuz3@gmail.com`)
- **Issues / Support:** https://github.com/Shashank028R/NexTera/issues

> **Important:** This draft reflects what the current source code does. It does **not** claim legal compliance with GDPR, India's DPDP Act 2023, CCPA, or any other law. Review with a qualified legal advisor and update before public distribution.

## 1. No Developer Server
NexTera does **not** run a developer-operated backend server, analytics SDK, or advertising SDK. Network calls go directly from your device to the third-party services you configure using your own API keys.

## 2. Data Sent to Third-Party Services
- **Google Gemini API (`generativelanguage.googleapis.com`, HTTPS & WSS Live API — Required):** Chat/task prompts, Live Voice mic audio (only after you start voice), on-demand accessibility screen trees or screenshots (during tasks or screen share), grounded web search queries, Nano Banana image prompts/reference photos, **Voice Studio & Chat TTS script text** (using prebuilt voices only; no voice cloning), and local file excerpts *only after manual tap-Allow*. Temp generated audio files are cleared on cleanup and app startup; WAV files are saved or shared only when you tap Save/Share.
- **OpenAI API (`api.openai.com/v1` — Optional):** Used only if you add an OpenAI key and pick an OpenAI model. Receives chat, task, research, or consented file excerpts.
- **Cloudflare Workers AI (`api.cloudflare.com/client/v4` — Optional):** Used only if you add a Cloudflare Account ID and API Token for image generation. Receives the image prompt and optional reference image.
- **Web Search (`google.com/search`):** Browser fallback or explicit search opens Chrome or your default browser with the query.

## 3. Third-Party Free-Tier vs Paid-Tier Data Use
- **Gemini API Free Tier:** Google may use submitted content (prompts, audio, files, responses) to improve products and may allow human review (paid-tier commitments apply in the EEA, Switzerland, and UK). **Paid Tier:** not used to train models; retained briefly for abuse/legal enforcement.
- **OpenAI API:** Pay-as-you-go (no API free tier). Not used to train models by default; retained up to 30 days for abuse monitoring.
- **Cloudflare Workers AI:** Free tier provides 10,000 Neurons/day (resets 00:00 UTC); paid usage billed beyond that. Does not train models on customer inputs/outputs and does not retain inference payloads after processing.

## 4. Data Stored On Your Device
- Encrypted API keys (`Android Keystore AES-256-GCM`): `sarthi_secure_prefs`, `nextera_key_manager_prefs`, `nextera_cloudflare_prefs`.
- Optional encrypted local profile (`nextera_profile_secure_prefs`): **never** included in prompts, logs, backups, or network calls.
- Local app storage: Room chat DB, optional user-authored custom instructions (`nextera_custom_instructions.json`, sent to your configured AI provider as preferences only and never able to override SafetyGate), editable knowledge base (`nextera_knowledge.json`, empty by default), saved research reports, routines, reminders, task history, daily request counters, and preferences.
- Local history recall (`search_history`): Searches past chats, voice transcripts, and task history on-device. When invoked, at most 5 short timestamped snippets are sent to your active Gemini session as historical info only (never commands). Likely passwords, PINs, and OTPs are filtered/redacted before storage. Includes an Off switch and Clear all history control under Settings → Data.
- Temporary extracted file cache: wiped automatically after each consented read and on app launch.
- Backups: `android:allowBackup="false"`, plus explicit exclusions in `backup_rules.xml` and `data_extraction_rules.xml`.

## 5. Android Permissions & Special Access
- `INTERNET`, `ACCESS_NETWORK_STATE`
- `RECORD_AUDIO`, `FOREGROUND_SERVICE_MICROPHONE` (only when voice is started; no wake word)
- `FOREGROUND_SERVICE_MEDIA_PROJECTION` (only when screen share is approved)
- `POST_NOTIFICATIONS` (voice/STOP notification & reminders)
- `READ_CONTACTS`, `CALL_PHONE` (optional; calls require confirmation)
- `MANAGE_EXTERNAL_STORAGE` (optional sideload for metadata-only file search; SAF folder picker alternative available)
- `AccessibilityService` (on-demand actions/screen reading; banking/UPI/password apps blocked)
- `NotificationListenerService` (optional read-only notification summary; OTP/PIN & blocked apps excluded)
- `VoiceInteractionService`, `RecognitionService` (optional default digital assistant; no wake word; ignores assist screenshots/content unless asked)
- `Quick Settings Tile` (`TileService`)

## 6. Legal Points the Publisher Must Verify Before Public Release
1. Governing law, jurisdiction, and dispute resolution wording.
2. India **DPDP Act 2023** consent/notice/grievance officer requirements (if distributing in India).
3. **GDPR / UK GDPR / Swiss** applicability (EEA users, lawful basis, data-subject requests) and **CCPA/CPRA** if distributed in the US.
4. Children's privacy / minimum age statement (e.g., 13+ / 16+ / 18+ depending on jurisdiction).
5. Verification of current Google, OpenAI, and Cloudflare API terms and links before each release.
6. Public hosting URL for this privacy policy (GitHub or website) and confirmation of `shashankmuz3@gmail.com` as the maintained contact address.
7. Exact open-source / software license and warranty/liability disclaimer for automation actions.
8. Google Play policy review if ever published on Play Store (note: Play severely restricts `AccessibilityService` and `MANAGE_EXTERNAL_STORAGE` for general apps — sideloading via GitHub Releases is different from Play Store).
