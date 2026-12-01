package mk.skopje.bus.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import mk.skopje.bus.core.Schedule
import mk.skopje.bus.data.Repo
import mk.skopje.bus.widget.BusWidget
import java.time.Instant
import java.time.ZoneId

class MainActivity : Activity() {
    private lateinit var content: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { if (Repo.schedule != null) render(null); handler.postDelayed(this, 30_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupWindow()
        val root = vbox().apply { setBackgroundColor(C.BG); fitsSystemWindows = true }
        root.add(header { render(null) })
        content = vbox(14)
        val scroll = ScrollView(this).apply { addView(content) }
        root.add(scroll, h = 0, weight = 1f)
        setContentView(root)
        if (savedInstanceState == null) Repo.resetDayOverride() // рачниот избор на ден важи само до следното отворање

        content.add(emptyNote("⏳ Се вчитува возниот ред на ЈСП…\n(првиот пат се симнуваат податоците, може да потрае до една минута)"))
        Repo.ensure(this) { err -> render(err); BusWidget.refreshAll(this) }
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }

    private var lastErr: String? = null

    private fun render(err: String?) {
        if (err != null) lastErr = err
        content.removeAllViews()
        val s = Repo.schedule
        if (s == null) {
            content.add(emptyNote("⚠️ ${lastErr ?: "Нема податоци."}\n\nПровери ја интернет врската и обиди се повторно."))
            content.add(pill("Обиди се повторно") { retry(true) }, top = dp(8))
            return
        }
        val day = Repo.today(this)!!
        lastErr?.let { content.add(text("⚠️ $it", 13f, false, C.PRIMARY_DARK), top = 0) }
        if (day.outsideFeed) content.add(text("ℹ️ Податоците важат до ${Schedule.fromYmd(s.feedEnd).format(SHORT_DATE)} – " +
                "прикажан е возниот ред за сличен ден. Освежи ги податоците подолу.", 13f, false, C.SUB))

        // Од – до
        val plan = card().apply {
            add(text("📍 Сакам да стигнам од – до", 17f, true))
            add(text("Кои автобуси одат таму, каде да се качам и на која постојка да се симнам", 13f, false, C.SUB))
            setOnClickListener { startActivity(Intent(this@MainActivity, PlannerActivity::class.java)) }
        }
        content.add(plan, top = dp(4))

        // Омилени
        content.add(text("Омилени", 20f, true), top = dp(20))
        val favs = Repo.favorites(this).mapNotNull { f -> Repo.resolve(f)?.let { f to it } }
        val favCard = card().apply { setPadding(0, 0, 0, 0) }
        if (favs.isEmpty()) {
            favCard.add(text("Отвори линија или постојка и притисни ☆ „Додај во омилени“. Првата омилена се прикажува на виџетот.",
                14f, false, C.SUB).apply { setPadding(dp(16), dp(14), dp(16), dp(14)) })
        }
        val now = nowSec()
        favs.forEachIndexed { i, (f, res) ->
            val (r, key, stop) = res
            val v = s.variant(r, key)!!
            val deps = s.departures(v, stop, day).filter { it.time >= now - 30 }.take(2)
            val row = hbox().apply { setPadding(dp(14), dp(12), dp(14), dp(12)) }
            row.add(lineBadge(s.g.routeShort[r], s.g.routeColor[r], 16f), ViewGroup.LayoutParams.WRAP_CONTENT)
            row.add(vbox().apply {
                setPadding(dp(12), 0, dp(8), 0)
                add(text(s.g.stopNames[stop], 15f, true).apply { maxLines = 1 })
                add(text("→ " + v.headsign + if (i == 0) "  · на виџет" else "", 12f, false, C.SUB).apply { maxLines = 1 })
            }, 0, weight = 1f)
            row.add(vbox().apply {
                gravity = Gravity.END
                add(text(if (deps.isEmpty()) "—" else deps.joinToString(" · ") { hhmm(it.time) }, 16f, true).apply { gravity = Gravity.END })
                add(text(deps.firstOrNull()?.let { inMinutes(it.time, now) } ?: "нема денес", 12f, true,
                    if (deps.isEmpty()) C.SUB else C.GREEN).apply { gravity = Gravity.END })
            }, ViewGroup.LayoutParams.WRAP_CONTENT)
            row.setOnClickListener { openTimetable(r, key, stop) }
            row.setOnLongClickListener {
                AlertDialog.Builder(this).setTitle(s.g.routeShort[r] + " · " + s.g.stopNames[stop])
                    .setItems(arrayOf("📌 Прикажи на виџет (стави прва)", "Отстрани од омилени")) { _, w ->
                        if (w == 0) Repo.moveFavoriteToTop(this, f) else Repo.toggleFavorite(this, f)
                        BusWidget.refreshAll(this); render(null)
                    }.show()
                true
            }
            favCard.add(row)
            if (i < favs.size - 1) favCard.divider()
        }
        content.add(favCard, top = dp(6))
        if (favs.size > 1) content.add(text("Задржи прст на омилена за да ја ставиш на виџет или да ја отстраниш.", 12f, false, C.SUB), top = dp(4))

        // Линии
        content.add(text("Линии", 20f, true), top = dp(22))
        val cols = 5
        val grid = GridLayout(this).apply { columnCount = cols }
        for (r in s.routesSorted) {
            val b = lineBadge(s.g.routeShort[r], s.g.routeColor[r], 17f).apply {
                setPadding(0, dp(12), 0, dp(12))
                setOnClickListener {
                    startActivity(Intent(this@MainActivity, LineActivity::class.java).putExtra("route", r))
                }
            }
            val lp = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f))
            lp.width = 0; lp.setMargins(dp(4), dp(4), dp(4), dp(4))
            grid.addView(b, lp)
        }
        content.add(grid, top = dp(6))

