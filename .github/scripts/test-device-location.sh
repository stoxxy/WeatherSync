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
replay_dir="$RUNNER_TEMP/weather-native-model-replays"
available_mb=$(awk '/^MemAvailable:/ { print int($2 / 1024) }' /proc/meminfo)
if (( available_mb >= 8192 )); then
    emulator_memory_mb=6144
elif (( available_mb >= 5120 )); then
    emulator_memory_mb=4096
else
    echo "Native model replays require at least 5120 MB of available runner memory." >&2
    exit 1
fi
printf 'Android replay RAM: %s MB; available host RAM: %s MB\n' "$emulator_memory_mb" "$available_mb"
mkdir -p "$ANDROID_AVD_HOME"
mkdir -p "$replay_dir"
if [[ ! -w /dev/kvm ]]; then
    sudo chgrp "$(id -gn)" /dev/kvm
    sudo chmod g+rw /dev/kvm
fi
"$sdk/cmdline-tools/latest/bin/sdkmanager" "$image" "emulator"
"$sdk/cmdline-tools/latest/bin/avdmanager" create avd --name "$name" --path "$avd_dir" --device pixel --package "$image"
test -s "$avd_dir/config.ini"
python3 - "$avd_dir/config.ini" <<'PY'
import pathlib, sys
path = pathlib.Path(sys.argv[1])
lines = [line for line in path.read_text().splitlines() if not line.startswith("disk.dataPartition.size=")]
path.write_text("\n".join(lines) + "\ndisk.dataPartition.size=8G\n")
PY
# The emulator looks up names via .ini files, including on SDK versions where
# avdmanager and the emulator use different default directories.
if [[ ! -s "$ANDROID_AVD_HOME/$name.ini" ]]; then
    printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-35\n' "$avd_dir" > "$ANDROID_AVD_HOME/$name.ini"
fi
"$sdk/emulator/emulator" -avd "$name" -port 5580 -no-window -no-audio -no-snapshot -no-boot-anim \
    -gpu swiftshader_indirect -memory "$emulator_memory_mb" >"$emulator_log" 2>&1 &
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
"${adb[@]}" shell pm grant com.weathersync.planner android.permission.ACCESS_COARSE_LOCATION

# Inspect the actual launcher without a preinstalled model, account or stored weather.
"${adb[@]}" shell am start -W -n com.weathersync.planner/com.weathersync.MainActivity
sleep 3
"${adb[@]}" shell pidof com.weathersync.planner
"${adb[@]}" exec-out screencap -p > "$replay_dir/planner-launch.png"
"${adb[@]}" shell am force-stop com.weathersync.planner
"${adb[@]}" shell run-as com.weathersync.planner mkdir -p no_backup

check_location() {
    local method=$1
    shift
    local output="$RUNNER_TEMP/$method.txt"
    "${adb[@]}" shell am instrument -w -e emulatorWeatherLocation true \
        -e class "com.weathersync.DeviceWeatherLocationTest#$method" "$@" \
        com.weathersync.planner.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$output"
    grep -Fxq 'OK (1 test)' "$output"
}

if [[ "${1:-}" != study ]]; then
"${adb[@]}" shell cmd location set-location-enabled false
check_location reportsDisabledSystemLocation
"${adb[@]}" shell cmd location set-location-enabled true

# Send exactly one fix before launch, as with a single press of Set Location in Android Studio.
# Kraków is deliberately different from both Wrocław and the AVD's default position.
latitude=50.0647
longitude=19.9450
"${adb[@]}" emu geo fix "$longitude" "$latitude"
check_location readsAndroidLocationWithApproximatePermission -e expectedLatitude "$latitude" -e expectedLongitude "$longitude"
fi

