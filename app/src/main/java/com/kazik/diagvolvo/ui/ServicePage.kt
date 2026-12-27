package com.kazik.diagvolvo.ui

import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import androidx.appcompat.app.AlertDialog
import com.kazik.diagvolvo.elm.*
import com.kazik.diagvolvo.obd.*
import kotlinx.coroutines.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Zakładka Serwis: kodowanie, adaptacje i funkcje serwisowe. */
class ServicePage(private val ui: MainActivity) {
    private val prefs = ui.getSharedPreferences("serwis", Context.MODE_PRIVATE)
    private val backupFile get() = File(ui.filesDir, "kopie.tsv")
    private val snapshots get() = File(ui.filesDir, "zrzuty").apply { mkdirs() }

    private fun saved() = prefs.getString("procedury", "").orEmpty().lines().mapNotNull { Procedure.decode(it) }
    private fun store(list: List<Procedure>) =
        prefs.edit().putString("procedury", list.joinToString("\n") { it.encode() }).apply()

    fun cards(): List<CardItem> {
        val sim = ui.sim
        val out = mutableListOf<CardItem>()
        if (sim != null) out += CardItem("Symulacja: ${sim.drive.label}",
            "Dotknij, aby zmienić stan auta. Kodowanie wymaga samego zapłonu.", "DEMO", Tone.WARN) {
            sim.drive = SimulatorLink.Drive.values().let { it[(sim.drive.ordinal + 1) % it.size] }
            ui.renderService()
        }
        out += CardItem("Raport zdrowia auta", "DPF i liczba wypalań, kody wtryskiwaczy, akumulator, skrzynia, przebieg i serwis.", "ODCZYT", Tone.OK) { health() }
        out += CardItem("Konfiguracja auta", "Silnik, skrzynia, zbiornik, tempomat, interwał serwisowy zapisane w CEM.", "ODCZYT", Tone.OK) { config() }
        out += CardItem("Kodowanie", "Odczyt i zmiana wartości DID w module. Przed zapisem powstaje kopia, po zapisie jest odczyt kontrolny.",
            "ZAPIS", Tone.BAD) { pickModule("Kodowanie: wybierz moduł") { m -> askDid(m) } }
        out += CardItem("Kopie zapasowe kodowania", "Przywróć wartość sprzed zmiany.") { showBackups() }
        out += CardItem("Porównaj zrzuty konfiguracji", "Pokazuje, które bajty zmieniły się między zrzutami. Zrzut zrobisz w Moduły → moduł → Kodowanie → Zrzut zakresu DID.") { compare() }
        out += CardItem("Restart modułu", "Ponowne uruchomienie sterownika bez odłączania akumulatora.", "ZAPIS", Tone.BAD) {
            pickModule("Restart: wybierz moduł") { m -> restart(m) }
        }
        out += CardItem("Test akumulatora i ładowania", "Zapisuje napięcie przez 30 s, także podczas rozruchu.") { battery() }
        out += CardItem("Reset interwału serwisowego", "Przyciskami w aucie, bez komputera.", "INSTRUKCJA", Tone.OK) { ui.info("Reset interwału serwisowego", RESET) }
        out += CardItem("Wymiana tylnych klocków (EPB)", "Cofnięcie tłoczka bez trybu serwisowego.", "INSTRUKCJA", Tone.OK) { ui.info("Tylne klocki z hamulcem elektrycznym", EPB) }
        Procedure.merge(saved()).mapTo(out) { card(it) }
        out += CardItem("Dodaj własną procedurę", "Funkcja serwisowa lub adaptacja, której kod znasz.") {
            edit(Procedure("u" + System.currentTimeMillis(), "", false, 0x7E0, Bus.HS, Engine.OFF))
        }
        return out
    }

    private fun card(p: Procedure): CardItem {
        val kind = if (p.adaptation) "Adaptacja" else "Funkcja serwisowa"
        return CardItem(p.name, "$kind · moduł %03X (${p.bus}) · silnik ${p.engine.label}".format(p.tx) +
            (p.routine?.let { "\nProcedura %04X".format(it) } ?: "\nVolvo nie publikuje kodu tej procedury. Dotknij, aby go wpisać."),
            if (p.routine == null) "BRAK KODU" else "ZAPIS", if (p.routine == null) Tone.WARN else Tone.BAD) {
            if (p.routine == null) edit(p) else actions(p)
        }
    }

    fun procedures(m: EcuModule, adaptation: Boolean) =
        Procedure.merge(saved()).filter { it.tx == m.tx && it.adaptation == adaptation }.map { card(it) }