        // Податоци и виџет
        val info = card()
        val upd = Repo.lastUpdate(this)
        val updTxt = if (upd == 0L) "—" else Instant.ofEpochMilli(upd).atZone(ZoneId.systemDefault()).toLocalDate().format(SHORT_DATE)
        info.add(text("Податоци: официјален GTFS возен ред на ЈСП Скопје\nСимнати: $updTxt · важат до ${Schedule.fromYmd(s.feedEnd).format(SHORT_DATE)}", 13f, false, C.SUB))
        info.add(text("Виџет: долго притисни празно место на почетниот екран → Виџети → „Бус Скопје“. " +
                "Виџетот ја прикажува првата омилена.", 13f, false, C.SUB), top = dp(8))
        if (android.os.Build.VERSION.SDK_INT >= 31 && BusWidget.hasWidgets(this) && !BusWidget.canExact(this)) {
            info.add(pill("⏰ Дозволи точно освежување на виџетот", false) {
                runCatching {
                    startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        android.net.Uri.parse("package:$packageName")))
                }
            }, top = dp(10))
        }
        val btns = hbox()
        btns.add(pill("⟳ Освежи податоци", false) { retry(true) }, ViewGroup.LayoutParams.WRAP_CONTENT)
        btns.add(text("Извор…", 13f, false, C.SUB).apply {
            setPadding(dp(16), dp(10), dp(8), dp(10)); setOnClickListener { editUrl() }
        }, ViewGroup.LayoutParams.WRAP_CONTENT)
        info.add(btns, top = dp(10))
        content.add(info, top = dp(20))
    }

    private fun retry(force: Boolean) {
        content.removeAllViews()
        content.add(emptyNote("⏳ Се симнува возниот ред…"))
        lastErr = null
        Repo.ensure(this, force) { err -> render(err); BusWidget.refreshAll(this) }
    }

    private fun editUrl() {
        val et = EditText(this).apply {
            setText(Repo.customUrl(this@MainActivity) ?: ""); hint = Repo.FEED_URLS.first(); setSingleLine()
        }
        AlertDialog.Builder(this).setTitle("Адреса на GTFS фидот (празно = стандардна)")
            .setView(et).setPositiveButton("Зачувај") { _, _ -> Repo.setCustomUrl(this, et.text.toString().trim()) }
            .setNegativeButton("Откажи", null).show()
    }

    private fun openTimetable(r: Int, key: String, stop: Int) =
        startActivity(Intent(this, TimetableActivity::class.java).putExtra("route", r).putExtra("var", key).putExtra("stop", stop))
}