check_model_case() {
    local model_name=$1
    local method=$2
    local flag=$3
    local output="$replay_dir/$model_name-$method.txt"
    local failed=0
    printf '\nModel: %s; case: %s\n' "$model_name" "$method" | tee "$output" || return 2
    "${adb[@]}" logcat -c || return 2
    local budget=300s
    timeout --signal=TERM --kill-after=15s "$budget" "${adb[@]}" shell am instrument -w -e "$flag" true \
        -e class "com.weathersync.LocalAIComparisonTest#$method" \
        com.weathersync.planner.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee -a "$output" || failed=$?
    # Keep model timing and memory counters, excluding other SDK logs and app data.
    "${adb[@]}" logcat -d -s WeatherSyncAI:I '*:S' | \
        grep -E 'CPU initMs=|preflightMs=|firstTokenSec=|requestMs=' | tee -a "$output" || true
    if grep -Fq 'Process crashed' "$output"; then
        # The disposable emulator contains only synthetic data. Keep native diagnostics
        # narrowly scoped to the signal, abort reason and LiteRT frames.
        "${adb[@]}" logcat -b crash -d -t 200 | grep -E 'signal [0-9]+|Abort message:|liblitert|libLiteRt|Fatal signal' | cut -c1-400 | tee -a "$output" || true
    fi
    [[ "$("${adb[@]}" get-state)" == device ]] || return 2
    # A timed-out model is an experimental failure. Other command failures indicate
    # a broken test transport or report pipeline and must fail the baseline too.
    (( failed == 0 || failed == 124 || failed == 137 )) || return 2
    (( failed == 0 )) || return 1
    grep -Fxq 'OK (1 test)' "$output"
}

replay_model() {
    local model_name=$1
    local model_url=$2
    local expected_sha=$3
    local expected_bytes=$4
    local model="$RUNNER_TEMP/weather-replay-model.litertlm"
    local intent_status=0
    local informal_status=0
    local longer_status=0
    local week_status=0
    local calendar_status=0
    local day_status=0
    local changing_status=0
    local night_status=0
    local grains_status=0
    local planner_status=0
    local split_status=0

    # These are published model exports. Model weights stay on the disposable runner.
    echo "Downloading model: $model_name"
    if ! curl --fail --location --silent --show-error --retry 3 --retry-delay 5 \
        --connect-timeout 30 --max-time 600 "$model_url" --output "$model"; then
        echo "::error title=Model download failed::$model_name"
        return 2
    fi
    local actual_sha actual_bytes
    actual_sha=$(sha256sum "$model" | awk '{print $1}') || return 2
    actual_bytes=$(stat -c '%s' "$model") || return 2
    if [[ "$actual_sha" != "$expected_sha" ]]; then
        echo "::error title=Model SHA-256 mismatch::$model_name expected $expected_sha, got $actual_sha"
        return 2
    fi
    if [[ "$actual_bytes" != "$expected_bytes" ]]; then
        echo "::error title=Model size mismatch::$model_name expected $expected_bytes bytes, got $actual_bytes"
        return 2
    fi
    printf '\nVerified model: %s; bytes: %s; SHA-256: %s; AVD RAM: %s MB\n' \
        "$model_name" "$expected_bytes" "$expected_sha" "$emulator_memory_mb" | tee "$replay_dir/$model_name-model.txt" || return 2

    "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
    # Stream into the CI app's private fixture. Avoid a second 2.6 GB copy on the AVD.
    "${adb[@]}" exec-in run-as com.weathersync.planner sh -c 'cat > no_backup/planner.litertlm' < "$model" || return 2
    local device_sha
    device_sha=$("${adb[@]}" shell run-as com.weathersync.planner sha256sum no_backup/planner.litertlm | awk '{print $1}')
    [[ "$device_sha" == "$expected_sha" ]] || return 2
    rm "$model" || return 2

    if [[ "$suite" == study ]]; then
        local horizon=false
        if [[ "$(git log -1 --format=%s)" == *"[horizon]"* ]]; then
            horizon=true
        fi
        local context_order
        local -a contexts
        case $((shard % 3)) in
            0) contexts=(1024 2048 4096); context_order='1024,2048,4096' ;;
            1) contexts=(2048 4096 1024); context_order='2048,4096,1024' ;;
            2) contexts=(4096 1024 2048); context_order='4096,1024,2048' ;;
        esac
        local study_failed=0
        local context_tokens
        for context_tokens in "${contexts[@]}"; do
            local output="$replay_dir/instrumentation-ctx${context_tokens}.txt" status=0
            local run_id="${GITHUB_SHA}-ctx${context_tokens}"
            local report="study-${run_id}-$shard.jsonl"
            "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
            "${adb[@]}" logcat -c || return 2
            "${adb[@]}" logcat -s WeatherSyncStudy:I WeatherSyncAI:I '*:S' > \
                "$replay_dir/timing-ctx${context_tokens}.txt" &
            local logging_pid=$!
            timeout --signal=TERM --kill-after=15s 1050s "${adb[@]}" shell am instrument -w \
                -e study "$GITHUB_SHA" -e runId "$run_id" -e shard "$shard" -e shards 6 \
                -e repeats 2 -e horizon "$horizon" -e contextTokens "$context_tokens" \
                -e contextOrder "$context_order" -e avdRamMiB "$emulator_memory_mb" \
                -e class 'com.weathersync.PlannerStudyTest#replay' \
                com.weathersync.planner.test/androidx.test.runner.AndroidJUnitRunner | \
                tr -d '\r' | tee "$output" || status=$?
            sleep 1
            kill "$logging_pid" || true
            wait "$logging_pid" || true
            if ! "${adb[@]}" exec-out run-as com.weathersync.planner cat "no_backup/$report" > \
                "$replay_dir/$report"; then
                study_failed=1
                continue
            fi
            if (( status != 0 )) || ! grep -Fxq 'OK (1 test)' "$output"; then
                study_failed=1
            fi
            if ! python3 - "$replay_dir/$report" "$shard" "$horizon" "$context_tokens" \
                "$context_order" "$emulator_memory_mb" <<'STUDY'
