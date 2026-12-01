package mk.skopje.bus.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import mk.skopje.bus.core.DayType
import mk.skopje.bus.core.GtfsData
import mk.skopje.bus.core.Planner
import mk.skopje.bus.core.Schedule
import mk.skopje.bus.core.Schedule.Companion.toYmd
import mk.skopje.bus.core.ServiceDay
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.concurrent.Executors

/** Омилена постојка за виџетот (чуваме ID-а за да преживее ажурирање на податоците). */
data class Favorite(val routeId: String, val variantKey: String, val stopId: String)

object Repo {
    /** Официјален GTFS фид на ЈСП Скопје (преку modeshift) + огледало на Mobility Database. */
    val FEED_URLS = listOf(
        "https://www.modeshift.app/api/v1/9814b106-2afe-47c8-919b-bdec6a5e521e/transport/gtfs/gtfs.zip",
        "https://files.mobilitydatabase.org/mdb-3045/latest.zip",
    )
    private const val REFRESH_AFTER_MS = 3L * 24 * 3600 * 1000

    val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile var schedule: Schedule? = null; private set
    @Volatile private var plannerInst: Planner? = null

    val planner: Planner?
        get() {
            val s = schedule ?: return null
            plannerInst?.let { return it }
            return Planner(s).also { plannerInst = it }
        }

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "gtfs.bin")
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("bus", Context.MODE_PRIVATE)

    fun lastUpdate(ctx: Context) = prefs(ctx).getLong("updated", 0L)
    fun customUrl(ctx: Context): String? = prefs(ctx).getString("url", null)?.takeIf { it.isNotBlank() }
    fun setCustomUrl(ctx: Context, url: String?) = prefs(ctx).edit().putString("url", url).apply()

    // ----- тип на ден (рачно, важи само додека е отворена апликацијата) -----
    @Volatile private var sessionDay: DayType = DayType.AUTO

    @Suppress("UNUSED_PARAMETER")
    fun dayOverride(ctx: Context): DayType = sessionDay

    @Suppress("UNUSED_PARAMETER")
    fun setDayOverride(ctx: Context, t: DayType) { sessionDay = t }

    fun resetDayOverride() { sessionDay = DayType.AUTO }

    /** Возен ред за денес; виџетот секогаш користи автоматски тип на ден (auto = true). */
    fun today(ctx: Context, date: LocalDate = LocalDate.now(), auto: Boolean = false): ServiceDay? =
        schedule?.serviceDay(date, if (auto) DayType.AUTO else dayOverride(ctx))

    // ----- омилени (првата се прикажува на виџетот) -----
    fun favorites(ctx: Context): List<Favorite> {
        val p = prefs(ctx)
        val raw = p.getString("favs", null)
        if (raw == null) { // стара верзија: една омилена
            val r = p.getString("fav_route", null) ?: return emptyList()
            return listOf(Favorite(r, p.getString("fav_var", "")!!, p.getString("fav_stop", "")!!))
        }
        if (raw.isEmpty()) return emptyList()
        return raw.split('\n').mapNotNull { line ->
            val x = line.split('\t'); if (x.size == 3) Favorite(x[0], x[1], x[2]) else null
        }
    }

    private fun saveFavs(ctx: Context, list: List<Favorite>) = prefs(ctx).edit()
        .putString("favs", list.joinToString("\n") { "${it.routeId}\t${it.variantKey}\t${it.stopId}" }).apply()

    fun isFavorite(ctx: Context, f: Favorite) = favorites(ctx).contains(f)

    /** Додава или отстранува; враќа true ако сега е омилена. */
    fun toggleFavorite(ctx: Context, f: Favorite): Boolean {
        val l = favorites(ctx).toMutableList()
        val now = if (l.remove(f)) false else { l.add(f); true }
        saveFavs(ctx, l)
        return now
    }

    fun moveFavoriteToTop(ctx: Context, f: Favorite) {
        val l = favorites(ctx).toMutableList(); l.remove(f); l.add(0, f); saveFavs(ctx, l)
    }

    /** Favorite → (линија, клуч на насока, постојка) според тековните податоци. */
    fun resolve(f: Favorite): Triple<Int, String, Int>? {
        val s = schedule ?: return null
        val r = s.g.routeIds.indexOf(f.routeId); if (r < 0) return null
        val st = s.g.stopIds.indexOf(f.stopId); if (st < 0) return null
        if (s.variant(r, f.variantKey) == null) return null
        return Triple(r, f.variantKey, st)
    }

    fun favOf(r: Int, key: String, stop: Int): Favorite? {
        val s = schedule ?: return null
        return Favorite(s.g.routeIds[r], key, s.g.stopIds[stop])
    }

    // ----- вчитување -----

    /** Синхроно вчитување од кеш (за виџет / позадина). */
    @Synchronized
    fun loadCachedBlocking(ctx: Context): Boolean {
        if (schedule != null) return true
        val f = cacheFile(ctx)
        if (!f.exists()) return false
        return try {
            val g = DataInputStream(BufferedInputStream(FileInputStream(f), 1 shl 16)).use { GtfsData.read(it) }
            schedule = Schedule(g); plannerInst = null
            true
        } catch (e: Exception) {
            f.delete(); false
        }
    }

    fun needsRefresh(ctx: Context): Boolean {
        val s = schedule ?: return true
        if (System.currentTimeMillis() - lastUpdate(ctx) > REFRESH_AFTER_MS) return true
        return LocalDate.now().plusDays(1).toYmd() > s.feedEnd
    }

    /** Симнува нов фид. Враќа null при успех или порака за грешка. */
    @Synchronized
    fun downloadBlocking(ctx: Context): String? {
        val urls = listOfNotNull(customUrl(ctx)) + FEED_URLS
        var lastErr = "непозната грешка"
        val tmpZip = File(ctx.cacheDir, "gtfs.zip")
        for (u in urls) {
            try {
                download(u, tmpZip)
                val g = BufferedInputStream(FileInputStream(tmpZip)).use { GtfsData.parseZip(it) }
                if (g.nTrips == 0) throw IllegalStateException("празен фид")
                val tmp = File(ctx.filesDir, "gtfs.bin.tmp")
                DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 1 shl 16)).use { g.write(it) }
                tmp.renameTo(cacheFile(ctx))
                schedule = Schedule(g); plannerInst = null
                prefs(ctx).edit().putLong("updated", System.currentTimeMillis()).apply()
                tmpZip.delete()
                return null
            } catch (e: Exception) {
                lastErr = "${e.javaClass.simpleName}: ${e.message}"
            }
        }
        tmpZip.delete()
        return lastErr
    }

    private fun download(url: String, out: File) {
        var u = URL(url)
        repeat(5) {
            val c = u.openConnection() as HttpURLConnection
            c.connectTimeout = 20000; c.readTimeout = 60000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "SkopjeBus-Android/1.0")
            val code = c.responseCode
            if (code in 300..399) { // редирект меѓу домени
                u = URL(u, c.getHeaderField("Location")); c.disconnect(); return@repeat
            }
            if (code != 200) { c.disconnect(); throw IllegalStateException("HTTP $code") }
            c.inputStream.use { inp -> FileOutputStream(out).use { inp.copyTo(it, 1 shl 16) } }
            c.disconnect()
            return
        }
        throw IllegalStateException("премногу редиректи")
    }

    /**
     * Обезбедува податоци: кеш → по потреба ново симнување.
     * onDone(error) се повикува на главната нишка; error == null значи сè е во ред.
     */
    fun ensure(ctx: Context, force: Boolean = false, onDone: (String?) -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            val had = loadCachedBlocking(app)
            var err: String? = null
            if (force || !had || needsRefresh(app)) {
                val e = downloadBlocking(app)
                if (e != null) err = if (had) "Не успеав да ги освежам податоците ($e). Се користат зачуваните." else "Не можам да ги симнам податоците: $e"
            }
            main.post { onDone(err) }
        }
    }

    fun favoriteResolved(ctx: Context): Triple<Int, String, Int>? =
        favorites(ctx).firstNotNullOfOrNull { resolve(it) }
}
