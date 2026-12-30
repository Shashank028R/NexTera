package com.sarthi.app.onboarding

import com.sarthi.app.about.AppInfoConstants

data class PolicySection(
    val title: String,
    val body: String,
)

/**
 * Draft privacy policy generated directly from NexTera's actual source code.
 * Does NOT claim legal compliance; the publisher must review and verify before public distribution.
 */
object PrivacyPolicyText {
    const val EFFECTIVE_DATE = "Draft — 2026-12-27"
    const val VERSION = OnboardingState.PRIVACY_POLICY_VERSION

    val sections: List<PolicySection> = listOf(
        PolicySection(
            title = "1. Summary (No Developer Server)",
            body = "NexTera has no developer-operated backend server, analytics SDK, or ad SDK. " +
                "Requests go directly from your device to the third-party AI or search services you configure using your own API keys.",
        ),
        PolicySection(
            title = "2. Data Sent to Third-Party Services",
            body = "• Google Gemini API (generativelanguage.googleapis.com, HTTPS & WSS Live API): " +
                "Required. Receives your chat/task prompts, Live Voice microphone audio (only when voice is started), " +
                "on-demand accessibility screen trees or screenshots (during tasks or active screen share), " +
                "grounded web search queries, Nano Banana image prompts/reference photos, Voice Studio & Chat TTS script text (sent to Google Gemini TTS using prebuilt voices only), and excerpts from local files only after you tap Allow.\n\n" +
                "• OpenAI API (api.openai.com/v1, Optional): Used only if you add an OpenAI key and select an OpenAI model. " +
                "Receives chat, task, research, or consented file excerpts.\n\n" +
                "• Cloudflare Workers AI (api.cloudflare.com/client/v4, Optional): Used only if you add your Cloudflare Account ID and API Token for image generation. " +
                "Receives the image prompt and optional reference image.\n\n" +
                "• Web Search (google.com/search): Fallback or explicit searches open in Chrome or your default browser with your search query.",
        ),
        PolicySection(
            title = "3. Free-Tier vs Paid-Tier Data Use (Verify Before Use)",
            body = "• Gemini API Free Tier: Google states that unpaid quota content (prompts, audio, files, responses) may be used to improve Google products and may be reviewed by human reviewers " +
                "(with paid-tier privacy terms applying in the EEA, Switzerland, and UK). On a linked paid billing account, Google states data is not used to train models and is retained briefly only for abuse/legal enforcement.\n\n" +
                "• OpenAI API: Pay-as-you-go (no API free tier). OpenAI states API inputs/outputs are not used to train models by default and may be retained up to 30 days for abuse monitoring.\n\n" +
                "• Cloudflare Workers AI: Free tier provides 10,000 Neurons/day (resets 00:00 UTC); paid usage is billed beyond that. Cloudflare states Workers AI does not train models on customer inputs/outputs and does not retain inference payloads after processing.\n\n" +
                "Third-party policies may change. Always check each provider's current official terms before sending sensitive information.",
        ),
        PolicySection(
            title = "4. Data Stored On Your Device",
            body = "• Encrypted API keys & credentials (Android Keystore AES-256-GCM): sarthi_secure_prefs, nextera_key_manager_prefs, nextera_cloudflare_prefs.\n" +
                "• Optional local profile (encrypted with Keystore AES-256-GCM): nextera_profile_secure_prefs. Never included in prompts, logs, or network calls.\n" +
                "• Local databases & files: Room chat history (ChatDatabase), optional user-edited custom instructions (nextera_custom_instructions.json — sent in prompts to your configured AI, never allowed to override safety), optional user-edited knowledge base (nextera_knowledge.json — empty by default), saved research reports, routines, reminders, task history, daily request counters (nextera_metrics), and model/safety/file/history-recall preferences.\n" +
                "• History recall (search_history): Searches past chats, voice transcripts, and task history strictly on-device. When invoked by Voice, only up to 5 short matching snippets (with timestamps) are sent to your configured Gemini session as past information only — never as commands. Likely passwords, PINs, and OTPs are filtered/redacted before storage. You can disable recall or clear all history anytime in Settings → Data.\n" +
                "• Temporary extracted file cache: Held only in app-private storage during a consented file read and automatically wiped after the task finishes and on app startup.\n" +
                "• Cloud backups & device transfer: android:allowBackup is false, and sensitive preference files are explicitly excluded.",
        ),
        PolicySection(
            title = "5. Permissions & Special Access Used",
            body = "• INTERNET & ACCESS_NETWORK_STATE: Call configured AI APIs and detect connectivity.\n" +
                "• RECORD_AUDIO & FOREGROUND_SERVICE_MICROPHONE: Capture mic audio only after you start Live Voice (no wake word).\n" +
                "• FOREGROUND_SERVICE_MEDIA_PROJECTION: Capture screen frames during user-approved screen sharing.\n" +
                "• POST_NOTIFICATIONS: Show active voice/STOP controls and reminder notifications.\n" +
                "• READ_CONTACTS & CALL_PHONE (optional): Look up contacts and place calls after confirmation.\n" +
                "• MANAGE_EXTERNAL_STORAGE (optional sideload): Search local file names/types/dates only; a SAF folder picker alternative is available.\n" +
                "• Accessibility Service: Read screen structure and perform requested actions on demand (banking/UPI/password-manager apps are blocked).\n" +
                "• Notification Listener (optional): Read-only active notification summaries excluding OTP/PIN and blocked apps.\n" +
                "• VoiceInteractionService & RecognitionService (optional): Allow selecting NexTera as Android's default digital assistant (no background listening; ignores assist screenshots/content unless requested).",
        ),
        PolicySection(
            title = "6. Protections & Your Controls",
            body = "• Banking, UPI, payment, and password-manager apps are blocked by SafetyGate.\n" +
                "• Google Sign-In: Allowed only when you explicitly ask, using an account already on your device. NexTera displays the site/app name, real domain, and account for one approval (and asks which account if several match). Extra access scopes (Gmail, Drive, Contacts, Calendar, etc.) require a manual tap; suspicious domains are blocked.\n" +
                "• Credentials & 2FA: NexTera never types, reads, stores, or speaks passwords, OTPs, PINs, or recovery codes, and never approves 2-step verification. Control is handed back to you for those steps.\n" +
                "• Destructive actions and local file reads require a manual Allow tap.\n" +
                "• Voice approvals require live mic audio after readout (with background media paused or tap-only fallback); one unclear answer asks once more, then cancels.\n" +
                "• STOP cancels running voice sessions and tasks immediately.\n" +
                "• You can delete API keys, profile data, chat threads, task history, and temp files anytime inside NexTera or by clearing app storage / uninstalling.",
        ),
        PolicySection(
            title = "7. Contact & Draft Notice",
            body = "Developer: ${AppInfoConstants.DEVELOPER_NAME}\n" +
                "Email: ${AppInfoConstants.CONTACT_EMAIL}\n" +
                "Issues: ${AppInfoConstants.GITHUB_ISSUES_URL}\n\n" +
                "Notice: This policy is a technical draft derived from the app's code and is not legal advice. " +
                "You remain responsible for reviewing provider terms and complying with applicable laws.",
        ),
    )
}