import hashlib, json, os, pathlib, sys
filename = 'planner-horizon.json' if sys.argv[3]=='true' else 'planner-study.json'
fixture = (pathlib.Path('app/src/androidTest/assets') / filename).read_bytes()
ids = [r['id'] for r in json.loads(fixture)][int(sys.argv[2])::6]
rows = [json.loads(line) for line in pathlib.Path(sys.argv[1]).read_text().splitlines()]
assert rows[0]['fixture_sha256'] == hashlib.sha256(fixture).hexdigest()
assert rows[0]['app_revision'] == os.environ['GITHUB_SHA']
assert rows[0]['context_tokens'] == int(sys.argv[4])
assert rows[0]['context_order'] == sys.argv[5]
assert rows[0]['avd_ram_mib'] == int(sys.argv[6])
for kind in ['start', 'result']:
    assert sorted((r['id'],r['repeat']) for r in rows if r['kind']==kind) == sorted((i,n) for i in ids for n in (1,2))
for r in rows:
    if r['kind']=='result':
        print(rows[0]['context_tokens'], r['id'], r['repeat'], r['status'], r['elapsed_ms'], r.get('selected_ids'))
STUDY
            then
                study_failed=1
            fi
        done
        return "$study_failed"
    fi

    check_model_case "$model_name" replayWalkingExplanationsOnCpu plannerAdviceReplay || planner_status=$?
    "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
    check_model_case "$model_name" replaySplitForecastOnCpu splitReplay || split_status=$?
    "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
    check_model_case "$model_name" replayInformalActivityOnCpu informalReplay || informal_status=$?
    "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
    check_model_case "$model_name" replayLongerActivityOnCpu longerReplay || longer_status=$?
    "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
    if [[ "$model_name" == gemma-4-e2b-it ]]; then
        check_model_case "$model_name" replayCalendarOnCpu calendarReplay || calendar_status=$?
        "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
        check_model_case "$model_name" replayDayInterpretationOnCpu dayReplay || day_status=$?
        if (( day_status == 1 )); then
            echo '::warning title=Calendar interpretation::Review the individual language and duration results.'
        fi
        "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
        check_model_case "$model_name" replayOppositeGoalsOnCpu intentReplay || intent_status=$?
        "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
        check_model_case "$model_name" replayWeekOnCpu weekReplay || week_status=$?
        "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
        check_model_case "$model_name" replayNightWalkOnCpu nightWalkReplay || night_status=$?
        if (( night_status == 1 )); then
            echo '::warning title=Night walk experiment::Inspect whether the explicit preference changed the chosen clock range.'
        fi
        "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
        check_model_case "$model_name" replaySnowGrainsOnCpu grainsReplay || grains_status=$?
        if (( grains_status == 1 )); then
            echo '::warning title=Precipitation experiment::Check if the model can select the opposite profile when requested.'
        fi
        "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
        check_model_case "$model_name" replayChangingForecastOnCpu changingReplay || changing_status=$?
        if (( changing_status == 1 )); then
            echo '::warning title=Changing forecast experiment::No verified selection. Inspect the E2B report for the 48-hour fog scenario.'
        fi
        "${adb[@]}" shell am force-stop com.weathersync.planner || return 2
    fi
    # Opt-in thesis smoke test on synthetic data. Keep negative model results
    # in the report. An interrupted or unreadable experiment fails the job.
    if [[ "$model_name" == gemma-4-e2b-it && "$(git log -1 --format=%s)" == *"[pilot-pl]"* ]]; then
        local pilot_output="$replay_dir/pilot-instrumentation.txt"
        timeout 390s "${adb[@]}" shell am instrument -w -e thesisPilot "$GITHUB_SHA" -e smokePL true \
            -e class 'com.weathersync.ThesisPilotTest#pairedCpuReplay' \
            com.weathersync.planner.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$pilot_output" || return 2
        grep -Fxq 'OK (1 test)' "$pilot_output" || return 2
        local report
        while read -r report; do
            [[ "$report" =~ ^pilot-[0-9]+(-blind)?\.jsonl$ ]] || continue
            "${adb[@]}" exec-out run-as com.weathersync.planner cat "no_backup/$report" > "$replay_dir/$report" || return 2
        done < <("${adb[@]}" shell run-as com.weathersync.planner ls no_backup | tr -d '\r')
        python3 - "$replay_dir" <<'PYTHON' || return 2
