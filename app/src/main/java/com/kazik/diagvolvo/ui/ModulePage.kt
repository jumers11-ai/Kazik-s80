package com.kazik.diagvolvo.ui

import com.kazik.diagvolvo.elm.*
import com.kazik.diagvolvo.obd.*
import kotlinx.coroutines.*

/** Ekran jednego modułu: menu z działami i osobna zawartość każdego działu. */
class ModulePage(private val ui: MainActivity) {
    private enum class Section(val title: String) {
        CODES("Kody błędów"), LIVE("Dane rzeczywiste"), CODING("Kodowanie"),
        ADAPT("Adaptacje"), TESTS("Testy elementów"), INFO("Informacje i restart")
    }

    var module: EcuModule? = null
        private set
    private var section: Section? = null

    private class Codes(val list: List<Dtc>, val notes: List<String>)
    private val codes = mutableMapOf<EcuModule, Codes>()
    private val results = mutableMapOf<Check, Pair<Verdict, String>>()

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    fun open(m: EcuModule) { module = m; go(null) }

    private fun go(s: Section?) {
        section = s
        ui.renderModules()
        ui.modulesToTop()
    }

    /** Krok wstecz; false, gdy żaden moduł nie był otwarty. */
    fun back(): Boolean {
        if (module == null) return false
        if (section == null) module = null
        go(null)
        return true
    }

    /** Lista modułów się zmieniła: zamknij ekran modułu, którego już nie ma. */
    fun sync(found: List<EcuModule>) {
        if (module !in found) { module = null; section = null }
        codes.keys.retainAll(found.toSet())
        if (found.isEmpty()) results.clear()
    }

    val backLabel get() = if (section == null) "‹ Wszystkie moduły" else "‹ ${module?.name}"
    val title get() = module?.let { m -> "${m.name} · ${m.title} · 0x%03X".format(m.tx) + (section?.let { "\n${it.title}" } ?: "") }.orEmpty()

    fun cards(ident: String): List<CardItem> {
        val m = module ?: return emptyList()
        val locked = m.tx in Vehicle.PROTECTED
        return when (section) {
            null -> menu(m, locked)
            Section.CODES -> codeCards(m)
            Section.LIVE -> liveCards(m)
            Section.CODING -> codingCards(m, locked)
            Section.ADAPT -> if (locked) listOf(lockedCard(m)) else {
                val own = ui.service.procedures(m, adaptation = true)
                listOf(CardItem("Skąd wziąć kody", "Volvo ich nie publikuje, a błędny kod może uszkodzić podzespół. Dlatego aplikacja ich nie zgaduje. Wpisz tylko kod z pewnego źródła dla S80 D5.")) +
                    own + ui.service.addProcedure(m, adaptation = true)
            }
            Section.TESTS -> testCards(m, locked)
            Section.INFO -> infoCards(m, ident, locked)
        }
    }

    private fun lockedCard(m: EcuModule) = CardItem("${m.name}: tylko odczyt",
        "Ten moduł odpowiada za bezpieczeństwo (hamulce, kierownica, poduszki lub radar). Aplikacja niczego w nim nie zapisuje poza kasowaniem kodów błędów.", "BLOKADA", Tone.WARN)

    private fun menu(m: EcuModule, locked: Boolean): List<CardItem> {
        val c = codes[m]
        val live = ui.liveCount(m)
        val tests = Check.of(m).size
        fun item(s: Section, text: String, pill: String = "", tone: Tone = Tone.OK) = CardItem(s.title, text, pill, tone) {
            go(s)
            if (s == Section.CODES && codes[m] == null) readCodes(m)
        }
        val lock = if (locked) "TYLKO ODCZYT" else ""
        return listOf(
            item(Section.CODES, "Odczyt i kasowanie kodów tego modułu.",
                if (c == null || (c.list.isEmpty() && c.notes.isNotEmpty())) "" else if (c.list.isEmpty()) "BRAK" else "${c.list.size}", if (c?.list?.isNotEmpty() == true) Tone.BAD else Tone.OK),
            item(Section.LIVE, "Parametry na żywo tylko z tego modułu.", if (live == 0) "" else "$live"),
            item(Section.CODING, if (locked) "Podgląd wartości, bez zapisu." else "Odczyt i zmiana ustawień, kopie zapasowe, zrzuty.", lock, Tone.WARN),
            item(Section.ADAPT, if (locked) "Niedostępne w tym module." else "Procedury adaptacyjne tego modułu.", lock, Tone.WARN),
            item(Section.TESTS, "Sprawdzanie czujników i podzespołów krok po kroku.", if (tests == 0) "" else "$tests"),
            item(Section.INFO, "Numery części, odczyt DID i restart.")
        )
    }

