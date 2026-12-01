package mk.skopje.bus.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.TimePickerDialog
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import mk.skopje.bus.core.Journey
import mk.skopje.bus.core.Leg
import mk.skopje.bus.core.Schedule
import mk.skopje.bus.data.Repo

class PlannerActivity : Activity() {
    private lateinit var content: LinearLayout
    private lateinit var results: LinearLayout
    private lateinit var fromTv: TextView
    private lateinit var toTv: TextView
    private lateinit var timeTv: TextView
    private var from: String? = null
    private var to: String? = null
    private var timeSec: Int? = null // null = сега
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("planner", Context.MODE_PRIVATE) }

    companion object { private const val NEAREST = "📍 Најблиска постојка до мене"; private const val REQ_LOC = 7 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupWindow()
        from = savedInstanceState?.getString("from") ?: prefs.getString("from", null)
        to = savedInstanceState?.getString("to") ?: prefs.getString("to", null)
        withSchedule { s -> build(s) }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out); out.putString("from", from); out.putString("to", to)
    }

    private fun build(s: Schedule) {
        val root = vbox().apply { setBackgroundColor(C.BG); fitsSystemWindows = true }
        root.add(header("Од – До", back = true) { search(s) })
        content = vbox(14)
        root.add(ScrollView(this).apply { addView(content) }, h = 0, weight = 1f)
        setContentView(root)

        val names = s.stopGroups.keys.toList()
        val form = card()
        fun field(label: String, onClick: () -> Unit): TextView {
            form.add(text(label, 13f, true, C.SUB))
            val tv = text("Избери постојка…", 18f, true).apply {
                setPadding(0, dp(4), 0, dp(10)); setOnClickListener { onClick() }
            }
            form.add(tv)
            return tv
        }
        fromTv = field("🟢 ОД") {
            pickStop("Од каде тргнуваш?", names, listOf(NEAREST)) { n -> if (n == NEAREST) locate(s) else { from = n; updateFields(); search(s) } }
        }
        form.divider()
        val swap = text("⇅  замени", 14f, true, C.PRIMARY).apply {
            gravity = Gravity.END; setPadding(0, dp(6), 0, dp(6))
            setOnClickListener { val t = from; from = to; to = t; updateFields(); search(s) }
        }
        form.add(swap)
        toTv = field("🔴 ДО") {
            pickStop("Каде сакаш да стигнеш?", names) { n -> to = n; updateFields(); search(s) }
        }
        form.divider()
        timeTv = text("", 15f, true, C.PRIMARY).apply {
            setPadding(0, dp(10), 0, 0)
            setOnClickListener {
                val now = timeSec ?: nowSec()
                TimePickerDialog(this@PlannerActivity, { _, h, m -> timeSec = h * 3600 + m * 60; updateFields(); search(s) },
                    now / 3600, (now / 60) % 60, true).apply {
                    setButton(TimePickerDialog.BUTTON_NEUTRAL, "Сега") { _, _ -> timeSec = null; updateFields(); search(s) }
                }.show()
            }
        }
        form.add(timeTv)
        content.add(form)

        results = vbox()
        content.add(results, top = dp(8))
        updateFields()
        search(s)
    }

    private fun updateFields() {
        fromTv.text = from ?: "Избери постојка…"
        toTv.text = to ?: "Избери постојка…"
        timeTv.text = "🕒 Поаѓање: " + (timeSec?.let { hhmm(it) } ?: "сега") + "  ▾"
        prefs.edit().putString("from", from).putString("to", to).apply()
    }

    private fun search(s: Schedule) {
        results.removeAllViews()
        val f = from; val t = to
        if (f == null || t == null) {
            results.add(emptyNote("Избери почетна и крајна постојка.")); return
        }
        if (f == t) { results.add(emptyNote("Почетната и крајната постојка се исти.")); return }
        val o = s.stopGroups[f] ?: return; val d = s.stopGroups[t] ?: return
        val day = Repo.today(this) ?: return
        val t0 = timeSec ?: nowSec()
        results.add(emptyNote("⏳ Барам автобуси…"))
        Repo.io.execute {
            val p = Repo.planner!!
            val direct = p.direct(o, d, day, t0)
            val withTr = p.plan(o, d, day, t0, 3)
            main.post { if (!isFinishing) showResults(s, direct, withTr, t0) }
        }
    }

    private fun showResults(s: Schedule, direct: List<Journey>, withTr: List<Journey>, t0: Int) {
        results.removeAllViews()
        val linesDirect = direct.map { it.rides[0].route }.distinct()
        if (linesDirect.isNotEmpty()) {
            results.add(text("Директни автобуси", 19f, true), top = dp(12))
            val chips = hbox()
            linesDirect.forEach { r -> chips.add(lineBadge(s.g.routeShort[r], s.g.routeColor[r], 15f), ViewGroup.LayoutParams.WRAP_CONTENT); chips.add(android.view.View(this), dp(6), 1) }
            results.add(text("Линии што одат таму:", 13f, false, C.SUB), top = dp(4))
            results.add(chips, top = dp(4))
            direct.forEach { results.add(journeyCard(s, it, t0), top = dp(10)) }
        }
        val bestDirectArr = direct.minOfOrNull { it.arr } ?: Int.MAX_VALUE
        val directSigs = direct.map { it.signature() }.toSet()
        val alt = withTr.filter { it.signature() !in directSigs && (direct.isEmpty() || it.arr < bestDirectArr - 120) }
        if (alt.isNotEmpty()) {
            results.add(text(if (direct.isEmpty()) "Најбрзи патувања" else "Побрзо со прекачување", 19f, true), top = dp(20))
            alt.forEach { results.add(journeyCard(s, it, t0), top = dp(10)) }
        }
        if (direct.isEmpty() && alt.isEmpty()) {
            results.add(emptyNote("Не најдов автобус за оваа релација во следните часови за избраниот ден.\nПробај друго време или соседна постојка."))
        }
    }

    private fun journeyCard(s: Schedule, j: Journey, now: Int): LinearLayout {
        val c = card()
        val dur = (j.arr - j.legs.first().dep) / 60
        val head = hbox()
        head.add(text(hhmm(j.legs.first().dep) + " → " + hhmm(j.arr), 20f, true), 0, weight = 1f)
        head.add(text("$dur мин", 15f, true, C.SUB), ViewGroup.LayoutParams.WRAP_CONTENT)
        c.add(head)
        val tr = j.transfers
        c.add(text((if (tr == 0) "без прекачување" else "$tr прекачување" + (if (tr > 1) "а" else "")) +
                " · тргнува " + inMinutes(j.dep, nowSec()), 13f, false, if (j.dep - nowSec() in 0..600) C.GREEN else C.SUB))
        j.legs.forEach { l -> c.add(legView(s, l), top = dp(10)) }
        return c
    }

    private fun legView(s: Schedule, l: Leg): LinearLayout {
        val g = s.g
        if (l.walk) {
            val same = g.stopNames[l.fromStop] == g.stopNames[l.toStop]
            val mins = ((l.arr - l.dep) / 60).coerceAtLeast(1)
            return hbox().apply {
                add(text(if (same) "🚶 Премини на постојката „${g.stopNames[l.toStop]}“ од другата страна (~$mins мин)"
                         else "🚶 Пешачи до „${g.stopNames[l.toStop]}“ (~$mins мин)", 14f, false, C.SUB))
            }
        }
        val box = hbox().apply { gravity = Gravity.TOP }
        box.add(lineBadge(g.routeShort[l.route], g.routeColor[l.route], 16f), ViewGroup.LayoutParams.WRAP_CONTENT)
        val info = vbox().apply { setPadding(dp(12), 0, 0, 0) }
        info.add(text("→ " + l.headsign, 13f, false, C.SUB))
        info.add(text("🟢 Качи се во ${hhmm(l.dep)} на „${g.stopNames[l.fromStop]}“", 15f, true))
        info.add(text("🔴 Симни се на „${g.stopNames[l.toStop]}“ во ${hhmm(l.arr)}", 15f, true, C.PRIMARY_DARK), top = dp(2))
        info.add(text("${l.stopsCount} " + (if (l.stopsCount == 1) "постојка" else "постојки") + " · ${(l.arr - l.dep) / 60} мин возење", 13f, false, C.SUB))
        box.add(info, 0, weight = 1f)
        return box
    }

    // ---------- локација ----------
    private var pendingSchedule: Schedule? = null

    private fun locate(s: Schedule) {
        pendingSchedule = s
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOC)
            return
        }
        fetchLocation(s)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == REQ_LOC) {
            val s = pendingSchedule ?: return
            if (res.any { it == PackageManager.PERMISSION_GRANTED }) fetchLocation(s)
            else Toast.makeText(this, "Без дозвола за локација избери ја постојката рачно.", Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("MissingPermission")
    private fun fetchLocation(s: Schedule) {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val recent = lm.getProviders(true).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 5 * 60_000 }
            .minByOrNull { it.accuracy }
        if (recent != null) { useLocation(s, recent); return }
        Toast.makeText(this, "Ја барам твојата локација…", Toast.LENGTH_SHORT).show()
        val provider = when {
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> { Toast.makeText(this, "Вклучи ја локацијата на телефонот.", Toast.LENGTH_LONG).show(); return }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            lm.getCurrentLocation(provider, null, mainExecutor) { loc ->
                if (loc != null) useLocation(s, loc)
                else Toast.makeText(this, "Не можам да ја најдам локацијата.", Toast.LENGTH_LONG).show()
            }
        } else {
            @Suppress("DEPRECATION")
            lm.requestSingleUpdate(provider, { loc -> useLocation(s, loc) }, Looper.getMainLooper())
        }
    }

    private fun useLocation(s: Schedule, loc: Location) {
        val near = Repo.planner?.nearestStops(loc.latitude, loc.longitude, 6) ?: return
        if (near.isEmpty()) return
        val labels = near.map { (n, d) -> "$n  (${d.toInt()} m)" }
        android.app.AlertDialog.Builder(this).setTitle("Најблиски постојки")
            .setItems(labels.toTypedArray()) { _, i -> from = near[i].first; updateFields(); search(s) }
            .show()
    }
}
