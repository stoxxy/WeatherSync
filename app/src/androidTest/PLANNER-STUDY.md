# Activity Planning evaluation protocol

Production source from 904f2541942f6f98aa7916f1a32497353d81a793. Keep the form, prompts, grouping, safety checks and default CPU inference unchanged. The on-device Android test uses synthetic normalized hours with a fixed local clock, 2026-12-14 00:00. Locale follows the request. The stored reference fields are for offline scoring only.

Run 42 cases in order, sharded by index modulo six, twice on the same six Android 35 emulators. Report the first pass separately and the second as a repeatability check. No extra attempts to improve scores. Flag any transport failure, retain partial output and identify reruns. This is a fixed diagnostic set, not a random sample. Do not rank languages or devices from these results.

- W01–12. Six pairs. Keep the request and form identical and swap the weather values. Both answers must follow the unique optimum for a pair to pass.
- C01–12. Constant weather. Only date and specified times matter. Three items allow any start on the right day.
- L01–08. Check every allowed start against the form and separately check the additional preference in the text.
- L09–12. No valid window. Require no_window without a calendar or inference trace. Exclude from model quality metrics.
- N01–06. One-hour task in free text with an empty form.

For the other 38 cases, a start match requires an accepted result, at least one selection, all displayed starts in the reference set, and the requested duration for every selection. Missing replies count as failures. Score calendar separately (exact day or ANY). Joint success requires both. An arbitrary date that happens to leave a correct hour fails calendar. Separately inspect the displayed reasons for factual contradictions, unsupported claims and language. Never count an automatically accepted explanation as validated prose.

Compare status, calendar, selected IDs, durations and verbatim text across repeats. Summarize elapsed plan call time for all 38 attempts and for accepted replies separately. Report peak sampled process PSS as sampled, not total device usage. No network request, model import, UI rendering, or post-run reconstruction in this timing. Do not infer phone performance or energy use. Green CI denotes completion of recording, not quality.

## Supplemental horizon check

The core suite has six week-long cases with all 168 starts available before reading the day. In those six the weather is constant and a specific date is requested. This cannot demonstrate choice across a varied week. A separate set H01–06 asks for the driest hour by relative humidity, in three languages, with no explicit dates and no form fields. For each translation the two-day input is the exact prefix of the seven-day input. Hourly values are synthetic. The longer series contains a new unique minimum on day six. The rule for success, repetition and timing is the same as above. Count this one translated task separately. Inspect which IDs reach each stage. Do not combine with the other 38 tasks to estimate a general success rate.

Opt in with -e horizon true or a CI push whose subject includes [horizon]. The default Android test uses the original 42 cases.
