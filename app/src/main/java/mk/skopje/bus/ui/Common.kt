package mk.skopje.bus.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextClock
import mk.skopje.bus.core.DayType
import mk.skopje.bus.core.ServiceDay
import mk.skopje.bus.core.Translit
import mk.skopje.bus.data.Repo
import mk.skopje.bus.widget.BusWidget
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

val MK: Locale = Locale("mk", "MK")
private val DATE_FMT = DateTimeFormatter.ofPattern("EEEE, d MMMM", MK)
val SHORT_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d.M.yyyy")

fun Activity.setupWindow() {
    @Suppress("DEPRECATION")
    window.statusBarColor = C.PRIMARY_DARK
    actionBar?.hide()
}

/** Црвено заглавие со часовник, датум и тип на ден. */
fun Activity.header(title: String? = null, back: Boolean = false, showDay: Boolean = true, onDayChanged: () -> Unit): LinearLayout {
    val h = vbox(16).apply { setBackgroundColor(C.PRIMARY) }
    val top = hbox()
    if (back) top.add(text("‹", 30f, true, Color.WHITE).apply {
        setPadding(0, 0, dp(14), 0); setOnClickListener { finish() }
    }, ViewGroup.LayoutParams.WRAP_CONTENT)
    val clock = TextClock(this).apply {
        format24Hour = "HH:mm"; format12Hour = "HH:mm"
        textSize = if (title == null) 56f else 30f; setTextColor(Color.WHITE)
        typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
    }
    top.add(clock, ViewGroup.LayoutParams.WRAP_CONTENT)
    if (title != null) top.add(text(title, 18f, true, Color.WHITE).apply { setPadding(dp(14), 0, 0, 0); maxLines = 2 },
        0, weight = 1f)
    h.add(top)
    h.add(text(LocalDate.now().format(DATE_FMT).replaceFirstChar { it.uppercase() }, 15f, false, 0xFFFFE0E0.toInt()))
    val dayTv = text("", 14f, true, Color.WHITE).apply {
        background = round(0x33FFFFFF, dp(14).toFloat())
        setPadding(dp(12), dp(6), dp(12), dp(6))
    }
    fun refresh() { dayTv.text = dayLabel(Repo.today(this)) + "  ▾" }
    refresh()
    dayTv.setOnClickListener {
        val types = DayType.values()
        AlertDialog.Builder(this).setTitle("Кој возен ред да се прикаже? (до следното отворање)")
            .setSingleChoiceItems(types.map { it.label }.toTypedArray(), types.indexOf(Repo.dayOverride(this))) { d, i ->
                Repo.setDayOverride(this, types[i]); d.dismiss(); refresh(); onDayChanged()
                BusWidget.refreshAll(this)
            }.show()
    }
    if (showDay) h.add(dayTv, ViewGroup.LayoutParams.WRAP_CONTENT, top = dp(8))
    return h
}

fun Activity.dayLabel(day: ServiceDay?): String {
    if (day == null) return "Возен ред"
    val auto = Repo.dayOverride(this) == DayType.AUTO
    val sb = StringBuilder("🗓 ").append(day.dayType.label)
    if (auto && day.holidayName != null) sb.append(" · ").append(day.holidayName)
    if (!auto) sb.append(" (рачно избрано)")
    return sb.toString()
}

/** Дијалог за избор на постојка со пребарување (кирилица или латиница). */
fun Activity.pickStop(title: String, names: List<String>, extra: List<String> = emptyList(), onPick: (String) -> Unit) {
    val box = vbox(12)
    val et = EditText(this).apply { hint = "Пиши име (на пр. Аеродром или aerodrom)"; setSingleLine() }
    box.add(et)
    val lv = ListView(this)
    box.add(lv, h = dp(380), top = dp(6))
    var current: List<String> = extra + names
    val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, ArrayList(current))
    lv.adapter = adapter
    val dlg = AlertDialog.Builder(this).setTitle(title).setView(box).setNegativeButton("Откажи", null).create()
    lv.setOnItemClickListener { _, _, pos, _ -> onPick(current[pos]); dlg.dismiss() }
    et.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) {
            val q = s?.toString().orEmpty()
            current = if (q.isBlank()) extra + names else names.filter { Translit.matches(it, q) }
            adapter.clear(); adapter.addAll(current); adapter.notifyDataSetChanged()
        }
    })
    dlg.show()
}

/** Ако процесот бил убиен, прво вчитај ги податоците од кеш. */
fun Activity.withSchedule(block: (mk.skopje.bus.core.Schedule) -> Unit) {
    Repo.schedule?.let { block(it); return }
    Repo.ensure(this) { Repo.schedule?.let(block) ?: finish() }
}

fun Activity.emptyNote(msg: String): View = text(msg, 15f, false, C.SUB).apply {
    gravity = Gravity.CENTER; setPadding(dp(16), dp(24), dp(16), dp(24))
}

fun LinearLayout.divider() {
    val v = View(context); v.setBackgroundColor(C.LINE)
    addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
}
