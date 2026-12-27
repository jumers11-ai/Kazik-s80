package com.kazik.diagvolvo.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.kazik.diagvolvo.BuildConfig
import com.kazik.diagvolvo.R
import com.kazik.diagvolvo.databinding.ActivityMainBinding
import com.kazik.diagvolvo.elm.*
import com.kazik.diagvolvo.obd.*
import kotlinx.coroutines.*
import java.io.IOException
import java.text.DateFormat
import java.util.Date

class MainActivity : AppCompatActivity() {

    private lateinit var ui: ActivityMainBinding
    private val liveAdapter = LiveAdapter()
    private val moduleAdapter = CardAdapter()
    private val dtcAdapter = CardAdapter()
    private val serviceAdapter = CardAdapter()
    internal lateinit var service: ServicePage
        private set
    internal lateinit var extra: ExtraPage
        private set
    private lateinit var modulePage: ModulePage
    private val recorder = TripRecorder(this)
    private val prefs by lazy { getSharedPreferences("live", MODE_PRIVATE) }

    private var devices: List<BluetoothDevice> = emptyList()
    internal var car: Vehicle? = null
        private set
    /** Symulowane auto albo null przy prawdziwym adapterze. */
    internal var sim: SimulatorLink? = null
        private set
    private var livePids: List<ObdPid> = emptyList()
    private var tab = 0

    private var pollJob: Job? = null
    private var opJob: Job? = null

    private val idents = mutableMapOf<EcuModule, String>()
    private var dtcs: List<Dtc> = emptyList()
    private var dtcNotes: List<String> = emptyList()
    private var dtcRead = false
    private val console = ArrayDeque<String>()

