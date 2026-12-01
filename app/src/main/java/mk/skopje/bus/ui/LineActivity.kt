package mk.skopje.bus.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import mk.skopje.bus.core.Schedule
import mk.skopje.bus.core.Variant

class LineActivity : Activity() {
    private lateinit var content: LinearLayout
    private var route = 0
    private var selKey: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupWindow()
        route = intent.getIntExtra("route", 0)
        selKey = savedInstanceState?.getString("var")
        withSchedule { s ->
            val root = vbox().apply { setBackgroundColor(C.BG); fitsSystemWindows = true }
            root.add(header("Линија " + s.g.routeShort[route] + "\n" + s.g.routeLong[route], back = true) { render(s) })
            content = vbox(14)
            root.add(ScrollView(this).apply { addView(content) }, h = 0, weight = 1f)
            setContentView(root)
            render(s)
        }
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("var", selKey) }

    private fun render(s: Schedule) {
        content.removeAllViews()
        val vars = s.variants(route)
        if (vars.isEmpty()) { content.add(emptyNote("Нема податоци за оваа линија.")); return }
        val v: Variant = vars.firstOrNull { it.key == selKey } ?: vars.first()
        selKey = v.key

        content.add(text("Насока", 14f, true, C.SUB))
        val dirs = hbox()
        for (x in vars) {
            dirs.add(pill("→ " + x.headsign, x.key == v.key) { selKey = x.key; render(s) }.apply {
                (layoutParams as? LinearLayout.LayoutParams)?.rightMargin = dp(8)
            }, ViewGroup.LayoutParams.WRAP_CONTENT)
            dirs.add(android.view.View(this), dp(8), 1)
        }
        content.add(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(dirs) }, top = dp(6))

        val day = mk.skopje.bus.data.Repo.today(this)!!
        val now = nowSec()
        content.add(text("Постојки (притисни за возен ред)", 14f, true, C.SUB), top = dp(18))
        val list = card().apply { setPadding(0, dp(4), 0, dp(4)) }
        v.stops.forEachIndexed { i, stop ->
            val isLast = i == v.stops.size - 1
            val row = hbox().apply { setPadding(dp(14), dp(12), dp(14), dp(12)) }
            row.add(text(if (i == 0) "◉" else if (isLast) "◎" else "○", 16f, false, C.PRIMARY), ViewGroup.LayoutParams.WRAP_CONTENT)
            row.add(text(s.g.stopNames[stop], 16f).apply { setPadding(dp(12), 0, dp(8), 0) }, 0, weight = 1f)
            if (!isLast) {
                val next = s.departures(v, stop, day).firstOrNull { it.time >= now }
                row.add(text(next?.let { hhmm(it.time) } ?: "—", 15f, true, if (next != null) C.GREEN else C.SUB),
                    ViewGroup.LayoutParams.WRAP_CONTENT)
                row.setOnClickListener {
                    startActivity(Intent(this, TimetableActivity::class.java)
                        .putExtra("route", route).putExtra("var", v.key).putExtra("stop", stop))
                }
            }
            list.add(row)
            if (!isLast) list.divider()
        }
        content.add(list, top = dp(6))
    }
}
