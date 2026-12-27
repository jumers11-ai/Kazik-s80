package com.kazik.diagvolvo.obd

import com.kazik.diagvolvo.elm.Bus

/**
 * Identyfikatory platformy P3 z samuelviklund/volvo-v60-can (MIT): V60 D3 z 2012 r.
 * z pięciocylindrowym dieslem Volvo. S80 D5 z 2008 r. ma starszy sterownik silnika,
 * dlatego ECM musi najpierw przejść porównanie z OBD.
 */
object P3 {
    private const val TEMP = "X/10-273.14"
    private const val PCT = "X/81.92"

    val ECM_REFS = listOf(
        Edc16.Ref(0xD954, ObdPid.COOLANT, TEMP, { 4.0 }, -35.0..125.0),
        Edc16.Ref(0xD96F, ObdPid.RPM, "X", { 80 + it * 0.1 }, 0.0..5500.0),
        Edc16.Ref(0xD941, ObdPid.MAP, "S/10", { 6 + it * 0.05 }, 60.0..350.0),
        Edc16.Ref(0xD937, ObdPid.BARO, "X/10", { 3.0 }, 75.0..107.0),
        Edc16.Ref(0xDA02, ObdPid.RAIL, "S/10", { 20 + it * 0.12 }, 0.0..2000.0),
        Edc16.Ref(0xD93B, ObdPid.VOLTAGE, "X/51.15", { 0.6 }, 9.0..16.0),
        Edc16.Ref(0xD9AA, ObdPid.IAT, TEMP, { 6.0 }, -35.0..110.0)
    )

    private fun p(tx: Int, bus: Bus, did: Int, name: String, unit: String, min: Double, max: Double, f: String) =
        ExtraParam(name, unit, min, max, Source.DID, tx, bus, did, f, false)
    private fun ecm(did: Int, name: String, unit: String, min: Double, max: Double, f: String) = p(0x7E0, Bus.HS, did, name, unit, min, max, f)
    private fun tcm(did: Int, name: String, unit: String, min: Double, max: Double, f: String) = p(0x7E1, Bus.HS, did, name, unit, min, max, f)
    private fun cem(did: Int, name: String, unit: String, min: Double, max: Double, f: String) = p(0x726, Bus.HS, did, name, unit, min, max, f)
    private fun bcm(did: Int, name: String, unit: String, min: Double, max: Double, f: String) = p(0x760, Bus.HS, did, name, unit, min, max, f)

    val ECM = listOf(
        ecm(0xD9F2, "DPF: masa sadzy", "g", 0.0, 60.0, "S/100"),
        ecm(0xD9F3, "DPF: różnica ciśnień", "hPa", 0.0, 400.0, "S"),
        ecm(0xD9F9, "Spaliny przed DPF", "°C", 0.0, 900.0, TEMP),
        ecm(0xD9E3, "Spaliny przed katalizatorem", "°C", 0.0, 900.0, TEMP),
        ecm(0xD9E4, "Doładowanie zadane (Volvo)", "kPa", 0.0, 300.0, "X/10"),
        ecm(0xD941, "Doładowanie rzeczywiste (Volvo)", "kPa", 0.0, 300.0, "S/10"),
        ecm(0xD9FF, "Listwa CR: ciśnienie zadane", "bar", 0.0, 2000.0, "X/10"),
        ecm(0xDA02, "Listwa CR: ciśnienie rzeczywiste", "bar", 0.0, 2000.0, "S/10"),
        ecm(0xD96E, "EGR: wysterowanie", "%", 0.0, 100.0, PCT),
        ecm(0xD952, "Moment silnika", "Nm", 0.0, 500.0, "X/10"),
        ecm(0xD9BE, "Dawka wtrysku", "mg/suw", 0.0, 100.0, "X/100"),
        ecm(0xD9C0, "Dawka zadana", "mg/suw", 0.0, 100.0, "S/100"),
        ecm(0xD915, "Przepływ powietrza (Volvo)", "kg/h", 0.0, 900.0, "X/10"),
        ecm(0xD916, "Powietrze na cylinder", "mg/suw", 0.0, 1500.0, "X/10"),
        ecm(0xDA18, "Pozycja przepustnicy (Volvo)", "%", 0.0, 100.0, PCT),
        ecm(0xD929, "Pedał gazu (Volvo ECM)", "%", 0.0, 100.0, PCT),
        ecm(0xD9DC, "Temp. oleju silnika (Volvo)", "°C", -40.0, 160.0, TEMP),
        ecm(0xD99C, "Temp. paliwa (Volvo)", "°C", -40.0, 120.0, TEMP),
        ecm(0xD9DB, "Poziom oleju", "mm", 0.0, 150.0, "X/10"),
        ecm(0xD924, "Prąd alternatora", "A", 0.0, 200.0, "X/100"),
        ecm(0xD93B, "Napięcie w ECM", "V", 10.0, 16.0, "X/51.15")
    )