    // ------------------------------------------------------------------ kody

    private fun codeCards(m: EcuModule): List<CardItem> {
        val out = mutableListOf(CardItem("Odczytaj kody", "Pobierz aktualną listę z modułu.", "ODCZYT") { readCodes(m) })
        val c = codes[m] ?: return out
        if (c.list.isNotEmpty()) out += CardItem("Skasuj kody", "Tylko w module ${m.name}. Najpierw zapisz je sobie.", "ZAPIS", Tone.BAD) { clearCodes(m) }
        if (c.list.isNotEmpty()) out += CardItem("Udostępnij listę", "Wyślij kody jako tekst.") {
            ui.share("${m.name}\n" + c.list.joinToString("\n") { "${it.code} ${it.state.label}: ${it.description}" })
        }
        if (m.tx == Vehicle.ECM) {
            out += CardItem("Stop-klatka", "Warunki, w których zapisał się kod.", "ODCZYT") { ui.readFreezeFrame() }
            out += CardItem("Testy gotowości", "Które układy zakończyły samokontrolę.", "ODCZYT") { ui.readReadiness() }
        }
        c.notes.forEach { out += CardItem("Uwaga", it, "NIEPEŁNE", Tone.WARN) }
        if (c.list.isEmpty() && c.notes.isEmpty()) out += CardItem("Brak kodów błędów", "Moduł odpowiedział i nie ma zapisanych usterek.", "OK")
        c.list.forEach { d ->
            out += CardItem(d.code + if (d.source == m.name) "" else " · ${d.source}", d.description,
                if (d.mil) "${d.state.label} · MIL" else d.state.label,
                if (d.state == DtcState.ACTIVE || d.mil) Tone.BAD else Tone.WARN)
        }
        return out
    }

    private suspend fun fetch(v: Vehicle, m: EcuModule): Codes {
        val list = mutableListOf<Dtc>()
        val notes = mutableListOf<String>()
        suspend fun part(name: String, read: () -> List<Dtc>) {
            try { list += io(read) }
            catch (e: NegativeResponse) { notes += "$name: ${e.message}" }
            catch (e: NoResponse) { notes += "$name: ${e.message}" }
        }
        part(m.name) { v.moduleDtcs(m) }
        if (m.tx == Vehicle.ECM) part("OBD") { v.obdDtcs() }
        return Codes(list, notes).also { codes[m] = it; ui.renderModules() }
    }

    private fun readCodes(m: EcuModule) = ui.operation("Kody ${m.name}") { v -> fetch(v, m) }

    private fun clearCodes(m: EcuModule) = ui.confirm("Skasować kody w ${m.name}?",
        "Operacji nie można cofnąć. Rób to na postoju, przy zgaszonym silniku i włączonym zapłonie.") {
        ui.operation("Kasowanie ${m.name}") { v ->
            io { v.clearModule(m) }
            val c = fetch(v, m)
            ui.info("Kody ${m.name}", when {
                c.notes.isNotEmpty() -> "Moduł przyjął kasowanie, ale ponowny odczyt jest niepełny:\n${c.notes.joinToString("\n")}"
                c.list.isEmpty() -> "Skasowane."
                else -> "Pozostało kodów: ${c.list.size}. Usterka może być nadal obecna."
            })
        }
    }

    // ------------------------------------------------------------ dane i zapis

    private fun liveCards(m: EcuModule): List<CardItem> {
        val n = ui.liveCount(m)
        return listOfNotNull(
            if (n == 0) CardItem("Brak danych z tego modułu", "Wykryj je poniżej. Aplikacja sprawdzi, które parametry moduł podaje.", "PUSTO", Tone.WARN)
            else CardItem("Pokaż dane na żywo", "Parametrów: $n. Wybór i nagrywanie CSV też dotyczą tylko ${m.name}.", "NA ŻYWO") { ui.openLive(m) },
            CardItem("Wykryj dane modułu", "Sprawdza znane parametry Volvo dla ${m.name}.", "ODCZYT") { ui.extra.detect(m) },
            CardItem("Szukaj zmieniających się danych", "Przegląda zakres identyfikatorów i pokazuje te, które się ruszają.", "ODCZYT") { ui.extra.hunt(m) },
            CardItem("Dodaj własny parametr", "Podaj DID i wzór, a pojawi się w Live.") { ui.extra.edit(m, null) }
        )
    }

