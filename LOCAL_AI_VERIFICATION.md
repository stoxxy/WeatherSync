# Sprawdzenie planera

`bash gradlew :app:testDebugUnitTest` uruchamia testy obliczeń, magazynu danych, stanu i interfejsu. Testy JVM z kontrolowanymi odpowiedziami sprawdzają między innymi zachowanie jedynego właściwego przedziału na wszystkich 47 i 167 pozycjach startowych dla odpowiednio dwóch i siedmiu dni. Ocenę wyboru przez model trzeba przeprowadzić osobno.

## Testy Androida z prawdziwym modelem

Skrypt `.github/scripts/test-device-location.sh` tworzy na maszynie CI własny emulator Androida 15, instaluje aplikację i APK testów, sprawdza reakcję na wyłączoną lokalizację oraz pojedynczy odczyt przy przybliżonym dostępie. Następnie pobiera model testowy, sprawdza rozmiar i SHA-256 i umieszcza plik w katalogu prywatnym. Ta procedura omija systemowy wybór pliku i nie sprawdza ręcznego importu. Testy modelu używają prognoz syntetycznych.

| Metoda w LocalAIComparisonTest | Badane zachowanie |
| --- | --- |
| replayWalkingExplanationsOnCpu | Wybór między dwoma profilami pogody w 48 godzinach, zgodność nagłówka i pochodzenie tekstu |
| replaySplitForecastOnCpu | Przejście dwóch grup i finału przy identycznej pogodzie, bez oceny jakości rankingu |
| replayOppositeGoalsOnCpu | Dwa różne cele fotograficzne w tej samej lokalizacji i tych samych dziewięciu godzinach |
| replayWeekOnCpu | Znalezienie jedynego pogodnego okresu na siódmy dzień przy trzech powtarzających się profilach |
| replayCalendarOnCpu | Dwa zapytania o powrót z biura różnią się tylko dniem tygodnia. W poniedziałek 14 grudnia 2026 r. o 12:23 „this wednesday” oznacza 16 grudnia, a „this friday” oznacza 18 grudnia. W obu przypadkach prognoza na niedzielę 20 grudnia jest korzystniejsza. |
| replayInformalActivityOnCpu | Potoczny opis z literówką i skrótem, bez podanego czasu trwania. Model porównuje kilka grup w prognozie obejmującej 48 różnych godzin. Test sprawdza uzyskanie odpowiedzi zgodnej z wierszem źródłowym, bez oceny optymalności. |
| replayLongerActivityOnCpu | Ta sama prognoza i wyraźna prośba o dwugodzinny spacer w samym opisie. Aplikacja powinna poprosić o potwierdzenie czasu trwania przed porównaniem pełnych przedziałów. |

Dla obu modeli wykonujemy próby spaceru, podziału prognozy, potocznego opisu i dłuższej aktywności. Próby przeciwnych celów, prognozy tygodniowej i wyboru daty dotyczą tylko E2B. Wariant 1B jest punktem odniesienia. Zielone zadanie pomiarowe 1B może zawierać negatywny wynik generowania. Należy odczytać status i treść odpowiedzi z raportu. Wynik `replayWeekOnCpu` dotyczy prognozy o małej liczbie profili. Nie wyznacza czasu działania dla 168 różnych wierszy.

W próbie `replayCalendarOnCpu` aplikacja otrzymuje 168 różnych prognoz godzinowych od poniedziałku o 13:00. Pola ograniczeń czasowych pozostają puste. Dla każdego zapytania test wymaga jednego rozpoznania daty przed porównaniem od jednej do czterech grup. Sprawdza datę, godzinę i parametry pogody w nagłówku względem oryginalnego wiersza. Nie ocenia, czy wybrana godzina odpowiada porze zakończenia pracy.

Próba dodatkowa `replayDayInterpretationOnCpu` sprawdza samo rozpoznawanie dnia przed podaniem pogody. Zawiera opis bez daty, „tomorrow”, środę po polsku i rosyjsku oraz środę z dwugodzinnym spacerem. Dla prognozy na 14 i 15 grudnia 2026 r. oraz jednej godziny wpisanej w formularzu sprawdzamy też rozpoznanie słowa „dziś” z C05 i odpowiedź `OUTSIDE` na prośbę o środę. Te dwie próby dotyczą wyłącznie kalendarza. Raport zachowuje wszystkie odpowiedzi, także w razie błędu. Próba generuje ostrzeżenie w CI. Nie zastępuje obowiązkowego testu dwóch dat z pełną prognozą.

Dodatkowe porównanie `CalendarComparisonTest.compareDaysOnCpu` uruchamia się dla Gemmy 4 E2B IT, gdy tytuł commitu zawiera `[calendar-study]`. Plik `app/src/androidTest/assets/calendar-evaluation.tsv` (SHA-256 `a0c9757a43450d5381b7a26cc60cc74a39271667a1aa5b106d7ee5bb421fc8c8`) zawiera 30 opisów w sześciu językach. Każdy wiersz podaje identyfikator, język, dzień wyszukiwania, liczbę kolejnych dat z uwzględnieniem dzisiejszej, kategorię, oczekiwany wynik i opis. Liczba dat opisuje zakres próby kalendarzowej, bez pobierania pogody. Czas trwania uznajemy za ustawiony w formularzu.