    /** Pozostałe moduły, które na V60 odpowiadały; bez punktu odniesienia zawsze ze znakiem (?). */
    val OTHER = listOf(
        tcm(0x1E3F, "Skrzynia: temp. oleju", "°C", -40.0, 150.0, "S"),
        tcm(0x6310, "Skrzynia: bieg (0=P 1=R 2=N 3=D)", "", 0.0, 9.0, "A"),
        tcm(0x1E14, "Skrzynia: poślizg konwertera", "obr/min", -200.0, 1000.0, "S"),
        tcm(0x1E24, "Skrzynia: lock-up (3=zablokowany)", "", 0.0, 3.0, "A"),
        tcm(0x1E2F, "Skrzynia: obroty wejściowe", "obr/min", 0.0, 5500.0, "X"),
        tcm(0x1E1B, "Skrzynia: obroty wyjściowe", "obr/min", 0.0, 5500.0, "X"),
        tcm(0x1E16, "Skrzynia: przełożenie rzeczywiste", "", 0.0, 5.0, "X/4096"),
        tcm(0x1E19, "Skrzynia: przełożenie zadane", "", 0.0, 5.0, "X/1000"),
        cem(0x402A, "Akumulator: napięcie", "V", 10.0, 16.0, "A/20+6"),
        cem(0x4028, "Akumulator: naładowanie", "%", 0.0, 100.0, "A"),
        cem(0x4090, "Akumulator: prąd", "A", -200.0, 200.0, "X/16-512"),
        cem(0x4029, "Akumulator: temperatura", "°C", -40.0, 80.0, "A-40"),
        cem(0x411D, "Żądane napięcie ładowania", "V", 10.0, 16.0, "A/10"),
        bcm(0x2B0D, "Ciśnienie hamulców", "bar", 0.0, 150.0, "S/3"),
        // V60 dodaje 7800 do surowej wartości; S80 z 2008 r. przy prostej kierownicy podał 22, czyli liczbę ze znakiem.
        bcm(0x3302, "Kąt kierownicy", "°", -780.0, 780.0, "S/10"),
        p(0x797, Bus.HS, 0x203A, "Kąt kierownicy (czujnik SAS)", "°", -780.0, 780.0, "T*45/1024"),
        bcm(0x2B06, "Koło lewe przednie", "km/h", 0.0, 250.0, "A"),
        bcm(0x2B07, "Koło prawe przednie", "km/h", 0.0, 250.0, "A"),
        bcm(0x2B08, "Koło lewe tylne", "km/h", 0.0, 250.0, "A"),
        bcm(0x2B09, "Koło prawe tylne", "km/h", 0.0, 250.0, "A"),
        bcm(0xDD05, "Temp. zewnętrzna (BCM)", "°C", -40.0, 60.0, "A-40"),
        p(0x733, Bus.MS, 0x9A1B, "Klimatyzacja: temp. wnętrza", "°C", -40.0, 80.0, "X/64-100"),
        p(0x733, Bus.MS, 0xD998, "Klimatyzacja: temp. parownika", "°C", -40.0, 80.0, "X/64-100"),
        p(0x733, Bus.MS, 0xD950, "Klimatyzacja: dmuchawa", "%", 0.0, 100.0, "X/64"),
        p(0x720, Bus.MS, 0xEE11, "Paliwo w zbiorniku", "l", 0.0, 80.0, "X/5"),
        p(0x7E1, Bus.HS, 0xDD8D, "Skrzynia: moment na wale", "Nm", -100.0, 500.0, "S/10"),
        p(0x7E1, Bus.HS, 0xE50F, "Skrzynia: obciążenie silnika", "%", 0.0, 100.0, "A*100/255"),
        p(0x7E1, Bus.HS, 0xDD84, "Skrzynia: prędkość auta", "km/h", 0.0, 250.0, "X/10"),
        p(0x726, Bus.HS, 0x411F, "Kluczyk (3=zapłon 4=rozruch)", "", 0.0, 4.0, "A"),
        p(0x726, Bus.HS, 0x417E, "Akumulator pomocniczy: napięcie", "V", 0.0, 16.0, "A/10"),
        p(0x726, Bus.HS, 0x41A5, "Akumulator: bilans ładunku", "Ah", -100.0, 100.0, "X/128-100"),
        p(0x726, Bus.HS, 0x4117, "Czujnik paliwa A", "V", 0.0, 5.0, "X*5/1023"),
        p(0x726, Bus.HS, 0x4118, "Czujnik paliwa B", "V", 0.0, 5.0, "X*5/1023"),
        p(0x726, Bus.HS, 0x721C, "Czujnik światła", "V", 0.0, 5.0, "X*5/1023"),
        p(0x760, Bus.HS, 0x2B35, "Pedał hamulca: skok", "mm", 0.0, 100.0, "X/25"),
        p(0x760, Bus.HS, 0x2B11, "Przyspieszenie wzdłużne", "g", -1.0, 1.0, "S/1000"),
        p(0x760, Bus.HS, 0x2800, "Prędkość przechyłu", "°/s", -50.0, 50.0, "S/5"),
        p(0x760, Bus.HS, 0xDD02, "Napięcie w BCM", "V", 0.0, 16.0, "A/4"),
        p(0x756, Bus.HS, 0x2B33, "Hamulec postojowy: prąd lewy", "A", 0.0, 30.0, "X/100"),
        p(0x756, Bus.HS, 0x2B34, "Hamulec postojowy: prąd prawy", "A", 0.0, 30.0, "X/100"),
        // V60 podaje tu °C, ale S80 przy zimnych hamulcach pokazał 319 po obu stronach; skala nieznana.
        p(0x756, Bus.HS, 0x2B37, "Tarcza tylna lewa: wartość surowa", "", 0.0, 1000.0, "X"),
        p(0x756, Bus.HS, 0x2B38, "Tarcza tylna prawa: wartość surowa", "", 0.0, 1000.0, "X"),
        p(0x730, Bus.HS, 0x4139, "Wspomaganie: prąd pompy", "A", 0.0, 127.0, "A/2"),
        p(0x730, Bus.HS, 0x413C, "Wspomaganie: obroty pompy", "obr/min", 0.0, 5100.0, "A*20"),
        p(0x730, Bus.HS, 0xD11C, "Wspomaganie: temp. pompy", "°C", -40.0, 150.0, "A-40"),
        p(0x720, Bus.MS, 0x61D1, "Zbiornik: strona pompy", "l", 0.0, 45.0, "X/10"),
        p(0x720, Bus.MS, 0x61D0, "Zbiornik: strona eżektora", "l", 0.0, 45.0, "X/10"),
        p(0x733, Bus.MS, 0xDD05, "Temp. zewnętrzna (klimatyzacja)", "°C", -40.0, 60.0, "A-40"),
        p(0x736, Bus.MS, 0xB112, "Parkowanie: tył lewy róg (150=nic)", "", 0.0, 150.0, "A"),
        p(0x736, Bus.MS, 0xB113, "Parkowanie: tył prawy róg (150=nic)", "", 0.0, 150.0, "A"),
        p(0x736, Bus.MS, 0xB114, "Parkowanie: tył środek lewy (150=nic)", "", 0.0, 150.0, "A"),
        p(0x736, Bus.MS, 0xB115, "Parkowanie: tył środek prawy (150=nic)", "", 0.0, 150.0, "A"),
        p(0x7E3, Bus.MS, 0x9A00, "Ogrzewanie postojowe: temp. płynu", "°C", -40.0, 120.0, "A-40"),
        p(0x7E3, Bus.MS, 0x9A01, "Ogrzewanie postojowe: napięcie", "V", 0.0, 16.0, "A*127/2000")
    )

