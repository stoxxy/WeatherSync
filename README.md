# WeatherSync — powtórzenie badania wyboru terminu

[Zestaw podstawowy](app/src/androidTest/assets/planner-study.json) zawiera 42 zadania z prognozami przygotowanymi dla Wrocławia. W [teście](app/src/androidTest/java/com/weathersync/PlannerStudyTest.kt) początek wyszukiwania przypada na 14 grudnia 2026 r. o północy. Model [Gemma 4 E2B IT](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/blob/6e5c4f1e395deb959c494953478fa5cec4b8008f/gemma-4-E2B-it.litertlm) pracuje na CPU z limitem 1024 tokenów.

| Zadania | Co sprawdza test |
| --- | --- |
| W01–W12 | Czy po zamianie dwóch wartości w prognozie model zmienia wybór godziny. |
| C01–C12 | Czy model rozpoznaje dzień lub godzinę przy stałej pogodzie. |
| L01–L08 | Czy wybrany termin spełnia ograniczenia formularza i dodatkową prośbę z opisu. |
| L09–L12 | Czy planer kończy wyszukiwanie bez wywołania modelu, gdy żaden termin nie spełnia warunków. |
| N01–N06 | Czy model uwzględnia warunki podane wyłącznie w opisie zajęcia. |

Cztery próby L09–L12 służą do kontroli filtra. Zgodnie z [protokołem](app/src/androidTest/PLANNER-STUDY.md) trafność wyboru terminu ocenia się w pozostałych 38 zadaniach.

## Jak odczytać wyniki

[GitHub Actions](.github/workflows/planner-study.yml) dzieli zestaw między sześć emulatorów z Androidem 15. Każdy wykonuje te same siedem zadań dwa razy. [Skrypt](.github/scripts/test-device-location.sh) sprawdza kompletność raportów. Trafność wyboru ocenia się osobno.

W [uruchomieniu dla tej wersji](https://github.com/stoxxy/WeatherSync/actions/runs/51645704051) pliki JSONL znajdują się w archiwach od `study-0` do `study-5`. Odszukaj wiersz z `kind=result`, kodem zadania w `id` i numerem przebiegu w `repeat`. Pole `selected_ids` wskazuje wybrane godziny, a `selected_hours` podaje czas trwania. Wartości oczekiwane znajdziesz w pliku z zadaniami.

Wyniki można porównać z [pierwszą serią](https://github.com/stoxxy/WeatherSync/actions/runs/49350351585) i [powtórzeniem z 15 grudnia](https://github.com/stoxxy/WeatherSync/actions/runs/49589503076).

## Kompilacja

Wymagane są JDK 21 i Android SDK 35. Polecenie buduje oba pakiety APK i uruchamia testy jednostkowe. Test z modelem uruchamia się osobno na urządzeniu lub emulatorze.

```bash
bash gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest
```

[Instalacja planera](https://github.com/stoxxy/WeatherSync/tree/thesis/activity-planning-only#uruchomienie) · [Pomiary na telefonie](https://github.com/stoxxy/WeatherSync/blob/0c94859a3f0f59a4c601725911cd00a1191395e2/LOCAL_AI_VERIFICATION.md) · [Opis pilotażu](https://github.com/stoxxy/WeatherSync/blob/0c94859a3f0f59a4c601725911cd00a1191395e2/PILOT.md)