    fun addProcedure(m: EcuModule, adaptation: Boolean) =
        CardItem(if (adaptation) "Dodaj adaptację" else "Dodaj sterowanie elementem", "Procedura, której kod znasz z pewnego źródła.") {
            edit(Procedure("u" + System.currentTimeMillis(), "", adaptation, m.tx, m.bus, Engine.OFF), m)
        }

    fun restart(m: EcuModule) = guarded("Restart ${m.name}", Engine.OFF, "Moduł na chwilę przestanie działać.") { v ->
        io { v.reset(m) }
        ui.info("Restart ${m.name}", "Wysłano. Odczekaj 10 sekund przed kolejną operacją.")
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    /** Kontrola stanu auta, potwierdzenie, ponowna kontrola i dopiero wtedy operacja. */
    private fun guarded(title: String, engine: Engine, text: String, block: suspend CoroutineScope.(Vehicle) -> Unit) =
        ui.operation(title) { v ->
            val known = io { v.requireState(engine) }
            ui.confirm(title, text + "\n\n" + if (known) "Auto stoi, silnik ${engine.label}: sprawdzone."
                else "NIE UDAŁO SIĘ sprawdzić obrotów i prędkości. Kontynuuj tylko, jeśli auto stoi, a silnik jest ${engine.label}.") {
                ui.operation(title) { w -> io { w.requireState(engine) }; block(w) }
            }
        }

    private fun pickModule(title: String, then: (EcuModule) -> Unit) {
        val v = ui.car ?: return ui.toast("Najpierw połącz się z adapterem")
        val list = v.found.filter { it.tx !in Vehicle.PROTECTED }
        if (list.isEmpty()) return ui.toast("Najpierw przeskanuj moduły")
        AlertDialog.Builder(ui).setTitle(title)
            .setItems(list.map { "${it.name} – ${it.title}" }.toTypedArray()) { _, i -> then(list[i]) }.show()
    }

    // --------------------------------------------------------------- odczyty

    private fun health() = ui.operation("Raport zdrowia") { v ->
        val h = io { v.health { t -> ui.runOnUiThread { ui.progress(t) } } }
        ui.info("Raport zdrowia auta", if (h.isEmpty()) "Żaden moduł nie podał tych danych. Twój rocznik może używać innych identyfikatorów." else
            h.groupBy { it.first.group }.entries.joinToString("\n\n") { (g, l) -> g + "\n" + l.joinToString("\n") { "${it.first.label}: ${it.second}" } } +
                "\n\nIdentyfikatory pochodzą z V60 D3 (2012). Jeśli wartość wygląda nierealnie, nie ufaj jej." +
                (if (v.session.autoSwitch) "" else " Przebieg i serwis wymagają MS-CAN."), share = h.isNotEmpty())
    }

    fun config() = ui.operation("Konfiguracja auta") { v ->
        val cem = Vehicle.MODULES.first { it.name == "CEM" }
        val d = io { v.readDid(cem, P3.CONFIG_DID) }
        val c = P3.decodeConfig(d)
        ui.info("Konfiguracja auta", if (c == null) "CEM odpowiedział (${d.size} bajtów), ale układ danych jest inny niż w znanym P3, więc go nie tłumaczę.\n\n${d.hex()}"
            else c.joinToString("\n") { "${it.first}: ${it.second}" } + "\n\nSuma kontrolna się zgadza.\n\n${d.hex()}", share = true)
    }

    // -------------------------------------------------------------- kodowanie

    fun askDid(m: EcuModule) = ui.prompt("DID w module ${m.name}", "np. DA01") { t ->
        val did = t.toIntOrNull(16)
        if (did == null || did !in 0..0xFFFF) ui.toast("Podaj liczbę szesnastkową 0000–FFFF")
        else ui.operation("Odczyt DID") { v -> editDid(m, did, io { v.readDid(m, did) }) }
    }

    private fun editDid(m: EcuModule, did: Int, old: IntArray) {
        val et = field("bajty w hex", old.hex())
        AlertDialog.Builder(ui).setTitle("${m.name} · DID %04X".format(did))
            .setMessage("Teraz: ${old.hex()}\nTekst: ${Vehicle.asText(old)}\n\nZmieniaj tylko bajty, których znaczenie znasz.")
            .setView(et).setNegativeButton("Anuluj", null)
            .setPositiveButton("Dalej") { _, _ ->
                val new = parseHex(et.text.toString())
                when {
                    new == null -> ui.toast("Błędny zapis hex")
                    new.size != old.size -> ui.toast("Musi być dokładnie ${old.size} bajtów")
                    new == old.toList() -> ui.toast("Nic nie zmieniono")
                    else -> write(m, did, old.toList(), new)
                }
            }.show()
    }

    private fun write(m: EcuModule, did: Int, old: List<Int>, new: List<Int>) {
        val changes = old.zip(new).withIndex().filter { it.value.first != it.value.second }
            .joinToString("\n") { (i, p) -> "bajt $i: %02X → %02X".format(p.first, p.second) }
        val warn = if (m.verified) "" else "\n\nAdres modułu nie jest potwierdzony - to może być inny sterownik."
        guarded("Kodowanie ${m.name} %04X".format(did), Engine.OFF,
            "$changes$warn\n\nZły kod może wyłączyć funkcje auta. Podłącz prostownik lub zadbaj o naładowany akumulator.") { v ->
            val now = io { v.readDid(m, did) }.toList()
            if (now != old) throw Refused("wartość w module zmieniła się od odczytu - zacznij od nowa")
            val vin = io { try { v.vin() } catch (e: NoResponse) { "" } catch (e: NegativeResponse) { "" } catch (e: BusError) { "" } }
            // Kopia musi istnieć, zanim cokolwiek zostanie wysłane.
            io { backupFile.appendText(Backup(System.currentTimeMillis(), vin, m.name, m.tx, m.bus, did, old).encode() + "\n") }
            try {
                withContext(NonCancellable) { io { v.writeDid(m, did, new.toIntArray()) } }
                ui.info("Zapisano", "Odczyt kontrolny potwierdził nową wartość:\n${new.toIntArray().hex()}\n\n" +
                    "Jeśli zmiany nie widać, zrestartuj moduł albo wyłącz i włącz zapłon.")
            } catch (e: NegativeResponse) {
                ui.info("Moduł odmówił zapisu", (e.message ?: "") + if (e.code == 0x33)
                    "\n\nTen DID chroni kod zabezpieczający Volvo. Aplikacja go nie omija; taką zmianę zrobi VIDA lub warsztat." else "")
            }
        }
    }

    fun showBackups(only: EcuModule? = null) {
        val list = if (backupFile.exists()) backupFile.readLines().mapNotNull { Backup.decode(it) }.reversed()
            .filter { only == null || (it.tx == only.tx && it.bus == only.bus) } else emptyList()
        if (list.isEmpty()) return ui.toast("Brak kopii. Powstają automatycznie przed każdym zapisem.")
        AlertDialog.Builder(ui).setTitle("Przywróć wartość")
            .setItems(list.map { "${date(it.time)}  ${it.module} %04X\n${it.data.toIntArray().hex()}".format(it.did) }.toTypedArray()) { _, i ->
                val b = list[i]
                ui.operation("Przywracanie") { v ->
                    if (b.vin.isNotEmpty() && b.vin != io { v.vin() }) throw Refused("kopia pochodzi z innego auta (${b.vin})")
                    val m = (v.found + Vehicle.MODULES).firstOrNull { it.tx == b.tx && it.bus == b.bus }
                        ?: EcuModule(b.module, "Nieznany moduł", b.tx, b.bus)
                    val now = io { v.readDid(m, b.did) }.toList()
                    when {
                        now == b.data -> ui.toast("Moduł ma już tę wartość")
                        now.size != b.data.size -> throw Refused("długość danych w module jest inna niż w kopii")
                        // Okno czeka, aż ta operacja się skończy; write() uruchamia następną.
                        else -> ui.confirm("Przywrócić wartość?", "Teraz: ${now.toIntArray().hex()}\nZ kopii: ${b.data.toIntArray().hex()}") {
                            write(m, b.did, now, b.data)
                        }
                    }
                }
            }.show()
    }

    fun saveSnapshot(m: EcuModule, values: Map<Int, IntArray>): String {
        val name = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date()) + "_${m.name}_${m.bus}.txt"
        File(snapshots, name).writeText(Snapshot.encode(values))
        return name
    }