    private val TABLE by lazy { (ECM + OTHER).associateBy { Triple(it.tx, it.bus, it.id) } }

    fun known(p: ExtraParam): ExtraParam? = if (p.source == Source.DID) TABLE[Triple(p.tx, p.bus, p.id)] else null

    /** Zapisana lista po aktualizacji aplikacji dostaje poprawione wzory; własne parametry zostają bez zmian. */
    fun refresh(p: ExtraParam): ExtraParam {
        val k = known(p) ?: return p
        // Inna nazwa oznacza parametr dodany ręcznie.
        return if (p.name == k.name || p.name in RENAMED) k.copy(sure = p.sure) else p
    }

    private val RENAMED = setOf("Tarcza tylna lewa: temperatura", "Tarcza tylna prawa: temperatura")

    /** Słowne znaczenie wartości będących kodami. */
    fun texts(p: ExtraParam): Map<Int, String> = if (known(p)?.name != p.name) emptyMap() else when (p.id) {
        0x6310 -> mapOf(0 to "P", 1 to "R", 2 to "N", 3 to "D")
        0x1E24 -> mapOf(0 to "otwarty", 1 to "poślizg", 3 to "zablok.")
        0x411F -> mapOf(3 to "zapłon", 4 to "rozruch")
        0xB112, 0xB113, 0xB114, 0xB115 -> mapOf(150 to "nic")
        else -> emptyMap()
    }

