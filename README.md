# Sarthi: build guide for Antigravity

Personal Android voice agent. Gemini Live talks to you; an accessibility service operates the phone.

## Before you start
1. Install Antigravity, Android Studio (for the SDK and JDK) and platform-tools (adb).
2. Create a Gemini API key in Google AI Studio. Do NOT paste it into chat or code; you type it into the app.
3. Phone: Developer options > USB debugging ON. Run `adb devices`; it must show `device`.
4. Unzip this folder and open it in Antigravity as the workspace.

## First prompt to paste
> Read AGENTS.md and docs/architecture.md. Then do only phases/phase-0.md. Run the tests on my connected phone, show me the results, and stop until I say "next".

For each later phase:
> Phase N passed. Do phases/phase-(N+1).md only, then stop.

If something fails:
> Phase N failed: <what you saw>. Read the logcat, fix the cause, and retest. Do not start the next phase.

## Phases
0 Project setup | 1 Screen reading | 2 Actions and safety | 3 Text agent | 4 Live voice
5 Long tasks | 6 UI | 7 Settings and vision | 8 Hardening

## Notes
- If Accessibility is greyed out: Settings > Apps > Sarthi > menu > Allow restricted settings.
- If Android Advanced Protection is on, it may block the accessibility service.
- Free tier has rate limits (see your AI Studio dashboard) and your data may be used to improve Google products. Test without private content on screen.
