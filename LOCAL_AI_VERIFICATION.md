# Local AI in the original application

Base on GitHub: `6250592` (original cloud product before the MVP: `1c77a25`). Use the full `debug` variant, package `com.weathersync`. The `localDemo` variant remains the earlier benchmark. It uses separate app storage.

| Flow | Earlier MVP | Full app on this branch |
|---|---|---|
| Home | Original cloud client on the full app | Current weather and three local suggestion lists. Room snapshot can appear before billing, forecast retrieval and generation finish. |
| Activity Planning | One ID or NONE, demo-specific activity and wind profiles | Original input up to 400 characters, entitlement-controlled 2 or 7 days, premium navigation and ad flow. Kotlin scans the forecast, filters explicit time constraints, checks contiguous rows for recognized durations and selects up to 12 starts. One model call selects up to three start IDs. Each selected window gets a separate explanation using only its own weather on the same loaded engine. The previous multipass strategy is available for comparison. Code fills the displayed times and measurements from the forecast. |
| Model | Planner-owned picker | One atomic import in Settings shared by both features. One CPU engine per request, shared engine lock, native cancellation of a Home request for interactive planning, separate forecast-file lock. |
| Weather | Snapshot and manual refresh | Fetch current forecast by default. Previous forecast requires explicit selection and displays its place and fetch time. Reject snapshots aged 24 hours or more, future fetch times and expired horizons. Billing, quota, sign-in and weather refresh can still require network. |
| Telemetry | Product and benchmark paths differed | Keep event counts and ad triggers. Omit activity text, recommendation bodies and weather JSON from generation events and error reports. |

## What the model writes and what Kotlin checks

Home uses one local engine to write six original sentences. Each prompt asks for an action and a reason. The task changes with the observation, for example an active outing in mild weather or a household task in rain. No list of prepared sentences is given to the model. The same candidate checks apply to complete and partial results. A single repair across all six tasks can replace a rejected sentence. Rejected text stays out of the UI and cache. When the contract version or imported model changes, the account can regenerate once before the ordinary automatic refresh interval applies again.

For a plain walking request in English, Polish or Russian, Kotlin first filters the whole requested duration. When the time is flexible, it prefers starts from 07:00 through 20:00 if available. It removes windows that another option beats on at least one of precipitation, comfort, wind, wet conditions or visibility without losing on any of them. These preferences are product choices. Special requests such as walking in snow retain the general selector. Gemma selects hours and writes a reason for each selection. Kotlin supplies the timestamps and measurements, checks for duplicate or unsupported reasons and allows one repair.

The content checks target known failures in English, Polish and Russian. They cannot establish that arbitrary prose is true. Review the raw answers as well as pass counts. In the opt-in Android comparison, each displayed tip and walking explanation must match an actual model reply. The same five English Home cases and 48-hour walking fixture run on CPU with both model files. Inspect the two reports independently, since only E2B gates the workflow.

## Capture the original screens on an Android Studio emulator

Start a Pixel AVD with a Google Play image. Select the full `app` / `debug` configuration and the Pixel in Android Studio, then click Run. Alternatively, `bash scripts/emulator-screenshots.sh` builds, installs and opens the same APK. Both Home and Activity Planning use Android location with the app's foreground approximate permission, including after an update from an older screenshot build.

1. In the emulated Android system, enable **Settings → Location → Use location**. Sign in to WeatherSync, allow location access while using the app and import the model in the full app’s Settings. Keep the emulator online to refresh weather.
2. In **Extended Controls → Location**, send the point to the virtual device with **Set Location**. For Wrocław the equivalent terminal command is `adb -s emulator-5554 emu geo fix 17.0386 51.1093` (longitude first). Substitute the actual emulator serial from `adb devices`. Use the Europe/Warsaw time zone for Polish local times.
3. On Home, pull to refresh and capture the resulting weather and suggestions with **Take Screenshot**. Verify the observation time if a saved result appears first. In Activity Planning enter `walking`, use the fresh forecast and capture the generated time windows. Note the AVD, simulated GPS position and observation time in the figure caption.

The CI device check starts the full app on an Android 35 AVD with approximate permission. It checks the system-location-off error and sends a GPS point different from the former preset through the emulator console. The assertion allows for Android's approximate-location precision. This test exercises the production location binding. The physical-device benchmarks and the authenticated UI run measure different parts of the application.

## Firebase and signing on a development Mac

1. From the project root on `thesis/unified-local-ai`, run `./gradlew :app:signingReport`. If an older checkout reports `permission denied`, run `bash gradlew :app:signingReport` or restore the execute bit with `chmod +x gradlew`.
2. In the `:app` report, find `Variant: debug`. In Firebase Console, open **Project settings → General → Your apps → com.weathersync → Add fingerprint**. Google Sign-In requires the SHA-1 of the certificate signing the installed APK. Add the local debug SHA-1 if it is missing. The same key keeps the same fingerprint across rebuilds. For a downloaded CI APK, obtain its actual signer with the Android SDK Build Tools command `apksigner verify --print-certs /path/to/app.apk`. A fresh CI runner can sign with a different key.
3. Confirm **Authentication → Sign-in method → Google** is enabled. Download the updated Firebase config for `com.weathersync` and place it at `app/google-services.json`. The app uses the Web OAuth client ID generated from the matching JSON entry with `client_type: 3`. Existing projects can still supply `WEB_CLIENT_ID` in `local.properties` when the generated resource is absent. Both files are ignored by Git. GitHub builds obtain their config from the existing base64 `GOOGLE_SERVICES_JSON` repository secret.
4. Choose the full `debug` variant. Run `./gradlew :app:processDebugGoogleServices :app:assembleDebug` to check the config and build the APK. Test Google sign-in on the phone. For a debug sign-in failure, capture `adb logcat -d -s WeatherSyncAuth:W` or read the stage and code from the snackbar. Android updates also require a compatible signing certificate to preserve installed app data.