    // ---------------------------------------------------------- raport zdrowia

    /** Fragment odpowiedzi: [size] bajtów od [from]; [formula] = null oznacza zapis hex. */
    class Item(val group: String, val tx: Int, val bus: Bus, val did: Int, val label: String,
               val from: Int, val size: Int, val formula: String?, val unit: String)

    private fun h(g: String, tx: Int, did: Int, l: String, from: Int, size: Int, f: String?, u: String = "", bus: Bus = Bus.HS) =
        Item(g, tx, bus, did, l, from, size, f, u)

    val HEALTH: List<Item> = listOf(
        h("DPF", 0x7E0, 0xD9F2, "Masa sadzy", 0, 2, "S/100", "g"),
        h("DPF", 0x7E0, 0xD9F3, "Różnica ciśnień", 0, 2, "S", "hPa"),
        h("DPF", 0x7E0, 0xDB11, "Udane wypalania", 20, 2, "X"),
        h("DPF", 0x7E0, 0xDB11, "Żądane wypalania", 22, 2, "X"),
        h("DPF", 0x7E0, 0xDB11, "Częściowo udane wypalania", 24, 1, "X"),
        h("DPF", 0x7E0, 0xDB11, "Popiół olejowy (jednostka nieznana)", 8, 4, "S"),
        h("DPF", 0x7E0, 0xDB11, "Dystans od wymiany filtra (jednostka nieznana)", 2, 2, "X"),
        h("SILNIK", 0x7E0, 0xD9DB, "Poziom oleju", 0, 2, "X/10", "mm"),
        h("SILNIK", 0x7E0, 0xF421, "Dystans z kontrolką MIL", 0, 2, "X", "km"),
        h("SILNIK", 0x7E0, 0xF431, "Dystans od kasowania kodów", 0, 2, "X", "km")
    ) + (0..4).map { h("KODY WTRYSKIWACZY", 0x7E0, 0xDB0B, "Cylinder ${it + 1}", it * 8, 8, null) } + listOf(
        h("SKRZYNIA", 0x7E1, 0x1E3F, "Temperatura oleju", 0, 2, "S", "°C"),
        h("SKRZYNIA", 0x7E1, 0xF431, "Dystans od kasowania kodów", 0, 2, "X", "km"),
        h("AKUMULATOR", 0x726, 0x402A, "Napięcie", 0, 1, "X/20+6", "V"),
        h("AKUMULATOR", 0x726, 0x4028, "Naładowanie", 0, 1, "X", "%"),
        h("AKUMULATOR", 0x726, 0x4029, "Temperatura", 0, 1, "X-40", "°C"),
        h("AKUMULATOR", 0x726, 0x4027, "Dni w użyciu", 0, 2, "X"),
        h("AKUMULATOR", 0x726, 0x41A5, "Bilans ładunku", 0, 2, "X/128-100", "Ah"),
        h("SERWIS I PRZEBIEG", 0x720, 0x630E, "Dystans od serwisu", 0, 2, "X", "km", Bus.MS),
        h("SERWIS I PRZEBIEG", 0x720, 0x630E, "Miesiące od serwisu", 2, 2, "X", "", Bus.MS),
        h("SERWIS I PRZEBIEG", 0x720, 0x61CC, "Przebieg przy serwisie", 0, 3, "X", "km", Bus.MS),
        h("SERWIS I PRZEBIEG", 0x720, 0x61BB, "Przebieg", 0, 3, "X", "km", Bus.MS),
        h("SERWIS I PRZEBIEG", 0x720, 0xEE9D, "Znaczniki ingerencji w licznik (00 = brak)", 0, 1, null, "", Bus.MS)
    )