Dla każdego opisu z tego zbioru (wiersze `CALPAIR`) test porównuje protokół z commitu `2af7af52` z bieżącym. Oba warianty korzystają z tego samego silnika i osobnych rozmów. Kolejność zmienia się po każdym opisie. Model nie otrzymuje etykiety języka, kategorii ani oczekiwanego wyniku. Plik `calendar-comparison.txt` w artefakcie `native-model-reports` zawiera surowe odpowiedzi, decyzje i czasy w milisekundach. Ocenie podlega dokładna zgodność daty, `ANY` albo `OUTSIDE`. Błędne odpowiedzi pozostają w mianowniku. Zaliczenie testu oznacza kompletność pomiaru. Próba nie ocenia rankingu pogody ani jakości obsługi całego języka.

Po zakończeniu porównania test powtarza wyłącznie bieżącą wersję na 30 wcześniejszych opisach z `calendar-cases.tsv` (wiersze `CALCHECK`). Ten zbiór posłużył do wykrycia problemu z rozróżnianiem braku daty i odpowiedzi niejednoznacznej. Jego wyniki podajemy osobno.

Eksperyment `replayNightWalkOnCpu` powtarza próbę spaceru, zmieniając wyłącznie zapytanie z „walking” na „walking at night”. Oczekiwany jest ten sam łagodniejszy profil, tym razem poza godzinami 07–20. Skrypt zgłasza ostrzeżenie w przypadku nietrafnego wyboru w dodatkowej próbie nocnej.

Próba kontrolna `replaySnowGrainsOnCpu` korzysta z tych samych 48 godzin. Polecenie dotyczy fotografowania śniegu ziarnistego w dzień. Powinien zostać wybrany drugi profil z wyższym prawdopodobieństwem opadów. Błędny wybór generuje ostrzeżenie. Dla powtarzających się profili etykiety `lowest`, `intermediate` i `highest` opisują wyłącznie położenie względem minimum i maksimum prawdopodobieństwa opadów w danej porze. Jeżeli wartości są równe, etykiety te są pomijane.

Dodatkowy eksperyment `replayChangingForecastOnCpu` sprawdza wybór pory na zdjęcia we mgle. Każdy z 48 wierszy różni się od pozostałych. Mgła występuje tylko przez trzy godziny drugiego dnia. W raporcie E2B widać wybory pośrednie oraz odpowiedź końcową. Błędna rekomendacja w tym eksperymencie generuje ostrzeżenie i pozostaje w raporcie. Dla E2B wymagamy zaliczenia wszystkich siedmiu testów z tabeli.

## Pomiar na telefonie

Zainstaluj oba pakiety z tej samej kompilacji, zaimportuj model w aplikacji i pobierz prognozę. Przed serią pomiarów zanotuj wersję systemu, stan termiczny telefonu oraz dostępny RAM.

```bash
bash gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w -e weatherBenchmark true -e repeats 3 \
  -e class 'com.weathersync.LocalAIComparisonTest#replaySavedForecast' \
  com.weathersync.planner.test/androidx.test.runner.AndroidJUnitRunner
adb exec-out run-as com.weathersync.planner cat no_backup/local-ai-comparison.csv > local-ai-comparison.csv
```

Test przywraca czas pobrania, aby kolejne próby korzystały z tych samych godzin. Porównuje adaptacyjny podział używany przez aplikację z historycznym wariantem benchmarkowym, który ogranicza grupę do 12 propozycji. Wariant benchmarkowy nie jest dostępny w zwykłej kompilacji aplikacji. Plik CSV zawiera identyfikator modelu, czas, próbkowaną pamięć PSS i status każdej próby. Próbkowanie co 200 ms może przeoczyć szczyt użycia pamięci. Raport nie zawiera współrzędnych ani tekstu zapytania. Nie publikuj plików urządzenia bez ich wcześniejszego sprawdzenia.

Weryfikację ręczną przeprowadź także po odłączeniu sieci. Sprawdź widoczność lokalizacji, anulowanie generowania i usunięcie poprzedniej odpowiedzi po zmianie zapytania. Dla każdej rekomendacji oceń oddzielnie termin, zgodność każdego twierdzenia z danymi i poprawność językową.

## Zgodność wyboru z prognozą

Model wybiera klucz w pojedynczej odpowiedzi JSON. Gdy dzień jest ustalony, możliwe początki mają jawne powiązanie lokalnej godziny z identyfikatorem źródłowym. W takim przypadku poza osią zdarzeń do wyboru wystarcza sama godzina, bo przy zmianie czasu odrzucono wiersze z niejednoznacznym początkiem lub końcem. W krótkiej osi czasu klucz łączy zjawisko, relację czasową i godzinę. Po ustaleniu daty zaczyna się od godziny, w pozostałych przypadkach od zjawiska. Każda kombinacja pochodzi z bieżącej prognozy. Zmiana pogody tuż za granicą dozwolonego terminu może stanowić kontekst, lecz nie daje prawa do rozpoczęcia aktywności po terminie. W dłuższej tabeli klucz podaje warunek na początku, prawdopodobieństwo opadów, temperaturę, godzinę i indeks w prognozie. Kiedy wśród propozycji występują różne pory dnia, klucz rozróżnia godziny rozpoczęcia od 07 do 20 czasu lokalnego i pozostałe godziny. Jest to zakres zegarowy, bez oceny nasłonecznienia. Jeśli ten sam profil występuje w obu porach, krótka tabela może pokazać oba prefiksy obok pomiarów. Wtedy model wybiera najpierw porę, a następnie prawdopodobieństwo opadów, warunek i konkretny termin w jednym kluczu. Model nadal może wskazać dowolną godzinę z tabeli. Czas trwania i dopuszczalność sprawdzane są dla całego przedziału. Powiązanie klucza z rzeczywistym wierszem nie gwarantuje, że model dobrze zrozumiał intencję lub że każde słowo uzasadnienia jest poprawne.
