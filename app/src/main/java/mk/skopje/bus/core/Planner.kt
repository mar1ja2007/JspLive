package mk.skopje.bus.core

import kotlin.math.cos
import kotlin.math.sqrt

class Leg(
    val walk: Boolean,
    val trip: Int,          // -1 за пешачење
    val route: Int,         // -1 за пешачење
    val headsign: String,
    val fromStop: Int,
    val toStop: Int,
    val dep: Int,
    val arr: Int,
    val stopsCount: Int,    // број на постојки возење
)

class Journey(val legs: List<Leg>) {
    val dep get() = legs.first { !it.walk }.dep
    val arr get() = legs.last().arr
    val rides get() = legs.filter { !it.walk }
    val transfers get() = (rides.size - 1).coerceAtLeast(0)
    fun signature() = rides.joinToString("|") { "${it.trip}:${it.fromStop}:${it.toStop}" }
}

/**
 * Планер „од – до“.
 *  - direct(): сите автобуси што одат директно (без прекачување)
 *  - plan(): најрано пристигнување со прекачувања и кратко пешачење (Connection Scan Algorithm)
 */
class Planner(private val s: Schedule) {
    private val g = s.g

    companion object {
        const val MAX_WALK_M = 450.0
        const val WALK_SPEED = 1.2        // m/s
        const val TRANSFER_SLACK = 60     // секунди при прекачување
        private const val INF = Int.MAX_VALUE
    }

    // ---------- пешачки врски меѓу блиски постојки ----------
    private val fpOff: IntArray
    private val fpTo: IntArray
    private val fpTime: IntArray

    init {
        val n = g.nStops
        val lists = Array(n) { ArrayList<Long>() }
        // мрежа за побрзо барање соседи
        val cell = 0.005
        val grid = HashMap<Long, MutableList<Int>>()
        fun key(la: Double, lo: Double) = (Math.floor(la / cell).toLong() shl 32) xor (Math.floor(lo / cell).toLong() and 0xffffffffL)
        for (i in 0 until n) grid.getOrPut(key(g.stopLat[i], g.stopLon[i])) { ArrayList() }.add(i)
        for (i in 0 until n) {
            val la = g.stopLat[i]; val lo = g.stopLon[i]
            if (la == 0.0 && lo == 0.0) continue
            for (dy in -1..1) for (dx in -1..1) {
                val k = key(la + dy * cell, lo + dx * cell)
                grid[k]?.forEach { j ->
                    if (j != i) {
                        val d = distM(la, lo, g.stopLat[j], g.stopLon[j])
                        if (d <= MAX_WALK_M) lists[i].add((j.toLong() shl 32) or (d * 1.25 / WALK_SPEED + 30).toLong())
                    }
                }
            }
        }
        fpOff = IntArray(n + 1)
        for (i in 0 until n) fpOff[i + 1] = fpOff[i] + lists[i].size
        fpTo = IntArray(fpOff[n]); fpTime = IntArray(fpOff[n])
        for (i in 0 until n) lists[i].forEachIndexed { k, v ->
            fpTo[fpOff[i] + k] = (v ushr 32).toInt(); fpTime[fpOff[i] + k] = (v and 0xffffffffL).toInt()
        }
    }

    fun distM(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val x = (lo2 - lo1) * cos(Math.toRadians((la1 + la2) / 2)) * 111320.0
        val y = (la2 - la1) * 110540.0
        return sqrt(x * x + y * y)
    }

    fun nearestStops(lat: Double, lon: Double, limit: Int = 5): List<Pair<String, Double>> {
        val best = HashMap<String, Double>()
        for ((name, ids) in s.stopGroups) {
            val d = ids.minOf { distM(lat, lon, g.stopLat[it], g.stopLon[it]) }
            best[name] = d
        }
        return best.entries.sortedBy { it.value }.take(limit).map { it.key to it.value }
    }

    // ---------- конекции за даден ден ----------
    private class Conns(val from: IntArray, val to: IntArray, val dep: IntArray, val arr: IntArray, val vtrip: IntArray, val pos: IntArray)

    private var cacheKey: Any? = null
    private var cache: Conns? = null

    private fun conns(day: ServiceDay): Conns {
        val key = Triple(day.effective, day.dayType, day.requested)
        cache?.let { if (cacheKey == key) return it }
        val nT = g.nTrips
        var cnt = 0
        val f = IntBuf(); val t = IntBuf(); val d = IntBuf(); val a = IntBuf(); val v = IntBuf(); val p = IntBuf()
        for (vt in 0 until 2 * nT) {
            val trip = vt % nT
            val prev = vt >= nT
            val on = if (prev) day.activePrev[g.tripService[trip]] else day.active[g.tripService[trip]]
            if (!on) continue
            val shift = if (prev) -86400 else 0
            val s0 = g.tripOffset[trip]; val s1 = g.tripOffset[trip + 1]
            for (i in s0 until s1 - 1) {
                val dep = g.stDep[i] + shift
                if (dep < 0) continue
                f.add(g.stStop[i]); t.add(g.stStop[i + 1]); d.add(dep); a.add(g.stArr[i + 1] + shift); v.add(vt); p.add(i)
                cnt++
            }
        }
        val keys = LongArray(cnt) { (d[it].toLong() shl 32) or it.toLong() }
        keys.sort()
        val idx = IntArray(cnt) { (keys[it] and 0xffffffffL).toInt() }
        val c = Conns(
            IntArray(cnt) { f[idx[it]] }, IntArray(cnt) { t[idx[it]] }, IntArray(cnt) { d[idx[it]] },
            IntArray(cnt) { a[idx[it]] }, IntArray(cnt) { v[idx[it]] }, IntArray(cnt) { p[idx[it]] },
        )
        cache = c; cacheKey = key
        return c
    }

