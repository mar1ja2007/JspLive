package mk.skopje.bus.core

import java.io.BufferedReader
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.ZipInputStream

/**
 * Компактен приказ на GTFS возниот ред во меморија.
 * Сите времиња се во секунди од полноќ на денот на услугата (може > 24:00).
 * Датумите се цели броеви во формат yyyymmdd.
 */
class GtfsData(
    val stopIds: Array<String>,
    val stopNames: Array<String>,
    val stopLat: DoubleArray,
    val stopLon: DoubleArray,
    val routeIds: Array<String>,
    val routeShort: Array<String>,
    val routeLong: Array<String>,
    val routeColor: Array<String>,
    val serviceIds: Array<String>,
    val svcDays: IntArray,      // бит 0 = понеделник ... бит 6 = недела
    val svcStart: IntArray,
    val svcEnd: IntArray,
    val exDate: IntArray,
    val exService: IntArray,
    val exType: IntArray,       // 1 = додадена, 2 = отстранета
    val tripRoute: IntArray,
    val tripService: IntArray,
    val tripDir: IntArray,      // -1 ако нема direction_id
    val tripHeadsign: Array<String>,
    val tripOffset: IntArray,   // големина nTrips+1, индекс во st*
    val stStop: IntArray,
    val stArr: IntArray,
    val stDep: IntArray,
) {
    val nStops get() = stopIds.size
    val nRoutes get() = routeIds.size
    val nTrips get() = tripRoute.size

    fun write(out: DataOutputStream) {
        out.writeInt(FORMAT_VERSION)
        writeStrings(out, stopIds); writeStrings(out, stopNames)
        writeDoubles(out, stopLat); writeDoubles(out, stopLon)
        writeStrings(out, routeIds); writeStrings(out, routeShort)
        writeStrings(out, routeLong); writeStrings(out, routeColor)
        writeStrings(out, serviceIds)
        writeInts(out, svcDays); writeInts(out, svcStart); writeInts(out, svcEnd)
        writeInts(out, exDate); writeInts(out, exService); writeInts(out, exType)
        writeInts(out, tripRoute); writeInts(out, tripService); writeInts(out, tripDir)
        writeStrings(out, tripHeadsign)
        writeInts(out, tripOffset); writeInts(out, stStop); writeInts(out, stArr); writeInts(out, stDep)
        out.flush()
    }

    companion object {
        const val FORMAT_VERSION = 3

        fun read(inp: DataInputStream): GtfsData {
            require(inp.readInt() == FORMAT_VERSION) { "стара верзија на кеш" }
            return GtfsData(
                readStrings(inp), readStrings(inp), readDoubles(inp), readDoubles(inp),
                readStrings(inp), readStrings(inp), readStrings(inp), readStrings(inp),
                readStrings(inp),
                readInts(inp), readInts(inp), readInts(inp),
                readInts(inp), readInts(inp), readInts(inp),
                readInts(inp), readInts(inp), readInts(inp),
                readStrings(inp),
                readInts(inp), readInts(inp), readInts(inp), readInts(inp),
            )
        }

        private fun writeStrings(o: DataOutputStream, a: Array<String>) { o.writeInt(a.size); a.forEach { o.writeUTF(it) } }
        private fun writeInts(o: DataOutputStream, a: IntArray) { o.writeInt(a.size); a.forEach { o.writeInt(it) } }
        private fun writeDoubles(o: DataOutputStream, a: DoubleArray) { o.writeInt(a.size); a.forEach { o.writeDouble(it) } }
        private fun readStrings(i: DataInputStream) = Array(i.readInt()) { i.readUTF() }
        private fun readInts(i: DataInputStream) = IntArray(i.readInt()) { i.readInt() }
        private fun readDoubles(i: DataInputStream) = DoubleArray(i.readInt()) { i.readDouble() }

        /** Чита GTFS .zip поток и го претвора во GtfsData. */
        fun parseZip(input: InputStream): GtfsData {
            val files = HashMap<String, List<Map<String, String>>?>()
            var stopTimesRaw: StopTimesRaw? = null
            // stop_times треба trip индекси, па го читаме во сурова форма и го спојуваме подоцна
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val name = e.name.substringAfterLast('/')
                    when (name) {
                        "stops.txt", "routes.txt", "trips.txt", "calendar.txt", "calendar_dates.txt" ->
                            files[name] = readCsvMaps(zip)
                        "stop_times.txt" -> stopTimesRaw = readStopTimes(zip)
                    }
                }
            }
            return build(files, stopTimesRaw ?: error("Нема stop_times.txt во фидот"))
        }

        private fun build(files: Map<String, List<Map<String, String>>?>, st: StopTimesRaw): GtfsData {
            val stops = files["stops.txt"] ?: error("Нема stops.txt")
            val routes = files["routes.txt"] ?: error("Нема routes.txt")
            val trips = files["trips.txt"] ?: error("Нема trips.txt")
            val cal = files["calendar.txt"] ?: emptyList()
            val calDates = files["calendar_dates.txt"] ?: emptyList()

            // Постојки (само вистински постојки, location_type 0/празно)
            val stopRows = stops.filter { (it["location_type"] ?: "").let { t -> t.isEmpty() || t == "0" } }
            val stopIdx = HashMap<String, Int>()
            stopRows.forEachIndexed { i, r -> stopIdx[r["stop_id"]!!] = i }

            val routeIdx = HashMap<String, Int>()
            routes.forEachIndexed { i, r -> routeIdx[r["route_id"]!!] = i }

            // Услуги
            val svcIdx = LinkedHashMap<String, Int>()
            fun svc(id: String) = svcIdx.getOrPut(id) { svcIdx.size }
            val calById = HashMap<String, Map<String, String>>()
            cal.forEach { calById[it["service_id"]!!] = it; svc(it["service_id"]!!) }
            calDates.forEach { svc(it["service_id"]!!) }
            trips.forEach { svc(it["service_id"]!!) }
            val serviceIds = svcIdx.keys.toTypedArray()
            val dayKeys = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
            val svcDays = IntArray(serviceIds.size)
            val svcStart = IntArray(serviceIds.size) { 99991231 }
            val svcEnd = IntArray(serviceIds.size) { 0 }
            serviceIds.forEachIndexed { i, id ->
                val r = calById[id] ?: return@forEachIndexed
                var m = 0
                dayKeys.forEachIndexed { b, k -> if (r[k] == "1") m = m or (1 shl b) }
                svcDays[i] = m
                svcStart[i] = r["start_date"]?.toIntOrNull() ?: 0
                svcEnd[i] = r["end_date"]?.toIntOrNull() ?: 99991231
            }
            val exDate = IntArray(calDates.size) { calDates[it]["date"]!!.toInt() }
            val exService = IntArray(calDates.size) { svcIdx[calDates[it]["service_id"]!!]!! }
            val exType = IntArray(calDates.size) { calDates[it]["exception_type"]!!.toInt() }

            // Патувања (само тие со позната линија)
            val tripRows = trips.filter { routeIdx.containsKey(it["route_id"]) }
            val tripIdx = HashMap<String, Int>()
            tripRows.forEachIndexed { i, r -> tripIdx[r["trip_id"]!!] = i }
            val nT = tripRows.size

            // Распредели stop_times по патувања
            val n = st.size
            val rowTrip = IntArray(n)
            val count = IntArray(nT + 1)
            for (k in 0 until n) {
                val t = tripIdx[st.tripId[k]] ?: -1
                val s = stopIdx[st.stopId[k]] ?: -1
                rowTrip[k] = if (s < 0) -1 else t
                if (rowTrip[k] >= 0) count[rowTrip[k]]++
            }
            val offset = IntArray(nT + 1)
            for (t in 0 until nT) offset[t + 1] = offset[t] + count[t]
            val total = offset[nT]
            val stStop = IntArray(total); val stArr = IntArray(total); val stDep = IntArray(total)
            val stSeq = IntArray(total)
            val fill = offset.copyOf()
            for (k in 0 until n) {
                val t = rowTrip[k]; if (t < 0) continue
                val p = fill[t]++
                stStop[p] = stopIdx[st.stopId[k]]!!
                stArr[p] = st.arr[k]; stDep[p] = st.dep[k]; stSeq[p] = st.seq[k]
            }
            // Сортирај секое патување по stop_sequence и пополни празни времиња
            for (t in 0 until nT) {
                val a = offset[t]; val b = offset[t + 1]
                for (i in a + 1 until b) {
                    var j = i
                    while (j > a && stSeq[j - 1] > stSeq[j]) {
                        swap(stSeq, j, j - 1); swap(stStop, j, j - 1); swap(stArr, j, j - 1); swap(stDep, j, j - 1); j--
                    }
                }
                for (i in a until b) {
                    if (stArr[i] < 0) stArr[i] = stDep[i]
                    if (stDep[i] < 0) stDep[i] = stArr[i]
                }
                interpolate(stArr, stDep, a, b)
            }

            return GtfsData(
                stopIds = Array(stopRows.size) { stopRows[it]["stop_id"]!! },
                stopNames = Array(stopRows.size) { cleanName(stopRows[it]["stop_name"] ?: "") },
                stopLat = DoubleArray(stopRows.size) { stopRows[it]["stop_lat"]?.toDoubleOrNull() ?: 0.0 },
                stopLon = DoubleArray(stopRows.size) { stopRows[it]["stop_lon"]?.toDoubleOrNull() ?: 0.0 },
                routeIds = Array(routes.size) { routes[it]["route_id"]!! },
                routeShort = Array(routes.size) { routes[it]["route_short_name"].orEmpty().ifBlank { routes[it]["route_id"]!! } },
                routeLong = Array(routes.size) { routes[it]["route_long_name"].orEmpty() },
                routeColor = Array(routes.size) { routes[it]["route_color"].orEmpty() },
                serviceIds = serviceIds, svcDays = svcDays, svcStart = svcStart, svcEnd = svcEnd,
                exDate = exDate, exService = exService, exType = exType,
                tripRoute = IntArray(nT) { routeIdx[tripRows[it]["route_id"]]!! },
                tripService = IntArray(nT) { svcIdx[tripRows[it]["service_id"]!!]!! },
                tripDir = IntArray(nT) { tripRows[it]["direction_id"]?.toIntOrNull() ?: -1 },
                tripHeadsign = Array(nT) { tripRows[it]["trip_headsign"].orEmpty().trim() },
                tripOffset = offset, stStop = stStop, stArr = stArr, stDep = stDep,
            )
        }

        private fun cleanName(s: String) = s.trim().replace(Regex("\\s+"), " ")

        private fun swap(a: IntArray, i: Int, j: Int) { val x = a[i]; a[i] = a[j]; a[j] = x }

        /** Линеарна интерполација за постојки без време (не-timepoint). */
        private fun interpolate(arr: IntArray, dep: IntArray, a: Int, b: Int) {
            var prev = -1
            for (i in a until b) {
                if (dep[i] >= 0) {
                    if (prev >= 0 && i - prev > 1) {
                        val t0 = dep[prev]; val t1 = arr[i]
                        for (k in prev + 1 until i) {
                            val v = t0 + (t1 - t0) * (k - prev) / (i - prev)
                            arr[k] = v; dep[k] = v
                        }
                    }
                    prev = i
                }
            }
            // ако на краевите нема време, копирај најблиско познато
            var last = -1
            for (i in a until b) if (dep[i] >= 0) last = dep[i] else if (last >= 0) { arr[i] = last; dep[i] = last }
            last = -1
            for (i in b - 1 downTo a) if (dep[i] >= 0) last = arr[i] else { arr[i] = maxOf(last, 0); dep[i] = maxOf(last, 0) }
        }

        // ---------- CSV ----------
        private class StopTimesRaw {
            val tripId = ArrayList<String>(); val stopId = ArrayList<String>()
            var arr = IntArray(1024); var dep = IntArray(1024); var seq = IntArray(1024)
            var size = 0
            fun add(t: String, s: String, a: Int, d: Int, q: Int) {
                if (size == arr.size) {
                    arr = arr.copyOf(size * 2); dep = dep.copyOf(size * 2); seq = seq.copyOf(size * 2)
                }
                tripId.add(t); stopId.add(s); arr[size] = a; dep[size] = d; seq[size] = q; size++
            }
        }

        private fun readStopTimes(inp: InputStream): StopTimesRaw {
            val r = reader(inp)
            val header = parseCsvLine(r.readLine()?.removePrefix("﻿") ?: return StopTimesRaw())
            val iT = header.indexOf("trip_id"); val iS = header.indexOf("stop_id")
            val iA = header.indexOf("arrival_time"); val iD = header.indexOf("departure_time")
            val iQ = header.indexOf("stop_sequence")
            val out = StopTimesRaw()
            val intern = HashMap<String, String>()
            while (true) {
                val line = r.readLine() ?: break
                if (line.isBlank()) continue
                val c = parseCsvLine(line)
                fun g(i: Int) = if (i >= 0 && i < c.size) c[i] else ""
                val t = g(iT).let { intern.getOrPut(it) { it } }
                val s = g(iS).let { intern.getOrPut(it) { it } }
                out.add(t, s, parseTime(g(iA)), parseTime(g(iD)), g(iQ).toIntOrNull() ?: out.size)
            }
            return out
        }

        fun parseTime(s: String): Int {
            val t = s.trim(); if (t.isEmpty()) return -1
            val p = t.split(':'); if (p.size < 2) return -1
            return (p[0].toIntOrNull() ?: return -1) * 3600 + (p[1].toIntOrNull() ?: 0) * 60 + (p.getOrNull(2)?.toIntOrNull() ?: 0)
        }

        private fun reader(inp: InputStream): BufferedReader =
            BufferedReader(InputStreamReader(NonClosing(inp), Charsets.UTF_8), 1 shl 16)

        private fun readCsvMaps(inp: InputStream): List<Map<String, String>> {
            val r = reader(inp)
            val header = parseCsvLine(r.readLine()?.removePrefix("﻿") ?: return emptyList()).map { it.trim() }
            val rows = ArrayList<Map<String, String>>()
            var pending: String? = null
            while (true) {
                var line = r.readLine() ?: break
                if (pending != null) { line = pending + "\n" + line; pending = null }
                if (line.count { it == '"' } % 2 == 1) { pending = line; continue } // ред со нов ред во наводници
                if (line.isBlank()) continue
                val c = parseCsvLine(line)
                val m = HashMap<String, String>(header.size * 2)
                header.forEachIndexed { i, h -> m[h] = c.getOrElse(i) { "" }.trim() }
                rows.add(m)
            }
            return rows
        }

        fun parseCsvLine(line: String): List<String> {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var q = false; var i = 0
            while (i < line.length) {
                val ch = line[i]
                if (q) {
                    if (ch == '"') {
                        if (i + 1 < line.length && line[i + 1] == '"') { sb.append('"'); i++ } else q = false
                    } else sb.append(ch)
                } else when (ch) {
                    '"' -> q = true
                    ',' -> { out.add(sb.toString()); sb.setLength(0) }
                    '\r' -> {}
                    else -> sb.append(ch)
                }
                i++
            }
            out.add(sb.toString())
            return out
        }
    }
}

/** Не дозволува BufferedReader да го затвори ZipInputStream. */
private class NonClosing(private val inp: InputStream) : InputStream() {
    override fun read() = inp.read()
    override fun read(b: ByteArray, off: Int, len: Int) = inp.read(b, off, len)
    override fun close() {}
}
