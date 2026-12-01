package mk.skopje.bus.core

import java.time.DayOfWeek
import java.time.LocalDate

enum class DayType(val label: String) {
    AUTO("Автоматски"),
    WEEKDAY("Работен ден"),
    SATURDAY("Сабота"),
    SUNDAY("Недела / празник"),
}

/** Варијанта (насока) на линија. */
class Variant(
    val route: Int,
    val key: String,
    val headsign: String,
    val stops: IntArray,     // постојки од најдолгото патување
    val trips: IntArray,
)

class Departure(val time: Int, val trip: Int, val headsign: String)

/** Резултат за избран датум: кои услуги важат. */
class ServiceDay(
    val requested: LocalDate,
    val effective: LocalDate,
    val dayType: DayType,      // вистински тип (WEEKDAY/SATURDAY/SUNDAY)
    val holidayName: String?,
    val outsideFeed: Boolean,  // податоците не го покриваат датумот, користиме сличен ден
    val active: BooleanArray,
    val activePrev: BooleanArray, // за патувања по полноќ од претходниот ден
)

class Schedule(val g: GtfsData) {

    val feedStart: Int
    val feedEnd: Int

    init {
        var s = 99991231; var e = 0
        for (i in g.serviceIds.indices) if (g.svcDays[i] != 0) { s = minOf(s, g.svcStart[i]); e = maxOf(e, g.svcEnd[i]) }
        for (d in g.exDate) { s = minOf(s, d); e = maxOf(e, d) }
        feedStart = s; feedEnd = e
    }

    private val exByDate: Map<Int, List<Int>> = g.exDate.indices.groupBy { g.exDate[it] }

    fun activeOn(date: LocalDate): BooleanArray {
        val ymd = date.toYmd()
        val bit = 1 shl (date.dayOfWeek.value - 1)
        val a = BooleanArray(g.serviceIds.size) { i ->
            (g.svcDays[i] and bit) != 0 && ymd >= g.svcStart[i] && ymd <= g.svcEnd[i]
        }
        exByDate[ymd]?.forEach { k -> a[g.exService[k]] = g.exType[k] == 1 }
        return a
    }

    fun naturalType(date: LocalDate): DayType = when {
        Holidays.name(date) != null -> DayType.SUNDAY
        date.dayOfWeek == DayOfWeek.SUNDAY -> DayType.SUNDAY
        date.dayOfWeek == DayOfWeek.SATURDAY -> DayType.SATURDAY
        else -> DayType.WEEKDAY
    }

    private fun inFeed(d: LocalDate) = d.toYmd() in feedStart..feedEnd

    /** Наоѓа датум во опсегот на фидот од бараниот тип (за застарени податоци или рачен избор). */
    private fun representative(type: DayType, near: LocalDate): LocalDate? {
        if (feedEnd == 0) return null
        val start = fromYmd(feedStart); val end = fromYmd(feedEnd)
        var best: LocalDate? = null
        var d = start
        while (!d.isAfter(end)) {
            if (naturalType(d) == type && activeOn(d).any { it }) {
                // претпочитај ист ден во неделата
                if (best == null || (d.dayOfWeek == near.dayOfWeek && best.dayOfWeek != near.dayOfWeek)) best = d
            }
            d = d.plusDays(1)
        }
        return best
    }

    fun serviceDay(date: LocalDate, override: DayType = DayType.AUTO): ServiceDay {
        val natural = naturalType(date)
        val wanted = if (override == DayType.AUTO) natural else override
        var eff = date
        var outside = false
        if (override != DayType.AUTO && override != natural) {
            eff = representative(wanted, date) ?: date
        } else if (!inFeed(date)) {
            outside = true
            eff = representative(wanted, date) ?: date
        }
        val act = activeOn(eff)
        if (!act.any { it }) { // последна шанса: по календарски знаменца
            val bit = when (wanted) { DayType.SATURDAY -> 1 shl 5; DayType.SUNDAY -> 1 shl 6; else -> 1 shl 2 }
            for (i in act.indices) act[i] = (g.svcDays[i] and bit) != 0
        }
        val prev = if (eff == date) activeOn(date.minusDays(1)) else activeOn(eff.minusDays(1))
        return ServiceDay(date, eff, wanted, Holidays.name(date), outside, act, prev)
    }

    // ---------- Линии и насоки ----------

    val routesSorted: List<Int> by lazy {
        g.routeShort.indices.filter { r -> variants(r).isNotEmpty() }
            .sortedWith(compareBy<Int>({ g.routeShort[it].takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 9999 }, { g.routeShort[it] }))
    }

    private val variantCache = HashMap<Int, List<Variant>>()

    fun variants(route: Int): List<Variant> = variantCache.getOrPut(route) {
        val groups = LinkedHashMap<String, MutableList<Int>>()
        for (t in 0 until g.nTrips) if (g.tripRoute[t] == route) {
            val k = if (g.tripDir[t] >= 0) "d${g.tripDir[t]}" else "h:${g.tripHeadsign[t]}"
            groups.getOrPut(k) { ArrayList() }.add(t)
        }
        groups.entries.sortedBy { it.key }.map { (k, ts) ->
            val longest = ts.maxByOrNull { g.tripOffset[it + 1] - g.tripOffset[it] }!!
            val stops = IntArray(g.tripOffset[longest + 1] - g.tripOffset[longest]) { g.stStop[g.tripOffset[longest] + it] }
            val hs = ts.groupingBy { g.tripHeadsign[it] }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
                .ifBlank { g.stopNames[stops.last()] }
            Variant(route, k, hs, stops, ts.toIntArray())
        }
    }

