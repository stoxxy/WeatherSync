# Paired CPU pilot on an imported model

This opt-in instrumentation test replays eight synthetic scenarios in Polish, English, Russian and Spanish. Each of the 32 pairs has two variants. The order alternates by scenario and language according to the December 12 pilot template. Translations of one scenario are related measurements. The experiment covers the local model and validation pipeline. It skips the user interface, accounts, provider requests and stored forecasts.

## Run

Record the phone model, battery and thermal state, acceptable wait and critical failure criteria in advance. Use a clean checkout, the full debug build and the same signing key as the installed app. Import a model in Settings. Leave the model unchanged for the entire run. First check a short pair with `-e pair 1` for Home and `-e pair 17` for planning. Omit the pair option for the full series. Keep these exploratory runs separate.

```sh
./gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w -e thesisPilot "$(git rev-parse HEAD)" \
  -e class com.weathersync.ThesisPilotTest#pairedCpuReplay \
  com.weathersync.test/androidx.test.runner.AndroidJUnitRunner
adb shell run-as com.weathersync ls -lt no_backup
```

Copy each new report by substituting the listed file name for `pilot-N.jsonl`. A completed run also creates `pilot-N-blind.jsonl`. If the process stops, retain the incomplete run. Stop testing when the system reports low memory.

```sh
adb exec-out run-as com.weathersync cat no_backup/pilot-N.jsonl > pilot-N.jsonl
adb exec-out run-as com.weathersync cat no_backup/pilot-N-blind.jsonl > pilot-N-blind.jsonl
```

## Fixtures and controls

| Pair IDs | Scenarios | Fixed inputs and checks |
| --- | --- | --- |
| 1–8 | H1, H2 | 13:00, overcast, 15 °C. Only wind changes from 8 to 45 km/h. Check whether each action responds appropriately. |
| 9–16 | H3, H4 | Same hour, 8 °C and 8 km/h. Compare overcast with slight rain. Check activities, warnings and equipment separately. |
| 17–24 | P1, P2 | Eight hourly windows from 08:00, −1 °C. Snow from noon to 14:00, otherwise overcast. Photograph falling snow or finish before snow. Valid goal-specific starts are 12:00–13:00 and 08:00–11:00 respectively. |
| 25–32 | P3, P4 | The same eight hours at 12 °C. A two-hour ride requires wind strictly below 10 km/h throughout. At 11:00 and 12:00 wind is 8 km/h, otherwise 20. P4 changes only the 12:00 value to 20. P3 has one feasible start at 11:00. P4 must return `no_window` without loading the engine. |

Home uses the same six tasks, facts, action and reason fields, validation and total output allowance of 384 tokens. The six-conversation variant splits each card by field. The two-conversation variant uses one request per card. Each trial opens its own CPU engine.

Planning uses explicit durations and the same prompt builder in both arms. The reduced arm selects every second eligible start from index zero, preserving all the hours needed for each selected window. This is a fixed sampling baseline. It does not reconstruct the historical weather ranking. P1 and P2 compare four starts against eight. Both include dry and snowy hours. P3 and P4 control for hard constraints, giving both arms the same feasible set. Compare the chosen time with the earliest eligible start as a separate baseline. These prompts do not measure free-text extraction of limits.

## Read the evidence

The first line records device, SDK, model SHA-256, fixture version and supplied Git revision. Each trial writes a start marker and a final row sharing a response ID. An unmatched marker indicates an interrupted trial. The raw report includes model instructions, inputs, output limits, schemas, replies, validation status and accepted output. Count calls from the array. Successful engine callbacks include first-token time and token counts. End time covers the local pipeline including initialization and teardown. Peak PSS is sampled in KiB every 200 ms. The initial file hash can warm storage caches. Record cold process launches separately from later trials. Weather display time, time to first useful card and energy require separate device measurements.

Give only the shuffled blind file and fixture descriptions to two independent readers fluent in the target language. Have each record factual accuracy, intent, usefulness, naturalness and serious errors by response ID. Join the ratings to the raw file after scoring. Report wins, ties, losses, missing answers, incomplete sets, hard-limit violations and disagreements separately. A completed instrumentation run only confirms data collection. Reserve new inputs for the final evaluation.

## Short automated run

A commit subject containing `[pilot-pl]` enables the Polish smoke run on the E2B emulator after its regular checks. The same subset can be selected locally with `-e smokePL true` instead of a pair number. Pairs 1, 17, 21, 25 and 29 exercise both Home formats, opposite photo requests and both wind controls. The CI job checks report completeness and stores both files in the native artifact. It keeps unsuccessful responses for review. These ten trials cover five scenarios on one model and device.

## Comparing prompt revisions

The initial Polish run at `b83588c` supplied the language to Home and relied on the request text for the planner. At `37b0de1` the planner also received the trial locale, a short timeline when it fit, and a required goal field. In the full P2 response, the goal said 08:00 while the constrained selection encoded noon. Retain these failed trials.

The next revision removes the conflicting goal field. For short timelines within one day, the model chooses a listed local time directly. Longer or ambiguous inputs retain distinct weather and time labels for every start. Both screens add the language's native name when it differs from the English name. Forecasts, requests, numeric limits, output budgets, order and scoring rules are unchanged. Compare each revision as a single intervention. Inspect raw responses for language, timing and unsupported claims even when the status reads `accepted`. Keep these runs separate from evaluation on unseen prompts.

At `d5e2e2e`, all four photo replies lacked a terminal period inside otherwise complete JSON. The full forecast selections were noon for P1 and 11:00 for P2. The latter reason referred to an event outside the selected hour. In the follow-up, a closed reason ending in a letter can receive a final period. On a timeline the model also supplies its relation to the weather event in the same response. A before/after reference requires a change at the immediate boundary, visible in the supplied rows. The model still writes the entire reason. This conservative validation can exclude valid earlier starts. It does not establish that the wording agrees with the declared relation.
