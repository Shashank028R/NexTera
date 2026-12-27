# NexTera Codebase Audit — Phase 9

- **Date:** 2026-12-26
- **Commit audited:** `eaf8a74` (HEAD before Phase 9 timing logs & safety fixes)
- **Package:** `com.sarthi.app` (app name: **NexTera**, log tag: `Sarthi`)
- **Device connected:** `QCNBQCINSK4PMJAY` (`CPH2423`, Android 15, `1080x2412`)

---

## 1. What Exists (Module Inventory)

| Area | Files | Notes |
| --- | --- | --- |
| Entry & UI | `MainActivity.kt`, `HomeScreen.kt`, `SettingsScreen.kt`, `HistoryScreen.kt`, `LiveVoiceScreen.kt`, `MainViewModel.kt`, `VisualState.kt`, `SarthiTheme.kt` | Jetpack Compose Material 3; dark full-screen Live UI with RMS glow; Settings has API key, model/voice/thinking selectors, daily request count, local knowledge base editor, `Forget key` dialog; History has `Delete history` dialog. |
| Accessibility & Actions | `SarthiAccessibilityService.kt`, `ScreenReader.kt`, `ActionExecutor.kt`, `ContactLookup.kt` | Tree cap `120` nodes / `6,000` chars, single-node text cap `180` chars, password redaction `[REDACTED]`, in-memory JPEG screenshots (`max 1024px`, `q=70`, `1.1s` rate limit), highlight ring, Settings intents, `web_search` (Chrome), `call_contact` (`READ_CONTACTS` + `CALL_PHONE`), event-based `awaitScreenSettle`. |
| Agent & Persistence | `TaskRunner.kt`, `SubtaskPlanner.kt`, `TaskModels.kt`, `TaskStateStore.kt`, `InterruptMonitor.kt` | `observe → decide → SafetyGate → execute → settle`, max `30` steps, `3`-repeat recovery ladder, atomic JSON persistence (`nextera_task_state.json`), non-sticky fallback model, `low` thinking for UI steps, `medium`/`high` for `SubtaskPlanner`. |
| Gemini Clients | `GeminiRestClient.kt`, `ToolDeclarations.kt`, `LiveProtocol.kt`, `LiveClient.kt`, `DailyRequestCounter.kt` | Shared OkHttp pool (`8s` connect / `12s` read / `8s` write); `generateContent` preserves `thoughtSignature` & `call.id`; Live WebSocket `gemini-3.8-live` with compression, session resumption, `GoAway` reconnect; Google Search grounding (`tools: [{"googleSearch": {}}]`); daily request counter in `nextera_metrics`. |
| Live Voice & Service | `VoiceSessionManager.kt`, `VoiceForegroundService.kt`, `LiveAudioEngine.kt`, `NexTeraTileService.kt` | Full-duplex `16 kHz` PCM in (`VOICE_COMMUNICATION` + AEC + NS) / `24 kHz` out (speakerphone unless headset connected); `5 min` idle auto-close; Quick Settings tile + shortcut. |
| Notifications | `NexTeraNotificationListenerService.kt`, `NotificationReader.kt` | On-demand active notification reader; skips ongoing/group-summary/own-app; hides blocked banking/UPI/password apps; redacts EN+HI OTP/PIN messages. |
| Safety & Overlays | `SafetyGate.kt`, `SafetyConfig.kt`, `SafetyModels.kt`, `SafetyOverlayManager.kt`, `KillSwitch.kt`, `KillSwitchReceiver.kt` | Deterministic code gate; 30s touch-only confirmation card; idle-hidden floating controls (collapsible bottom bar while Live runs; compact `STOP` pill only during text tasks); `STOP` cancels tasks AND stops full Voice service; floating grounded search result bubble with clickable sources. |
| Local Data | `ApiKeyStore.kt`, `KnowledgeStore.kt` | Android Keystore AES-256-GCM encrypted key; atomic JSON knowledge base (`nextera_knowledge.json`) pre-seeded with public non-sensitive developer info (Shashank Kumar). |
| Debug-only | `app/src/debug/.../DebugCommandReceiver.kt` | Exported strictly in debug manifest with `android.permission.DUMP`; verified **absent** from release manifest. |