import json, pathlib, sys
root = pathlib.Path(sys.argv[1])
raw, = [f for f in root.glob("pilot-*.jsonl") if not f.name.endswith("-blind.jsonl")]
blind, = root.glob("pilot-*-blind.jsonl")
rows = [json.loads(line) for line in raw.read_text().splitlines()[1:]]
finished = [r for r in rows if r["status"] != "started"]
assert len(rows) == 16 and len(finished) == len(blind.read_text().splitlines()) == 8
for row in finished:
    print("PL pilot", row["scenario"], row["variant"], row["status"], row["end_ms"], row.get("selected_ids", "-"), row.get("all_starts_match_goal", "-"))
PYTHON
    fi
    (( day_status < 2 && calendar_status < 2 && longer_status < 2 && informal_status < 2 && grains_status < 2 && night_status < 2 && changing_status < 2 && intent_status < 2 && week_status < 2 && planner_status < 2 && split_status < 2 )) || return 2
    (( calendar_status == 0 && longer_status == 0 && informal_status == 0 && intent_status == 0 && week_status == 0 && planner_status == 0 && split_status == 0 )) || return 1
}

# Gemma 3 is a public redistribution under the Gemma terms listed in its model card.
# Gemma 4 uses the official LiteRT community export. SHA-256 pins both test fixtures.
failed=0
suite=${1:-all}
shard=${2:-0}
[[ "$suite" != study || "$shard" =~ ^[0-5]$ ]] || exit 2
[[ "$suite" == study || "$suite" == baseline || "$suite" == device || "$suite" == all ]] || exit 2
if [[ "$suite" != device && "$suite" != study ]]; then
    baseline_status=0
    replay_model gemma-3-1b-it \
        'https://huggingface.co/cuesetac/gemma-3-1b-it-litertlm/resolve/main/Gemma3-1B-IT_multi-prefill-seq_q4_ekv4096.litertlm' \
        1325ae366d31950f137c9c357b9fa89448b176d76998180c08ceaca78bba98be 584417280 || baseline_status=$?
    printf 'Observational baseline exit status: %s (0 passed, 1 generation failed, 2 infrastructure failed)\n' \
        "$baseline_status" | tee -a "$replay_dir/gemma-3-1b-it-model.txt"
    if (( baseline_status == 1 )); then
        echo '::notice title=Gemma 3 observational baseline::Generation checks failed. The negative result and model replies are preserved in the baseline report.'
    elif (( baseline_status != 0 )); then
        echo '::error title=Gemma 3 baseline infrastructure::The baseline could not be provisioned or verified. This is a CI failure.'
        failed=1
    fi
fi
if [[ "$suite" != baseline ]]; then
    recommended_status=0
    replay_model gemma-4-e2b-it \
        'https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/6e5c4f1e395deb959c494953478fa5cec4b8008f/gemma-4-E2B-it.litertlm' \
        181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c 2588147712 || recommended_status=$?
    printf 'E2B gating exit status: %s (0 passed, 1 generation failed, 2 infrastructure failed)\n' \
        "$recommended_status" | tee -a "$replay_dir/gemma-4-e2b-it-model.txt"
    if (( recommended_status != 0 )); then
        failed=1
    fi
fi
exit "$failed"
