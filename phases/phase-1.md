# Phase 1: Screen reading
Build: AccessibilityService (canRetrieveWindowContent, canPerformGestures, canTakeScreenshot). Onboarding with a button to Accessibility settings and live on/off status.
ScreenReader: walk all interactive windows; output compact JSON of visible, useful nodes: id, class, text/description, bounds, clickable, editable, scrollable, plus foreground package. Never output password field values. Cap size; rebuild ids on each read.
Debug-only BroadcastReceiver for adb testing, exported only in the debug manifest and protected by android.permission.DUMP. Commands: `dump`.
Unit tests: filtering, password redaction, size cap.
Phone test: open Settings and Play Store, run dump, compare with what is on screen.
Pass: search box, buttons and list items appear with correct bounds. Stop.
