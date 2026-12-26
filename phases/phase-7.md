# Phase 7: Settings and vision
Build: open_settings(page) using Settings intents (wifi, bluetooth, display, sound, apps, etc.). screenshot() via AccessibilityService.takeScreenshot, downscaled JPEG, respect its rate limit; use only when the node tree is insufficient or the user asks "what's on my screen". No screenshots in blocked apps; show an indicator when one is sent. Optional annotation: circle a target instead of tapping ("show me where").
Phone test: change brightness, open Bluetooth, describe an image on screen, "show me the NFC setting" (or another one if no NFC).
Pass: correct results; secure screens fail gracefully. Stop.
