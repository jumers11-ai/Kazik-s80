package com.kazik.diagvolvo.ui

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.kazik.diagvolvo.R
import com.kazik.diagvolvo.databinding.ItemCardBinding
import com.kazik.diagvolvo.databinding.ItemLiveBinding
import java.util.Locale

/** Kafelek danych live; [key] to nazwa ObdPid, BOOST albo klucz ExtraParam. */
data class LiveItem(
    val key: String, val label: String, val unit: String,
    val min: Double, val max: Double, val module: String, val texts: Map<Int, String> = emptyMap(), var value: Double? = null
)

fun formatValue(v: Double): String =
    if (v == Math.rint(v)) decimals(v, 0) else decimals(v, 1)

/** Zaokrąglone zero nie może mieć minusa. */
private fun decimals(v: Double, n: Int): String {
    val zero = Math.abs(v) < 0.5 * Math.pow(10.0, -n.toDouble())
    return String.format(Locale.getDefault(), "%.${n}f", if (zero) 0.0 else v)
}

/** Małe zakresy (przyspieszenie, napięcie, przełożenie) potrzebują drugiego miejsca po przecinku. */
fun LiveItem.text(v: Double): String = texts[v.toInt()]?.takeIf { v == Math.rint(v) }
    ?: if (max - min <= 6 && v != Math.rint(v)) decimals(v, 2) else formatValue(v)

class LiveAdapter : RecyclerView.Adapter<LiveAdapter.VH>() {
    class VH(val b: ItemLiveBinding) : RecyclerView.ViewHolder(b.root)

    private var items = listOf<LiveItem>()

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<LiveItem>) { items = list; notifyDataSetChanged() }

    fun update(key: String, value: Double?) {
        val i = items.indexOfFirst { it.key == key }
        if (i >= 0) { items[i].value = value; notifyItemChanged(i) }
    }

    fun keys(from: Int, to: Int): Set<String> =
        if (from < 0) emptySet() else items.subList(from, minOf(to + 1, items.size)).map { it.key }.toSet()

    override fun getItemCount() = items.size
    override fun onCreateViewHolder(p: ViewGroup, t: Int) =
        VH(ItemLiveBinding.inflate(LayoutInflater.from(p.context), p, false))

    override fun onBindViewHolder(h: VH, i: Int) {
        val it = items[i]
        h.b.tvLabel.text = it.label
        h.b.tvUnit.text = it.unit
        val v = it.value
        h.b.tvValue.text = if (v == null) "–" else it.text(v)
        h.b.barValue.progress = if (v == null) 0
            else ((v - it.min) / (it.max - it.min) * 1000).coerceIn(0.0, 1000.0).toInt()
    }
}

enum class Tone(val bg: Int, val fg: Int) {
    OK(R.drawable.bg_pill_ok, R.color.ok_green),
    WARN(R.drawable.bg_pill_warn, R.color.warn_amber),
    BAD(R.drawable.bg_pill_bad, R.color.bad_red)
}

data class CardItem(
    val title: String, val text: String, val pill: String = "", val tone: Tone = Tone.OK,
    val onClick: (() -> Unit)? = null
)

class CardAdapter : RecyclerView.Adapter<CardAdapter.VH>() {
    class VH(val b: ItemCardBinding) : RecyclerView.ViewHolder(b.root)

    private var items = listOf<CardItem>()

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<CardItem>) { items = list; notifyDataSetChanged() }

    override fun getItemCount() = items.size
    override fun onCreateViewHolder(p: ViewGroup, t: Int) =
        VH(ItemCardBinding.inflate(LayoutInflater.from(p.context), p, false))

    override fun onBindViewHolder(h: VH, i: Int) {
        val it = items[i]
        h.b.tvTitle.text = it.title
        h.b.tvText.text = it.text
        h.b.tvPill.visibility = if (it.pill.isEmpty()) View.GONE else View.VISIBLE
        h.b.tvPill.text = it.pill
        h.b.tvPill.setBackgroundResource(it.tone.bg)
        h.b.tvPill.setTextColor(h.b.root.context.getColor(it.tone.fg))
        val click = it.onClick
        h.b.root.setOnClickListener(if (click == null) null else View.OnClickListener { click() })
        h.b.root.isClickable = click != null
    }
}
