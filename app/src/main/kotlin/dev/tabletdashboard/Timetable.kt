package dev.tabletdashboard

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

val MONTREAL: TimeZone = TimeZone.getTimeZone("America/Montreal")

data class Stop(val id: String, val code: String, val name: String)

data class Route(val id: String, val shortName: String, val color: String)

/** One scheduled departure. [seconds] counts from the start of the service day and can exceed 24 h. */
class Departure(
    val stopId: String,
    val tripId: String,
    val routeId: String,
    val serviceId: String,
    val headsign: String,
    val direction: Int,
    val sequence: Int,
    val seconds: Int,
)

/** GTFS service calendar. Dates are integers like 20261222. [days] runs Monday to Sunday. */
class Service(val days: BooleanArray, val start: Int, val end: Int)

class ServiceCalendar(
    private val services: Map<String, Service>,
    private val added: Set<Pair<String, Int>>,
    private val removed: Set<Pair<String, Int>>,
) {
    fun runsOn(serviceId: String, date: Int): Boolean {
        val key = serviceId to date
        if (key in removed) return false
        if (key in added) return true
        val service = services[serviceId] ?: return false
        return date in service.start..service.end && service.days[Dates.weekday(date)]
    }
}

class Timetable(
    val stops: Map<String, Stop>,
    val routes: Map<String, Route>,
    val departures: Map<String, List<Departure>>,
    val calendar: ServiceCalendar,
    /** Trips that only let people off, by stop. */
    val dropOffs: Map<String, Set<String>> = emptyMap(),
) {
    companion object {
        val EMPTY = Timetable(emptyMap(), emptyMap(), emptyMap(), ServiceCalendar(emptyMap(), emptySet(), emptySet()))
    }
}

object Dates {
    fun of(epochMs: Long): Int = toInt(calendar().apply { timeInMillis = epochMs })

    fun plusDays(date: Int, days: Int): Int = toInt(at(date, 12).apply { add(Calendar.DAY_OF_MONTH, days) })

    /** The first day of the month that is [months] after the one with [date]. */
    fun monthStart(date: Int, months: Int): Int =
        toInt(at(date / 100 * 100 + 1, 12).apply { add(Calendar.MONTH, months) })

    /** Six weeks from Sunday to Saturday, which always fit the month that starts on [monthStart]. */
    fun monthGrid(monthStart: Int): List<Int> {
        val before = (weekday(monthStart) + 1) % 7
        return List(42) { plusDays(monthStart, it - before) }
    }

    /** 0 is Monday, 6 is Sunday. */
    fun weekday(date: Int): Int = (at(date, 12).get(Calendar.DAY_OF_WEEK) + 5) % 7

    /** GTFS measures times from noon minus 12 h, which differs from midnight on daylight-saving days. */
    fun serviceDayStart(date: Int): Long = at(date, 12).timeInMillis - 12 * 3_600_000L

    fun minuteOfDay(epochMs: Long): Int =
        calendar().run { timeInMillis = epochMs; get(Calendar.HOUR_OF_DAY) * 60 + get(Calendar.MINUTE) }

    private fun calendar() = GregorianCalendar(MONTREAL)

    private fun at(date: Int, hour: Int) = calendar().apply {
        clear()
        set(date / 10000, date / 100 % 100 - 1, date % 100, hour, 0, 0)
    }

    private fun toInt(c: Calendar) =
        c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH)
}
