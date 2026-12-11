#!/usr/bin/env bash
# GitHub-hosted Linux runner. All adb commands target the AVD created by this job.
set -euo pipefail

sdk=${ANDROID_HOME:?}
image='system-images;android-35;google_apis;x86_64'
name="weather-location-${GITHUB_RUN_ID:?}-${GITHUB_RUN_ATTEMPT:?}"
adb=("$sdk/platform-tools/adb" -s emulator-5580)
emulator_log="${RUNNER_TEMP:?}/weather-location-emulator.log"
export ANDROID_USER_HOME="$RUNNER_TEMP/weathersync-android"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
avd_dir="$ANDROID_AVD_HOME/$name.avd"
mkdir -p "$ANDROID_AVD_HOME"
if [[ ! -w /dev/kvm ]]; then
    sudo chgrp "$(id -gn)" /dev/kvm
    sudo chmod g+rw /dev/kvm
fi
"$sdk/cmdline-tools/latest/bin/sdkmanager" "$image" "emulator"
"$sdk/cmdline-tools/latest/bin/avdmanager" create avd --name "$name" --path "$avd_dir" --device pixel --package "$image"
test -s "$avd_dir/config.ini"
# The emulator looks up names via .ini files, including on SDK versions where
# avdmanager and the emulator use different default directories.
if [[ ! -s "$ANDROID_AVD_HOME/$name.ini" ]]; then
    printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-35\n' "$avd_dir" > "$ANDROID_AVD_HOME/$name.ini"
fi
"$sdk/emulator/emulator" -avd "$name" -port 5580 -no-window -no-audio -no-snapshot -no-boot-anim \
    -gpu swiftshader_indirect -memory 2048 >"$emulator_log" 2>&1 &
emulator_pid=$!
trap 'kill "$emulator_pid" 2>/dev/null || true' EXIT
boot_deadline=$((SECONDS + 360))
until [[ "$("${adb[@]}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; do
    if ! kill -0 "$emulator_pid" 2>/dev/null || (( SECONDS >= boot_deadline )); then
        tail -40 "$emulator_log" >&2
        exit 1
    fi
    sleep 2
done

"${adb[@]}" shell input keyevent KEYCODE_WAKEUP
"${adb[@]}" shell wm dismiss-keyguard
"${adb[@]}" install -r -t app/build/outputs/apk/debug/app-debug.apk
"${adb[@]}" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
"${adb[@]}" shell pm grant com.weathersync android.permission.ACCESS_COARSE_LOCATION

# Simulate an existing install that previously used the screenshot preset. The normal
# app must now report the location supplied by Android even with the obsolete file present.
"${adb[@]}" shell run-as com.weathersync mkdir -p no_backup
"${adb[@]}" shell run-as com.weathersync touch no_backup/screenshot-location-wroclaw

check_location() {
    local method=$1
    shift
    local output="$RUNNER_TEMP/$method.txt"
    "${adb[@]}" shell am instrument -w -e emulatorWeatherLocation true \
        -e class "com.weathersync.DeviceWeatherLocationTest#$method" "$@" \
        com.weathersync.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$output"
    grep -Fxq 'OK (1 test)' "$output"
}

"${adb[@]}" shell cmd location set-location-enabled false
check_location reportsDisabledSystemLocation
"${adb[@]}" shell cmd location set-location-enabled true

# Send exactly one fix before launch, as with a single press of Set Location in Android Studio.
# Kraków is deliberately different from both Wrocław and the AVD's default position.
latitude=50.0647
longitude=19.9450
"${adb[@]}" emu geo fix "$longitude" "$latitude"
check_location readsAndroidLocationWithApproximatePermission -e expectedLatitude "$latitude" -e expectedLongitude "$longitude"
