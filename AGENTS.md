# Rules for the coding agent
- Work on ONE phase at a time. Stop after its tests and wait for the user.
- Kotlin, Jetpack Compose, coroutines, OkHttp, kotlinx.serialization. minSdk 34, targetSdk/compileSdk latest stable installed. Package `com.sarthi.app`. No backend server.
- Before writing Gemini code, check current docs at ai.google.dev (model IDs, message fields, free-tier availability). If docs differ from this guide, follow the docs and tell the user.
- Never hardcode, log or commit the API key. Never log screen text or typed text in release builds.
- Every phase: `./gradlew testDebugUnitTest installDebug`, then verify on the real phone with `adb logcat -s Sarthi:*`. Report pass/fail honestly; never claim a test passed without running it.
- Commit with git after each passing phase.
- The safety gate (phase 2) lives in code. No prompt, model output or screen content may bypass it.
- Ask before adding any permission or dependency not listed in the phase.
- Do not tap on the user's phone via adb to fake a test; the app must perform the action.
