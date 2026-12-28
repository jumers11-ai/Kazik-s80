# Kazik Diag Volvo

Aplikacja Android do diagnostyki Volvo S80 II D5 AWD (2008, platforma P3) przez adapter
ELM327 Bluetooth.

Autor: **Kazik** · kontakt: huminiakk@gmail.com

## Pobranie APK

Pobierz **[Kazik-Diag-Volvo.apk](https://github.com/jumers11-ai/Kazik-s80/releases/latest/download/Kazik-Diag-Volvo.apk)** (zawsze najnowsza wersja, bez logowania) i otwórz na telefonie.
Wszystkie wersje są w zakładce **[Releases](https://github.com/jumers11-ai/Kazik-s80/releases)**.
3. Rozpakuj ZIP i zainstaluj `Kazik-Diag-Volvo.apk` na telefonie (Android 7.0 lub nowszy).

Nowe wydanie powstaje samo, gdy na `main` trafi nowy `versionName`. Opis pochodzi z `RELEASE_NOTES.md`.

Od wersji 1.9 każdy APK ma ten sam podpis, więc nowszą wersję instaluje się na starszą bez utraty
danych. Wersję 1.8 i starsze trzeba raz odinstalować. Klucz `signing/kazik.p12` jest zaszyfrowany,
a hasło do niego jest w sekrecie `KEY_PASSWORD`.

## Funkcje

- **Live:** ponad 50 parametrów SAE J1979 i wyliczane doładowanie. Wybierasz, które widać (także zestawy: turbo,
  DPF i EGR, paliwo, temperatury), i nagrywasz je do CSV. Nagranie można przeanalizować w aplikacji.
- **Dane Volvo:** masa sadzy DPF, temperatury spalin, doładowanie i ciśnienie zadane, skrzynia,
  akumulator, hamulce, klimatyzacja. Dane silnika są włączane tylko po zgodności z OBD. Do tego wyszukiwanie zmieniających się DID i własne parametry ze wzorem.
- **Moduły:** skan znanych modułów i pełny skan adresów, identyfikacja, kody każdego modułu,
  odczyt i przeszukiwanie DID.
- **Kody:** zapisane i oczekujące kody OBD, kody modułów (UDS), stop-klatka, kasowanie.
- **Raport zdrowia i konfiguracja auta:** wypalania DPF, kody wtryskiwaczy, przebieg, dane z CEM.
- **Serwis:** kodowanie DID z kopią zapasową i odczytem kontrolnym, zrzuty konfiguracji i ich
  porównanie, restart modułu, test akumulatora, instrukcje resetu serwisu i wymiany tylnych klocków.
- **Adaptacje i procedury serwisowe:** uruchamianie UDS 0x31. Kody trzeba wpisać samemu.
- **Konsola:** własne żądania UDS/OBD i komendy AT. Wszystko poza odczytem wymaga potwierdzenia.
- **Menu:** VIN, testy gotowości, napięcie, MS-CAN, udostępnianie raportu.
- **Symulacja (bez auta i adaptera):** na liście adapterów są trzy warianty: OBDLink MX+,
  ELM327 z przełącznikiem HS/MS i zwykły ELM327.

## Czego nie ma

- **Gotowych kodów Volvo** dla kodowania, adaptacji i wypalania DPF. Nie są publiczne. Szablony
  są w aplikacji, ale działają dopiero po wpisaniu kodu z pewnego źródła.
- **Programowania pamięci, kodów PIN i immobilizera.** Moduły chronione kodem Volvo odrzucą zapis.
- **Zapisu do poduszek, hamulców i kierownicy** oraz zmiany VIN: zablokowane celowo.

## Zanim użyjesz w aucie

Aplikacja była sprawdzona tylko na symulatorze. Na innych autach P3 potwierdzono adresy ECM, TCM, CEM i BCM. Pozostałe pochodzą
od społeczności i mają oznaczenie „ADRES NIEPEWNY”. Zacznij od odczytów, na postoju.

- Adapter: ELM327 z klasycznym Bluetooth, sparowany wcześniej w ustawieniach telefonu
  (PIN zwykle 1234 lub 0000). Adaptery tylko BLE i Wi-Fi nie są obsługiwane.

## MS-CAN: klimatyzacja, drzwi, multimedia

Te moduły są na osobnej magistrali (piny 3 i 11, 125 kbit/s). Zwykły ELM327 ma podłączone
tylko piny 6 i 14, więc żadna aplikacja ich przez niego nie odczyta. Potrzebny jest:

- **OBDLink MX+** albo **Vgate vLinker MC/MC+, FD/FD+ lub MS** (Bluetooth): aplikacja sama wybiera magistralę dla każdego modułu, albo
- **ELM327 z przełącznikiem HS/MS** i klasycznym Bluetooth: przełączasz ręcznie.

To, co potrafi Twój adapter, pokaże **⋮ → Informacje o adapterze**. Przy automatycznym wystarczy **Moduły → Skanuj**. Z ręcznym przełącznikiem najpierw wybierz
**⋮ → Przełącz na MS-CAN**.
Aplikacja najpierw tylko nasłuchuje. Jeśli nie usłyszy poprawnego ruchu, niczego nie nada.

## Licencje

Dane i część rozwiązań pochodzą z OpenVolvoDiag (MIT), a analiza przejazdu i zrzuty są wzorowane
na VolvoDiagToolkit (MIT). Identyfikatory P3 pochodzą z volvo-v60-can (MIT).
Zobacz `THIRD_PARTY_LICENSES.md`.
Projekt nieoficjalny, niezwiązany z Volvo Cars. Nazwa i logo Volvo należą do ich właściciela.