    fun variant(route: Int, key: String) = variants(route).firstOrNull { it.key == key }

    /** Поаѓања од постојка за насока, во секунди од полноќ на бараниот ден. */
    fun departures(v: Variant, stop: Int, day: ServiceDay): List<Departure> {
        val out = ArrayList<Departure>()
        for (t in v.trips) {
            val today = day.active[g.tripService[t]]
            val prev = day.activePrev[g.tripService[t]]
            if (!today && !prev) continue
            val a = g.tripOffset[t]; val b = g.tripOffset[t + 1]
            for (i in a until b - 1) if (g.stStop[i] == stop) {
                val tm = g.stDep[i]
                if (today) out.add(Departure(tm, t, g.tripHeadsign[t]))
                if (prev && tm >= 86400) out.add(Departure(tm - 86400, t, g.tripHeadsign[t]))
            }
        }
        out.sortBy { it.time }
        return out
    }

    /** Поаѓања од почетната постојка на секое патување во насоката (time = поаѓање од почетна). */
    fun tripDepartures(v: Variant, day: ServiceDay): List<Departure> {
        val out = ArrayList<Departure>()
        for (t in v.trips) {
            val a = g.tripOffset[t]
            if (g.tripOffset[t + 1] - a < 2) continue
            val tm = g.stDep[a]
            if (day.active[g.tripService[t]]) out.add(Departure(tm, t, g.tripHeadsign[t]))
            if (day.activePrev[g.tripService[t]] && tm >= 86400) out.add(Departure(tm - 86400, t, g.tripHeadsign[t]))
        }
        out.sortBy { it.time }
        return out
    }

    // ---------- Постојки по име ----------

    /** Уникатни имиња на постојки → сите stop индекси со тоа име. */
    val stopGroups: Map<String, IntArray> by lazy {
        val used = BooleanArray(g.nStops); g.stStop.forEach { used[it] = true }
        g.stopNames.indices.filter { used[it] }.groupBy { g.stopNames[it] }
            .mapValues { it.value.toIntArray() }.toSortedMap(compareBy { it })
    }

    fun routesAtStops(stops: IntArray): List<Int> {
        val set = stops.toHashSet()
        val r = HashSet<Int>()
        for (t in 0 until g.nTrips) {
            if (g.tripRoute[t] in r) continue
            for (i in g.tripOffset[t] until g.tripOffset[t + 1]) if (g.stStop[i] in set) { r.add(g.tripRoute[t]); break }
        }
        return routesSorted.filter { it in r }
    }

    companion object {
        fun LocalDate.toYmd() = year * 10000 + monthValue * 100 + dayOfMonth
        fun fromYmd(v: Int): LocalDate = LocalDate.of(v / 10000, (v / 100) % 100, v % 100)
        fun hhmm(sec: Int): String { val s = ((sec % 86400) + 86400) % 86400; return "%02d:%02d".format(s / 3600, (s / 60) % 60) }
    }
}

/** Државни празници во С. Македонија (неработни за сите граѓани). */
object Holidays {
    fun name(d: LocalDate): String? {
        when (d.monthValue * 100 + d.dayOfMonth) {
            101 -> return "Нова година"
            107 -> return "Божиќ"
            501 -> return "Ден на трудот"
            524 -> return "Св. Кирил и Методиј"
            802 -> return "Илинден"
            908 -> return "Ден на независноста"
            1011 -> return "Ден на народното востание"
            1023 -> return "Ден на македонската револуционерна борба"
            1208 -> return "Св. Климент Охридски"
        }
        val easter = orthodoxEaster(d.year)
        if (d == easter.plusDays(1)) return "Велигден (втор ден)"
        if (d == easter.minusDays(2)) return "Велики петок"
        return null
    }

    /** Православен Велигден (григоријански датум). */
    fun orthodoxEaster(year: Int): LocalDate {
        val a = year % 4; val b = year % 7; val c = year % 19
        val d = (19 * c + 15) % 30
        val e = (2 * a + 4 * b - d + 34) % 7
        val month = (d + e + 114) / 31
        val day = (d + e + 114) % 31 + 1
        return LocalDate.of(year, month, day).plusDays(13)
    }
}

/** Пребарување на латиница или кирилица. */
object Translit {
    private val map = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'ѓ' to "gj", 'е' to "e", 'ж' to "zh",
        'з' to "z", 'ѕ' to "dz", 'и' to "i", 'ј' to "j", 'к' to "k", 'л' to "l", 'љ' to "lj", 'м' to "m",
        'н' to "n", 'њ' to "nj", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'ќ' to "kj",
        'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "c", 'ч' to "ch", 'џ' to "dj", 'ш' to "sh",
    )

    fun norm(s: String): String {
        val sb = StringBuilder()
        for (ch in s.lowercase()) {
            val m = map[ch]
            when {
                m != null -> sb.append(m)
                ch == 'š' -> sb.append("sh"); ch == 'č' || ch == 'ć' -> sb.append("ch")
                ch == 'ž' -> sb.append("zh"); ch == 'đ' -> sb.append("dj")
                ch.isLetterOrDigit() -> sb.append(ch)
                else -> sb.append(' ')
            }
        }
        // поедноставување за полесно совпаѓање (kj/ch, gj/dj…)
        return sb.toString().replace("kj", "k").replace("ch", "c").replace("gj", "g").replace("dj", "d")
            .replace("zh", "z").replace("sh", "s").replace(Regex("\\s+"), " ").trim()
    }

    fun matches(name: String, query: String): Boolean {
        val q = norm(query); if (q.isEmpty()) return true
        val n = norm(name)
        return q.split(' ').all { n.contains(it) }
    }
}
