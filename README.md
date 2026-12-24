# WeatherSync — planer aktywności

WeatherSync pomaga wybrać porę na spacer, przejażdżkę rowerem czy zdjęcia w plenerze. Aplikacja sprawdza prognozę godzina po godzinie i odrzuca terminy, które nie spełniają warunków z formularza. Model Gemma porównuje pozostałe terminy na telefonie i uzasadnia swój wybór.

Planer ma własny identyfikator pakietu (`com.weathersync.planner`), więc możesz go zainstalować obok pełnej wersji WeatherSync.

## Pierwsze uruchomienie

Potrzebujesz urządzenia z Androidem 9 lub nowszym (ARM64 lub x86_64). Model działa na CPU. Podczas importu na urządzeniu muszą się zmieścić pobrany plik i jego kopia w katalogu aplikacji.

1. Pobierz `WeatherSync-planner-debug` z [GitHub Actions](https://github.com/stoxxy/WeatherSync/actions?query=branch%3Athesis%2Factivity-planning-only) i zainstaluj plik APK z archiwum albo [zbuduj aplikację ze źródeł](#kompilacja).
2. Pobierz [model Gemma 4 E2B IT w formacie LiteRT-LM](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/blob/6e5c4f1e395deb959c494953478fa5cec4b8008f/gemma-4-E2B-it.litertlm). W aplikacji wybierz **Importuj model** i wskaż plik `.litertlm`.
3. Wybierz **2 dni** lub **7 dni** i zezwól na dostęp do przybliżonej lokalizacji. Sprawdź miejscowość i strefę czasową. Jeśli dziś jest poniedziałek, a wyjazd planujesz na piątek, pobierz prognozę na siedem dni.
4. W polu **Co planujesz?** wpisz np. „Chcę pojeździć na rowerze, najlepiej rano”. Rozwiń **Czas i warunki pogodowe**. Wpisz 2 w polu czasu trwania i 10 w polu **Wiatr poniżej (km/h)**.
5. Wybierz **Znajdź najlepszy termin**. W obu godzinach prędkość wiatru musi być niższa niż 10 km/h. Sprawdź, czy model uwzględnił też prośbę o poranek.

<details>
<summary>Rozmiar i suma kontrolna modelu użytego w testach</summary>

Plik `gemma-4-E2B-it.litertlm` ma 2 588 147 712 bajtów. Suma SHA-256 używana w [skrypcie testowym](.github/scripts/test-device-location.sh) to `181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c`.

</details>

## Jak działa planer

- **Termin.** W formularzu możesz też podać próg temperatury odczuwalnej, najwcześniejszy początek i najpóźniejszy koniec. Jeśli po sprawdzeniu warunków nie zostaje żaden termin, planer kończy wyszukiwanie bez uruchamiania modelu.
- **Uzasadnienie.** Model może pomylić dzień albo źle porównać wartości. Sprawdź dane w nagłówku propozycji. Jeśli przy opadach widzisz np. 20–40%, są to najmniejsze i największe prawdopodobieństwa opadów w poszczególnych godzinach.
- **Zakres porównania.** Jeśli terminy nie mieszczą się w kontekście modelu (1024 tokeny), planer porównuje je w grupach. Do kolejnej rundy przechodzą tylko wybrane propozycje. Najlepszy termin może odpaść wcześniej.

## Lokalizacja i praca bez sieci

Podczas odświeżania prognozy aplikacja wysyła przybliżone współrzędne do [Open-Meteo](https://open-meteo.com/). Jeśli Android udostępnia usługę Geocoder, aplikacja przekazuje jej te same współrzędne, żeby ustalić nazwę miejsca. Geocoder może korzystać z sieci. Opis zajęcia pozostaje na urządzeniu.

Po imporcie modelu i pobraniu prognozy możesz planować bez internetu. Po zmianie miejscowości odśwież prognozę ręcznie. Po sześciu godzinach aplikacja ostrzega o wieku danych, a po 24 godzinach lub zmianie strefy czasowej wymaga odświeżenia.

## Kompilacja

Do kompilacji użyj JDK 21 i Android SDK 35. Polecenia uruchom w głównym katalogu projektu.

```bash
bash gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest
bash gradlew :app:installDebug
```

Wersję wydaniową zbudujesz poleceniem `bash gradlew :app:assembleRelease`.

## Testy

Testy jednostkowe sprawdzają m.in. filtrowanie godzin bez ładowania modelu. [Skrypt GitHub Actions](.github/workflows/local-ai-check.yml) uruchamia także [testy z modelami](app/src/androidTest/java/com/weathersync/LocalAIComparisonTest.kt). Korzystają one z przygotowanych prognoz i emulatorów z Androidem 15.

Sprawdź raporty nawet po udanym uruchomieniu. Błędna odpowiedź w próbie pomocniczej nie przerywa całego zadania. Wyniki dla modelu Gemma 4 E2B IT znajdziesz w `native-model-reports`, a dla modelu Gemma 3 1B IT w `baseline-model-reports`.

Do prób na urządzeniu potrzebujesz `adb`. Podłącz telefon z włączonym debugowaniem USB, zainstaluj oba pakiety i zaimportuj model w aplikacji.

```bash
bash gradlew :app:installDebug :app:installDebugAndroidTest
```

<details>
<summary>Pomiar czasu i pamięci na telefonie</summary>

Pobierz prognozę w aplikacji. Test powtarza zapytanie „walking” dla tych samych godzin. W każdym powtórzeniu porównuje podział na grupy stosowany w aplikacji z podziałem na grupy po najwyżej 12 terminów.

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

W pliku `pilot-*.jsonl` sprawdź ostatni wpis dla każdej odpowiedzi. Status `accepted` oznacza, że aplikacja przyjęła odpowiedź. Trafność terminu i jakość uzasadnienia oceń osobno. Plik `*-blind.jsonl` zawiera odpowiedzi w losowej kolejności bez nazw wariantów.

</details>
