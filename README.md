# WeatherSync — planer aktywności na Androida

WeatherSync szuka w prognozie godzinowej terminu na wybrane zajęcie. [Planer](app/src/main/java/com/weathersync/utils/ai/ForecastPlanner.kt) sprawdza warunki z formularza. Jeśli żaden termin ich nie spełnia, kończy wyszukiwanie bez wywołania modelu. Dostępne terminy porównuje lokalny model Gemma.

## Uruchomienie

Planer wymaga Androida 9 lub nowszego (ARM64 lub x86_64). Pakiet `com.weathersync.planner` można zainstalować obok pełnej wersji WeatherSync.

1. W [GitHub Actions](https://github.com/stoxxy/WeatherSync/actions?query=branch%3Athesis%2Factivity-planning-only) otwórz udany przebieg, pobierz archiwum `WeatherSync-planner-debug` i zainstaluj zawarty w nim APK. Możesz też [zbudować aplikację ze źródeł](#kompilacja).
2. Pobierz model [Gemma 4 E2B IT](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/blob/6e5c4f1e395deb959c494953478fa5cec4b8008f/gemma-4-E2B-it.litertlm). Wybierz **Importuj model** i wskaż plik `.litertlm`. Podczas importu potrzebujesz miejsca na pobrany plik i jego kopię w aplikacji.
3. Wybierz **2 dni** lub **7 dni**, zezwól na dostęp do przybliżonej lokalizacji i sprawdź miejscowość oraz strefę czasową.
4. W polu **Co planujesz?** wpisz np. „Chcę pojeździć na rowerze, najlepiej rano”. W sekcji **Czas i warunki pogodowe** ustaw czas trwania na 2 godziny i wpisz 10 w polu **Wiatr poniżej (km/h)**. Wybierz **Znajdź najlepszy termin**.

<details>
<summary>Plik modelu użyty w testach</summary>

[Skrypt testowy](.github/scripts/test-device-location.sh) sprawdza rozmiar pliku `gemma-4-E2B-it.litertlm` (2 588 147 712 bajtów) i sumę SHA-256 `181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c`.

</details>

## Jak odczytać wynik

W przykładzie z rowerem wiatr w obu godzinach musi być słabszy niż 10 km/h. Prośbę o poranek interpretuje model i może ją pominąć. Jeśli musisz wrócić do południa, ustaw **Koniec najpóźniej** na 12.00 wybranego dnia.

Gemma działa na CPU. Gdy planer szacuje, że zapytanie i odpowiedź przekroczą łącznie 1024 tokeny, dzieli terminy na grupy. Do kolejnej rundy trafiają tylko propozycje wybrane przez model, więc dobry termin może odpaść wcześniej.

Sprawdź dzień i pogodę w nagłówku propozycji. Model może pomylić datę lub błędnie porównać wartości. Zakres opadów 20–40% oznacza, że w poszczególnych godzinach prawdopodobieństwo opadów wynosi od 20 do 40%.

## Lokalizacja i praca bez sieci

Przy pobieraniu prognozy aplikacja przekazuje przybliżone współrzędne do [Open-Meteo](https://open-meteo.com/) oraz do usługi Geocoder, jeśli jest dostępna. Geocoder może korzystać z sieci, żeby ustalić nazwę miejsca. Opis zajęcia zostaje na urządzeniu.

Po imporcie modelu i pobraniu prognozy możesz planować bez internetu. Po zmianie miejscowości odśwież prognozę ręcznie. Po 6 godzinach pojawia się ostrzeżenie, a po 24 godzinach lub zmianie strefy czasowej aplikacja wymaga nowej prognozy.

## Kompilacja

Do kompilacji użyj JDK 21 i Android SDK 35. Polecenia uruchom w głównym katalogu projektu.

```bash
bash gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest
bash gradlew :app:installDebug
```

Po uruchomieniu emulatora z usługami Google Play polecenie [`bash scripts/run-emulator.sh`](scripts/run-emulator.sh) zbuduje, zainstaluje i otworzy aplikację. Wersję wydaniową zbudujesz poleceniem `bash gradlew :app:assembleRelease`.

## Testy

Testy jednostkowe sprawdzają m.in. filtrowanie godzin bez ładowania modelu. [GitHub Actions](.github/workflows/local-ai-check.yml) uruchamia też [testy z modelami](app/src/androidTest/java/com/weathersync/LocalAIComparisonTest.kt) na emulatorach z Androidem 15. Błędna odpowiedź w próbie pomocniczej nie przerywa całego zadania. Raporty znajdziesz w `native-model-reports` (Gemma 4 E2B IT) i `baseline-model-reports` (Gemma 3 1B IT).

[Badanie trafności wyboru terminu](https://github.com/stoxxy/WeatherSync/blob/9ebf2c2d069a44a00b3a5b71018d84893ec8970a/app/src/androidTest/PLANNER-STUDY.md) korzysta z osobnych danych. Zestaw [42 zadań](https://github.com/stoxxy/WeatherSync/blob/9ebf2c2d069a44a00b3a5b71018d84893ec8970a/app/src/androidTest/assets/planner-study.json) obejmuje cztery próby bez dopuszczalnego terminu. W [sześciu dodatkowych próbach](https://github.com/stoxxy/WeatherSync/blob/9ebf2c2d069a44a00b3a5b71018d84893ec8970a/app/src/androidTest/assets/planner-horizon.json) porównano prognozy na dwa i siedem dni dla tego samego zadania.

### Testy na telefonie

Włącz debugowanie USB i podłącz telefon. Zainstaluj oba pakiety poniższym poleceniem, a następnie zaimportuj model w aplikacji.

```bash
bash gradlew :app:installDebug :app:installDebugAndroidTest
```

<details>
<summary>Pomiar czasu i pamięci na telefonie</summary>

Pobierz prognozę w aplikacji. Dla zapytania „walking” test porówna dwa sposoby grupowania tych samych godzin. Wariant `adaptive` dobiera rozmiar grup jak w aplikacji, a `batches12` ogranicza pierwszą rundę do 12 terminów w grupie.

```bash
adb shell am instrument -w -e weatherBenchmark true -e repeats 3 \
  -e class 'com.weathersync.LocalAIComparisonTest#replaySavedForecast' \
  com.weathersync.planner.test/androidx.test.runner.AndroidJUnitRunner
adb exec-out run-as com.weathersync.planner cat no_backup/local-ai-comparison.csv > local-ai-comparison.csv
```

Test dopisuje kolejne wyniki do pliku CSV na urządzeniu. Czas podaje w milisekundach, a zużycie pamięci (PSS) w KiB. Pomiar co 200 ms może pominąć krótki wzrost zużycia pamięci.

</details>

<details>
<summary>Pilotaż na sztucznej prognozie</summary>

[ThesisPilotTest](app/src/androidTest/java/com/weathersync/ThesisPilotTest.kt) porównuje dwa warianty tego samego zadania. Wariant `full` uwzględnia wszystkie dopuszczalne godziny rozpoczęcia, a `reduced` co drugą. Aplikacja nie stosuje tego skrótu. Do pilotażu wystarczy zaimportowany model.

```bash
adb shell am instrument -w -e thesisPilot "$(git rev-parse HEAD)" -e smokePL true \
  -e class 'com.weathersync.ThesisPilotTest#pairedCpuReplay' \
  com.weathersync.planner.test/androidx.test.runner.AndroidJUnitRunner
adb shell run-as com.weathersync.planner ls no_backup
```

Polecenie uruchamia cztery pary po polsku (17, 21, 25 i 29). Zastąp `-e smokePL true` przez `-e pair 17`, żeby sprawdzić jedną parę, albo usuń tę opcję, żeby uruchomić wszystkie 16 par.

W pliku `pilot-<numer>.jsonl` odczytaj ostatni wpis dla każdej próby. Status `accepted` oznacza, że aplikacja przyjęła odpowiedź. Trafność terminu i jakość uzasadnienia oceń osobno. Plik `*-blind.jsonl` zawiera odpowiedzi w losowej kolejności bez nazw wariantów.

</details>
