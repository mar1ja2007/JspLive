package mk.skopje.bus.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import mk.skopje.bus.core.DayType
import mk.skopje.bus.core.Schedule
import mk.skopje.bus.core.Variant
import mk.skopje.bus.data.Repo
import mk.skopje.bus.widget.BusWidget

/**
 * Линија: сите поаѓања од почетната станица за избраната насока и ден.
 * Со „+“ се отвора тој автобус по постојки (време на секоја постојка).
 */
class LineActivity : Activity() {
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private var route = 0
    private var selKey: String? = null
    private var openKey: String? = null   // "trip:time" на отворениот ред
    private var autoScroll = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupWindow()
        route = intent.getIntExtra("route", 0)
        selKey = savedInstanceState?.getString("var")
        withSchedule { s ->
            val root = vbox().apply { setBackgroundColor(C.BG); fitsSystemWindows = true }
            val long = s.g.routeLong[route].ifBlank { s.variants(route).joinToString(" – ") { it.headsign } }
            root.add(header("Линија " + s.g.routeShort[route] + "\n" + long, back = true, showDay = false) { render(s) })
            content = vbox(14)
            scroll = ScrollView(this).apply { addView(content) }
            root.add(scroll, h = 0, weight = 1f)
            setContentView(root)
            render(s)
        }
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("var", selKey) }

    private fun segmented(labels: List<String>, selected: Int, onPick: (Int) -> Unit): LinearLayout {
        val box = hbox().apply {
            background = round(0xFFE6E6EA.toInt(), dp(12).toFloat()); setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        labels.forEachIndexed { i, l ->
            val on = i == selected
            val b = text(l, 13f, true, if (on) C.PRIMARY else C.SUB).apply {
                gravity = Gravity.CENTER; maxLines = 2
                setPadding(dp(6), dp(10), dp(6), dp(10))
                if (on) background = round(C.CARD, dp(9).toFloat())
                setOnClickListener { onPick(i) }
            }
            box.add(b, 0, weight = 1f)
        }
        return box
    }

    private fun render(s: Schedule) {
        content.removeAllViews()
        val vars = s.variants(route)
        if (vars.isEmpty()) { content.add(emptyNote("Нема податоци за оваа линија.")); return }
        val v: Variant = vars.firstOrNull { it.key == selKey } ?: vars.first()
        selKey = v.key
        val g = s.g
        val start = v.stops.first()

        // ☆ омилена
        val fav = Repo.favOf(route, v.key, start)!!
        val isFav = Repo.isFavorite(this, fav)
        val favRow = hbox()
        favRow.add(text("Насока", 14f, true, C.SUB), 0, weight = 1f)
        favRow.add(pill(if (isFav) "★ Во омилени" else "☆ Додај во омилени", isFav) {
            val now = Repo.toggleFavorite(this, fav)
            Toast.makeText(this, if (now) "Додадено во омилени" else "Отстрането од омилени", Toast.LENGTH_SHORT).show()
            BusWidget.refreshAll(this)
            autoScroll = false; render(s)
        }, ViewGroup.LayoutParams.WRAP_CONTENT)
        content.add(favRow)

        // насоки
        content.add(segmented(vars.map { "Од " + g.stopNames[it.stops.first()] }, vars.indexOf(v)) { i ->
            selKey = vars[i].key; openKey = null; autoScroll = true; render(s)
        }, top = dp(8))

        // тип на ден
        val day = Repo.today(this)!!
        val types = listOf(DayType.WEEKDAY, DayType.SATURDAY, DayType.SUNDAY)
        val chips = hbox()
        types.forEach { t ->
            val on = day.dayType == t
            chips.add(text(t.label, 13f, true, if (on) Color.WHITE else C.TEXT).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = if (on) round(C.TEXT, dp(18).toFloat()) else round(C.CARD, dp(18).toFloat(), 0xFFD6D6DB.toInt(), dp(1))
                setOnClickListener {
                    val natural = s.naturalType(java.time.LocalDate.now())
                    Repo.setDayOverride(this@LineActivity, if (t == natural) DayType.AUTO else t)
                    openKey = null; autoScroll = true; render(s)
                }
            }, ViewGroup.LayoutParams.WRAP_CONTENT)
            chips.add(View(this), dp(8), 1)
        }
        content.add(chips, top = dp(12))
        if (Repo.dayOverride(this) != DayType.AUTO)
            content.add(text("Рачно избрано – при следно отворање пак е автоматски.", 12f, false, C.SUB), top = dp(4))

        // поаѓања од почетната станица
        val head = hbox()
        head.add(text("Поаѓања од " + g.stopNames[start], 15f, true), 0, weight = 1f)
        head.add(text("+ = по постојки", 12f, false, C.SUB), ViewGroup.LayoutParams.WRAP_CONTENT)
        content.add(head, top = dp(16))

        val deps = s.tripDepartures(v, day)
        val list = card().apply { setPadding(0, 0, 0, 0) }
        if (deps.isEmpty()) list.add(emptyNote("Оваа линија не вози на овој ден."))
        val now = nowSec()
        val nextIdx = deps.indexOfFirst { it.time >= now - 30 }
        var nextRow: View? = null
        deps.forEachIndexed { i, d ->
            val past = i < nextIdx || nextIdx < 0
            val key = "${d.trip}:${d.time}"
            val open = key == openKey
            val row = hbox().apply { setPadding(dp(16), dp(8), dp(10), dp(8)); minimumHeight = dp(52) }
            row.add(text(hhmm(d.time), 22f, true, if (past) 0xFFA3A3A8.toInt() else C.TEXT), ViewGroup.LayoutParams.WRAP_CONTENT)
            val note = when {
                past -> "заминал"
                i == nextIdx -> "следен · " + inMinutes(d.time, now)
                d.time - now < 3 * 3600 -> inMinutes(d.time, now)
                else -> ""
            }
            row.add(text(note, 13f, i == nextIdx, if (i == nextIdx) C.GREEN else C.SUB).apply { setPadding(dp(12), 0, dp(8), 0) },
                0, weight = 1f)
            val plus: TextView = text(if (open) "−" else "+", 20f, true, C.PRIMARY).apply {
                gravity = Gravity.CENTER
                background = round(C.CARD, dp(20).toFloat(), C.PRIMARY, dp(2))
                contentDescription = "Прикажи по постојки"
            }
            row.add(plus, dp(40), dp(40))
            val toggle = View.OnClickListener { openKey = if (open) null else key; autoScroll = false; render(s) }
            row.setOnClickListener(toggle); plus.setOnClickListener(toggle)
            list.add(row)
            if (i == nextIdx) nextRow = row
            if (open) list.add(stopsOf(s, v, d.trip, d.time))
            list.divider()
        }
        content.add(list, top = dp(6))

        if (autoScroll) {
            val target = nextRow
            if (target != null) scroll.post { scroll.scrollTo(0, (list.top + target.top - dp(140)).coerceAtLeast(0)) }
            else scroll.post { scroll.scrollTo(0, 0) }
        }
    }

    /** Времиња на сите постојки за едно патување. */
    private fun stopsOf(s: Schedule, v: Variant, trip: Int, depTime: Int): LinearLayout {
        val g = s.g
        val a = g.tripOffset[trip]; val b = g.tripOffset[trip + 1]
        val shift = depTime - g.stDep[a]
        val box = vbox().apply { setPadding(dp(22), 0, dp(16), dp(12)) }
        for (i in a until b) {
            val stop = g.stStop[i]
            val ends = i == a || i == b - 1
            val r = hbox().apply { minimumHeight = dp(34) }
            r.add(View(this).apply {
                background = round(if (ends) C.PRIMARY else C.CARD, dp(6).toFloat(), C.PRIMARY, dp(2))
            }, dp(12), dp(12))
            r.add(text(g.stopNames[stop], 14f).apply { setPadding(dp(12), 0, dp(8), 0) }, 0, weight = 1f)
            r.add(text(hhmm(g.stDep[i] + shift), 14f, true), ViewGroup.LayoutParams.WRAP_CONTENT)
            if (i < b - 1) r.setOnClickListener {
                startActivity(Intent(this, TimetableActivity::class.java)
                    .putExtra("route", route).putExtra("var", v.key).putExtra("stop", stop))
            }
            box.add(r)
        }
        box.add(text("Притисни постојка за целиот нејзин возен ред", 12f, false, C.SUB), top = dp(4))
        return box
    }
}
