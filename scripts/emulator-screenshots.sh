#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
if [[ $# -gt 1 ]]; then
    echo "Usage: bash scripts/emulator-screenshots.sh [emulator-5554]" >&2
    exit 2
fi

serial=${1:-}
if [[ -z "$serial" ]]; then
    serial=$(adb devices | awk '$1 ~ /^emulator-[0-9]+$/ && $2 == "device" {print $1}')
fi
if [[ ! "$serial" =~ ^emulator-[0-9]+$ ]]; then
    echo "Start one Android Studio emulator, or pass its emulator-XXXX serial from adb devices." >&2
    exit 2
fi

target=(adb -s "$serial")
if [[ "$("${target[@]}" get-state)" != device ]]; then
    echo "Wait for $serial to come online." >&2
    exit 1
fi
if [[ -z "$("${target[@]}" shell pm path com.google.android.gms)" ]]; then
    echo "Choose a Pixel system image with Google Play services for WeatherSync sign-in." >&2
    exit 1
fi

bash gradlew :app:assembleDebug
"${target[@]}" install -r app/build/outputs/apk/debug/app-debug.apk
"${target[@]}" shell run-as com.weathersync mkdir -p no_backup
"${target[@]}" shell run-as com.weathersync touch no_backup/screenshot-location-wroclaw
"${target[@]}" shell am start -S -n com.weathersync/.MainActivity
echo "WeatherSync on $serial will request weather for Wrocław (51.1093, 17.0386)."
