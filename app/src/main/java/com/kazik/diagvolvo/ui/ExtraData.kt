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
class ExtraData(private val ui: MainActivity) {
    private val prefs = ui.getSharedPreferences("dodatkowe", Context.MODE_PRIVATE)
    // Symulacja ma osobną listę, żeby zmyślone parametry nie trafiły do prawdziwego auta.
    private val slot get() = if (ui.sim != null) "demo" else "auto"

    fun params(): List<ExtraParam> =
        prefs.getString(slot, "").orEmpty().lines().mapNotNull { ExtraParam.decode(it) }.distinctBy { it.key }

    private fun store(list: List<ExtraParam>) {
        prefs.edit().putString(slot, list.distinctBy { it.key }.joinToString("\n") { it.encode() }).apply()
        ui.showLive()
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    fun menu() {
        if (ui.car == null) return ui.toast("Najpierw połącz się z autem")
        if (ui.recording()) return ui.toast("Najpierw zatrzymaj nagrywanie")
        AlertDialog.Builder(ui).setTitle("Więcej danych rzeczywistych")
            .setItems(arrayOf("Wykryj dane Volvo EDC16", "Stan i prąd akumulatora (CEM)", "Szukaj zmieniających się danych",
                "Dodaj własny parametr", "Usuń dodatkowe parametry")) { _, i ->
                when (i) { 0 -> detect(); 1 -> battery(); 2 -> hunt(); 3 -> edit(0x7E0, null); 4 -> remove() }
            }.show()
    }

    private fun detect() = ui.confirm("Wykryj dane Volvo EDC16", "Uruchom silnik i zostaw go na biegu jałowym, na postoju.\n\n" +
        "Aplikacja tylko czyta. Porówna dane z tablicy dla EDC16C31 (Volvo V50) z odczytem OBD i włączy je tylko wtedy, gdy się zgodzą.") {
        ui.operation("Wykrywanie EDC16") { v ->
            val c = io { v.checkEdc16() }
            if (c == null) {
                ui.info("Brak protokołu D2", "Silnik nie odpowiada w starszym protokole Volvo. Twój sterownik używa pewnie UDS, więc tablica z V50 się nie przyda.\n\n" +
                    "Użyj „Szukaj zmieniających się danych”.")
                return@operation
            }
            val table = c.compared.joinToString("\n") { x ->
                "${x.ref.pid.label}: Volvo ${formatValue(x.volvo)}, OBD ${x.obd?.let { formatValue(it) } ?: "brak"} " +
                    when (x.ok) { true -> "✓"; false -> "✗"; null -> "–" }
            }
            if (c.verdict == Edc16.Verdict.MISMATCH) {
                ui.info("Tablica nie pasuje", "Sterownik odpowiada pod adresem %02X, ale wartości się nie zgadzają. Niczego nie dodano, bo dane byłyby fałszywe.\n\n".format(c.address) + table, share = true)
                return@operation
            }
            val sure = c.verdict == Edc16.Verdict.MATCH
            val found = Edc16.params(c.address, sure).filter { p ->
                ui.progress(p.name)
                io { try { v.extra(p) != null } catch (e: NoResponse) { false } catch (e: NegativeResponse) { false } }
            }
            store(params().filter { it.source != Source.D2 } + found)
            ui.info("Dodano parametrów: ${found.size}", (if (sure) "Wartości kontrolne zgadzają się z OBD. Pozostałe parametry pochodzą z tej samej tablicy, ale nie da się ich sprawdzić przez OBD."
                else "OBD milczy, więc nie było z czym porównać. Wartości wyglądają wiarygodnie, ale mają znak (?).") + "\n\n$table", share = true)
        }
    }

    private fun battery() = ui.operation("Akumulator (CEM)") { v ->
        val lines = mutableListOf<String>()
        val found = ExtraParam.BATTERY.filter { p ->
            val x = io { try { v.extra(p) } catch (e: NoResponse) { null } catch (e: NegativeResponse) { null } }
            lines += "${p.name}: ${x?.let { formatValue(it) + " " + p.unit } ?: "brak odpowiedzi"}"
            x != null
        }
        if (found.isNotEmpty()) store(params() + found)
        ui.info("Akumulator", lines.joinToString("\n") + if (found.isEmpty()) "\n\nTwój CEM nie podaje tych danych. Starsze roczniki mogą nie mieć czujnika akumulatora."
            else "\n\nDodano do Live ze znakiem (?), bo identyfikatory pochodzą z V70 P3 i nie są potwierdzone w S80.")
    }

    private fun hunt() {
        val ranges = listOf(0xD000..0xD1FF, 0x1000..0x11FF, 0x0100..0x02FF, 0xF400..0xF4FF)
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
