package dev.tabletdashboard

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.util.zip.ZipFile

/** Keeps all stops and routes, but departures only for the selected stops. */
class GtfsStore(context: Context) : SQLiteOpenHelper(context, "gtfs.db", null, VERSION) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE stops (id TEXT PRIMARY KEY, code TEXT, name TEXT, search TEXT)")
        db.execSQL("CREATE TABLE routes (id TEXT PRIMARY KEY, short_name TEXT, color TEXT)")
        db.execSQL("CREATE TABLE services (id TEXT PRIMARY KEY, days TEXT, start INTEGER, end INTEGER)")
        db.execSQL("CREATE TABLE exceptions (service_id TEXT, date INTEGER, type INTEGER)")
        db.execSQL(
            "CREATE TABLE departures (stop_id TEXT, trip_id TEXT, route_id TEXT, service_id TEXT, " +
                "headsign TEXT, direction INTEGER, sequence INTEGER, seconds INTEGER)"
        )
        createDropOffs(db)
    }

    /** [TimetableSync] sees the new [VERSION] and fills the table from the saved file. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = createDropOffs(db)

    private fun createDropOffs(db: SQLiteDatabase) = db.execSQL("CREATE TABLE drop_offs (stop_id TEXT, trip_id TEXT)")

    private class StopTime(val stopId: String, val tripId: String, val sequence: Int, val seconds: Int)

    fun rebuild(file: File, stopIds: Set<String>) = ZipFile(file).use { zip ->
        fun open(name: String) = zip.getInputStream(requireNotNull(zip.getEntry(name)) { "$name is missing from the timetable" })

        val times = ArrayList<StopTime>()
        val dropOffs = ArrayList<Pair<String, String>>()
        if (stopIds.isNotEmpty()) {
            open("stop_times.txt").use { input ->
                Gtfs.scanStopTimes(input, stopIds) { row ->
                    val seconds = Gtfs.seconds(row["departure_time"]) ?: Gtfs.seconds(row["arrival_time"])
                    // Pickup type 1 means the bus only lets people off, as at the end of its route.
                    if (row["pickup_type"] == "1") {
                        dropOffs += row["stop_id"] to row["trip_id"]
                    } else if (seconds != null) {
                        times += StopTime(row["stop_id"], row["trip_id"], row["stop_sequence"].toIntOrNull() ?: 0, seconds)
                    }
                }
            }
        }
        val timesByTrip = times.groupBy { it.tripId }

        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            for (table in listOf("stops", "routes", "services", "exceptions", "departures", "drop_offs")) db.delete(table, null, null)
            for ((stopId, tripId) in dropOffs) db.add("drop_offs", "stop_id" to stopId, "trip_id" to tripId)
            open("stops.txt").use { input ->
                Gtfs.forEachRow(input) { row ->
                    if (row["location_type"].ifEmpty { "0" } == "0") {
                        db.add("stops", "id" to row["stop_id"], "code" to row["stop_code"], "name" to row["stop_name"],
                            "search" to searchable(row["stop_name"]))
                    }
                }
            }
            open("routes.txt").use { input ->
                Gtfs.forEachRow(input) { row ->
                    db.add("routes", "id" to row["route_id"], "short_name" to row["route_short_name"], "color" to row["route_color"])
                }
            }
            open("calendar.txt").use { input ->
                Gtfs.forEachRow(input) { row ->
                    db.add("services", "id" to row["service_id"], "days" to DAYS.joinToString("") { row[it] },
                        "start" to row["start_date"].toInt(), "end" to row["end_date"].toInt())
                }
            }
            open("calendar_dates.txt").use { input ->
                Gtfs.forEachRow(input) { row ->
                    db.add("exceptions", "service_id" to row["service_id"], "date" to row["date"].toInt(),
                        "type" to row["exception_type"].toInt())
                }
            }
            if (timesByTrip.isNotEmpty()) open("trips.txt").use { input ->
                Gtfs.forEachRow(input) { row ->
                    for (time in timesByTrip[row["trip_id"]].orEmpty()) {
                        db.add("departures", "stop_id" to time.stopId, "trip_id" to time.tripId,
                            "route_id" to row["route_id"], "service_id" to row["service_id"],
                            "headsign" to row["trip_headsign"], "direction" to (row["direction_id"].toIntOrNull() ?: 0),
                            "sequence" to time.sequence, "seconds" to time.seconds)
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun load(): Timetable {
        val routes = query("SELECT id, short_name, color FROM routes") {
            Route(it.getString(0), it.getString(1), it.getString(2))
        }.associateBy { it.id }
        val services = query("SELECT id, days, start, end FROM services") {
            val days = it.getString(1)
            it.getString(0) to Service(BooleanArray(7) { d -> days.getOrNull(d) == '1' }, it.getInt(2), it.getInt(3))
        }.toMap()
        val exceptions = query("SELECT service_id, date, type FROM exceptions") {
            (it.getString(0) to it.getInt(1)) to it.getInt(2)
        }
        val shared = HashMap<String, String>()
        fun Cursor.shared(column: Int) = getString(column).let { shared.getOrPut(it) { it } }
        val departures = query(
            "SELECT stop_id, trip_id, route_id, service_id, headsign, direction, sequence, seconds FROM departures"
        ) {
            Departure(it.shared(0), it.getString(1), it.shared(2), it.shared(3), it.shared(4),
                it.getInt(5), it.getInt(6), it.getInt(7))
        }.groupBy { it.stopId }
        val stops = query(
            "SELECT id, code, name FROM stops WHERE id IN (SELECT DISTINCT stop_id FROM departures)", read = ::stop
        ).associateBy { it.id }
        val calendar = ServiceCalendar(
            services,
            added = exceptions.filter { it.second == 1 }.mapTo(HashSet()) { it.first },
            removed = exceptions.filter { it.second == 2 }.mapTo(HashSet()) { it.first },
        )
        val dropOffs = query("SELECT stop_id, trip_id FROM drop_offs") { it.shared(0) to it.getString(1) }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
        return Timetable(stops, routes, departures, calendar, dropOffs)
    }

    fun findStops(text: String): List<Stop> {
        val words = searchable(text).split(' ', '/').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val byName = words.joinToString(" AND ") { "instr(search, ?) > 0" }
        return query(
            "SELECT id, code, name FROM stops WHERE code = ? OR ($byName) ORDER BY code <> ?, name LIMIT 30",
            text.trim(), *words.toTypedArray(), text.trim(), read = ::stop,
        )
    }

    fun stop(id: String): Stop? = query("SELECT id, code, name FROM stops WHERE id = ?", id, read = ::stop).firstOrNull()

    private fun stop(cursor: Cursor) = Stop(cursor.getString(0), cursor.getString(1), cursor.getString(2))

    private fun <T> query(sql: String, vararg args: String, read: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args).use { cursor ->
            ArrayList<T>(cursor.count).apply { while (cursor.moveToNext()) add(read(cursor)) }
        }

    private fun SQLiteDatabase.add(table: String, vararg values: Pair<String, Any>) {
        val row = ContentValues(values.size)
        for ((column, value) in values) if (value is Int) row.put(column, value) else row.put(column, value.toString())
        insertWithOnConflict(table, null, row, SQLiteDatabase.CONFLICT_REPLACE)
    }

    companion object {
        /** Raising it also imports the timetable again. */
        const val VERSION = 2
        private val DAYS = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
    }
}

/** Lower case without accents, so "cote" finds "Côte". */
fun searchable(text: String): String =
    java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").lowercase()
