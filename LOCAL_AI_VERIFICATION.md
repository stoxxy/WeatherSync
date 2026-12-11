# Local AI in the original application

Base on GitHub: `6250592` (original cloud product before the MVP: `1c77a25`). Use the full `debug` variant, package `com.weathersync`. The `localDemo` variant remains the earlier benchmark. It uses separate app storage.

| Flow | Earlier MVP | Full app on this branch |
|---|---|---|
| Home | Original cloud client on the full app | Current weather and three local suggestion lists. Room snapshot can appear before billing, forecast retrieval and generation finish. |
| Activity Planning | One ID or NONE, demo-specific activity and wind profiles | Original input up to 400 characters, entitlement-controlled 2 or 7 days, premium navigation and ad flow. Kotlin scans the forecast, filters explicit time constraints, checks contiguous rows for recognized durations and selects up to 12 starts. One model call returns up to three start IDs with reasons. The previous multipass strategy is available for comparison. Code fills the displayed times and measurements from the forecast. |
| Model | Planner-owned picker | One atomic import in Settings shared by both features. One CPU engine per request, shared engine lock, native cancellation of a Home request for interactive planning, separate forecast-file lock. |
| Weather | Snapshot and manual refresh | Fetch current forecast by default. Previous forecast requires explicit selection and displays its place and fetch time. Reject snapshots aged 24 hours or more, future fetch times and expired horizons. Billing, quota, sign-in and weather refresh can still require network. |
| Telemetry | Product and benchmark paths differed | Keep event counts and ad triggers. Omit activity text, recommendation bodies and weather JSON from generation events and error reports. |

## Capture the original screens on an Android Studio emulator

Start a Pixel AVD with a Google Play image. From this checkout run `bash scripts/emulator-screenshots.sh`. With several running emulators pass the specific serial, for example `bash scripts/emulator-screenshots.sh emulator-5554`. The script builds the full debug app with the project's Firebase configuration and local signing key, installs it on the selected emulator and opens its launcher activity. A connected physical phone is ignored.

The script enables a private debug setting that supplies Wrocław (51.1093° N, 17.0386° E) to Home and Activity Planning. It works without a GPS fix and survives an ordinary debug update. Release builds always use the device location. Sign in, grant location access when prompted, and import the model in the full app's Settings on this AVD. Keep the emulator online for fresh weather. Set its time zone to Europe/Warsaw for Polish local times.

1. On Home, refresh when available and wait for Wrocław's weather and the generated suggestions. Capture the finished screen with **Take Screenshot** (camera icon) on the emulator toolbar.
2. Open **Activity Planning**, enter `walking`, use the fresh forecast and start generation. Capture the returned recommendations after they appear. Each capture shows what the app actually returned for that run.
3. For a terminal capture, use `adb -s emulator-5554 exec-out screencap -p > WeatherSync-Home.png` and use a separate filename for Activity Planning. Substitute the AVD serial shown by `adb devices`.

Identify the emulator and the preset location in the figure caption. Use the observation or forecast time displayed by the app when reporting the weather. The preset does not supply weather, model text or timing data. For fresh screenshots, check the place and timestamp if the app initially displays a saved result. To use the AVD's device location again, run `adb -s emulator-5554 shell run-as com.weathersync rm -f no_backup/screenshot-location-wroclaw` and restart the app. Existing model, user and weather data are retained.

## Firebase and signing on a development Mac

1. From the project root on `thesis/unified-local-ai`, run `./gradlew :app:signingReport`. If an older checkout reports `permission denied`, run `bash gradlew :app:signingReport` or restore the execute bit with `chmod +x gradlew`.
2. In the `:app` report, find `Variant: debug`. In Firebase Console, open **Project settings → General → Your apps → com.weathersync → Add fingerprint**. Google Sign-In requires the SHA-1 of the certificate signing the installed APK. Add the local debug SHA-1 if it is missing. The same key keeps the same fingerprint across rebuilds. For a downloaded CI APK, obtain its actual signer with the Android SDK Build Tools command `apksigner verify --print-certs /path/to/app.apk`. A fresh CI runner can sign with a different key.
3. Confirm **Authentication → Sign-in method → Google** is enabled. Download the updated Firebase config for `com.weathersync` and place it at `app/google-services.json`. The app uses the Web OAuth client ID generated from the matching JSON entry with `client_type: 3`. Existing projects can still supply `WEB_CLIENT_ID` in `local.properties` when the generated resource is absent. Both files are ignored by Git. GitHub builds obtain their config from the existing base64 `GOOGLE_SERVICES_JSON` repository secret.
4. Choose the full `debug` variant. Run `./gradlew :app:processDebugGoogleServices :app:assembleDebug` to check the config and build the APK. Test Google sign-in on the phone. For a debug sign-in failure, capture `adb logcat -d -s WeatherSyncAuth:W` or read the stage and code from the snackbar. Android updates also require a compatible signing certificate to preserve installed app data.