    fun compare(only: EcuModule? = null) {
        val files = snapshots.listFiles().orEmpty().filter { only == null || it.name.endsWith("_${only.name}_${only.bus}.txt") }.sortedBy { it.name }
        if (files.size < 2) return ui.toast("Potrzebne są co najmniej dwa zrzuty tego samego modułu")
        val picked = BooleanArray(files.size)
        AlertDialog.Builder(ui).setTitle("Zaznacz dwa zrzuty")
            .setMultiChoiceItems(files.map { it.name }.toTypedArray(), picked) { _, i, on -> picked[i] = on }
            .setNegativeButton("Anuluj", null)
            .setPositiveButton("Porównaj") { _, _ ->
                val two = files.filterIndexed { i, _ -> picked[i] }
                fun module(f: File) = f.name.split("_", limit = 3).last()
                if (two.size != 2) ui.toast("Zaznacz dokładnie dwa zrzuty")
                else if (module(two[0]) != module(two[1])) ui.toast("To zrzuty różnych modułów")
                else ui.info("Różnice", Snapshot.diff(two[0].readText(), two[1].readText()), share = true)
            }.show()
    }

    // -------------------------------------------------------------- procedury

    private fun actions(p: Procedure) {
        AlertDialog.Builder(ui).setTitle(p.name).setItems(arrayOf("Uruchom", "Edytuj", "Usuń kod")) { _, i ->
            when (i) {
                0 -> run(p)
                1 -> edit(p)
                2 -> ui.confirm("Usunąć?", p.name) { store(saved().filter { it.id != p.id }); ui.renderService() }
            }
        }.show()
    }