[Firebase Google Sign-In setup](https://firebase.google.com/docs/auth/android/google-signin) · [Android signing certificates](https://developers.google.com/android/guides/client-auth)

## Full-app test on Galaxy A34

1. Complete Firebase and signing setup above. Run `./gradlew :app:testDebugUnitTest :app:assembleDebug`. Select the A34 in Android Studio and run the full app.
2. In Settings import Gemma 4 E2B IT in LiteRT-LM format for the full text-advice evaluation. Record its full filename, byte length and SHA-256. Return to Home, pull to refresh and time both the weather's appearance and all three lists. Expect two distinct, complete tips in each list. For a cool, breezy observation, check the actions and their reasons against the actual temperature, wind and reported condition; reject invented ice, gusts or later weather. Include the output token count when comparing with earlier three-tip runs. Reopen to check the saved result and timestamp. Confirm that a failed import leaves the prior working model available.
3. In Activity Planning try `walking` and `Spacer jutro po 16:00`. Compare dates, hours, units and explanations with the forecast. Test a 400-character input, the final forecast day, no eligible hour and changing the locale or 12/24-hour preference. Exercise free and premium accounts, an exhausted quota, the keyboard and navigation while generating.
4. Save a forecast online. Test explicit reuse for the displayed place and timestamp. In airplane mode distinguish model execution from the earlier subscription/limit checks. Record whichever stage succeeds or fails. Inspect network traffic for AI-provider requests and sensitive analytics payloads.
5. Compare with the Gemma 3 1B IT file used for the MVP, also in text-only CPU mode. Use equal inputs and output requirements. Capture anonymous debug timing lines with `adb logcat -s WeatherSyncAI:I`. Record availability before launch, app PSS during inference, cold and repeat latency, first-token latency if instrumented, output quality, failures and battery/temperature conditions. Measure both screens separately. Confirm E2B resource use and advice quality on the physical A34 before adopting that device configuration. The E2B preflight for the 2,588,147,712-byte export (SHA-256 `181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c`, from the [published model pointer](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/blob/main/gemma-4-E2B-it.litertlm)) uses a provisional memory estimate and the OS reserve. Validate before extending it to other exports.
6. Re-test a minified full build with the device's signing configuration. Log any JNI, serialization, memory or model errors with the build SHA. Keep benchmark logs free of location, personal activity text and device identifiers.

To replay the A34 Home failure independently of billing, location, a saved forecast and cached advice, import the model in the full app and install the matching instrumentation APK. Run this command on the connected phone:

```bash
adb shell am instrument -w -e homeAdviceReplay true -e class 'com.weathersync.LocalAIComparisonTest#replayRainyHomeOnCpu' com.weathersync.test/androidx.test.runner.AndroidJUnitRunner
```

This headless test runs the Home generator on CPU in English with 41.9 °F, 12.6 km/h wind and slight rain. Starting instrumentation can close the visible Home screen. Leave the command running until it prints the JUnit result. This fixed-input replay prints its model replies in the terminal. The normal app records only diagnostic field names and reasons. Home generates six short suggestions in independent conversations on one loaded engine. Each conversation receives one task and the measured weather. Kotlin validates the resulting sentences and returns the existing Suggestions representation to the UI. One additional conversation can repair a rejected sentence. Accepted model text stays out of other prompts. `OK (1 test)` requires six validated model tips. If repair still leaves gaps, Home can show the usable tips, marks them as partial and skips saving or charging them as a completed generation. The replay still fails and reports which fields failed validation.

Prior MVP v7 measured about 17.1 seconds on CPU and 36.0 seconds on GPU on the A34 for a short selector response. The compact planner selects IDs first and explains each selected window in a separate conversation, so both runtime and output quality require fresh measurements. Cloud comparisons should replay the same weather snapshot on the original revision.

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

The CI emulator also runs the four Home fixtures (cold overcast, cold rain, warm clear and thunderstorm) and a walking forecast with both pinned Gemma 3 1B and Gemma 4 E2B exports. The native report artifact contains their synthetic replies and timing counters. Gemma 3 is an observational comparison baseline, with generation failures recorded explicitly. Gemma 4 E2B generation checks gate CI; provisioning and checksum failures for either model also fail CI. Review every action against the supplied weather even when JUnit reports success. The location smoke test and these engine replays exercise different parts of the application. End-to-end sign-in, quota handling and UI generation require a separate full-app run.
