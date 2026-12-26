# Phase 2: Actions and safety (no AI yet)
Build ActionExecutor for every tool in architecture.md except screenshot.
- tap: ACTION_CLICK on node or clickable parent, else gesture at center.
- type_text: ACTION_SET_TEXT. press_enter: ACTION_IME_ENTER.
- open_app: match launcher label (add a <queries> launcher intent entry).
- Re-check that the target still exists before acting; return success or a clear error.
SafetyGate (all actions pass through it):
- CONFIRM (on-screen Allow/Deny tap, showing app and action): pay, buy, purchase, price buttons, send, post, call, delete, remove, uninstall, reset, sign out, grant permission, security settings. Include Hindi equivalents. Enter in messaging/email apps counts as send.
- BLOCK: typing into password/OTP/PIN fields; any action inside banking, UPI or password-manager apps (editable package list); changing Sarthi's own safety settings.
- Unclear icon-only button in a sensitive app: CONFIRM. No answer in 30s: Deny.
Kill switch: floating STOP (TYPE_ACCESSIBILITY_OVERLAY) and notification action; cancels queued actions immediately.
Unit tests: every rule. Debug commands: tap, type, open, scroll.
Phone test: open Play Store, tap search, type "VLC", press enter, using debug commands. Try a Delete button on a dummy file and a password field.
Pass: actions work; Delete asks; password typing refused; STOP works. Stop.