    private fun codingCards(m: EcuModule, locked: Boolean): List<CardItem> = listOfNotNull(
        if (locked) lockedCard(m) else CardItem("Odczytaj i zmień wartość", "Podaj DID. Przed zapisem powstaje kopia, po zapisie jest odczyt kontrolny.", "ZAPIS", Tone.BAD) { ui.service.askDid(m) },
        if (m.name == "CEM") CardItem("Konfiguracja auta", "Silnik, skrzynia, zbiornik, tempomat i interwał serwisowy.", "ODCZYT") { ui.service.config() } else null,
        CardItem("Zrzut zakresu DID", "Zapisuje wiele wartości naraz do późniejszego porównania.", "ODCZYT") { ui.askSweep(m) },
        CardItem("Porównaj zrzuty", "Pokazuje bajty, które zmieniły się między dwoma zrzutami ${m.name}.") { ui.service.compare(m) },
        if (locked) null else CardItem("Kopie zapasowe", "Przywróć wartość ${m.name} sprzed zmiany.") { ui.service.showBackups(m) }
    )

    // ----------------------------------------------------------------- testy

    private fun testCards(m: EcuModule, locked: Boolean): List<CardItem> {
        val out = mutableListOf<CardItem>()
        Check.of(m).forEach { c ->
            val r = results[c]
            out += CardItem(c.name, r?.second ?: c.how, r?.first?.label ?: "${c.seconds} S",
                when (r?.first) { Verdict.WARN -> Tone.BAD; Verdict.UNKNOWN -> Tone.WARN; else -> Tone.OK }) { start(m, c) }
        }
        if (m.name == "CEM" || m.tx == Vehicle.ECM) out += CardItem("Rozruch i akumulator", "Zapisuje napięcie przez 30 s, także podczas rozruchu.", "30 S") { ui.service.battery() }
        if (out.isEmpty()) out += CardItem("Brak gotowych testów", "Dla ${m.name} nie znam parametrów, które dałoby się wiarygodnie ocenić.", "PUSTO", Tone.WARN)
        if (locked) out += CardItem("Sterowanie elementami", "W tym module wyłączone, bo dotyczy bezpieczeństwa.", "BLOKADA", Tone.WARN)
        else {
            out += ui.service.procedures(m, adaptation = false)
            out += ui.service.addProcedure(m, adaptation = false)
        }
        return out
    }

    private fun start(m: EcuModule, c: Check) = ui.confirm(c.name,
        "${c.how}\n\nTest trwa ${c.seconds} s i tylko czyta dane. Zacząć?") {
        ui.operation(c.name) { v ->
            val data = c.signals.map { mutableListOf<Double>() }
            val end = System.currentTimeMillis() + c.seconds * 1000L
            var rounds = 0
            // Co najmniej trzy pełne odczyty, nawet przy bardzo wolnym adapterze.
            while (System.currentTimeMillis() < end || rounds < 3) {
                for ((i, s) in c.signals.withIndex()) {
                    ensureActive()
                    val x = io { try { s.read(v) } catch (e: NoResponse) { null } catch (e: NegativeResponse) { null } }
                    if (x != null) data[i] += x
                }
                rounds++
                val left = maxOf(0, (end - System.currentTimeMillis()) / 1000)
                ui.progress("Zostało $left s · " + data.joinToString(" / ") { d -> d.lastOrNull()?.let { formatValue(it) } ?: "–" })
                if (rounds >= 3 && data.any { it.isEmpty() }) break
            }
            val (verdict, text) = c.evaluate(data)
            val table = c.signals.zip(data).joinToString("\n") { (s, d) ->
                if (d.isEmpty()) "${s.label}: brak" else "${s.label}: ${formatValue(d.min())} … ${formatValue(d.max())} ${s.unit}"
            }
            results[c] = verdict to "$text\n$table"
            ui.renderModules()
            ui.info("${c.name}: ${verdict.label}", "$text\n\n$table\n\nPróbek: $rounds. Próg oceny jest orientacyjny, nie pochodzi od Volvo.", share = true)
        }
    }

    // ------------------------------------------------------------ informacje

    private fun infoCards(m: EcuModule, ident: String, locked: Boolean): List<CardItem> = listOfNotNull(
        CardItem("Identyfikacja", ident.ifEmpty { "Moduł nie podał numerów." }, if (m.verified) "OK" else "ADRES NIEPEWNY", if (m.verified) Tone.OK else Tone.WARN),
        CardItem("Odczytaj DID", "Pojedyncza wartość w hex i jako tekst.", "ODCZYT") { ui.askDidRead(m) },
        if (locked) null else CardItem("Restart modułu", "Ponowne uruchomienie sterownika bez odłączania akumulatora.", "ZAPIS", Tone.BAD) { ui.service.restart(m) }
    )
}
