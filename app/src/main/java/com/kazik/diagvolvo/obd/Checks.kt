package com.kazik.diagvolvo.obd

/** Jedna mierzona wielkość testu: PID OBD albo identyfikator z tabel [P3]. */
class Signal(val label: String, val unit: String, val read: (Vehicle) -> Double?)

enum class Verdict(val label: String) { OK("W NORMIE"), WARN("SPRAWDŹ"), UNKNOWN("BRAK WYNIKU") }

/**
 * Test elementu, który tylko czyta: człowiek porusza elementem, a aplikacja ocenia czujnik.
 * Progi są orientacyjne i własne, nie pochodzą z dokumentacji Volvo.
 */
class Check(
    val name: String, val tx: Int, val seconds: Int, val how: String, val signals: List<Signal>,
    private val judge: (List<List<Double>>) -> Pair<Boolean, String>
) {
    /** [data]: próbki kolejnych sygnałów. Brak choćby jednego sygnału nie oznacza usterki. */
    fun evaluate(data: List<List<Double>>): Pair<Verdict, String> {
        val missing = signals.filterIndexed { i, _ -> data[i].isEmpty() }
        if (missing.isNotEmpty()) return Verdict.UNKNOWN to "Moduł nie podał: ${missing.joinToString { it.label }}. To nie oznacza usterki, Twój rocznik może tego nie udostępniać."
        val (ok, text) = judge(data)
        return (if (ok) Verdict.OK else Verdict.WARN) to text
    }

    companion object {
        private fun obd(p: ObdPid) = Signal(p.label, p.unit) { it.live(p) }
        private fun did(tx: Int, id: Int): Signal {
            val p = (P3.ECM + P3.OTHER).first { it.tx == tx && it.id == id }
            return Signal(p.name, p.unit) { it.extra(p) }
        }
        private fun List<Double>.spread() = max() - min()
        private const val SIT = "Auto stoi, bieg P, hamulec postojowy zaciągnięty."

        val ALL: List<Check> = listOf(
            Check("Ciśnienie paliwa w listwie", 0x7E0, 20, "$SIT Uruchom silnik i zostaw na biegu jałowym.",
                listOf(did(0x7E0, 0xD9FF), did(0x7E0, 0xDA02))) { (set, real) ->
                val diff = Math.abs(set.average() - real.average())
                (diff <= maxOf(40.0, set.average() * 0.1)) to "Średnia różnica między ciśnieniem zadanym a rzeczywistym powinna być mała."
            },
            Check("Czujnik doładowania", 0x7E0, 8, "$SIT Zgaś silnik i włącz sam zapłon. Bez pracy silnika oba ciśnienia powinny być prawie równe.",
                listOf(obd(ObdPid.MAP), obd(ObdPid.BARO), obd(ObdPid.RPM))) { (map, baro, rpm) ->
                if (rpm.max() > 0) false to "Silnik pracował, więc wynik jest nieważny. Zgaś go i powtórz test."
                else (Math.abs(map.average() - baro.average()) <= 5) to "Różnica do 5 kPa jest prawidłowa."
            },
            Check("Czujniki temperatury na zimno", 0x7E0, 8, "Zrób to po nocnym postoju, przed uruchomieniem silnika, przy samym zapłonie. Wszystkie temperatury powinny być podobne.",
                listOf(obd(ObdPid.COOLANT), obd(ObdPid.IAT), did(0x7E0, 0xD9DC), did(0x7E0, 0xD99C))) { d ->
                (d.map { it.average() }.spread() <= 10) to "Rozrzut do 10 °C jest prawidłowy na zimnym silniku. Na ciepłym test nic nie mówi."
            },
            Check("Pedał gazu", 0x7E0, 15, "$SIT Zgaś silnik i włącz sam zapłon. Powoli wciśnij gaz do podłogi i puść, kilka razy.",
                listOf(did(0x7E0, 0xD929))) { (p) ->
                (p.min() <= 5 && p.max() >= 90) to "Odczyt powinien przejść od ok. 0 do ok. 100%."
            },
            Check("Równość biegu jałowego", 0x7E0, 20, "$SIT Uruchom rozgrzany silnik, wyłącz klimatyzację i nie dotykaj gazu.",
                listOf(obd(ObdPid.RPM))) { (r) ->
                if (r.min() < 400) false to "Silnik nie pracował przez cały test."
                else (r.spread() <= 80) to "Wahania do 80 obr/min są prawidłowe."
            },
            Check("Wybierak biegów", 0x7E1, 25, "Auto stoi na płaskim, silnik zgaszony, zapłon włączony, hamulec postojowy zaciągnięty. Trzymaj hamulec nożny i przestawiaj powoli P, R, N, D. W każdej pozycji odczekaj 4 sekundy.",
                listOf(did(0x7E1, 0x6310))) { (g) ->
                val names = listOf("P", "R", "N", "D")
                val seen = names.filterIndexed { i, _ -> i.toDouble() in g }
                (seen.size == 4) to "Rozpoznane pozycje: ${seen.joinToString().ifEmpty { "żadna" }}. Powinny być wszystkie cztery."
            },
            Check("Ładowanie akumulatora", 0x726, 12, "$SIT Uruchom silnik.",
                listOf(did(0x726, 0x402A))) { (u) ->
                (u.average() in 13.2..15.2) to "Przy pracującym silniku zwykle 13,2–15,2 V."
            },
            Check("Czujniki prędkości kół", 0x760, 25, "Jedź prosto ze stałą prędkością ok. 20–30 km/h na pustym placu. Telefon obsługuje pasażer, nie kierowca.",
                listOf(did(0x760, 0x2B06), did(0x760, 0x2B07), did(0x760, 0x2B08), did(0x760, 0x2B09))) { d ->
                val avg = d.map { it.average() }
                if (avg.max() < 5) false to "Auto stało albo jechało za wolno. Powtórz test w ruchu."
                else (avg.spread() <= 3) to "Wszystkie koła powinny pokazywać prawie to samo, różnica do 3 km/h. Koło z zerem wskazuje na jego czujnik lub przewód."
            },
            Check("Czujnik ciśnienia hamulców", 0x760, 15, "$SIT Uruchom silnik. Kilka razy mocno wciśnij i puść pedał hamulca.",
                listOf(did(0x760, 0x2B0D))) { (p) ->
                (p.min() <= 5 && p.max() >= 20) to "Ciśnienie powinno wracać blisko zera i rosnąć powyżej 20 bar."
            },
            Check("Czujnik kąta skrętu", 0x797, 20, "$SIT Uruchom silnik. Skręć kierownicę o pół obrotu w lewo, potem w prawo i ustaw prosto.",
                listOf(did(0x797, 0x203A))) { (a) ->
                (a.min() < -90 && a.max() > 90) to "Kąt powinien przejść przez obie strony, poza −90° i +90°."
            },
            Check("Silniczki hamulca postojowego", 0x756, 25, "Auto stoi na płaskim, bieg P. Kilka razy zaciągnij i zwolnij hamulec postojowy przyciskiem w aucie.",
                listOf(did(0x756, 0x2B33), did(0x756, 0x2B34))) { (l, r) ->
                val a = l.max(); val b = r.max()
                (minOf(a, b) >= 1 && minOf(a, b) >= maxOf(a, b) * 0.5) to "Oba silniczki powinny pobierać podobny prąd. Szczyt trwa krótko i można go przegapić, więc przy złym wyniku powtórz test."
            },
            Check("Pompa wspomagania", 0x730, 15, "$SIT Uruchom silnik i powoli kręć kierownicą w obie strony.",
                listOf(did(0x730, 0x413C), did(0x730, 0x4139))) { (rpm, amp) ->
                (rpm.max() > 0 && amp.spread() > 0) to "Pompa powinna się kręcić, a prąd rosnąć podczas skrętu."
            },
            Check("Dmuchawa nawiewu", 0x733, 20, "Włącz zapłon. Ustaw nawiew na minimum, a potem powoli zwiększ do maksimum.",
                listOf(did(0x733, 0xD950))) { (f) ->
                (f.spread() >= 30) to "Wysterowanie powinno wyraźnie wzrosnąć."
            },
            Check("Czujniki parkowania z tyłu", 0x736, 30, "SILNIK ZGASZONY przez cały test, sam zapłon. Auto na płaskim, hamulec postojowy zaciągnięty. Trzymaj hamulec nożny i włącz R. Dopiero wtedy druga osoba przechodzi powoli za zderzakiem od lewej do prawej.",
                listOf(did(0x736, 0xB112), did(0x736, 0xB114), did(0x736, 0xB115), did(0x736, 0xB113))) { d ->
                val seen = d.count { it.min() < 150 }
                (seen == 4) to "Przeszkodę zauważyło czujników: $seen z 4."
            }
        )

        fun of(m: EcuModule): List<Check> = ALL.filter { it.tx == m.tx }
    }
}