    fun healthValue(i: Item, data: IntArray): Double? {
        if (data.size < i.from + i.size || i.formula == null) return null
        return Formula.parse(i.formula)!!.eval(data.copyOfRange(i.from, i.from + i.size))
    }

    // ------------------------------------------------------- konfiguracja auta

    const val CONFIG_DID = 0xF106

    private val YES_NO = mapOf(1 to "nie", 2 to "tak")
    private val CONFIG = listOf(
        Triple(5, "Silnik", mapOf(0x09 to "D5244T4 (D5 185 KM)", 0x14 to "D5244T5 (D5 163 KM)", 0x03 to "B6324S2", 0x02 to "B6324S",
            0x04 to "B8444S (V8)", 0x07 to "B6304T2 (T6)", 0x0F to "D5244T17", 0x15 to "D4204T", 0x19 to "B5254T6", 0x1A to "D5204T3",
            0x2E to "D5204T2", 0x3F to "D5204T", 0x48 to "D5244T10", 0x51 to "D5244T14", 0x76 to "D5244T16", 0x8B to "D5244T15")),
        Triple(9, "Skrzynia", mapOf(1 to "M66 FWD", 2 to "M66 AWD", 3 to "TF-80SC (automat)", 4 to "TF-80SC AWD (automat)", 8 to "MPS6 (Powershift)", 0x10 to "MMT6")),
        Triple(11, "Zbiornik paliwa", mapOf(1 to "70 l", 2 to "80 l", 3 to "68 l", 4 to "75 l", 5 to "72 l", 9 to "70 l", 0x0A to "80 l", 0x0B to "68 l", 0x0C to "75 l", 0x0D to "72 l")),
        Triple(22, "Ogrzewanie dodatkowe", mapOf(1 to "nie", 2 to "tak", 3 to "postojowe spalinowe", 4 to "postojowe spalinowe z zegarem")),
        Triple(23, "Tempomat", mapOf(1 to "nie", 2 to "zwykły", 3 to "adaptacyjny", 4 to "adaptacyjny Stop & Go")),
        Triple(52, "Interwał serwisowy", mapOf(1 to "własny", 2 to "15 000 km / 12 mies.", 5 to "12 000 km / 12 mies.", 6 to "5 000 km / 12 mies.",
            7 to "10 000 km / 12 mies.", 8 to "30 000 km / 12 mies.", 9 to "20 000 km / 12 mies.", 0x11 to "20 000 km / 12 mies.", 0x14 to "30 000 km / 12 mies.")),
        Triple(54, "Podgrzewane fotele przednie", YES_NO),
        Triple(59, "Czujniki parkowania", mapOf(1 to "nie", 2 to "tył", 3 to "przód i tył"))
    )

    /** Opis konfiguracji albo null, gdy układ bajtów nie jest taki jak w znanym P3. */
    fun decodeConfig(d: IntArray): List<Pair<String, String>>? {
        // Bajt 0 to długość reszty, bajt 1 to suma kontrolna. Bez zgodności opis byłby zgadywaniem.
        if (d.size < 62 || d[0] != d.size - 2 || d[1] != d.drop(2).sum() % 256) return null
        return CONFIG.map { (n, label, codes) -> label to (codes[d[n + 1]] ?: "kod %02X".format(d[n + 1])) }
    }
}
