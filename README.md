# WeatherSync — galeria wyników planera

W [galerii z GitHub Actions](https://github.com/stoxxy/WeatherSync/actions/runs/51645704123) każdy scenariusz ma osobny zrzut ekranu z wynikiem albo komunikatem o błędzie. To osobna sesja z jednym wykonaniem każdego zadania. Wyniki pomiarów z 14 grudnia mogą się różnić.

## Jak znaleźć konkretny ekran

W archiwum `activity-planning-screenshot-gallery` otwórz `index.csv` i wyszukaj kod zadania w kolumnie `id`. Nazwę pliku PNG znajdziesz w `result_screenshot`. Jeżeli obliczenia trwały jeszcze podczas wykonywania zrzutu postępu, kolumna `generating_screenshot` zawiera nazwę drugiego pliku.

Galeria obejmuje 49 scenariuszy. W pliku [planner-study.json](app/src/androidTest/assets/planner-study.json) są 42 zadania podstawowe. Plik [planner-horizon.json](app/src/androidTest/assets/planner-horizon.json) zawiera sześć prób suszenia namiotu (H01–H06) i dodatkowe pytanie o powrót z biura w środę (R01).

## Jak powstaje galeria

[Test w Compose](app/src/androidTest/java/com/weathersync/PlannerScreenshotStudyTest.kt) przekazuje przygotowaną prognozę do planera. Jeśli filtr pozostawi dopuszczalne terminy, porównuje je model [Gemma 4 E2B IT](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/blob/6e5c4f1e395deb959c494953478fa5cec4b8008f/gemma-4-E2B-it.litertlm). Test wyświetla wynik bezpośrednio w `ActivityPlanningScreenContent` w jasnym motywie. Pomija ViewModel, pobieranie lokalizacji i odczyt prognozy z pamięci urządzenia.

[Konfiguracja GitHub Actions](.github/workflows/activity-planning-screenshots.yml) dzieli główny zestaw na trzy części. Czwarty emulator obsługuje przypadki H01–H06 i R01. [Skrypt uruchomieniowy](.github/scripts/capture-planner-study.sh) przygotowuje emulatory z Androidem 15 i sprawdza sumę kontrolną modelu. Po zakończeniu testów GitHub Actions zbiera pliki i tworzy indeks galerii.

## Kompilacja

Wymagane są JDK 21 i Android SDK 35. Polecenie buduje oba pakiety APK i uruchamia testy jednostkowe. Test z modelem uruchamia się osobno na urządzeniu lub emulatorze.

```bash
bash gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest
```

[Instalacja planera](https://github.com/stoxxy/WeatherSync/tree/thesis/activity-planning-only#uruchomienie) · [Pomiary na telefonie](https://github.com/stoxxy/WeatherSync/blob/8e5f51a73b5993930dffd668881e47844beea186/LOCAL_AI_VERIFICATION.md) · [Opis pilotażu](https://github.com/stoxxy/WeatherSync/blob/8e5f51a73b5993930dffd668881e47844beea186/PILOT.md)