    private val askPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshDevices() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)

        ui.rvLive.layoutManager = GridLayoutManager(this, 2)
        ui.rvLive.itemAnimator = null // bez migotania przy ciągłym odświeżaniu
        ui.rvLive.adapter = liveAdapter
        ui.rvModules.layoutManager = LinearLayoutManager(this)
        ui.rvModules.adapter = moduleAdapter
        ui.rvDtc.layoutManager = LinearLayoutManager(this)
        ui.rvDtc.adapter = dtcAdapter
        service = ServicePage(this)
        extra = ExtraPage(this)
        modulePage = ModulePage(this)
        ui.btnModuleBack.setOnClickListener { modulePage.back() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Z danych otwartych w module wracamy do modułu, a stamtąd do listy.
                if (tab == 0 && modulePage.module != null) return showTab(1)
                if (tab == 1 && modulePage.back()) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })
        ui.btnMore.setOnClickListener { extra.menu() }
        ui.rvService.layoutManager = LinearLayoutManager(this)
        ui.rvService.adapter = serviceAdapter

        tabs().forEachIndexed { i, b -> b.setOnClickListener { showTab(i) } }
        ui.btnRefresh.setOnClickListener { checkPermission() }
        ui.btnConnect.setOnClickListener { if (car == null) connect() else disconnect() }
        ui.tvStatus.setOnClickListener { if (car != null && livePids.isEmpty()) retryEcm() }
        ui.btnMenu.setOnClickListener { showMenu() }
        ui.btnScan.setOnClickListener { scan(full = false) }
        ui.btnProbe.setOnClickListener { confirmProbe() }
        ui.btnReadDtc.setOnClickListener { readDtcs() }
        ui.btnClearDtc.setOnClickListener { chooseClear() }
        ui.btnFreeze.setOnClickListener { readFreezeFrame() }
        ui.btnPick.setOnClickListener { pickLive() }
        ui.btnRecord.setOnClickListener { toggleRecording() }
        ui.btnLogs.setOnClickListener { recorder.showList() }
        ui.btnSend.setOnClickListener { sendConsole() }
        ui.btnCancel.setOnClickListener { opJob?.cancel() }

        showDisconnected()
        showTab(0)
        checkPermission()
    }

    override fun onDestroy() {
        recorder.stop()
        car?.session?.close()
        super.onDestroy()
    }

    // --------------------------------------------------- adaptery i połączenie

    private fun checkPermission() {
        val p = Manifest.permission.BLUETOOTH_CONNECT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) askPermission.launch(p)
        else refreshDevices()
    }

    @SuppressLint("MissingPermission")
    private fun refreshDevices() {
        val bt = getSystemService(BluetoothManager::class.java)?.adapter
        devices = try {
            if (bt?.isEnabled == true) bt.bondedDevices.toList() else emptyList()
        } catch (e: SecurityException) { emptyList() }
        // Adaptery OBD na początek listy.
        devices = devices.sortedByDescending { d ->
            val n = d.name.orEmpty()
            // Vgate ogłasza też nazwę "IOS-…" - to kanał BLE, z którym ta aplikacja się nie połączy.
            !n.contains("IOS", true) && listOf("OBD", "ELM", "VLINK", "VGATE", "KONNWEI").any { n.contains(it, true) }
        }
        val names = devices.map { it.name ?: it.address } + SimulatorLink.Kind.values().map { it.label }
        ui.spinnerDevices.adapter =
            ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        if (devices.isEmpty()) toast("Włącz Bluetooth i sparuj ELM327 w ustawieniach telefonu")
    }

    private fun connect() {
        val pos = ui.spinnerDevices.selectedItemPosition
        val device = devices.getOrNull(pos)
        val kind = SimulatorLink.Kind.values().getOrElse(pos - devices.size) { SimulatorLink.Kind.OBDLINK }
        ui.btnConnect.isEnabled = false
        ui.btnConnect.text = "Łączę…"
        lifecycleScope.launch {
            var link: ElmLink? = null
            try {
                val (v, pids) = withContext(Dispatchers.IO) {
                    val l = if (device == null) SimulatorLink(kind) else BluetoothLink(device)
                    link = l
                    val v = Vehicle(DiagSession(l, ::log).apply { open() })
                    // Adapter bywa gotowy, gdy auto śpi - połączenie ma sens także bez odpowiedzi ECM.
                    val pids = try { v.findEcm() }
                        catch (e: NoResponse) { null }
                        catch (e: BusError) { null }
                        catch (e: NegativeResponse) { emptySet() }
                    v to pids
                }
                car = v
                sim = link as? SimulatorLink
                setLivePids(pids)
                renderService()
                ui.btnConnect.text = "Rozłącz"
                status(if (pids == null) "● Brak ECM" else "● ${v.session.name}",
                    if (pids == null) Tone.WARN else Tone.OK)
                if (pids == null) ecmSilent()
                renderModules()
                poll()
            } catch (e: CancellationException) {
                link?.close()
                throw e
            } catch (e: Exception) {
                link?.close()
                showDisconnected()
                info("Nie udało się połączyć", e.message ?: e.toString())
            } finally {
                ui.btnConnect.isEnabled = true
            }
        }
    }

    private fun ecmSilent() {
        AlertDialog.Builder(this).setTitle("Sterownik silnika milczy")
            .setMessage("Adapter działa. Uruchom silnik i naciśnij „Spróbuj ponownie”.\n\n" +
                "Bez uruchamiania: włóż kluczyk i, nie dotykając hamulca, przytrzymaj START kilka sekund, aż zapalą się wszystkie kontrolki. Krótkie naciśnięcie włącza tylko pozycję I, w której silnik nie odpowiada.")
            .setPositiveButton("Spróbuj ponownie") { _, _ -> retryEcm() }
            .setNeutralButton("Test połączenia") { _, _ -> connectionTest() }
            .setNegativeButton("Zamknij", null).show()
    }

    private var ecmTried = 0L

    private fun ecmFound(pids: Set<Int>) {
        setLivePids(pids)
        status("● ${car?.session?.name.orEmpty()}", Tone.OK)
    }

    private fun visibleKeys(): Set<String> {
        val lm = ui.rvLive.layoutManager as GridLayoutManager
        return liveAdapter.keys(lm.findFirstVisibleItemPosition(), lm.findLastVisibleItemPosition())
    }

    private fun retryEcm() = operation("Szukanie sterownika silnika") { v ->
        val pids = io { try { v.findEcm() } catch (e: NoResponse) { null } catch (e: BusError) { null } }
        if (pids == null) return@operation ecmSilent()
        ecmFound(pids)
        toast("Silnik odpowiada: ${v.session.ecmPath.label}")
    }

    private fun connectionTest() = operation("Test połączenia") { v ->
        val text = io { v.connectionTest { t -> runOnUiThread { progress(t) } } }
        info("Test połączenia", "${v.session.version} ${v.session.chip}\n$text", share = true)
    }

    private fun setLivePids(supported: Set<Int>?) {
        livePids = ObdPid.values().filter { supported != null && it.pid in supported }
        showLive()
    }

    private fun hasBoost() = ObdPid.MAP in livePids && ObdPid.BARO in livePids

    /** Wszystko, co obsługuje auto; doładowanie jest wyliczane z dwóch PID-ów. */
    private fun available(): List<LiveItem> {
        val items = livePids.map { LiveItem(it.name, it.label, it.unit, it.min, it.max, "ECM") }.toMutableList()
        if (hasBoost()) items.add(minOf(2, items.size), LiveItem(BOOST, "Doładowanie (MAP − atm.)", "bar", -1.0, 2.0, "ECM"))
        if (car != null) extra.params().mapTo(items) { LiveItem(it.key, it.label, it.unit, it.min, it.max, moduleOf(it), P3.texts(it)) }
        return items
    }

    private fun moduleOf(p: ExtraParam) = if (p.source == Source.D2) "ECM"
        else Vehicle.MODULES.firstOrNull { it.tx == p.tx && it.bus == p.bus }?.name ?: "%03X".format(p.tx)

    /** Moduł wybrany w Live; pusty oznacza wszystkie. */
    private fun moduleFilter(all: List<LiveItem>) =
        prefs.getString("modul", "").orEmpty().takeIf { m -> all.any { it.module == m } }.orEmpty()

    private fun setModule(name: String) {
        if (recorder.active) return toast("Najpierw zatrzymaj nagrywanie")
        prefs.edit().putString("modul", name).apply()
        showLive()
        ui.rvLive.scrollToPosition(0)
        poll()
    }

    private fun renderModuleFilter(all: List<LiveItem>) {
        val active = moduleFilter(all)
        val names = all.map { it.module }.distinct()
        ui.scrollModules.visibility = if (names.size < 2) View.GONE else View.VISIBLE
        ui.boxModules.removeAllViews()
        val dp = resources.displayMetrics.density
        for (n in listOf("") + names) {
            val on = n == active
            val b = Button(this, null, 0, if (on) R.style.PrimaryButton else R.style.GhostButton)
            b.text = if (n.isEmpty()) "Wszystkie" else "$n ${all.count { it.module == n }}"
            b.contentDescription = if (n.isEmpty()) "Wszystkie moduły" else "Tylko moduł $n"
            b.isSelected = on
            b.gravity = Gravity.CENTER
            b.setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
            b.setOnClickListener { setModule(n) }
            ui.boxModules.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (44 * dp).toInt())
                .apply { val m = (3 * dp).toInt(); setMargins(m, m, m, m) })
        }
    }

    internal fun recording() = recorder.active
    // Zapisujemy ukryte, a nie wybrane: PID-y nowego auta są wtedy domyślnie widoczne.
    private fun hidden(): Set<String> = prefs.getStringSet("ukryte", emptySet()).orEmpty()
    private fun shown(): List<LiveItem> {
        val h = hidden()
        val all = available()
        val module = moduleFilter(all)
        return all.filter { it.key !in h && (module.isEmpty() || it.module == module) }
    }

    internal fun showLive() {
        val items = shown()
        val all = available()
        renderModuleFilter(all)
        liveAdapter.submit(items)
        ui.tvLiveEmpty.text = when {
            car != null && all.isEmpty() -> "Silnik nie podaje danych OBD. Włącz zapłon albo użyj „Więcej”."
            car == null -> "Połącz się z autem. Zobaczysz tu parametry, które obsługuje sterownik silnika."
            items.isEmpty() -> "Nie wybrano żadnych danych. Naciśnij „Wybierz”."
            else -> "Wybrano ${items.size} z ${all.size}. Mniej danych to szybsze odświeżanie."
        }
    }

    private fun pickLive() {
        if (recorder.active) return toast("Najpierw zatrzymaj nagrywanie")
        val everything = available()
        if (everything.isEmpty()) return toast("Najpierw połącz się z autem")
        val module = moduleFilter(everything)
        val all = everything.filter { module.isEmpty() || it.module == module }
        val h = hidden()
        val on = BooleanArray(all.size) { all[it].key !in h }
        fun save(all: List<LiveItem>, selected: (Int) -> Boolean) {
            // Ustawienia PID-ów, których to auto nie zgłasza, zostają bez zmian.
            val keys = all.map { it.key }
            val next = h.filter { it !in keys }.toSet() + keys.filterIndexed { i, _ -> !selected(i) }
            prefs.edit().putStringSet("ukryte", next).apply()
            showLive()
            poll()
        }
        AlertDialog.Builder(this).setTitle(if (module.isEmpty()) "Dane rzeczywiste" else "Dane rzeczywiste: $module")
            .setMultiChoiceItems(all.map { it.label }.toTypedArray(), on) { _, i, c -> on[i] = c }
            .setPositiveButton("Pokaż") { _, _ -> save(all) { on[it] } }
            .setNegativeButton("Anuluj", null)
            .setNeutralButton("Zestawy") { _, _ ->
                val volvo = "Dane Volvo"
                val names = listOf("Wszystkie") + PRESETS.keys + volvo
                AlertDialog.Builder(this).setTitle("Zestawy danych").setItems(names.toTypedArray()) { _, n ->
                    val set = PRESETS[names[n]]
                    // Zestaw dotyczy całego auta, więc wraca widok wszystkich modułów.
                    val hits = everything.indices.filter { i -> if (names[n] == volvo) ':' in everything[i].key else set == null || everything[i].key in set }
                    if (hits.isEmpty()) toast("Auto nie obsługuje danych z tego zestawu") else {
                        prefs.edit().putString("modul", "").apply()
                        save(everything) { it in hits }
                    }
                }.show()
            }.show()
    }

    private fun toggleRecording() {
        if (recorder.active) return finishRecording()
        val v = car ?: return toast("Najpierw połącz się z autem")
        val items = shown()
        if (items.isEmpty()) return toast("Wybierz dane do nagrania")
        if (!hsReady(v)) return toast("Nagrywanie działa tylko na HS-CAN")
        recorder.start(items.map { LogColumn(it.key, it.label, it.unit) })
        if (!recorder.active) return
        ui.btnRecord.text = "■ Stop"
        toast("Nagrywam. Nie zamykaj aplikacji i nie wygaszaj ekranu.")
        poll()
    }

    private fun finishRecording() {
        val f = recorder.stop() ?: return
        ui.btnRecord.text = "● CSV"
        recorder.show(f)
    }

    internal fun renderService() {
        serviceAdapter.submit(service.cards())
        if (modulePage.module != null) renderModules()
    }

    private fun disconnect() {
        finishRecording()
        val v = car ?: return
        val op = opJob
        ui.btnConnect.isEnabled = false
        lifecycleScope.launch {
            pollJob?.cancelAndJoin()
            op?.cancelAndJoin() // procedura serwisowa musi zdążyć wysłać zatrzymanie
            v.session.close()
            if (car === v) showDisconnected()
            ui.btnConnect.isEnabled = true
        }
    }

    private fun showDisconnected() {
        finishRecording()
        car = null
        sim = null
        idents.clear()
        dtcs = emptyList(); dtcNotes = emptyList(); dtcRead = false
        setLivePids(null)
        renderModules()
        renderDtcs()
        renderService()
        ui.btnConnect.text = "Połącz"
        status("● Rozłączono", Tone.BAD)
    }

    private fun status(text: String, tone: Tone) {
        ui.tvStatus.text = text
        ui.tvStatus.setBackgroundResource(tone.bg)
        ui.tvStatus.setTextColor(getColor(tone.fg))
    }

    // ---------------------------------------------------- współdzielenie łącza

    /** Dane live są czytane na widocznej zakładce lub podczas nagrywania, nigdy równolegle z operacją. */
    private fun poll() {
        // Zmiana zakładki nie może zrobić dziury w nagraniu.
        if (recorder.active && pollJob?.isActive == true) return
        pollJob?.cancel()
        val v = car ?: return
        if ((tab != 0 && !recorder.active) || !hsReady(v) || opJob?.isActive == true) return
        val items = shown()
        if (items.isEmpty() && livePids.isNotEmpty()) return
        val boost = items.any { it.key == BOOST }
        val pids = livePids.filter { p -> items.any { it.key == p.name } || (boost && (p == ObdPid.MAP || p == ObdPid.BARO)) }
        val extras = extra.params().filter { p -> items.any { it.key == p.key } }.sortedWith(compareBy({ it.source }, { it.bus }, { it.tx })) // mniej przełączania między modułami
        pollJob = lifecycleScope.launch {
            val misses = mutableMapOf<String, Int>()
            var round = 0
            try {
                // Zapłon mógł zostać włączony już po połączeniu.
                if (livePids.isEmpty() && System.currentTimeMillis() - ecmTried > 20_000) {
                    ecmTried = System.currentTimeMillis()
                    val found = io { try { v.findEcm() } catch (e: NoResponse) { null } catch (e: BusError) { null } }
                    if (!found.isNullOrEmpty()) {
                        ecmFound(found)
                        // Lista parametrów się zmieniła, więc odczyt musi ruszyć od nowa.
                        ui.root.post { poll() }
                        return@launch
                    }
                }
                while (isActive) {
                    val begin = System.currentTimeMillis()
                    val values = mutableMapOf<String, Double?>()
                    // Poza nagrywaniem czytamy tylko kafelki widoczne na ekranie - reszta spowalniałaby odczyt.
                    val seen = if (recorder.active) null else visibleKeys()
                    suspend fun read(key: String, get: () -> Double?) {
                        val needed = seen == null || key in seen ||
                            (BOOST in seen && (key == ObdPid.MAP.name || key == ObdPid.BARO.name))
                        if (!needed) return
                        // Milczący parametr nie może spowalniać pozostałych.
                        if ((misses[key] ?: 0) >= 3 && round % 12 != 0) return
                        val value = withContext(Dispatchers.IO) {
                            try { get() }
                            catch (e: NoResponse) { null }
                            catch (e: NegativeResponse) { null }
                            catch (e: BusError) { null }
                        }
                        misses[key] = if (value == null) (misses[key] ?: 0) + 1 else 0
                        values[key] = value
                        liveAdapter.update(key, value)
                    }
                    for (p in pids) read(p.name) { v.live(p) }
                    for (p in extras) read(p.key) { v.extra(p) }
                    val m = values[ObdPid.MAP.name]; val b = values[ObdPid.BARO.name]
                    if (boost && (seen == null || BOOST in seen)) {
                        values[BOOST] = if (m != null && b != null) (m - b) / 100 else null
                        liveAdapter.update(BOOST, values[BOOST])
                    }
                    recorder.add(values)
                    round++
                    val rate = 1000.0 / maxOf(1, System.currentTimeMillis() - begin)
                    ui.tvLiveEmpty.text = "Wybrano ${items.size} · %.1f odświeżeń/s".format(rate) + (if (recorder.active) "" else " (widoczne)") +
                        if (recorder.active) " · nagrywanie %d:%02d".format(recorder.seconds / 60, recorder.seconds % 60) else ""
                    delay(if (values.isEmpty()) 300 else 20)
                }
            } catch (e: IOException) {
                lost(v, e)
            }
        }
    }

    /** Wykonuje operację na wyłączność; odczyt live wraca po jej zakończeniu. */
    internal fun operation(title: String, block: suspend CoroutineScope.(Vehicle) -> Unit) {
        val v = car ?: return toast("Najpierw połącz się z adapterem")
        if (opJob?.isActive == true) return toast("Poczekaj na koniec bieżącej operacji")
        opJob = lifecycleScope.launch {
            pollJob?.cancelAndJoin()
            progress(title)
            ui.progressBar.visibility = View.VISIBLE
            try {
                block(v)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                lost(v, e)
            } catch (e: Exception) {
                info(title, "Nie powiodło się: ${e.message}")
            } finally {
                ui.progressBar.visibility = View.GONE
            }
        }.also { job ->
            job.invokeOnCompletion { runOnUiThread { if (!isDestroyed && car === v) poll() } }
        }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    internal fun progress(text: String) { ui.tvProgress.text = text }

    private fun lost(v: Vehicle, e: IOException) {
        if (car !== v) return
        v.session.close()
        showDisconnected()
        info("Utracono połączenie", e.message ?: "Adapter przestał odpowiadać")
    }

    // ----------------------------------------------------------------- moduły

    private fun scan(full: Boolean) = operation("Skanowanie modułów") { v ->
        v.found.clear()
        idents.clear()
        renderModules()
        val all = v.scanList(full)
        var msProblem: String? = null
        try {
            for ((i, m) in all.withIndex()) {
                ensureActive()
                if (m.bus == Bus.MS && msProblem != null) continue
                progress("${i + 1}/${all.size}  ${m.bus}-CAN  ${m.name}")
                val answered = try { io { v.ping(m) } } catch (e: BusError) {
                    // Kłopot z MS-CAN nie może przekreślić wyników z HS-CAN.
                    if (m.bus == Bus.HS || !v.session.autoSwitch) throw e
                    msProblem = e.message
                    false
                }
                if (answered) {
                    v.found += m
                    idents[m] = io { v.identify(m) }.joinToString("\n") { "${it.first}: ${it.second}" }
                    renderModules()
                    if (m.tx == Vehicle.ECM && livePids.isEmpty())
                        io { try { v.findEcm() } catch (e: NoResponse) { null } catch (e: BusError) { null } }
                            ?.takeIf { it.isNotEmpty() }?.let { ecmFound(it) }
                }
            }
        } finally {
            renderModules()
        }
        toast("Znaleziono modułów: ${v.found.size}")
        msProblem?.let { info("Moduły MS-CAN pominięte", it) }
    }

    private fun confirmProbe() = confirm("Pełny skan adresów",
        "Aplikacja wyśle zapytania tylko do odczytu na około 240 adresów. Zajmie to kilka minut.\n\n" +
            "Rób to na postoju, z włączonym zapłonem i zgaszonym silnikiem.") { scan(full = true) }

    internal fun renderModules() {
        val v = car
        val list = v?.found.orEmpty()
        ui.tvModulesHint.text = when {
            v == null -> "Połącz się z adapterem, aby przeskanować moduły."
            list.isEmpty() -> "${busInfo(v)} Naciśnij „Skanuj”."
            else -> "${busInfo(v)} Dotknij modułu, aby zobaczyć funkcje."
        }
        modulePage.sync(list)
        val open = modulePage.module
        ui.btnModuleBack.visibility = if (open == null) View.GONE else View.VISIBLE
        ui.btnScan.visibility = if (open == null) View.VISIBLE else View.GONE
        ui.btnProbe.visibility = ui.btnScan.visibility
        if (open != null) {
            ui.btnModuleBack.text = modulePage.backLabel
            ui.tvModulesHint.text = modulePage.title
            moduleAdapter.submit(modulePage.cards(idents[open].orEmpty()))
            return
        }
        moduleAdapter.submit(list.map { m ->
            CardItem("${m.name} · ${m.bus} · 0x%03X".format(m.tx),
                listOf(m.title, idents[m].orEmpty()).filter { it.isNotEmpty() }.joinToString("\n"),
                if (m.verified) "OK" else "ADRES NIEPEWNY",
                if (m.verified) Tone.OK else Tone.WARN) { modulePage.open(m) }
        })
    }

    private fun busInfo(v: Vehicle) =
        if (v.session.autoSwitch) "HS-CAN i MS-CAN (automatycznie)." else "Magistrala ${v.session.bus}-CAN."

    internal fun askDidRead(m: EcuModule) = prompt("DID modułu ${m.name}", "np. F190") { t ->
        val did = t.toIntOrNull(16)
        if (did == null || did !in 0..0xFFFF) toast("Podaj numer DID: od 1 do 4 znaków, np. F190")
        else operation("Odczyt DID") { v ->
            val raw = io { v.readDid(m, did) }
            info("DID %04X".format(did), "${raw.hex()}\n\n${Vehicle.asText(raw)}")
        }
    }

    internal fun askSweep(m: EcuModule) = prompt("Zakres DID ${m.name}", "np. F180-F19F") { t -> sweep(m, t) }

    internal fun modulesToTop() = ui.rvModules.scrollToPosition(0)

    internal fun liveCount(m: EcuModule) = available().count { it.module == m.name }

    internal fun openLive(m: EcuModule) {
        if (recorder.active) return toast("Najpierw zatrzymaj nagrywanie")
        setModule(m.name)
        showTab(0)
    }

    private fun sweep(m: EcuModule, range: String) {
        val p = range.split("-").map { it.trim().toIntOrNull(16) }
        val from = p.getOrNull(0); val to = p.getOrNull(1)
        if (p.size != 2 || from == null || to == null || from < 0 || to > 0xFFFF || from > to)
            return toast("Podaj zakres, np. F180-F19F")
        operation("Przeszukiwanie DID") { v ->
            val out = StringBuilder()
            val values = linkedMapOf<Int, IntArray>()
            try {
                for (did in from..to) {
                    ensureActive()
                    progress("DID %04X / %04X".format(did, to))
                    val raw = io {
                        try { v.readDid(m, did) }
                        catch (e: NegativeResponse) { null } catch (e: NoResponse) { null }
                    } ?: continue
                    values[did] = raw
                    out.append("%04X: %s\n".format(did, Vehicle.asText(raw)))
                }
            } finally {
                if (values.isEmpty()) info("DID ${m.name}", "Nic nie odczytano.")
                else info("DID ${m.name}", "Zapisano zrzut: ${service.saveSnapshot(m, values)}\n\n$out", share = true)
            }
        }
    }

    // ------------------------------------------------------------ kody błędów

    private fun readDtcs() = operation("Odczyt kodów") { v ->
        val list = mutableListOf<Dtc>()
        val notes = mutableListOf<String>()
        suspend fun part(name: String, read: () -> List<Dtc>) {
            progress("Kody: $name")
            try { list += io(read) }
            catch (e: NegativeResponse) { notes += "$name: ${e.message}" }
            catch (e: NoResponse) { notes += "$name: ${e.message}" }
            catch (e: BusError) { notes += "$name: ${e.message}" }
        }
        if (hsReady(v)) part("OBD") { v.obdDtcs() }
        for (m in v.found.toList()) { ensureActive(); part(m.name) { v.moduleDtcs(m) } }
        if (v.found.isEmpty()) notes += "Odczytano tylko kody OBD silnika. Przeskanuj moduły, aby czytać całe auto."
        dtcs = list; dtcNotes = notes; dtcRead = true
        renderDtcs()
    }

    private fun renderDtcs() {
        ui.tvDtcHint.text = when {
            !dtcRead -> "Naciśnij „Odczytaj”."
            // Brak odpowiedzi to nie to samo co brak usterek.
            dtcs.isEmpty() && dtcNotes.isNotEmpty() -> "Nie znaleziono kodów w modułach, które odpowiedziały.\n" + dtcNotes.joinToString("\n")
            dtcs.isEmpty() -> "Brak zapisanych kodów."
            else -> (listOf("Liczba kodów: ${dtcs.size}") + dtcNotes).joinToString("\n")
        }
        dtcAdapter.submit(dtcs.map { d ->
            CardItem("${d.source} · ${d.code}", d.description,
                if (d.mil) "${d.state.label} · MIL" else d.state.label,
                if (d.state == DtcState.ACTIVE || d.mil) Tone.BAD else Tone.WARN)
        })
    }

    private fun chooseClear() {
        AlertDialog.Builder(this).setTitle("Co skasować?")
            .setItems(arrayOf("Kody OBD silnika (tryb 04)", "Kody we wszystkich znalezionych modułach")) { _, i ->
                confirm("Skasować kody?",
                    (if (i == 0) "Wyzeruje to też testy gotowości i stop-klatkę. " else "") +
                        "Operacji nie można cofnąć. Rób to na postoju, przy zgaszonym silniku.") {
                    if (i == 0) operation("Kasowanie kodów OBD") { v ->
                        io { v.clearObd() }
                        cleared("Sterownik potwierdził skasowanie.")
                    } else operation("Kasowanie kodów") { v ->
                        if (v.found.isEmpty()) throw NoResponse("najpierw przeskanuj moduły")
                        val report = v.found.toList().map { m ->
                            ensureActive()
                            progress("Kasowanie: ${m.name}")
                            m.name + ": " + io {
                                try { v.clearModule(m); "skasowano" }
                                catch (e: NegativeResponse) { e.message }
                                catch (e: NoResponse) { e.message }
                            }
                        }
                        cleared(report.joinToString("\n"))
                    }
                }
            }.show()
    }

    private fun cleared(report: String) {
        dtcs = emptyList(); dtcNotes = emptyList(); dtcRead = false
        renderDtcs()
        info("Kasowanie kodów", "$report\n\nOdczytaj kody ponownie, aby sprawdzić, czy nie wróciły.")
    }

    internal fun readFreezeFrame() = operation("Stop-klatka") { v ->
        val f = io { v.freezeFrame(livePids) }
        info("Stop-klatka", if (f == null) "Sterownik nie ma zapisanej stop-klatki."
            else "Zapisana przez kod ${f.first}\n\n" +
                f.second.joinToString("\n") { (p, x) -> "${p.label}: ${formatValue(x)} ${p.unit}" })
    }

    // ---------------------------------------------------------------- konsola

    private fun sendConsole() {
        val text = ui.etCommand.text.toString().trim().uppercase()
        if (text.isEmpty()) return
        if (text.startsWith("AT")) {
            confirm("Wysłać komendę AT?", "$text\n\nMoże zmienić ustawienia adaptera do następnego połączenia.") {
                operation("Konsola") { v -> io { v.session.rawAt(text) } }
            }
            return
        }
        val tx = ui.etTarget.text.toString().trim().toIntOrNull(16)
        val hex = text.replace(" ", "")
        if (tx == null || tx !in 0..0x7F7) return toast("Adres modułu: 000–7F7")
        if (hex.length % 2 != 0 || hex.length > 14 || !hex.all { it in "0123456789ABCDEF" })
            return toast("Podaj 1–7 bajtów w hex, np. 22 F1 90")
        val req = hex.chunked(2).map { it.toInt(16) }.toIntArray()
        val send = { operation("Konsola") { v -> io { v.raw(tx, req) } } }
        if (Vehicle.isReadOnly(req)) send()
        else confirm("To nie jest zwykły odczyt",
            "${req.hex()} → %03X\n\nŻądanie może zmienić stan modułu lub uruchomić podzespół auta. Wysłać?".format(tx)) { send() }
    }

    private fun log(line: String) {
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            console.addFirst(line)
            while (console.size > 300) console.removeLast()
            if (tab == 4) ui.tvConsole.text = console.joinToString("\n")
        }
    }

    // ------------------------------------------------------------ menu i okna

    private fun showMenu() {
        val auto = car?.session?.autoSwitch == true
        val actions = listOfNotNull<Pair<String, () -> Unit>>(
            "Odczytaj VIN" to { operation("Odczyt VIN") { v -> info("VIN", io { v.vin() }) } },
            "Testy gotowości" to { readReadiness() },
            "Napięcie akumulatora" to {
                operation("Napięcie") { v -> info("Napięcie na złączu OBD", io { v.session.rawAt("ATRV") }.joinToString(" ")) }
            },
            // OBDLink wybiera magistralę sam, więc ręczny przełącznik byłby zbędny.
            if (auto) null else
                (if (car?.session?.bus == Bus.MS) "Wróć na HS-CAN" else "Przełącz na MS-CAN") to { switchBus() },
            "Więcej danych live" to { extra.menu() },
            "Test połączenia" to { connectionTest() },
            "Informacje o adapterze" to { adapterInfo() },
            "Udostępnij raport" to { share(report()) },
            "O aplikacji" to { about() }
        )
        PopupMenu(this, ui.btnMenu).apply {
            actions.forEachIndexed { i, a -> menu.add(0, i, i, a.first) }
            setOnMenuItemClickListener { actions[it.itemId].second(); true }
        }.show()
    }

    private fun adapterInfo() {
        val s = car?.session ?: return toast("Najpierw połącz się z adapterem")
        info("Adapter", "Nazwa: ${s.name}\nWersja: ${s.version}\nUkład: ${s.chip.ifEmpty { "zwykły ELM327" }}\n\n" +
            if (s.autoSwitch) "MS-CAN: obsługiwany, przełączanie automatyczne."
            else "MS-CAN: brak automatycznego przełączania. Moduły komfortu są dostępne tylko, " +
                "jeśli adapter ma ręczny przełącznik HS/MS.")
    }

    private fun hsReady(v: Vehicle) = v.session.autoSwitch || v.session.bus == Bus.HS

    internal fun readReadiness() = operation("Testy gotowości") { v ->
        val r = io { v.readiness() }
        info("Testy gotowości", "Kontrolka MIL: ${if (r.mil) "włączona" else "wyłączona"}\nLiczba kodów: ${r.count}\n\n" +
            r.monitors.joinToString("\n") { (n, done) -> "${if (done) "✓" else "…"} $n: ${if (done) "zakończony" else "niezakończony"}" })
    }

    private fun switchBus() {
        val v = car ?: return toast("Najpierw połącz się z adapterem")
        val to = if (v.session.bus == Bus.HS) Bus.MS else Bus.HS
        confirm("Przełączyć na $to-CAN?",
            "NAJPIERW ustaw przełącznik adaptera na $to, potem potwierdź. " +
                "Zwykły ELM327 bez przełącznika HS/MS nie ma połączenia z MS-CAN.\n\n" +
                "Przed każdym nowym połączeniem ustaw przełącznik z powrotem na HS." +
                "\n\nAplikacja najpierw posłucha magistrali. Rób to na postoju, z włączonym zapłonem i zgaszonym silnikiem.") {
            operation("Zmiana magistrali") {
                try {
                    io { v.session.selectBus(to) }
                } catch (e: BusError) {
                    v.session.close()
                    showDisconnected()
                    info("Nie przełączono na $to-CAN",
                        "${e.message}.\n\nRozłączyłem adapter. Ustaw przełącznik na HS i połącz się ponownie.")
                    return@operation
                }
                v.found.clear(); idents.clear()
                renderModules()
            }
        }
    }

    private fun report(): String = buildString {
        append("${getString(R.string.app_name)} ${BuildConfig.VERSION_NAME}\n")
        append(DateFormat.getDateTimeInstance().format(Date())).append("\n")
        append("Adapter: ${car?.session?.name ?: "brak"} ${car?.session?.version.orEmpty()} ${car?.session?.chip.orEmpty()}\nSilnik: ${car?.session?.ecmPath?.label.orEmpty()}\nMS-CAN automatycznie: ${if (car?.session?.autoSwitch == true) "tak" else "nie"}\n\nMODUŁY\n")
        car?.found.orEmpty().forEach { append("${it.name} ${it.bus} %03X\n".format(it.tx)).append(idents[it].orEmpty()).append("\n") }
        append("\nPID-Y OBD: ${livePids.map { it.pid }.distinct().joinToString(" ") { "%02X".format(it) }}\n")
        append("\nKODY BŁĘDÓW\n")
        append(if (dtcRead) ui.tvDtcHint.text.toString() + "\n" else "nie odczytano\n")
        dtcs.forEach { append("${it.source} ${it.code} ${it.state.label}: ${it.description}\n") }
        append("\nKONSOLA (od najnowszych)\n").append(console.joinToString("\n"))
    }

    private fun about() {
        val mail = getString(R.string.author_contact)
        AlertDialog.Builder(this).setTitle(R.string.app_name)
            .setMessage("Wersja ${BuildConfig.VERSION_NAME}\nAutor: ${getString(R.string.author_name)}\nKontakt: $mail\n\n" +
                "Protokół i dane PID na podstawie OpenVolvoDiag, analiza przejazdu i zrzuty wzorowane na VolvoDiagToolkit, skąd pochodzi też tablica EDC16. Identyfikatory P3 z volvo-v60-can Samuela Viklunda (licencje MIT).\n\n" +
                "Aplikacja nieoficjalna, niezwiązana z Volvo Cars.")
            .setPositiveButton("OK", null)
            .setNeutralButton("Napisz") { _, _ ->
                try { startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$mail"))) }
                catch (e: android.content.ActivityNotFoundException) { toast(mail) }
            }.show()
    }

    internal fun share(text: String) = startActivity(Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Udostępnij"))

    internal fun info(title: String, text: String, share: Boolean = false) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton("OK", null)
            .apply { if (share) setNeutralButton("Udostępnij") { _, _ -> share(text) } }.show()
    }

    internal fun confirm(title: String, text: String, yes: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(text)
            .setPositiveButton("Tak") { _, _ -> yes() }.setNegativeButton("Anuluj", null).show()
    }

    internal fun prompt(title: String, hint: String, ok: (String) -> Unit) {
        val et = EditText(this).apply {
            this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        AlertDialog.Builder(this).setTitle(title).setView(et)
            .setPositiveButton("Odczytaj") { _, _ -> ok(et.text.toString().trim()) }
            .setNegativeButton("Anuluj", null).show()
    }

    private fun tabs() = listOf(ui.tabLive, ui.tabModules, ui.tabDtc, ui.tabService, ui.tabConsole)

    private fun showTab(i: Int) {
        tab = i
        listOf(ui.pageLive, ui.pageModules, ui.pageDtc, ui.pageService, ui.pageConsole)
            .forEachIndexed { n, p -> p.visibility = if (n == i) View.VISIBLE else View.GONE }
        tabs().forEachIndexed { n, b ->
            b.setBackgroundResource(if (n == i) R.drawable.bg_button_primary else R.drawable.bg_button_ghost)
            b.setTextColor(getColor(if (n == i) R.color.on_accent else R.color.text_dim))
        }
        if (i == 4) ui.tvConsole.text = console.joinToString("\n")
        poll()
    }

    internal fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
