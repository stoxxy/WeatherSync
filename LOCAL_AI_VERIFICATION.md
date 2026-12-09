# Local AI in the original application

Base on GitHub: `6250592` (original cloud product before the MVP: `1c77a25`). Use the full `debug` variant, package `com.weathersync`. The `localDemo` variant remains the earlier benchmark. It uses separate app storage.

| Flow | Earlier MVP | Full app on this branch |
|---|---|---|
| Home | Original cloud client on the full app | Current weather and three local suggestion lists. Room snapshot can appear before billing, forecast retrieval and generation finish. |
| Activity Planning | One ID or NONE, demo-specific activity and wind profiles | Original input up to 400 characters, entitlement-controlled 2 or 7 days, premium navigation and ad flow. All eligible hours compete in batches. The model picks up to three, then explains each. Code fills the displayed times and measurements from the forecast. |
| Model | Planner-owned picker | One atomic import in Settings shared by both features. One CPU engine per request, shared lock, conversation closed between batches. |
| Weather | Snapshot and manual refresh | Fetch current forecast by default. Previous forecast requires explicit selection and displays its place and fetch time. Billing, quota, sign-in and weather refresh can still require network. |
| Telemetry | Product and benchmark paths differed | Keep event counts and ad triggers. Omit activity text, recommendation bodies and weather JSON from generation events and error reports. |

## Full-app test on Galaxy A34

1. Check out `thesis/unified-local-ai`. Supply the existing application's `app/google-services.json` and normal local sign-in/ads properties. Run `bash gradlew testDebugUnitTest assembleDebug`. Install via Android Studio on the A34. If the installed original has a different signature, use its matching signing configuration to preserve its data.
2. In Settings import the same Gemma 3 1B IT file used for the MVP. Record its full filename, byte length and SHA-256. Return to Home, refresh when quota allows and time both the weather's appearance and all three lists. Reopen to check the saved result and timestamp. Confirm that a failed import leaves the prior working model available.
3. In Activity Planning try `walking` and `Spacer jutro po 16:00`. Compare dates, hours, units and explanations with the forecast. Test a 400-character input, the final forecast day, no eligible hour and changing the locale or 12/24-hour preference. Exercise free and premium accounts, an exhausted quota, the keyboard and navigation while generating.
4. Save a forecast online. Test explicit reuse for the displayed place and timestamp. In airplane mode distinguish model execution from the earlier subscription/limit checks. Record whichever stage succeeds or fails. Inspect network traffic for AI-provider requests and sensitive analytics payloads.
5. Repeat with Gemma 4 E2B IT in text-only CPU mode. Use equal inputs and output requirements. Capture anonymous debug timing lines with `adb logcat -s WeatherSyncAI:I`. Record availability before launch, app PSS during inference, cold and repeat latency, first-token latency if instrumented, output quality, failures and battery/temperature conditions. Measure both screens separately. Only adopt E2B as default after device results. The E2B preflight for the known 2,588,147,712-byte export uses a provisional memory estimate and the OS reserve. Validate before extending it to other exports.
6. Re-test a minified full build with the device's signing configuration. Log any JNI, serialization, memory or model errors with the build SHA. Keep benchmark logs free of location, personal activity text and device identifiers.

Prior MVP v7 measured about 17.1 seconds on CPU and 36.0 seconds on GPU on the A34 for a short selector response. The full planner evaluates every batch and generates text, so both runtime and output quality require fresh measurements. Cloud comparisons should replay the same weather snapshot on the original revision.