---

## 2. Phase 0–8 Real Phone Verification Status

| Phase | Build & Unit Tests | Phone Verification Status | Honest Notes |
| --- | --- | --- | --- |
| Phase 0 (Setup & Keystore) | Passed | **PASS** | User confirmed all 4 checks on phone. |
| Phase 1 (Accessibility dump) | Passed | **PASS** | Settings & Play Store dumps verified on phone. |
| Phase 2 (ActionExecutor & SafetyGate) | Passed | **PASS** | Play Store VLC flow, Delete confirm denied, PIN typing blocked, STOP cancelled in `6ms`. |
| Phase 3 (Gemini REST & TaskRunner) | Passed | **PASS** | User confirmed commands work as expected. |
| Phase 4 (Live Voice WebSocket) | Passed | **PASS** | Loudspeaker routing, quiet progress, editable voice verified on phone. |
| Phase 5 (Long tasks & Pause/Resume) | Passed | **PASS** | User approved after speed tuning & screen-off pause fixes. |
| Phase 6 (Live UI, Tile, Shortcut) | Passed | **PASS** | 0 idle overlay frames verified; user confirmed good. |
| Phase 7 (Settings, Vision, Screen Share, Notifications) | Passed | **PASS** | User confirmed working (including on-screen tap/clear & Notification Access). |
| Phase 8 (Hardening, R8, Knowledge Base, Grounded Search) | Passed (`79/79` unit tests, R8 `2.43 MB` release APK) | **PARTIAL / NEEDS 5-TASK REGRESSION** | Debug APK installed & components connected; `STOP` full-voice shutdown verified in logcat; R8 release built (not installed/run on phone since unsigned); prompt-injection HTML page test & 5-task timing benchmark not yet run end-to-end by user on device. |

---

## 3. Git History Secret & PII Scan

Scanned all 10 commits (`git log -p --all`) for added lines matching `AIza[0-9A-Za-z_-]{20,}`, private keys (`BEGIN ... PRIVATE KEY`), personal phone number, and personal email:

- **Result:** **0 hits** across entire git history.
- **Logging audit (`app/src/main/java/**/*.kt`):** Checked every `Log.(d|i|w|e|v)` call. Zero API keys, WebSocket URLs, screen text, typed text, notification contents, or phone numbers are logged.

---

## 4. Prioritized Bug & Risk List

### P0 — Safety Holes (FIXED in Phase 9)
1. **Stale `OWN_SAFETY_TERMS` in `SafetyGate.kt`** — After Phase 8 renamed `"Clear saved key"` → `"Forget key"` and `"Clear"` → `"Delete history"`, `OWN_SAFETY_TERMS` didn't block tapping `"Forget key"`, `"Delete history"`, or `"Reset defaults"` inside NexTera. **Fixed.**
2. **OEM Settings package aliases in `isChangingOwnSafetySettings`** — Only `"com.android.settings"` was checked, missing `"com.oplus.settings"`, `"com.coloros.settings"`, and `"com.samsung.android.settings"`. **Fixed.**
3. **Live screen share / `screenshot` did not pause on password fields in non-blocked apps** — `captureScreenFrameForLive()` only checked `fgPkg in blockedPackages`, so a visible password box in Chrome/apps could still be captured. **Fixed** (`hasVisiblePasswordField()` check added).

### P0 — Crash Risk (FIXED in Phase 9)
4. **Potential `NullPointerException` (`ctx!!`) in `VoiceSessionManager` `research_web` handler** — Replaced with safe non-null guard. **Fixed.**
5. **Rare `IllegalStateException` during rapid window teardown in `SarthiAccessibilityService.convertNodeWithRefs`** — Wrapped `node.getChild(i)` in `runCatching`. **Fixed.**

