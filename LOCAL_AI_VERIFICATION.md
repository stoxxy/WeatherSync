# Local AI in the original application

Use the original app on `thesis/unified-local-ai`, variant `debug`, package `com.weathersync`. Historical revisions include the cloud app at `1c77a25`, the integrated planner at `6250592` and the earlier Home and planner pipeline at `d5ccc57`. The `localDemo` variant remains a separate benchmark with its own app storage.

| Flow | Earlier MVP | Full app on this branch |
|---|---|---|
| Home | Original cloud client on the full app | Current weather and three local suggestion lists. Room snapshot can appear before billing, forecast retrieval and generation finish. |
| Activity Planning | One ID or NONE, demo-specific activity and wind profiles | Free input up to 400 characters and optional numeric limits. Two or seven days according to entitlement. Gemma compares the forecast and writes the reasons. Kotlin supplies time and weather values from the selected rows. |
| Model | Planner-owned picker | One atomic import in Settings shared by both features. One CPU engine per request, shared engine lock, native cancellation of a Home request for interactive planning, separate forecast-file lock. |
| Weather | Snapshot and manual refresh | Fetch current forecast by default. Previous forecast requires explicit selection and displays its place and fetch time. Reject snapshots aged 24 hours or more, future fetch times and expired horizons. Billing, quota, sign-in and weather refresh can still require network. |
| Telemetry | Product and benchmark paths differed | Keep event counts and ad triggers. Omit activity text, recommendation bodies and weather JSON from generation events and error reports. |

## What the model writes and what Kotlin checks

Home displays the observation before inference. The two requests on one loaded CPU engine cover the activities and cautions, then clothing and equipment. For each task Gemma writes separate action and reason fields. Kotlin joins them with a dash and checks the content. The replay compares both fields with the raw JSON. No list of prepared responses is provided. Check the original text, accepted text and field-level errors separately. A usable partial answer can be saved. A missing line does not start a repair conversation.

Automatic reuse is scoped to the signed-in user and generator context. With a matching fresh observation and saved advice, reopening within two hours should not generate again. The app can invalidate advice after a model, language or contract change. Pull-to-refresh deliberately requests new weather and generation without checking the automatic allowance. The planner retains a separate six-hour quota of two or eight successful requests, depending on subscription. Retrying an uncertain write uses the same event ID. The quota check and the write are separate, so simultaneous requests on two devices are not a single server-side reservation.

The full planner requests hourly UTC samples including the endpoint of the final interval. It uses the beginning of each hour for instantaneous data and the following sample for the preceding hour’s precipitation probability. The code skips invalid rows, time gaps and ambiguous local intervals. Old saved forecasts without the current time-zone metadata require a fresh download. A saved forecast must belong to this user, time zone and entitlement and be less than 24 hours old. Its age does not guarantee unchanged weather.

Kotlin preserves every eligible start. Only explicit controls remove starts. The earliest start and latest finish refer to the displayed device zone. Duration is in whole hours. Each hourly sample must be strictly below the specified wind limit (km/h) and strictly above the specified apparent temperature (°C) when those fields are set. The former language-specific time parser is a historical test fixture. Free text remains in the prompt. The model interprets other preferences and may misread them. A numerical constraint mentioned only in prose is not a guaranteed filter. Equal profiles share a row with their ordered IDs. Values shared by many different profiles appear once. No walk-specific ranking discards hours before inference.

The planner estimates input cost against the engine’s 1,024-token context, reserving room for the reply. A fitting request uses one call for selection and explanations. For long forecasts the user can see which group is being compared and cancel. Each group sees complete windows and nominates one start. The model compares the finalists and writes the reasons. Each selectable key carries the precipitation probability, condition, temperature, local clock time and original ID. The app resolves the exact key against the corresponding rows. This preserves first-pass coverage but can exclude a second good option from the same batch. Large forecasts can take multiple calls. The estimate cannot guarantee a token count or latency. Use a narrower time range for a shorter comparison. An unverified duration can require explicit numeric input. If the first recommended start passes during a pending save, the UI discards the result. A write already committed by Firestore cannot be undone locally.

If three explanations would exceed the estimated context, the planner keeps the full input and requests one best start with a shorter output budget. If even the smaller format would split all starts into separate singletons, the app requests a narrower time range before loading the model.

