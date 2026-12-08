# WeatherSync local activity planner

This branch replaces cloud text generation in the activity-planning flow with a local LiteRT-LM
runtime while preserving the original WeatherSync screen and navigation. The rest of the full app
still uses its existing Google/Firebase services. The standalone `localDemo` variant contains only
the planner, Open-Meteo forecast refresh, and the native on-device runtime; it excludes Firebase,
ads, billing, Google sign-in, Gemini and OpenAI from its runtime classpath.

## Build and run

### Full WeatherSync app

The repository intentionally does not contain credentials. Download your Android configuration
from Firebase and place it at `app/google-services.json` (that path is gitignored). Put the existing
API/client values in the root `local.properties` file when the corresponding legacy cloud features
are needed:

```properties
WEB_CLIENT_ID=...
GEMINI_API_KEY=...
OPENAI_API_KEY=...
INTERSTITIAL_AD_UNIT_ID=...
HOME_PROMO_AD_UNIT_ID=...
ACTIVITY_PLANNING_PROMO_AD_UNIT_ID=...
```

Then open the repository root in Android Studio or build it directly:

```bash
./gradlew assembleDebug
```

The production `ActivityPlanning` destination now resolves the on-device implementation. The old
cloud activity-planning classes remain in source for regression tests and thesis comparison but are
not instantiated by production navigation.

### Standalone planner build

```bash
./gradlew assembleLocalDemo
```

Install `app/build/outputs/apk/localDemo/app-localDemo.apk` on Android 9 or newer. The APK contains
ARM64 and x86_64 LiteRT-LM native libraries. Import a compatible `.litertlm` model from the system
file picker, refresh a two- or seven-day forecast, enter an activity, and generate a recommendation.
The model is deliberately not bundled in the APK because current mobile models are several
gigabytes and have device-specific memory requirements.

The build uses LiteRT-LM Android 0.16.1. CPU is the conservative default; GPU is exposed for
device/model comparison. Cold-start latency, initialization time, first-token latency, token rates,
and sampled process PSS are displayed after inference. LiteRT-LM's private compiled-model cache is
enabled to reduce later initialization time; no prompt or recommendation is written to that cache.

## Data and safety flow

1. Open-Meteo returns hourly values in ISO local time.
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
greater than the model file plus Android's low-memory threshold or 1 GiB, whichever reserve is
larger.

## Privacy boundary

Activity text and model inference stay on the device. Only an explicit press of a Refresh button
uses the network; coordinates are sent directly to Open-Meteo to obtain the forecast. Therefore the
stronger claim that location never leaves the device is not currently true. Meeting that claim
requires an offline forecast source or an explicitly imported forecast file.

## Verification

```bash
bash gradlew testLocalDemoUnitTest
```

The focused tests cover expired and severe-weather filtering, prompt-output injection, malformed
observations, drone hard limits and unit conversion, and the exact six-hour and 24-hour snapshot
boundaries. `lintLocalDemo` and `assembleLocalDemo` are also required before distributing an APK. A
real device and an actual compatible model are still required to measure production latency,
battery use and runtime compatibility.
