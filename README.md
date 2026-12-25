# WeatherSync — zrzuty ekranu planera w testach Compose

[ActivityPlanningScreenTest](app/src/test/java/com/weathersync/features/activityPlanning/presentation/ui/ActivityPlanningScreenTest.kt) zapisuje pięć obrazów PNG. Testy korzystają z Robolectric (API 34), jasnego motywu i angielskich napisów. Stan ekranu jest ustawiany bezpośrednio, więc do wygenerowania obrazów nie potrzeba modelu ani pobranej prognozy.

## Jak odtworzyć zrzuty

W katalogu głównym projektu uruchom poniższe polecenie z JDK 21 i Android SDK 35.

```bash
GITHUB_WORKSPACE="$PWD" bash gradlew :app:testDebugUnitTest \
  --tests '*ActivityPlanningScreenTest.*CapturedForDocumentation' --rerun-tasks
```

Pliki znajdziesz w `app/build/reports/tests/`.

| Katalog | Plik | Widoczny stan |
| --- | --- | --- |
| `freshness-screens` | `freshness-stale-after-6h.png` | Ostrzeżenie o wieku prognozy. Planowanie jest dostępne. |
| `freshness-screens` | `freshness-expired-after-24h.png` | Prognoza wymaga odświeżenia. Przycisk planowania jest nieaktywny. |
| `duration-screens` | `duration-required-after-model.png` | Prośba o podanie czasu trwania zajęcia. |
| `duration-screens` | `duration-field-after-prompt.png` | Pole czasu trwania po rozwinięciu formularza. |
| `duration-screens` | `comparison-groups-1-of-11.png` | Porównywanie pierwszej z jedenastu grup godzin. |

Testy ekranu sprawdzają widoczność komunikatów i dostępność przycisków. Wpływ wieku prognozy i zmiany strefy czasowej na planowanie sprawdza osobno [ActivityPlanningViewModelTest](app/src/test/java/com/weathersync/features/activityPlanning/presentation/ActivityPlanningViewModelTest.kt).

[Instalacja planera](https://github.com/stoxxy/WeatherSync/tree/thesis/activity-planning-only#uruchomienie) · [Pomiary na telefonie](https://github.com/stoxxy/WeatherSync/blob/cb2c71411c1008e3229b43ad6eb2d6f13daca145/LOCAL_AI_VERIFICATION.md) · [Opis pilotażu](https://github.com/stoxxy/WeatherSync/blob/cb2c71411c1008e3229b43ad6eb2d6f13daca145/PILOT.md)