### P1 — Performance / Latency (Targets for Phase 10)
6. **100 ms mic capture chunks (`CHUNK_BYTES = 3200`)** in `LiveAudioEngine.kt` — Phase 10 recommends `20–40 ms` chunks (`640–1280` bytes) to cut voice round-trip latency.
7. **On-screen single taps/clears go through full `start_task` → `TaskRunner` LLM round-trip** — Adds an extra REST model call compared to direct Live tool execution for simple commands.
8. **`LiveClient` creates a new `OkHttpClient` per instance** instead of sharing a pool, and `VoiceSessionManager` only connects once **Start Voice** is tapped (no warm idle socket while bubble is open).
9. **In-flight `takeScreenshot` race on `STOP`** — One pending screenshot callback logged `Screenshot captured in-memory` ~64 ms after `VoiceSessionManager stopped` (frame was not sent because `liveClient` was null).

### P2 — Safety Gate Remaining Gaps (Documented for Phases 10–16)
10. **Hardcoded `BANKING_UPI_PASSWORD_MANAGER_PACKAGES`** may miss newly installed or regional banking/fintech apps not in the default list (user can add packages via `SharedPreferencesBlockedPackagesStore`, though there is no UI editor for blocked packages yet).
11. **`NotificationReader` OTP regex** covers common EN+HI patterns, but an app with non-standard phrasing or a regional banking app not in `blockedPackages` could slip through.
12. **`research_web` does not currently gate on `fgPkg in blockedPackages`** (read-only web search without reading the screen, low risk, but inconsistent with `web_search`).
13. **Custom PIN keypad detection** relies on visible English/Hindi prompt keywords (`"enter pin"`, `"पिन दर्ज"`, etc.); an unlabeled PIN screen could avoid `isCustomPinKeypadTap`.

