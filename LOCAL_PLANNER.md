# WeatherSync local activity planner

The full application uses LiteRT-LM for both Home and Activity Planning. It retains Google sign-in,
Firebase, subscription checks, advertising and Open-Meteo weather data. The separate `localDemo`
benchmark has its own model, cache, interface and build dependencies.

## Build and run

### Full WeatherSync app

Download the Firebase Android configuration for `com.weathersync` and put it at
`app/google-services.json`. Git ignores this file. Register the debug signing certificate for
Google sign-in if necessary. The app uses the Web OAuth client from the configuration or an
existing `WEB_CLIENT_ID` in `local.properties`. Home and the planner need no cloud AI credentials.

```bash
bash gradlew :app:processDebugGoogleServices :app:installDebug
```

Sign in, allow foreground location access, import a compatible `.litertlm` file from Settings,
then refresh Home. In Activity Planning start with a new forecast. For a full explanation of
the data flow, account limits, screenshots and repeatable tests, see
[Local AI verification](LOCAL_AI_VERIFICATION.md).

### Standalone planner build

```bash
./gradlew assembleLocalDemo
```

Install `app/build/outputs/apk/localDemo/app-localDemo.apk` on Android 9 or newer. The APK contains
ARM64 and x86_64 LiteRT-LM native libraries. Import a compatible `.litertlm` model from the system
file picker, refresh a two- or seven-day forecast, enter an activity, and generate a recommendation.
The model is deliberately not bundled in the APK because current mobile models are several
gigabytes and have device-specific memory requirements.

The build uses LiteRT-LM Android 0.16.1. CPU is the default. GPU is exposed for
device/model comparison. Cold-start latency, initialization time, first-token latency, token rates,
and sampled process PSS are displayed after inference. LiteRT-LM's private compiled-model cache is
enabled to reduce later initialization time; no prompt or recommendation is written to that cache.

## Standalone benchmark only

1. The demo obtains hourly values from Open-Meteo.
2. The app validates column lengths, timestamps, numeric ranges and WMO weather codes.
3. Expired, malformed, physically implausible and thunderstorm hours are removed. The drone profile
   also removes fog and precipitation, rain probability above 10%, and wind above the
   aircraft-specific limit before the model sees the data.
4. The compact prompt contains only selectable rows with integer IDs.
5. Constrained decoding permits only an existing ID or `NONE`; the result is resolved back to the
   already validated row. Free-form model text is never shown as a recommendation.

The first six hours of a forecast snapshot are treated as fresh. Generation never refreshes weather
implicitly: it can continue completely offline with a visibly marked stale snapshot for up to 24
hours. After 24 hours the user must explicitly refresh. Model and forecast files are stored in the
app's no-backup private directory. Before loading the model, the app requires available memory
above the runtime estimate. The pinned E2B model has a dedicated estimate. For other files the
threshold is the greater of twice the model file size and 1 GiB. Android’s low-memory flag blocks loading.

## Standalone privacy boundary

Activity text and model inference stay on the device. Only an explicit press of a Refresh button
uses the network; coordinates are sent directly to Open-Meteo to obtain the forecast. Therefore the
stronger claim that location never leaves the device is not currently true. Meeting that claim
requires an offline forecast source or an explicitly imported forecast file.

## Standalone verification

```bash
bash gradlew testLocalDemoUnitTest
```

The focused tests cover expired and severe-weather filtering, prompt-output injection, malformed
observations, drone hard limits and unit conversion, and the exact six-hour and 24-hour snapshot
boundaries. `lintLocalDemo` and `assembleLocalDemo` are also required before distributing an APK. A
real device and an actual compatible model are still required to measure production latency,
battery use and runtime compatibility.
