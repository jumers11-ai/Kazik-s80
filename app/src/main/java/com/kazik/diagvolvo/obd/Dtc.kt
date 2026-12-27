package com.kazik.diagvolvo.obd

enum class DtcState(val label: String) {
    ACTIVE("AKTYWNY"), CONFIRMED("ZAPISANY"), PENDING("OCZEKUJĄCY"), OTHER("INNY STATUS")
}

data class Dtc(val source: String, val code: String, val state: DtcState, val mil: Boolean = false) {
    val description: String
        get() = DESCRIPTIONS[code.take(5)] ?: "Brak opisu w bazie aplikacji"
}

fun saeCode(b1: Int, b2: Int): String =
    "%c%d%X%02X".format("PCBU"[b1 shr 6], (b1 shr 4) and 3, b1 and 0x0F, b2)

/** Kody ogólne SAE J2012; większość tłumaczona z OpenVolvoDiag (MIT). */
private val DESCRIPTIONS = mapOf(
    "P0087" to "Za niskie ciśnienie na listwie paliwowej",
    "P0088" to "Za wysokie ciśnienie na listwie paliwowej",
    "P0100" to "Przepływomierz (MAF) - obwód",
    "P0101" to "Przepływomierz (MAF) - zakres/działanie",
    "P0102" to "Przepływomierz (MAF) - sygnał za niski",
    "P0103" to "Przepływomierz (MAF) - sygnał za wysoki",
    "P0106" to "Czujnik ciśnienia w kolektorze - zakres/działanie",
    "P0110" to "Czujnik temp. powietrza dolotowego - obwód",
    "P0115" to "Czujnik temp. płynu chłodzącego - obwód",
    "P0128" to "Termostat - silnik poniżej temperatury pracy",
    "P0130" to "Sonda lambda (rząd 1, czujnik 1) - obwód",
    "P0171" to "Mieszanka za uboga (rząd 1)",
    "P0172" to "Mieszanka za bogata (rząd 1)",
    "P0234" to "Za wysokie ciśnienie doładowania",
    "P0299" to "Za niskie ciśnienie doładowania",
    "P0300" to "Wypadanie zapłonów - różne cylindry",
    "P0301" to "Wypadanie zapłonów - cylinder 1",
    "P0302" to "Wypadanie zapłonów - cylinder 2",
    "P0303" to "Wypadanie zapłonów - cylinder 3",
    "P0304" to "Wypadanie zapłonów - cylinder 4",
    "P0305" to "Wypadanie zapłonów - cylinder 5",
    "P0306" to "Wypadanie zapłonów - cylinder 6",
    "P0335" to "Czujnik położenia wału korbowego - obwód",
    "P0340" to "Czujnik położenia wałka rozrządu - obwód",
    "P0400" to "EGR - przepływ",
    "P0401" to "EGR - za mały przepływ",
    "P0402" to "EGR - za duży przepływ",
    "P0420" to "Sprawność katalizatora poniżej progu (rząd 1)",
    "P0455" to "Układ EVAP - duża nieszczelność",
    "P0500" to "Czujnik prędkości pojazdu",
    "P0562" to "Za niskie napięcie instalacji",
    "P0563" to "Za wysokie napięcie instalacji",
    "P0600" to "Łącze komunikacji szeregowej",
    "P0700" to "Usterka zgłoszona przez sterownik skrzyni biegów",
    "P0715" to "Czujnik obrotów wejściowych skrzyni - obwód",
    "P0717" to "Czujnik obrotów wejściowych skrzyni - brak sygnału",
    "P0720" to "Czujnik obrotów wyjściowych skrzyni - obwód",
    "P0730" to "Nieprawidłowe przełożenie",
    "P0750" to "Elektrozawór zmiany biegów A",
    "P0755" to "Elektrozawór zmiany biegów B",
    "P0780" to "Nieprawidłowa zmiana biegu",
    "P2002" to "Sprawność filtra cząstek (DPF) poniżej progu",
    "P2263" to "Układ doładowania - działanie",
    "P2453" to "Czujnik różnicy ciśnień DPF - zakres/działanie",
    "P2463" to "DPF - nagromadzenie sadzy",
    "U0001" to "Magistrala HS-CAN",
    "U0100" to "Brak komunikacji ze sterownikiem silnika (ECM)",
    "U0101" to "Brak komunikacji ze sterownikiem skrzyni (TCM)",
    "U0121" to "Brak komunikacji z modułem ABS",
    "U0140" to "Brak komunikacji z modułem nadwozia",
    "U0155" to "Brak komunikacji z zestawem wskaźników"
)