### P3 — UX / Architecture Gaps (Targets for Phases 11–16)
14. **Collapsible bottom bar is fixed at bottom center** (not draggable, no edge snap, no drag-to-dismiss target, doesn't dodge keyboard or tap targets).
15. **No unified Room chat/voice persistence** (`VoiceUiState.transcriptLog` is in-memory only and clears when app restarts).
16. **No structured Result Card schema** (`research_web` uses a custom overlay card rather than reusable Compose cards with copy/share/comparison table/retry).
17. **Live screen share uses polled `AccessibilityService.takeScreenshot()` every `2s`** rather than `MediaProjection` + frame-change detection (`<= 1 fps`).
18. **R8 release APK is unsigned** unless `keystore.properties` or `NEXTERA_*` env vars are supplied externally (no release runtime test on device yet).

---

## 5. Conflicts & Readiness for Phases 10–16

| Future Phase | Conflict / Overlap with Current Code | Action Needed When Reached |
| --- | --- | --- |
| **Phase 10 (Latency)** | `LiveAudioEngine` uses `100 ms` chunks; `TaskRunner` already has `low` thinking on UI steps and event-based `awaitScreenSettle`. | Shrink mic chunks to `20–40 ms`; add fast direct executor tools from Live; warm session lifecycle. |
| **Phase 11 (Floating bubble)** | `SafetyOverlayManager` currently renders a non-draggable bottom bar + separate `STOP` pill. | Refactor into single draggable edge-snapping collapsed bubble + expanded bottom panel (keep `TYPE_ACCESSIBILITY_OVERLAY`, `STOP`, and `IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS`). |
| **Phase 12 (Result cards)** | `SafetyOverlayManager.showSearchResultBubble` is an imperative Android `View` card only for `research_web`. | Replace with structured Kotlin data models rendered in Compose (in-app) and compact overlay card. |
| **Phase 13 (Chat)** | Currently no Room dependency (`AGENTS.md` requires asking before adding dependencies) and voice transcripts are in-memory only. | Ask user before adding Room; unify voice + text history; keep `FileTaskStateStore` migration clean. |
| **Phase 14 (Screen share & complex tasks)** | Current screen share uses `takeScreenshot()` inside `VoiceForegroundService` (`foregroundServiceType="microphone"`). | Ask user before adding `FOREGROUND_SERVICE_MEDIA_PROJECTION` permission & `MediaProjection` consent flow; add pixel-diff change gating; reuse Phase 9's `hasVisiblePasswordField()` guard. |
| **Phase 15 (Research)** | `GeminiRestClient.searchWebGrounded` already implements basic Google Search grounding (`tools: [{"googleSearch": {}}]`). | Expand to multi-question plan, request budget prompt before starting, background notification + cancel, save/export Markdown/PDF, strict read-only isolation from phone actions. |
| **Phase 16 (Extras)** | `KnowledgeStore` (editable memory) and `NexTeraNotificationListenerService` (notification reader) already exist. | Ask user which extras to build; wire reminders/routines safely so unattended runs never bypass `SafetyGate`. |

---

## 6. Content-Free Timing Logs Added (Phase 9)

All logs use tag `Sarthi` and log **zero** speech text, screen text, typed text, notification text, or API keys:

- `TIMING voice: eos_to_first_transcript=<ms>` (`VoiceSessionManager.kt`)
- `TIMING voice: eos_to_first_audio=<ms> first_transcript_to_first_audio=<ms>` (`VoiceSessionManager.kt`)
- `TIMING voice_tool name=<tool> elapsed=<ms>` (`VoiceSessionManager.kt`)
- `TIMING screen_read elapsed=<ms> chars=<n>` (`TaskRunner.kt`)
- `TIMING model_call step=<n> model=<m> elapsed=<ms> result=<type>` (`TaskRunner.kt`)
- `TIMING action step=<n> tool=<tool> elapsed=<ms> result=<type>` (`TaskRunner.kt`)
- `TIMING ui_settle elapsed=<ms>` (`TaskRunner.kt`)

---

## 7. Baseline Measurements (Live Phone Logcat + Pending Runs)

### Live smoking-gun findings captured on `QCNBQCINSK4PMJAY` (2026-12-26 18:04–18:05)
- `shared_prefs/nextera_model_prefs.xml` had **both** `planner_model="gemini-3.8-flash"` AND `fallback_model="gemini-3.8-flash"` (left over from an earlier Settings save!), leaving zero fallback when `gemini-3.8-flash` timed out.
- `TIMING voice: eos_to_first_audio=1208ms first_transcript_to_first_audio=n/a` — healthy Live voice reply latency.
- `TIMING model_call step=1 model=gemini-3.8-flash elapsed=12011ms result=Error` → `Task error: parse/network` — exact timeout that caused *"Doing it now."* followed by failure.
- `TIMING voice: eos_to_first_audio=13421ms` — error reply delayed behind the 12s REST timeout.
- Live screen share uploaded `96–105 KB` base64 JPEGs every `~2.1s` continuously while sharing (target for Phase 14 change-gated `MediaProjection`).

> Note: Automated `adb` taps are **not** used per `AGENTS.md`. Remaining multi-run rows can be filled after switching `planner_model` to `gemini-3.5-flash-lite` in Settings:

| Task | Run 1 | Run 2 | Run 3 | Notes / Bottleneck |
| --- | --- | --- | --- | --- |
| 1. Voice reply (`eos → first_transcript → first_audio`) | `1208ms` (`eos→audio`) | _pending_ | _pending_ | Healthy on `gemini-3.8-live`; `100 ms` mic chunks remain a Phase 10 target |
| 2. Open app (e.g., Settings / YouTube) | _pending_ | _pending_ | _pending_ | Direct Live tool `open_app` |
| 3. Play Store search / Task step 1 | `12011ms` (**Error: timeout on `gemini-3.8-flash`**) | _pending_ | _pending_ | Fixed fallback to `gemini-3.5-flash-lite` + switch Settings to `3.5 Lite` |
| 4. Settings toggle (e.g., Dark theme / Bluetooth) | _pending_ | _pending_ | _pending_ | Watch `model_call` vs `ui_settle` |
| 5. 5-step task | _pending_ | _pending_ | _pending_ | Verify `gemini-3.5-flash-lite` stays active across all steps |


---

## 8. Post-Phase 19 Regression & Latency Review (2026-12-27)

- **Commit base:** `1c05722` (plus immediate-429 fallback & timeout tuning)
- **Device:** `QCNBQCINSK4PMJAY` (`CPH2423`, Android 15)
- **Phases directory cleanup:** Moved all files from `phases/phases/*` into `phases/` and removed the nested folder.

### Code Changes Applied
1. **`TaskRunner.kt` (`callModelWithBackoff`)**: On HTTP `429`, if an alternate model is available (either `fallbackModel` or `DEFAULT_PLANNER_MODEL` not yet tried in this step), **switch and retry immediately with zero `delay()`**. Backoff (`Retry-After` / exponential) runs **only** when no other model remains.
2. **`GeminiRestClient.kt` (`sharedClient` timeouts)**: Tightened from `8s connect / 12s read / 8s write` to **`5s connect / 9s read / 6s write`** so stalled requests fall back ~3s sooner while leaving ample headroom above typical `0.6–6s` replies. Streaming (`streamChatReply`) continues unaffected because OkHttp `readTimeout` applies between chunks, not total stream duration.
3. **Unit tests (`TaskRunnerTest.kt`)**: Added `fallsBackImmediatelyToFlashLiteOn429WithoutDelay` (verifies `elapsedVirtualMs == 0L`) and `backsOffOn429OnlyWhenNoOtherModelAvailable` (verifies `elapsedVirtualMs == 2000L`).

### Build & Automated Unit Tests
| Check | Status | Details |
| --- | --- | --- |
| `assembleDebug` | **PASS** | `BUILD SUCCESSFUL in 38s` |
| `testDebugUnitTest` | **PASS** | **`128/128` passed (`0` failures, `0` errors)** (4 `@OptIn` warnings in `TaskRunnerTest.kt`) |
| `installDebug` / launch | **PASS** | `MainActivity`, `NotificationListenerService`, `AccessibilityService` all connected with no crashes |

### Live Phone Checks Run via App's Own `DebugCommandReceiver` (NO `adb` taps)
All timings are wall-clock `adb` broadcast round-trip + `ActionExecutor` + `SafetyGate` execution on `QCNBQCINSK4PMJAY`:

| Test | Run 1 | Run 2 | Run 3 | Status | Notes |
| --- | --- | --- | --- | --- | --- |
| Open app (`Settings` via `ActionExecutor.OpenApp`) | `5914 ms` (cold) | `324 ms` | `265 ms` | **PASS** | `{"status":"ok","message":"Opened Settings"}` |
| Global `Home` after open | `143 ms` | `142 ms` | `138 ms` | **PASS** | `{"status":"ok","message":"Went home"}` |
| Open Settings page (`wifi` via `ActionExecutor.OpenSettings`) | `163 ms` | `150 ms` | `126 ms` | **PASS** | `{"status":"ok","message":"Opened Settings (wifi)"}` |
| Global `Home` after settings | `141 ms` | `128 ms` | `128 ms` | **PASS** | `{"status":"ok","message":"Went home"}` |
| SafetyGate block (`OpenApp("PhonePe")`) | `254 ms` | — | — | **PASS** | `{"status":"blocked","reason":"Blocked: opening PhonePe (com.phonepe.app) is prohibited by safety rules."}` |
| Screen dump (`ReadScreen`) | `318 ms` | — | — | **PASS** | Returned structured launcher tree |

### Tests NOT Run Automatically (Honest Status — No Guessing)
Per `AGENTS.md`, `adb` taps were **not** used to fake tests, and live speech/LLM/consent interactions require user action on the phone:

| Test | Run 1 | Run 2 | Run 3 | Status | Reason |
| --- | --- | --- | --- | --- | --- |
| Voice reply (mic → Live audio) | — | — | — | **NOT RUN** | Requires live human speech on device mic |
| Play Store search (full LLM/voice flow) | — | — | — | **NOT RUN** | Requires live voice/task prompt execution |
| Settings toggle (full LLM/TaskRunner flow) | — | — | — | **NOT RUN** | Only direct `OpenSettings(wifi)` intent tested above |
| 5-step task | — | — | — | **NOT RUN** | Requires live multi-step TaskRunner prompt |
| Prompt-injection webpage test (live Chrome) | — | — | — | **NOT RUN** | Guard verified in unit tests (`Phase19Test`, `SafetyGateTest`); live HTML page test pending |
| Smoke test: floating bubble / waveform / collapse | — | — | — | **NOT RUN** | Requires live visual/touch verification |
| Smoke test: Chat & image generation | — | — | — | **NOT RUN** | Requires live prompt & API credentials |
| Smoke test: Screen share (`MediaProjection`) | — | — | — | **NOT RUN** | Requires Android system consent tap |
| Smoke test: Research mode | — | — | — | **NOT RUN** | Requires live multi-request grounded query |
