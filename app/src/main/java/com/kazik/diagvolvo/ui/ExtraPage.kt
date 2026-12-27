package com.kazik.diagvolvo.ui

import android.content.Context
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import androidx.appcompat.app.AlertDialog
import com.kazik.diagvolvo.elm.*
import com.kazik.diagvolvo.obd.*
import kotlinx.coroutines.*

/** Parametry live spoza standardu OBD: Volvo EDC16, DID-y modułów i własne wzory. */
class ExtraPage(private val ui: MainActivity) {
    private val prefs = ui.getSharedPreferences("dodatkowe", Context.MODE_PRIVATE)
    // Symulacja ma osobną listę, żeby zmyślone parametry nie trafiły do prawdziwego auta.
    private val slot get() = if (ui.sim != null) "demo" else "auto"

    fun params(): List<ExtraParam> =
        prefs.getString(slot, "").orEmpty().lines().mapNotNull { ExtraParam.decode(it) }.map { P3.refresh(it) }.distinctBy { it.key }

    private fun store(list: List<ExtraParam>) {
        prefs.edit().putString(slot, list.distinctBy { it.key }.joinToString("\n") { it.encode() }).apply()
        ui.showLive()
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    fun menu() {
        if (ui.car == null) return ui.toast("Najpierw połącz się z autem")
        if (ui.recording()) return ui.toast("Najpierw zatrzymaj nagrywanie")
        AlertDialog.Builder(ui).setTitle("Więcej danych rzeczywistych")
            .setItems(arrayOf("Wykryj dane Volvo", "Szukaj zmieniających się danych",
                "Dodaj własny parametr", "Usuń dodatkowe parametry")) { _, i ->
                when (i) { 0 -> detect(); 1 -> hunt(); 2 -> edit(0x7E0, null); 3 -> remove() }
            }.show()
    }

    private fun detect() = ui.confirm("Wykryj dane Volvo", "Uruchom silnik i zostaw go na biegu jałowym, na postoju.\n\n" +
        "Aplikacja tylko czyta. Dane silnika włączy dopiero, gdy zgodzą się z odczytem OBD. Potrwa to około minuty.") {
        ui.operation("Wykrywanie danych") { v ->
            val found = mutableListOf<ExtraParam>()
            val report = StringBuilder()
            suspend fun answering(list: List<ExtraParam>): List<ExtraParam> = list.filter { p ->
                ensureActive()
                ui.progress(p.name)
                io { try { v.extra(p) != null } catch (e: NoResponse) { false } catch (e: NegativeResponse) { false } catch (e: BusError) { false } }
            }
            suspend fun engine(name: String, c: Vehicle.Edc16Check, params: (Boolean) -> List<ExtraParam>) {
                report.append("SILNIK – $name\n")
                c.compared.forEach { x ->
                    report.append("${x.ref.pid.label}: Volvo ${formatValue(x.volvo)}, OBD ${x.obd?.let { formatValue(it) } ?: "brak"} ${when (x.ok) { true -> "✓"; false -> "✗"; null -> "–" }}\n")
                }
                if (c.verdict == Edc16.Verdict.MISMATCH) report.append("Wartości się nie zgadzają, więc nic nie dodano.\n\n")
                else {
                    val ok = answering(params(c.verdict == Edc16.Verdict.MATCH))
                    found += ok
                    report.append("Dodano: ${ok.size}" + (if (c.verdict == Edc16.Verdict.UNSURE) " (niepewne, OBD milczy)" else "") + "\n\n")
                }
            }
            val p3 = io { v.checkP3() }
            if (p3 != null) engine("dane P3 (UDS)", p3) { sure -> P3.ECM.map { it.copy(sure = sure) } }
            if (found.isEmpty()) {
                val d2 = io { v.checkEdc16() }
                if (d2 != null) engine("dane EDC16C31 (D2)", d2) { sure -> Edc16.params(d2.address, sure) }
                else if (p3 == null) report.append("SILNIK\nBrak odpowiedzi w obu protokołach Volvo. Użyj „Szukaj zmieniających się danych”.\n\n")
            }
            val other = answering(P3.OTHER.filter { it.bus == Bus.HS || v.session.autoSwitch })
            found += other
            report.append("INNE MODUŁY\nDodano: ${other.size} z ${P3.OTHER.size}. Mają znak (?), bo nie ma ich z czym porównać.")
            store(params().filter { p -> p.source != Source.D2 && (P3.ECM + P3.OTHER).none { it.tx == p.tx && it.id == p.id } } + found)
            ui.info("Dodano parametrów: ${found.size}", report.toString() +
                if (found.isEmpty()) "" else "\n\nWybierz potrzebne w Live → Wybierz. Im mniej, tym szybsze odświeżanie.", share = true)
        }
    }

    private fun hunt() {
        val ranges = listOf(0xD900..0xDBFF, 0xD000..0xD1FF, 0x1000..0x11FF, 0x0100..0x02FF, 0xF400..0xF4FF)
        AlertDialog.Builder(ui).setTitle("Zakres DID w sterowniku silnika")
            .setItems(ranges.map { "%04X–%04X".format(it.first, it.last) }.toTypedArray() + "Inny zakres…") { _, i ->
                if (i < ranges.size) hunt(ranges[i])
                else ui.prompt("Zakres DID", "np. D200-D3FF") { t ->
                    val p = t.split("-").mapNotNull { it.trim().toIntOrNull(16) }
                    if (p.size != 2 || p[0] !in 0..p[1] || p[1] > 0xFFFF) ui.toast("Podaj zakres, np. D200-D3FF") else hunt(p[0]..p[1])
                }
            }.show()
    }

    private fun hunt(range: IntRange) = ui.operation("Szukanie danych") { v ->
        val ecm = Vehicle.MODULES.first { it.tx == Vehicle.ECM }
        fun read(did: Int) = try { v.readDid(ecm, did) } catch (e: NoResponse) { null } catch (e: NegativeResponse) { null }
        val first = linkedMapOf<Int, IntArray>()
        for (d in range) {
            ensureActive()
            ui.progress("DID %04X / %04X, znaleziono: ${first.size}".format(d, range.last))
            io { read(d) }?.let { first[d] = it }
        }
        val changed = linkedMapOf<Int, IntArray>()
        repeat(3) { n ->
            ui.progress("Sprawdzanie zmian ${n + 1}/3 - dodaj lekko gazu na postoju")
            for ((d, old) in first) {
                ensureActive()
                val now = io { read(d) } ?: continue
                if (!now.contentEquals(old)) changed[d] = now
            }
        }
        if (changed.isEmpty()) return@operation ui.info("Szukanie danych",
            "Odpowiedziało DID: ${first.size}, żaden się nie zmienił. Spróbuj z pracującym silnikiem albo w innym zakresie.")
        val ids = changed.keys.toList()
        AlertDialog.Builder(ui).setTitle("Zmieniające się DID: ${ids.size}")
            .setItems(ids.map { d -> "%04X:  %s → %s".format(d, first.getValue(d).hex(), changed.getValue(d).hex()) }.toTypedArray()) { _, i -> edit(Vehicle.ECM, ids[i]) }
            .setPositiveButton("Zamknij", null)
            .setNeutralButton("Udostępnij") { _, _ -> ui.share(ids.joinToString("\n") { "%04X %s".format(it, changed.getValue(it).hex()) }) }
            .show()
    }

    private fun edit(tx: Int, did: Int?) {
        fun field(hint: String, value: String) = EditText(ui).apply {
            this.hint = hint; setText(value)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val modules = Vehicle.MODULES
        val module = Spinner(ui).apply {
            adapter = ArrayAdapter(ui, android.R.layout.simple_spinner_dropdown_item, modules.map { "${it.name} – ${it.title}" })
            setSelection(modules.indexOfFirst { it.tx == tx })
        }
        val name = field("Nazwa", did?.let { "DID %04X".format(it) }.orEmpty())
        val id = field("DID, np. D010", did?.let { "%04X".format(it) }.orEmpty())
        val formula = field("Wzór, np. X/10-40", "X")
        val unit = field("Jednostka", "")
        val min = field("Minimum paska", "0")
        val max = field("Maksimum paska", "65535")
        val form = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, 0, p, 0)
            listOf(name, module, id, formula, unit, min, max).forEach { addView(it) }
        }
        AlertDialog.Builder(ui).setTitle("Własny parametr")
            .setMessage("A, B, C to kolejne bajty odpowiedzi, X to cała wartość, S to wartość ze znakiem.")
            .setView(ScrollView(ui).apply { addView(form) }).setNegativeButton("Anuluj", null)
            .setPositiveButton("Dodaj") { _, _ ->
                val m = modules[module.selectedItemPosition]
                val d = id.text.toString().trim().toIntOrNull(16)
                val lo = min.text.toString().replace(',', '.').toDoubleOrNull()
                val hi = max.text.toString().replace(',', '.').toDoubleOrNull()
                if (name.text.isBlank() || d == null || d !in 0..0xFFFF || lo == null || hi == null || hi <= lo) ui.toast("Uzupełnij nazwę, DID i zakres paska")
                else if (Formula.parse(formula.text.toString()) == null) ui.toast("Błędny wzór")
                else {
                    val p = ExtraParam(name.text.toString().trim(), unit.text.toString().trim(), lo, hi, Source.DID, m.tx, m.bus, d, formula.text.toString().trim(), true)
                    store(params() + p)
                    ui.toast("Dodano do Live")
                }
            }.show()
    }

    private fun remove() {
        val list = params()
        if (list.isEmpty()) return ui.toast("Brak dodatkowych parametrów")
        val on = BooleanArray(list.size)
        AlertDialog.Builder(ui).setTitle("Usuń parametry")
            .setMultiChoiceItems(list.map { it.label }.toTypedArray(), on) { _, i, c -> on[i] = c }
            .setNegativeButton("Anuluj", null)
            .setPositiveButton("Usuń zaznaczone") { _, _ -> store(list.filterIndexed { i, _ -> !on[i] }) }.show()
    }
}