The content checks target known failures in English, Polish and Russian. They cannot establish that arbitrary prose is true. Review the raw answers as well as pass counts. In the opt-in Android comparison, each displayed tip and walking explanation must match an actual model reply. The same five English Home cases and 48-hour walking fixture run on CPU with both model files. Inspect the two reports independently, since only E2B gates the workflow.

An explicit Restore plan action can reopen the most recent matching result from private app storage. A saved two-day regular plan can open before the network check. New generations still require quota verification. Premium plans require a verified entitlement. A pending result can retry the same usage receipt and is hidden until confirmation. Stored inputs and generated text stay in per-account files under noBackupFilesDir. The app keeps the latest confirmed and pending entries and rejects unrelated or expired entries. Data can remain on disk until replaced or app data is cleared.

For the reproducible multilingual experiment and anonymous scoring files see [PILOT.md](PILOT.md).

## Capture the original screens on an Android Studio emulator

Start a Pixel AVD with a Google Play image. Select the full `app` / `debug` configuration and the Pixel in Android Studio, then click Run. Alternatively, `bash scripts/emulator-screenshots.sh` builds, installs and opens the same APK. Both Home and Activity Planning use Android location with the app's foreground approximate permission, including after an update from an older screenshot build.

1. In the emulated Android system, enable **Settings → Location → Use location**. Sign in to WeatherSync, allow location access while using the app and import the model in the full app’s Settings. Keep the emulator online to refresh weather.
2. In **Extended Controls → Location**, send the point to the virtual device with **Set Location**. For Wrocław the equivalent terminal command is `adb -s emulator-5554 emu geo fix 17.0386 51.1093` (longitude first). Substitute the actual emulator serial from `adb devices`. Use the Europe/Warsaw time zone for Polish local times.
3. On Home, pull to refresh and capture the resulting weather and suggestions with **Take Screenshot**. Verify the observation time if a saved result appears first. In Activity Planning enter `walking`, use the fresh forecast and capture the generated time windows. Note the AVD, simulated GPS position and observation time in the figure caption.

The CI device check starts the full app on an Android 35 AVD with approximate permission. It checks the system-location-off error and sends a GPS point different from the former preset through the emulator console. The assertion allows for Android's approximate-location precision. This test exercises the production location binding. The physical-device benchmarks and the authenticated UI run measure different parts of the application.

## Firebase and signing on a development Mac

1. From the project root on `thesis/unified-local-ai`, run `./gradlew :app:signingReport`. If an older checkout reports `permission denied`, run `bash gradlew :app:signingReport` or restore the execute bit with `chmod +x gradlew`.
2. In the `:app` report, find `Variant: debug`. In Firebase Console, open **Project settings → General → Your apps → com.weathersync → Add fingerprint**. Google Sign-In requires the SHA-1 of the certificate signing the installed APK. Add the local debug SHA-1 if it is missing. The same key keeps the same fingerprint across rebuilds. For a downloaded CI APK, obtain its actual signer with the Android SDK Build Tools command `apksigner verify --print-certs /path/to/app.apk`. A fresh CI runner can sign with a different key.
3. Confirm **Authentication → Sign-in method → Google** is enabled. Download the updated Firebase config for `com.weathersync` and place it at `app/google-services.json`. The app uses the Web OAuth client ID generated from the matching JSON entry with `client_type: 3`. Existing projects can still supply `WEB_CLIENT_ID` in `local.properties` when the generated resource is absent. Both files are ignored by Git. CI uses a base64 `GOOGLE_SERVICES_JSON` secret if configured. Otherwise the compile-only configuration cannot authenticate. CI may upload a debug APK only for the configured path. Neither build nor fixed-input replay demonstrates successful Google sign-in.
4. Choose the full `debug` variant. Run `./gradlew :app:processDebugGoogleServices :app:assembleDebug` to check the config and build the APK. Test Google sign-in on the phone. For a debug sign-in failure, capture `adb logcat -d -s WeatherSyncAuth:W` or read the stage and code from the snackbar. Android updates also require a compatible signing certificate to preserve installed app data.

