# WeatherSync · Activity Planning

Wariant aplikacji na Androida z jednym ekranem. Model językowy na telefonie wybiera termin i uzasadnia propozycję na podstawie prognozy godzinowej. W tej gałęzi nie ma kont użytkowników, subskrypcji, reklam ani automatycznego generowania porad po uruchomieniu.

## Pierwsze uruchomienie

1. Zainstaluj APK z zadania `WeatherSync-planner-debug` w [GitHub Actions](https://github.com/stoxxy/WeatherSync/actions/workflows/local-ai-check.yml?query=branch%3Athesis%2Factivity-planning-only) lub skompiluj aplikację. Identyfikator `com.weathersync.planner` pozwala zachować dotychczasową instalację WeatherSync i jej dane.
2. Pobierz [gemma-4-E2B-it.litertlm](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/blob/6e5c4f1e395deb959c494953478fa5cec4b8008f/gemma-4-E2B-it.litertlm). Jest to wersja użyta w testach aplikacji: 2 588 147 712 bajtów, SHA-256 `181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c`. Wybierz na ekranie aplikacji opcję importu i wskaż ten plik. Na czas kopiowania potrzebne jest miejsce zarówno na plik źródłowy, jak i kopię prywatną. Plik nie wchodzi w skład APK.
3. Pobierz prognozę na dwa lub siedem dni. Przyznaj dostęp do przybliżonej lokalizacji. Sprawdź miejscowość, strefę czasową i datę pobrania.
4. Wpisz po polsku, na przykład „Chcę skończyć zdjęcia przed opadami śniegu”. Ważne ograniczenia liczbowe wpisz w rozwijanym formularzu. Dostępne są czas trwania, górna granica prędkości wiatru, dolna granica temperatury odczuwalnej i granice czasowe.
5. Uruchom planowanie. Model działa na procesorze telefonu. Przy dłuższym porównaniu można śledzić postęp i anulować pracę.

## Dane i ograniczenia

Prognozę dostarcza [Open-Meteo](https://open-meteo.com/). Pobranie wymaga połączenia i wysłania współrzędnych. Te same współrzędne otrzymuje Android Geocoder, który zależnie od implementacji systemowej może korzystać z sieci. Kod WeatherSync nie wysyła opisu aktywności do usługi generatywnej. Po imporcie modelu i pobraniu prognozy samo planowanie nie wywołuje repozytorium pogodowego. Używa ostatniej zapisanej lokalizacji. Po zmianie miejsca trzeba odświeżyć prognozę. Po sześciu godzinach aplikacja oznacza starsze dane. Po upływie doby lub zmianie strefy czasowej wymaga odświeżenia.

Model porównuje dostępne godziny i formułuje uzasadnienie. Aplikacja sprawdza ciągłość przedziału, jawne granice z formularza oraz zgodność wybranych identyfikatorów ze źródłem. Nagłówek wyniku zawiera pomiary z prognozy. Podany procent oznacza godzinowe prawdopodobieństwo opadów. Przy dłuższym przedziale zakres pokazuje najmniejszą i największą wartość godzinową. Ograniczenia podane wyłącznie w swobodnym tekście zależą od interpretacji modelu. Uzasadnienie może zawierać błędy.

Przy prognozie na dwa lub siedem dni model najpierw odczytuje z opisu, czy użytkownik wskazał dzień rozpoczęcia. Na tym etapie nie otrzymuje kalendarza ani pogody. Dla każdego języka obowiązuje ta sama instrukcja. W jednym wywołaniu model zwraca oznaczenie dnia, np. `Tomorrow`, nazwę dnia tygodnia, liczbę dni od dziś, datę z rokiem lub bez roku albo informację o braku wskazania dnia (`None`). Jeśli dzień jest podany, a pole czasu trwania jest puste, w tej samej odpowiedzi model klasyfikuje czas trwania. Domyślny przedział trwa godzinę. Przy dłuższej aktywności aplikacja prosi o potwierdzenie liczby godzin w formularzu.

Datę oblicza aplikacja względem lokalnego dnia wyszukiwania. Nazwa dnia tygodnia oznacza najbliższe wystąpienie z uwzględnieniem dzisiejszego dnia. Oznaczenie `Next_` wyklucza dzisiejszy dzień. Dla daty bez roku kod szuka najbliższego wystąpienia od dziś. Interpretacja zależy od modelu, szczególnie przy sformułowaniach wieloznacznych i zakresach dat. Niepoprawny format odpowiedzi i nieistniejące daty nie pozwalają na wybór godziny. Tylko `None` pozostawia wszystkie dni do porównania (`ANY`).

Aplikacja sprawdza, czy na obliczony dzień przypada początek co najmniej jednego poprawnego, jeszcze nierozpoczętego lub właśnie rozpoczynającego się przedziału prognozy. Przykładowo 48 godzin od poniedziałku o północy obejmuje poniedziałek i wtorek. Od poniedziałku o 13.00 obejmuje też część środy. Jeśli wskazany dzień wypada poza dostępnymi datami (`OUTSIDE`) lub żadna godzina nie spełnia ograniczeń, aplikacja zgłasza brak terminu. Nie przesuwa aktywności na inny dzień. Aktywność może skończyć się po północy.

Kontekst modelu ma 1024 tokeny. Aplikacja najpierw próbuje porównać wszystkie dopuszczalne terminy w jednym zapytaniu. Jeśli oszacowany tekst się nie mieści, dzieli terminy na grupy, wybiera zwycięzców grup i porównuje finalistów. To przybliżenie może pominąć najlepszą propozycję. Przy szerokim zakresie dat na słabszym urządzeniu warto ograniczyć porównanie do interesujących godzin.

## Kompilacja

Wymagane są JDK 21, Android SDK 35 oraz urządzenie z Androidem 9 lub nowszym, ARM64 albo x86_64. Konfiguracja Firebase i klucze usług generatywnych są zbędne.

```bash
bash gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest
bash gradlew :app:installDebug
bash gradlew :app:assembleRelease
```

[Procedura testowa i pomiary na urządzeniu](LOCAL_AI_VERIFICATION.md) · [Eksperyment z zakresem prognozy](PILOT.md)
