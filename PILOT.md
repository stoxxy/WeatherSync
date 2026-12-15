# Pilotaż planowania aktywności

Test `ThesisPilotTest` zachowuje historyczne identyfikatory 17–32, aby wyniki dało się porównać z wcześniejszym protokołem. Każda para zawiera te same dane i ten sam cel w dwóch wariantach. Wariant `full` pokazuje wszystkie dopuszczalne początki przedziałów. Wariant `reduced` pozostawia co drugi dopuszczalny początek wyłącznie na potrzeby eksperymentu. Aplikacja nie stosuje tej redukcji. Kolejność wariantów jest naprzemienna.

| Scenariusz | PL | EN | RU | ES | Znaczenie |
| --- | --- | --- | --- | --- | --- |
| P1 | 17 | 18 | 19 | 20 | Zdjęcia podczas opadów śniegu |
| P2 | 21 | 22 | 23 | 24 | Koniec zdjęć przed początkiem opadów |
| P3 | 25 | 26 | 27 | 28 | Tylko jeden przedział spełnia ograniczenie wiatru przez obie godziny |
| P4 | 29 | 30 | 31 | 32 | Brak pełnego przedziału bez uruchamiania modelu |

W P1 i P2 osoba oceniająca powinna sprawdzić także opis intensywności i kolejność zdarzeń. W P3 filtr liczbowy pozostawia jeden możliwy początek. P3 i P4 nie stanowią testu rankingu. Osiem prób w jednym języku obejmuje cztery scenariusze.

## Uruchomienie

Zainstaluj oba APK debug z tej samej kompilacji i zaimportuj model. Poniższe polecenie sprawdza wszystkie cztery pary po polsku. Zamiast `-e smokePL true` można wskazać pojedynczą parę przez `-e pair 17` lub pominąć obie opcje, aby sprawdzić 16 par.

```bash
adb shell am instrument -w -e thesisPilot "$(git rev-parse HEAD)" -e smokePL true \
  -e class 'com.weathersync.ThesisPilotTest#pairedCpuReplay' \
  com.weathersync.planner.test/androidx.test.runner.AndroidJUnitRunner
adb shell run-as com.weathersync.planner ls no_backup
```

W CI dopisek `[pilot-pl]` w tytule commitu uruchamia serię polską dla E2B. W archiwum `native-model-reports` plik `pilot-*.jsonl` zawiera dane wejściowe, odpowiedzi, pomiary i statusy. Pierwszy wiersz to metadane. Kolejne wiersze z oznaczeniem `started` pozwalają zidentyfikować przerwaną próbę. Do oceny użyj końcowego wiersza każdego identyfikatora. Plik z końcówką `-blind.jsonl` zawiera losowo uporządkowane odpowiedzi bez oznaczeń wariantu. Status `accepted` oznacza przyjęcie odpowiedzi przez aplikację. Trafność i jakość uzasadnienia podlegają osobnej ocenie.