[Firebase Google Sign-In setup](https://firebase.google.com/docs/auth/android/google-signin) · [Android signing certificates](https://developers.google.com/android/guides/client-auth)

## Full-app test on Galaxy A34

1. Complete Firebase and signing setup above. Run `./gradlew :app:testDebugUnitTest :app:assembleDebug`. Select the A34 in Android Studio and run the full app.
2. In Settings import Gemma 4 E2B IT in LiteRT-LM format for the full text-advice evaluation. Record its full filename, byte length and SHA-256. Return to Home, pull to refresh and time both the weather's appearance and all three lists. Expect two distinct, complete tips in each list. For a cool, breezy observation, check the actions and their reasons against the actual temperature, wind and reported condition; reject invented ice, gusts or later weather. Include the output token count when comparing with earlier three-tip runs. Reopen to check the saved result and timestamp. Confirm that a failed import leaves the prior working model available.
3. In Activity Planning refresh the forecast once after upgrading. Try `walking` and `Spacer jutro po 16:00`. Open **Set time and weather limits**, enter 2 hours and a strict 10 km/h limit and test a bike ride. Verify every hour against the raw forecast, including the second hour. If no pair qualifies, expect an explicit message. Clear the limits. Check a 400-character input, the final forecast day, changing units, locale and 12/24-hour preference, free and premium accounts, an exhausted quota, the keyboard and cancellation during generation.
4. Save a forecast online. Test explicit reuse for the displayed place and timestamp. In airplane mode distinguish model execution from the earlier subscription/limit checks. Record whichever stage succeeds or fails. Inspect network traffic for AI-provider requests and sensitive analytics payloads.
5. Compare with the Gemma 3 1B IT file used for the MVP, also in text-only CPU mode. Use equal inputs and output requirements. Capture anonymous debug timing lines with `adb logcat -s WeatherSyncAI:I`. Record availability before launch, app PSS during inference, cold and repeat latency, first-token latency if instrumented, output quality, failures and battery/temperature conditions. Measure both screens separately. Confirm E2B resource use and advice quality on the physical A34 before adopting that device configuration. The E2B preflight for the 2,588,147,712-byte export (SHA-256 `181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c`, from the [published model pointer](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/blob/main/gemma-4-E2B-it.litertlm)) uses a provisional memory estimate and the OS reserve. Validate before extending it to other exports.
6. Re-test a minified full build with the device's signing configuration. Log any JNI, serialization, memory or model errors with the build SHA. Keep benchmark logs free of location, personal activity text and device identifiers.

To replay the A34 Home failure independently of billing, location, a saved forecast and cached advice, first run `bash gradlew :app:installDebug :app:installDebugAndroidTest`. If and only if the existing test package has a different signer, remove that test package with `adb uninstall com.weathersync.test` and repeat the command. Keep the main app installed. Open **Settings** in the full app and verify its imported model. Then run the command below.

```bash
adb shell am instrument -w -e homeAdviceReplay true -e class 'com.weathersync.LocalAIComparisonTest#replayRainyHomeOnCpu' com.weathersync.test/androidx.test.runner.AndroidJUnitRunner
```

The replay uses 41.9 °F, 12.6 km/h wind and slight rain. Instrumentation may close the visible screen. Wait for the JUnit result. This fixed-input test prints raw model replies. The normal app omits them from its diagnostics. `OK (1 test)` requires six validated model tips even if the UI can present a partial result. Inspect the reported rejected fields and original text.

Prior MVP v7 measured about 17.1 seconds on CPU and 36.0 seconds on GPU on the A34 for a short selector response. Re-measure this implementation with written reasons on the phone. For a fair cloud comparison use the same weather, language and expected output on the historical revision.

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

The Android 35 CI emulator also runs five English Home cases (cold overcast, cold rain, cold snow, warm clear and thunderstorm) and two planner fixtures with both pinned Gemma 3 1B and Gemma 4 E2B exports. The 48-hour walking replay expects one call. A forced split over 13 possible two-hour bike rides exercises two shortlists followed by a comparison with written reasons. The separate `native-model-reports` (E2B) and `baseline-model-reports` (1B) artifacts contain synthetic replies and timing counters. Each model runs on its own emulator. Record the AVD RAM in each report and avoid treating different hosts as a controlled speed comparison. Gemma 3 is an observational baseline. Gemma 4 E2B checks gate CI. Provisioning and checksum failures for either model also fail CI. Review every action against the supplied weather even when JUnit reports success. End-to-end sign-in, quota handling and UI generation require a separate full-app run.