[Firebase Google Sign-In setup](https://firebase.google.com/docs/auth/android/google-signin) · [Android signing certificates](https://developers.google.com/android/guides/client-auth)

## Full-app test on Galaxy A34

1. Complete Firebase and signing setup above. Run `./gradlew :app:testDebugUnitTest :app:assembleDebug`. Select the A34 in Android Studio and run the full app.
2. In Settings import the same Gemma 3 1B IT file used for the MVP. Record its full filename, byte length and SHA-256. Return to Home, refresh when quota allows and time both the weather's appearance and all three lists. Expect two distinct, complete tips in each list. For a cool, breezy observation, check the actions and their reasons against the actual temperature, wind and reported condition; reject invented ice, gusts or later weather. Include the output token count when comparing with earlier three-tip runs. Reopen to check the saved result and timestamp. Confirm that a failed import leaves the prior working model available.
3. In Activity Planning try `walking` and `Spacer jutro po 16:00`. Compare dates, hours, units and explanations with the forecast. Test a 400-character input, the final forecast day, no eligible hour and changing the locale or 12/24-hour preference. Exercise free and premium accounts, an exhausted quota, the keyboard and navigation while generating.
4. Save a forecast online. Test explicit reuse for the displayed place and timestamp. In airplane mode distinguish model execution from the earlier subscription/limit checks. Record whichever stage succeeds or fails. Inspect network traffic for AI-provider requests and sensitive analytics payloads.
5. Repeat with Gemma 4 E2B IT in text-only CPU mode. Use equal inputs and output requirements. Capture anonymous debug timing lines with `adb logcat -s WeatherSyncAI:I`. Record availability before launch, app PSS during inference, cold and repeat latency, first-token latency if instrumented, output quality, failures and battery/temperature conditions. Measure both screens separately. Only adopt E2B as default after device results. The E2B preflight for the 2,588,147,712-byte export (SHA-256 `181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c`, from the [published model pointer](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/blob/main/gemma-4-E2B-it.litertlm)) uses a provisional memory estimate and the OS reserve. Validate before extending it to other exports.
6. Re-test a minified full build with the device's signing configuration. Log any JNI, serialization, memory or model errors with the build SHA. Keep benchmark logs free of location, personal activity text and device identifiers.

To replay the A34 Home failure independently of billing, location, a saved forecast and cached advice, import the model in the full app and install the matching instrumentation APK. Run this command on the connected phone:

```bash
adb shell am instrument -w -e homeAdviceReplay true -e class 'com.weathersync.LocalAIComparisonTest#replayRainyHomeOnCpu' com.weathersync.test/androidx.test.runner.AndroidJUnitRunner
```

This headless test runs the Home generator on CPU in English with 41.9 °F, 12.6 km/h wind and slight rain. Starting instrumentation can close the visible Home screen. Leave the command running until it prints the JUnit result. This fixed-input replay prints its model replies in the terminal. The normal app records only diagnostic field names and reasons. A single additional conversation on the same engine can recover a native grammar failure or regenerate missing, incomplete, duplicate or incorrectly worded tips. A content repair requests only the affected fields. `OK (1 test)` requires six validated model tips. If repair still leaves gaps, Home can show the usable tips, marks them as partial and skips saving or charging them as a completed generation. The replay still fails and reports which fields failed validation.

Prior MVP v7 measured about 17.1 seconds on CPU and 36.0 seconds on GPU on the A34 for a short selector response. The compact planner returns reasons in its first response, so both runtime and output quality require fresh measurements. Cloud comparisons should replay the same weather snapshot on the original revision.

## Repeatable comparison on the connected phone

1. Use the same debug signing key as the installed full app. Check that `adb devices -l` shows the Galaxy A34. Install the current full app, import the model in Settings and generate once in Activity Planning with fresh weather. This supplies a real saved forecast in the full app's private storage. A seven-day snapshot requires the corresponding entitlement.
2. With the phone connected, run the opt-in instrumented test from the project directory:

   ```bash
   bash gradlew :app:connectedDebugAndroidTest \
     -Pandroid.testInstrumentationRunnerArguments.class=com.weathersync.LocalAIComparisonTest \
     -Pandroid.testInstrumentationRunnerArguments.weatherBenchmark=true \
     -Pandroid.testInstrumentationRunnerArguments.repeats=1
   ```

3. Export the measurements locally:

   ```bash
   adb exec-out run-as com.weathersync cat no_backup/local-ai-comparison.csv > local-ai-comparison.csv
   ```

The test appends one row for Home and one per planner strategy on each repetition. Both strategies use the same local model, saved forecast, fixed reference time and `walking` request. The Home fixture uses the first forecast row as a fixed input to the real Home suggestion repository. Each invocation opens a new engine. OS and backend caches may persist. Planner order alternates across repetitions. The CSV includes file SHA-256, forecast fetch time, horizon, elapsed time, sampled peak process PSS, result count and error status. It measures the AI portion of each flow. Measure UI startup, account checks and weather fetch separately using the normal screens. A 200 ms sampling interval can miss short-lived memory peaks.

Repeat under comparable battery and thermal conditions and with the same snapshot for the second model. For the interactive comparison build the alternative with `bash gradlew :app:assembleDebug -PbenchmarkMultipass=true`. Inspect the actual explanations against the source records. Include a final-day request, one rare Sunday fog window, no qualifying hour, a two-hour activity followed by bad weather and a revised forecast that reverses an earlier recommendation. A suitable hour surviving compression and a useful answer from the model are separate quality checks. No new device measurements are claimed by these instructions.
