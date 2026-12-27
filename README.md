# Kazik Diag Volvo

Aplikacja Android do diagnostyki Volvo S80 II D5 AWD (2008, platforma P3) przez adapter
ELM327 Bluetooth.

Autor: **Kazik** · kontakt: huminiakk@gmail.com

## Pobranie APK

1. Otwórz zakładkę **Actions**, a w niej ostatni zielony przebieg **Build APK**.
2. Na dole pobierz artefakt **Kazik-Diag-Volvo** (wymaga zalogowania do GitHuba).
3. Rozpakuj ZIP i zainstaluj `Kazik-Diag-Volvo.apk` na telefonie (Android 7.0 lub nowszy).

Wypchnięcie tagu `v*` (np. `v1.0`) tworzy wydanie w zakładce **Releases** z plikiem APK.

To wersja debug, a każdy przebieg podpisuje ją innym kluczem. Przed instalacją nowszej
wersji trzeba odinstalować poprzednią.

## Funkcje

- **Live:** ponad 40 PID-ów SAE J1979 i wyliczane doładowanie. Widać tylko te, które obsługuje auto.
- **Moduły:** skan znanych modułów i pełny skan adresów, identyfikacja, kody każdego modułu,
  odczyt i przeszukiwanie DID.
- **Kody:** zapisane i oczekujące kody OBD, kody modułów (UDS), stop-klatka, kasowanie.
- **Konsola:** własne żądania UDS/OBD i komendy AT. Wszystko poza odczytem wymaga potwierdzenia.
- **Menu:** VIN, testy gotowości, napięcie, MS-CAN, udostępnianie raportu.
- **Symulacja (bez auta i adaptera):** na liście adapterów są trzy warianty: OBDLink MX+,
  ELM327 z przełącznikiem HS/MS i zwykły ELM327.

## Czego nie ma

- **Reset serwisu i wymuszone wypalanie DPF:** identyfikatory procedur Volvo nie są publiczne.
  Bez nich aplikacja mogłaby tylko zgadywać.
- **Programowanie modułów, kody PIN i immobilizer:** błąd może trwale uszkodzić moduł.

## Zanim użyjesz w aucie

Aplikacja była sprawdzona tylko na symulatorze. Pewne są adresy ECM i TCM. Pozostałe pochodzą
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

Dane i część rozwiązań pochodzą z OpenVolvoDiag (MIT), zobacz `THIRD_PARTY_LICENSES.md`.
Projekt nieoficjalny, niezwiązany z Volvo Cars. Nazwa i logo Volvo należą do ich właściciela.
