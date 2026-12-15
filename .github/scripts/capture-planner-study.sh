#!/usr/bin/env bash
set -euo pipefail

suite=${1:?A or H}
shards=${2:?shard count}
shard=${3:?shard index}
[[ "$suite" == A || "$suite" == H ]]

sdk=${ANDROID_HOME:?}
image='system-images;android-35;google_apis;x86_64'
name="planner-screens-${GITHUB_RUN_ID:?}-${GITHUB_RUN_ATTEMPT:?}-${suite}-${shard}"
adb=("$sdk/platform-tools/adb" -s emulator-5580)
export ANDROID_USER_HOME="$RUNNER_TEMP/planner-screens-android-$suite-$shard"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
avd_dir="$ANDROID_AVD_HOME/$name.avd"
output="$RUNNER_TEMP/planner-screenshot-study/$suite-$shard"
mkdir -p "$ANDROID_AVD_HOME" "$output"

available_mb=$(awk '/^MemAvailable:/ { print int($2 / 1024) }' /proc/meminfo)
if (( available_mb >= 8192 )); then
    emulator_memory_mb=6144
elif (( available_mb >= 5120 )); then
    emulator_memory_mb=4096
else
    echo "Screenshot study requires at least 5120 MB of available runner memory." >&2
    exit 1
fi

if [[ ! -w /dev/kvm ]]; then
    sudo chgrp "$(id -gn)" /dev/kvm
    sudo chmod g+rw /dev/kvm
fi
"$sdk/cmdline-tools/latest/bin/sdkmanager" "$image" emulator
"$sdk/cmdline-tools/latest/bin/avdmanager" create avd --name "$name" --path "$avd_dir" \
    --device pixel --package "$image"
python3 - "$avd_dir/config.ini" <<'PY'
import pathlib, sys
path = pathlib.Path(sys.argv[1])
lines = [line for line in path.read_text().splitlines() if not line.startswith("disk.dataPartition.size=")]
path.write_text("\n".join(lines) + "\ndisk.dataPartition.size=8G\n")
PY
if [[ ! -s "$ANDROID_AVD_HOME/$name.ini" ]]; then
    printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-35\n' "$avd_dir" > "$ANDROID_AVD_HOME/$name.ini"
fi

emulator_log="$output/emulator-$suite-$shard.log"
"$sdk/emulator/emulator" -avd "$name" -port 5580 -no-window -no-audio -no-snapshot \
    -no-boot-anim -gpu swiftshader_indirect -memory "$emulator_memory_mb" >"$emulator_log" 2>&1 &
emulator_pid=$!
trap 'kill "$emulator_pid" 2>/dev/null || true' EXIT
deadline=$((SECONDS + 360))
until [[ "$("${adb[@]}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; do
    if ! kill -0 "$emulator_pid" 2>/dev/null || (( SECONDS >= deadline )); then
        tail -60 "$emulator_log" >&2
        exit 1
    fi
    sleep 2
done

"${adb[@]}" shell input keyevent KEYCODE_WAKEUP
"${adb[@]}" shell wm dismiss-keyguard
"${adb[@]}" shell cmd uimode night no
"${adb[@]}" shell wm size 1080x2400
"${adb[@]}" shell wm density 420
"${adb[@]}" shell wm size | grep -Fq 'Override size: 1080x2400'
"${adb[@]}" install -r -t app/build/outputs/apk/debug/app-debug.apk
"${adb[@]}" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
"${adb[@]}" shell run-as com.weathersync.planner mkdir -p no_backup

model="$RUNNER_TEMP/gemma-4-e2b-it-$suite-$shard.litertlm"
model_url='https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/6e5c4f1e395deb959c494953478fa5cec4b8008f/gemma-4-E2B-it.litertlm'
model_sha='181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c'
curl --fail --location --silent --show-error --retry 3 --retry-delay 5 \
    --connect-timeout 30 --max-time 600 "$model_url" --output "$model"
printf '%s  %s\n' "$model_sha" "$model" | sha256sum --check --status
[[ "$(stat -c '%s' "$model")" == 2588147712 ]]
"${adb[@]}" exec-in run-as com.weathersync.planner sh -c 'cat > no_backup/planner.litertlm' < "$model"
rm "$model"

run_id="screens-${suite,,}-${shard}"
horizon=false
[[ "$suite" == H ]] && horizon=true
instrumentation="$output/instrumentation-$suite-$shard.txt"
failed=0
timeout --signal=TERM --kill-after=20s 1500s "${adb[@]}" shell am instrument -w \
    -e study "$GITHUB_SHA" -e runId "$run_id" -e shards "$shards" -e shard "$shard" \
    -e horizon "$horizon" -e workflowRunId "$GITHUB_RUN_ID" \
    -e class 'com.weathersync.PlannerScreenshotStudyTest#replayAndCapture' \
    com.weathersync.planner.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$instrumentation" || failed=$?

while IFS= read -r file; do
    case "$file" in
        "$run_id"-*.png|screens-"$run_id".jsonl)
            "${adb[@]}" exec-out run-as com.weathersync.planner cat "no_backup/$file" > "$output/$file"
            ;;
    esac
done < <("${adb[@]}" shell run-as com.weathersync.planner ls no_backup | tr -d '\r')

python3 - "$output" "$suite" "$shards" "$shard" "$emulator_memory_mb" <<'PY'
import hashlib, json, pathlib, sys
root = pathlib.Path(sys.argv[1])
reports = list(root.glob("screens-*.jsonl"))
assert len(reports) == 1, f"expected one report, found {len(reports)}"
rows = [json.loads(line) for line in reports[0].read_text().splitlines()]
results = [row for row in rows if row.get("kind") == "result"]
expected = 7 if sys.argv[2] == "H" else 42 // int(sys.argv[3])
assert len(results) == expected, (len(results), expected)
result_files = {row["result_screenshot"] for row in results}
generating_files = {row["generating_screenshot"] for row in results if row.get("generating_screenshot")}
actual_pngs = {file.name for file in root.glob("*.png")}
assert result_files | generating_files == actual_pngs, (result_files | generating_files) ^ actual_pngs
checksums = {
    file.name: hashlib.sha256(file.read_bytes()).hexdigest()
    for file in sorted(root.glob("*.png"))
}
checksums[reports[0].name] = hashlib.sha256(reports[0].read_bytes()).hexdigest()
summary = {
    "suite": sys.argv[2], "shards": int(sys.argv[3]), "shard": int(sys.argv[4]),
    "emulator_memory_mib": int(sys.argv[5]), "report_count": len(reports),
    "scenario_count": len(results), "result_png_count": len(result_files),
    "generating_png_count": len(generating_files), "sha256": checksums,
}
summary["scenario_ids"] = [row["id"] for row in results]
(root / f"artifact-summary-{sys.argv[2]}-{sys.argv[4]}.json").write_text(
    json.dumps(summary, ensure_ascii=False, indent=2) + "\n")
print(json.dumps(summary, ensure_ascii=False))
PY

grep -Fxq 'OK (1 test)' "$instrumentation" || failed=1
exit "$failed"
