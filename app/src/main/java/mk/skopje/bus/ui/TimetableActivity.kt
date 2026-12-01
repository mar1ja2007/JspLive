package mk.skopje.bus.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import mk.skopje.bus.core.Schedule
import mk.skopje.bus.data.Repo
import mk.skopje.bus.widget.BusWidget

class TimetableActivity : Activity() {
    private lateinit var content: LinearLayout
    private var route = 0
    private var key = ""
    private var stop = 0
    private val handler = Handler(Looper.getMainLooper())
    private var sched: Schedule? = null
    private val ticker = object : Runnable {
        override fun run() { sched?.let { render(it) }; handler.postDelayed(this, 30_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupWindow()
        route = intent.getIntExtra("route", 0)
        key = intent.getStringExtra("var") ?: ""
        stop = intent.getIntExtra("stop", 0)
        withSchedule { s ->
            sched = s
            val root = vbox().apply { setBackgroundColor(C.BG); fitsSystemWindows = true }
            root.add(header(s.g.stopNames.getOrElse(stop) { "" }, back = true) { render(s) })
            content = vbox(14)
            root.add(ScrollView(this).apply { addView(content) }, h = 0, weight = 1f)
            setContentView(root)
            render(s)
        }
    }

    override fun onResume() { super.onResume(); handler.postDelayed(ticker, 30_000) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }

    private fun render(s: Schedule) {
        content.removeAllViews()
        val v = s.variant(route, key)
        if (v == null || stop !in 0 until s.g.nStops) { content.add(emptyNote("Нема податоци.")); return }
        val day = Repo.today(this)!!
        val deps = s.departures(v, stop, day)
        val now = nowSec()
        val next = deps.filter { it.time >= now - 30 }

        val top = card()
        val row = hbox()
        row.add(lineBadge(s.g.routeShort[route], s.g.routeColor[route], 22f), ViewGroup.LayoutParams.WRAP_CONTENT)
        row.add(text("→ " + v.headsign, 17f, true).apply { setPadding(dp(12), 0, 0, 0) }, 0, weight = 1f)
        top.add(row)
        if (next.isEmpty()) {
            top.add(text("Нема повеќе поаѓања за овој ден.", 16f, false, C.SUB), top = dp(12))
        } else {
            top.add(text("Следен автобус", 13f, false, C.SUB), top = dp(12))
            top.add(text(hhmm(next[0].time) + "  ·  " + inMinutes(next[0].time, now), 30f, true, C.GREEN))
            if (next.size > 1) top.add(text("потоа: " + next.drop(1).take(4).joinToString("   ") { hhmm(it.time) }, 16f, false, C.TEXT))
        }
        val fav = Repo.favOf(route, key, stop)!!
        val isFav = Repo.isFavorite(this, fav)
        val btns = hbox()
        btns.add(pill(if (isFav) "★ Во омилени" else "☆ Додај во омилени", isFav) {
            val now = Repo.toggleFavorite(this, fav)
            BusWidget.refreshAll(this)
            Toast.makeText(this, if (now) "Додадено во омилени" else "Отстрането од омилени", Toast.LENGTH_SHORT).show()
            render(s)
        }, ViewGroup.LayoutParams.WRAP_CONTENT)
        btns.add(android.view.View(this), dp(8), 1)
        btns.add(pill("📌 На виџет", false) {
            if (!Repo.isFavorite(this, fav)) Repo.toggleFavorite(this, fav)
            Repo.moveFavoriteToTop(this, fav)
            BusWidget.refreshAll(this)
            Toast.makeText(this, "Виџетот ќе ја прикажува оваа постојка", Toast.LENGTH_SHORT).show()
            render(s)
        }, ViewGroup.LayoutParams.WRAP_CONTENT)
        top.add(btns, top = dp(14))
        content.add(top)

        // Цел возен ред по часови
        content.add(text("Возен ред · " + day.dayType.label + (day.holidayName?.let { " ($it)" } ?: ""), 17f, true), top = dp(20))
        val table = card().apply { setPadding(dp(8), dp(8), dp(8), dp(8)) }
        if (deps.isEmpty()) table.add(emptyNote("Оваа линија не вози на овој ден."))
        val byHour = deps.groupBy { (it.time / 3600) % 24 }.toSortedMap(compareBy { if (it < 3) it + 24 else it })
        for ((h, list) in byHour) {
            val r = hbox().apply { setPadding(dp(6), dp(7), dp(6), dp(7)) }
            val isNow = h == (now / 3600)
            r.add(text("%02d".format(h), 18f, true, if (isNow) android.graphics.Color.WHITE else C.PRIMARY).apply {
                gravity = android.view.Gravity.CENTER
                if (isNow) background = round(C.PRIMARY, dp(6).toFloat())
            }, dp(40))
            val mins = GridLayout(this).apply { columnCount = 6 }
            list.distinctBy { it.time }.forEach { d ->
                val past = d.time < now - 30
                mins.addView(text("%02d".format((d.time / 60) % 60), 16f, !past, if (past) 0xFFB0B0B5.toInt() else C.TEXT).apply {
                    setPadding(dp(10), dp(2), dp(10), dp(2))
                })
            }
            r.add(mins, 0, weight = 1f)
            table.add(r)
            table.divider()
        }
        content.add(table, top = dp(6))

        // Други линии на истата постојка
        val group = s.stopGroups[s.g.stopNames[stop]] ?: intArrayOf(stop)
        val others = s.routesAtStops(group).filter { it != route }
        if (others.isNotEmpty()) {
            content.add(text("Други линии на оваа постојка", 15f, true, C.SUB), top = dp(20))
            val grid = GridLayout(this).apply { columnCount = 6 }
            others.forEach { r ->
                grid.addView(lineBadge(s.g.routeShort[r], s.g.routeColor[r], 15f).apply {
                    setOnClickListener { startActivity(Intent(this@TimetableActivity, LineActivity::class.java).putExtra("route", r)) }
                }, GridLayout.LayoutParams().apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            content.add(grid, top = dp(6))
        }
    }
}