    private fun run(p: Procedure) {
        val v0 = ui.car ?: return ui.toast("Najpierw połącz się z adapterem")
        val m = (v0.found + Vehicle.MODULES).firstOrNull { it.tx == p.tx && it.bus == p.bus }
            ?: EcuModule("%03X".format(p.tx), "Nieznany moduł", p.tx, p.bus)
        val heat = if (p.id == "dpf") "\n\nSpaliny i wydech będą bardzo gorące. Tylko na zewnątrz, z dala od suchej trawy i materiałów palnych. Nie odchodź od auta." else ""
        guarded(p.name, p.engine, "${p.request(1).hex()} → ${m.name}\n\nAplikacja nie wie, co robi ten kod w Twoim aucie. " +
            "Uruchom tylko kod z pewnego źródła dla S80 D5.$heat\n\n„Przerwij” zatrzymuje procedurę.") { v ->
            io { v.startRoutine(m, p) }
            var last: IntArray? = null
            val begin = System.currentTimeMillis()
            try {
                while (isActive) {
                    last = io { v.routineResult(m, p) } ?: last
                    // Auto nie może ruszyć w trakcie procedury.
                    if (p.bus == Bus.HS || v.session.autoSwitch) io { v.requireState(p.engine) }
                    ui.progress("${p.name}: ${(System.currentTimeMillis() - begin) / 1000} s, wynik: ${last?.hex() ?: "brak"}")
                    delay(1500)
                }
            } finally {
                withContext(NonCancellable) {
                    val end = try { io { v.stopRoutine(m, p) }; "Wysłano polecenie zatrzymania, moduł je potwierdził." }
                        catch (e: Exception) { "Zatrzymanie niepotwierdzone (${e.message}). Moduł sam kończy sesję po kilku sekundach bez łączności; w razie wątpliwości wyłącz zapłon." }
                    ui.info(p.name, "$end\n\nOstatni wynik: ${last?.hex() ?: "moduł nie podał"}")
                }
            }
        }
    }

    private fun edit(p: Procedure, own: EcuModule? = null) {
        // Nieznany moduł z pełnego skanu musi być na liście, inaczej kod trafiłby do ECM.
        val target = own ?: Vehicle.MODULES.firstOrNull { it.tx == p.tx && it.bus == p.bus } ?: EcuModule("%03X".format(p.tx), "Nieznany moduł", p.tx, p.bus)
        val modules = (Vehicle.MODULES + target).distinct().filter { it.tx !in Vehicle.PROTECTED }
        val name = field("Nazwa", p.name).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val module = Spinner(ui).apply {
            adapter = ArrayAdapter(ui, android.R.layout.simple_spinner_dropdown_item, modules.map { "${it.name} – ${it.title}" })
            setSelection(modules.indexOfFirst { it.tx == p.tx && it.bus == p.bus }.coerceAtLeast(0))
        }
        val routine = field("Identyfikator procedury (4 znaki hex)", p.routine?.let { "%04X".format(it) }.orEmpty())
        val data = field("Dodatkowe dane hex (opcjonalnie)", p.data.toIntArray().hex())
        val adapt = CheckBox(ui).apply { text = "To adaptacja"; isChecked = p.adaptation }
        val engine = CheckBox(ui).apply { text = "Wymaga pracującego silnika"; isChecked = p.engine == Engine.RUNNING }
        AlertDialog.Builder(ui).setTitle("Procedura UDS 31")
            .setMessage("Wpisz kod z pewnego źródła, np. z podsłuchu sesji VIDA na takim samym aucie.")
            .setView(form(name, module, routine, data, adapt, engine)).setNegativeButton("Anuluj", null)
            .setPositiveButton("Zapisz") { _, _ ->
                val r = routine.text.toString().trim().toIntOrNull(16)
                val d = parseHex(data.text.toString())
                val m = modules[module.selectedItemPosition]
                if (name.text.isBlank() || r == null || r !in 0..0xFFFF || d == null || d.size > 64) ui.toast("Uzupełnij nazwę i poprawny kod hex")
                else {
                    val n = p.copy(name = name.text.toString().trim(), adaptation = adapt.isChecked, tx = m.tx, bus = m.bus,
                        engine = if (engine.isChecked) Engine.RUNNING else Engine.OFF, routine = r, data = d)
                    val no = Vehicle.refusal(n.tx, n.request(1))
                    if (no != null) ui.info("Nie zapisano", no)
                    else { store(saved().filter { it.id != p.id } + n); ui.renderService() }
                }
            }.show()
    }

