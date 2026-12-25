# WeatherSync — wpływ rozmiaru kontekstu na wybór godziny

W [zadaniach H01–H06](app/src/androidTest/assets/planner-horizon.json) planer ma wybrać godzinę o najniższej wilgotności do suszenia namiotu. Każdy z trzech opisów (angielski, polski i rosyjski) występuje z prognozą na 48 i 168 godzin. Pierwsze 48 godzin jest wspólne. W dłuższej prognozie najniższa wilgotność przypada na szósty dzień.

## Przebieg badania

[PlannerStudyTest](app/src/androidTest/java/com/weathersync/PlannerStudyTest.kt) uruchamia model [Gemma 4 E2B IT](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/blob/6e5c4f1e395deb959c494953478fa5cec4b8008f/gemma-4-E2B-it.litertlm) na CPU. Każde zadanie wykonuje po dwa razy dla każdego z trzech limitów (1024, 2048 i 4096 tokenów). Łącznie daje to 36 wyników w jednym uruchomieniu. Kolejność limitów zmienia się między emulatorami.

Limit określa zarówno wielkość kontekstu w [LiteRT-LM](app/src/main/java/com/weathersync/features/activityPlanning/local/LocalPlannerStore.kt), jak i to, ile terminów [planer](app/src/main/java/com/weathersync/utils/ai/ForecastPlanner.kt) spróbuje porównać w jednej grupie. Domyślna wartość w aplikacji wynosi 1024 tokeny.

## Wybór zestawu danych

[Skrypt](.github/scripts/test-device-location.sh) odczytuje tytuł ostatniego commitu. Znacznik `[horizon]` wybiera H01–H06. Bez niego skrypt wczytuje [42 zadania podstawowe](app/src/androidTest/assets/planner-study.json), nawet jeśli nazwa kroku w [GitHub Actions](.github/workflows/planner-study.yml) wskazuje H01–H06.

Przy ręcznym uruchamianiu testu na emulatorze ustaw `horizon=true` i przekaż identyfikator wersji w `study`, limit w `contextTokens`, kolejność trzech limitów w `contextOrder` oraz rozmiar pamięci emulatora w `avdRamMiB`. Dla każdego limitu użyj osobnego `runId` i ustaw `repeats=2`.

## Wyniki

[Seria A](https://github.com/stoxxy/WeatherSync/actions/runs/50660414191) i [seria B](https://github.com/stoxxy/WeatherSync/actions/runs/50661639683) to dwa uruchomienia z 20 grudnia. [Kolejne powtórzenie](https://github.com/stoxxy/WeatherSync/actions/runs/51645704498) ma osobne raporty. W archiwach od `context-window-study-0` do `context-window-study-5` każdy limit ma osobny plik JSONL. Wiersze z `kind=result` zawierają odpowiedź, wybrane godziny i czas obliczeń.

[Kryteria oceny](app/src/androidTest/PLANNER-STUDY.md) rozdzielają próby z namiotem i zadania podstawowe.

## Kompilacja

Wymagane są JDK 21 i Android SDK 35. Polecenie buduje oba pakiety APK i uruchamia testy jednostkowe. Test z modelem uruchamia się osobno na urządzeniu lub emulatorze.

```bash
bash gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest
```

[Instalacja planera](https://github.com/stoxxy/WeatherSync/tree/thesis/activity-planning-only#uruchomienie) · [Pomiary na telefonie](https://github.com/stoxxy/WeatherSync/blob/5119ac8aa5f223cb31d39c8471b79d576f056384/LOCAL_AI_VERIFICATION.md) · [Opis pilotażu](https://github.com/stoxxy/WeatherSync/blob/5119ac8aa5f223cb31d39c8471b79d576f056384/PILOT.md)
