# Phase 17: Approve by saying "Allow" (messages and calls)
This replaces the earlier rule that voice cannot approve. Update AGENTS.md to match; change nothing else in the safety gate.
- Before a message or call, show a card and speak the exact recipient, number/app and message text. Accept a tap, or "allow" from the live mic only after the readout ends. Never from playback, notifications, screen or file content.
- One approval = one action, expires in 20s; any change to recipient or text needs a new one. Unclear speech = no. No voice approval on the lock screen.
- Payments, purchases, UPI/banking: never tapped by NexTera and never voice-approved. It stops and the user touches the screen and enters any PIN.
- Delete, reset, uninstall and security settings still need a tap. Password/OTP typing stays blocked.
Tests: allow, deny, silence, speaker saying "allow", recipient changed after approval, fake pay button.