    fun battery() = ui.operation("Test akumulatora") { v ->
        ui.toast("Uruchom silnik w ciągu 30 sekund")
        val u = mutableListOf<Double>()
        val end = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < end) {
            ensureActive()
            val x = io { v.session.rawAt("ATRV") }.firstNotNullOfOrNull { Regex("\\d+\\.\\d+").find(it)?.value?.toDoubleOrNull() }
            if (x != null) { u += x; ui.progress("Napięcie: ${formatValue(x)} V, minimum: ${formatValue(u.min())} V") }
            delay(100)
        }
        ui.info("Akumulator i ładowanie", if (u.isEmpty()) "Adapter nie podał napięcia." else
            "Na początku: ${u.first()} V\nMinimum: ${u.min()} V\nNa końcu: ${u.last()} V\n\n" +
                "Orientacyjnie: w spoczynku ok. 12,4–12,8 V, podczas rozruchu powyżej ok. 9,6 V, z pracującym silnikiem ok. 13,5–14,8 V.\n\n" +
                "Tani adapter mierzy z błędem i może nie złapać krótkiego spadku. Przed wymianą akumulatora sprawdź go miernikiem.")
    }

    // ------------------------------------------------------------------ widok

    private fun date(t: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(t))

    private fun field(hint: String, value: String) = EditText(ui).apply {
        this.hint = hint
        setText(value)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }

    private fun form(vararg views: View) = ScrollView(ui).apply {
        addView(LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, 0, p, 0)
            views.forEach { addView(it) }
        })
    }

    private companion object {
        const val RESET = "Zamknij drzwi, maskę i bagażnik. Nie wciskaj hamulca.\n\n" +
            "1. Pokaż na wyświetlaczu licznik T1.\n" +
            "2. Naciśnij krótko START, aby włączyć stacyjkę (pozycja I).\n" +
            "3. Wciśnij i trzymaj przycisk zerowania licznika dziennego.\n" +
            "4. Trzymając go, przytrzymaj START przez kilka sekund, aż włączy się zapłon (pozycja II). Silnik ma pozostać zgaszony.\n" +
            "5. Puść START, dalej trzymaj zerowanie licznika.\n" +
            "6. Gdy po około 10 sekundach lampka informacyjna zacznie migać, od razu puść przycisk.\n\n" +
            "Może się udać dopiero za kolejnym razem. Opis pochodzi z forów właścicieli XC70 i V70 z 2008 r.; część osób pisze, że u nich pomogła dopiero VIDA."
        const val EPB = "Dla osób, które umieją bezpiecznie naprawiać hamulce.\n\n" +
            "1. Zablokuj przednie koła, zwolnij hamulec postojowy i wyłącz zapłon. Oprzyj auto na podstawkach.\n" +
            "2. Odłącz wtyczkę silniczka hamulca przy zacisku.\n" +
            "3. Odkręć silniczek od zacisku. Odsłoni się wałek tłoczka.\n" +
            "4. Cofnij mechanizm, obracając wałek końcówką Torx T40, a potem wciśnij tłoczek ściskiem.\n" +
            "5. Wymień klocki, przykręć silniczek i podłącz wtyczkę.\n" +
            "6. Przed jazdą pompuj pedałem, aż stwardnieje. Zaciągnij i zwolnij hamulec postojowy kilka razy i sprawdź, czy nie ma komunikatu o usterce.\n\n" +
            "Nie używaj hamulca postojowego przy zdjętym silniczku lub zacisku.\n\nŹródło: poradnik FCP Euro dla Volvo P3 (fcpeuro.com, „How To Reset A Volvo Electronic Parking Brake Without VIDA”)."
    }
}