    // ---------- директни автобуси ----------
    fun direct(origins: IntArray, targets: IntArray, day: ServiceDay, t0: Int, limit: Int = 8): List<Journey> {
        val oSet = origins.toHashSet(); val tSet = targets.toHashSet()
        val res = ArrayList<Journey>()
        val nT = g.nTrips
        for (vt in 0 until 2 * nT) {
            val trip = vt % nT; val prev = vt >= nT
            val on = if (prev) day.activePrev[g.tripService[trip]] else day.active[g.tripService[trip]]
            if (!on) continue
            val shift = if (prev) -86400 else 0
            val s0 = g.tripOffset[trip]; val s1 = g.tripOffset[trip + 1]
            var lastO = -1
            for (i in s0 until s1) {
                val st = g.stStop[i]
                if (lastO >= 0 && st in tSet && i > lastO) {
                    val r = g.tripRoute[trip]
                    res.add(Journey(listOf(Leg(false, trip, r, g.tripHeadsign[trip], g.stStop[lastO], st,
                        g.stDep[lastO] + shift, g.stArr[i] + shift, i - lastO))))
                    break
                }
                if (st in oSet && g.stDep[i] + shift >= t0 && i < s1 - 1) lastO = i
            }
        }
        return res.sortedWith(compareBy({ it.dep }, { it.arr })).take(limit)
    }

    // ---------- со прекачување (CSA) ----------
    fun plan(origins: IntArray, targets: IntArray, day: ServiceDay, t0: Int, count: Int = 3): List<Journey> {
        val out = ArrayList<Journey>()
        val seen = HashSet<String>()
        var t = t0
        repeat(count + 2) {
            if (out.size >= count) return out
            val j = csa(origins, targets, day, t) ?: return out
            if (seen.add(j.signature())) out.add(j)
            t = j.dep + 60
        }
        return out
    }

    private fun csa(origins: IntArray, targets: IntArray, day: ServiceDay, t0: Int): Journey? {
        val c = conns(day)
        val n = g.nStops
        val T = IntArray(n) { INF }
        val kind = ByteArray(n)      // 1 почеток, 2 возење, 3 пешачење
        val inEnter = IntArray(n) { -1 }; val inExit = IntArray(n) { -1 }
        val walkFrom = IntArray(n) { -1 }; val walkT = IntArray(n)
        val isTarget = BooleanArray(n); targets.forEach { isTarget[it] = true }
        val reach = IntArray(2 * g.nTrips) { -1 }
        var best = INF; var bestStop = -1

        fun relaxWalk(from: Int, at: Int) {
            for (k in fpOff[from] until fpOff[from + 1]) {
                val to = fpTo[k]; val tt = at + fpTime[k]
                if (tt < T[to]) {
                    T[to] = tt; kind[to] = 3; walkFrom[to] = from; walkT[to] = fpTime[k]
                    if (isTarget[to] && tt < best) { best = tt; bestStop = to }
                }
            }
        }
        for (o in origins) { T[o] = t0; kind[o] = 1; if (isTarget[o]) return null }
        for (o in origins) relaxWalk(o, t0)

        // прва конекција со dep >= t0
        var lo = 0; var hi = c.dep.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (c.dep[m] < t0) lo = m + 1 else hi = m }

        for (i in lo until c.dep.size) {
            if (c.dep[i] >= best) break
            val vt = c.vtrip[i]
            if (reach[vt] < 0) {
                val f = c.from[i]; val tf = T[f]
                if (tf == INF) continue
                val slack = if (kind[f] == 2.toByte()) TRANSFER_SLACK else 0
                if (tf.toLong() + slack > c.dep[i]) continue
                reach[vt] = i
            }
            val to = c.to[i]
            if (c.arr[i] < T[to]) {
                T[to] = c.arr[i]; kind[to] = 2; inEnter[to] = reach[vt]; inExit[to] = i
                if (isTarget[to] && c.arr[i] < best) { best = c.arr[i]; bestStop = to }
                relaxWalk(to, c.arr[i])
            }
        }
        if (bestStop < 0) return null

        // реконструкција
        val legs = ArrayList<Leg>()
        var cur = bestStop; var guard = 0
        while (kind[cur] != 1.toByte() && guard++ < 30) {
            when (kind[cur]) {
                2.toByte() -> {
                    val e = inEnter[cur]; val x = inExit[cur]
                    val trip = c.vtrip[e] % g.nTrips
                    legs.add(Leg(false, trip, g.tripRoute[trip], g.tripHeadsign[trip], c.from[e], cur,
                        c.dep[e], c.arr[x], c.pos[x] - c.pos[e] + 1))
                    cur = c.from[e]
                }
                3.toByte() -> {
                    legs.add(Leg(true, -1, -1, "", walkFrom[cur], cur, T[cur] - walkT[cur], T[cur], 0))
                    cur = walkFrom[cur]
                }
                else -> return null
            }
        }
        legs.reverse()
        if (legs.none { !it.walk }) return null
        // почетното пешачење нека заврши точно пред првиот автобус
        if (legs.first().walk && legs.size > 1) {
            val w = legs.first(); val dur = w.arr - w.dep; val nx = legs[1].dep
            legs[0] = Leg(true, -1, -1, "", w.fromStop, w.toStop, nx - dur - 60, nx - 60, 0)
        }
        return Journey(legs)
    }

    private class IntBuf {
        var a = IntArray(4096); var size = 0
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
    }
}
