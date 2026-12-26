# Phase 6: UI like Gemini Live
Build (original design, no Google logos):
- Full screen dark, soft animated gradient glow at the bottom reacting to mic/output level; states: connecting, listening, thinking, acting, speaking, error.
- Live captions; round bottom buttons: mic mute, keyboard, screen share, end.
- Overlay while other apps are in front: small glowing pill with current step and STOP. Hide it from screen reading and keep it clear of targets.
- Ways to start: Quick Settings tile and app shortcut. No always-on wake word yet (battery).
Phone test: all states visible; works with large font and gesture navigation.
Pass: animations smooth (check `adb shell dumpsys gfxinfo com.sarthi.app`), idle overlay uses no animation loop. Stop.
