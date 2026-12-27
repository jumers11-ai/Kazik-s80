package com.kazik.diagvolvo.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import com.kazik.diagvolvo.obd.Csv
import com.kazik.diagvolvo.obd.LogColumn
import com.kazik.diagvolvo.obd.TripAnalysis
import java.io.File
import java.io.IOException
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Nagrywanie danych live do CSV i lista zapisanych nagrań. */
class TripRecorder(private val ui: MainActivity) {
    private val dir get() = File(ui.filesDir, "logi").apply { mkdirs() }
    private var writer: Writer? = null
    private var file: File? = null
    private var columns: List<LogColumn> = emptyList()
    private var started = 0L
    private var toSave: File? = null

    val active get() = writer != null
    val seconds get() = (System.currentTimeMillis() - started) / 1000

    private val saveAs = ui.registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri: Uri? ->
        val f = toSave
        if (uri != null && f != null) try {
            val out = ui.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("brak dostępu do pliku")
            out.use { o -> f.inputStream().use { it.copyTo(o) } }
            ui.toast("Zapisano")
        } catch (e: IOException) { ui.info("Nie zapisano pliku", e.message.orEmpty()) }
    }

    fun start(cols: List<LogColumn>) {
        try {
            val f = File(dir, SimpleDateFormat("'S80_'yyyy-MM-dd_HH-mm-ss'.csv'", Locale.US).format(Date()))
            writer = f.bufferedWriter().apply { write(Csv.header(cols)); flush() }
            file = f
            columns = cols
            started = System.currentTimeMillis()
        } catch (e: IOException) { ui.info("Nie można nagrywać", e.message.orEmpty()) }
    }

    fun add(values: Map<String, Double?>) {
        val w = writer ?: return
        try {
            // Zapis po każdym wierszu: zerwane połączenie nie może skasować nagrania.
            w.write(Csv.row(Date(), System.currentTimeMillis() - started, columns.map { values[it.key] }))
            w.flush()
        } catch (e: IOException) {
            stop()
            ui.info("Nagrywanie przerwane", e.message.orEmpty())
        }
    }

    /** Kończy nagranie i zwraca plik. */
    fun stop(): File? {
        val w = writer ?: return null
        writer = null
        try { w.close() } catch (_: IOException) {}
        return file
    }

    fun showList() {
        val files = dir.listFiles().orEmpty().filter { it != file || !active }.sortedByDescending { it.name }
        if (files.isEmpty()) return ui.toast("Brak nagrań. Użyj przycisku „Nagraj CSV”.")
        AlertDialog.Builder(ui).setTitle("Nagrania")
            .setItems(files.map { "${it.name}  (${it.length() / 1024 + 1} kB)" }.toTypedArray()) { _, i -> show(files[i]) }
            .show()
    }

    fun show(f: File) {
        AlertDialog.Builder(ui).setTitle(f.name)
            .setItems(arrayOf("Analiza przejazdu", "Zapisz na telefonie", "Udostępnij plik CSV", "Usuń")) { _, i ->
                when (i) {
                    0 -> ui.info("Analiza przejazdu", TripAnalysis.report(f.readText()), share = true)
                    1 -> { toSave = f; saveAs.launch(f.name) }
                    2 -> {
                        val uri = FileProvider.getUriForFile(ui, ui.packageName + ".files", f)
                        ui.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/csv")
                            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Udostępnij CSV"))
                    }
                    3 -> ui.confirm("Usunąć nagranie?", f.name) { f.delete() }
                }
            }.show()
    }
}
