package dev.tabletdashboard

/** A stop to show. [routes] is null to show every route that serves it. */
data class StopSelection(val stopId: String, val routes: Set<String>?)

/** [scheduledMs] is the timetable's time for a live bus, or null when there is nothing to compare with. */
data class Arrival(val epochMs: Long, val live: Boolean, val scheduledMs: Long? = null) {
    /** Minutes behind the timetable, negative when early. */
    val delayMinutes: Int? get() = scheduledMs?.let { Math.round((epochMs - it) / 60_000.0).toInt() }
}

data class ArrivalRow(
    val stopId: String,
    val stopName: String,
    val route: String,
    val color: String,
    val headsign: String,
    val arrivals: List<Arrival>,
    val direction: Int,
) {
    val key: String get() = "$stopId/$route/$direction"
}

object Arrivals {
    const val MAX_ROWS = 6
    private const val KEEP_PER_ROW = 14
    private const val HORIZON_MS = 24 * 3_600_000L
    private const val GRACE_MS = 20_000L

    fun compute(now: Long, timetable: Timetable, selections: List<StopSelection>, live: LiveFeed?): List<ArrivalRow> =
        selections.flatMap { rowsFor(now, timetable, it, live) }.take(MAX_ROWS)

    fun upcoming(arrivals: List<Arrival>, now: Long): List<Arrival> = arrivals.filter { it.epochMs >= now - GRACE_MS }

    private class Candidate(val route: String, val direction: Int, val headsign: String?, val arrival: Arrival)

    private fun rowsFor(now: Long, timetable: Timetable, selection: StopSelection, live: LiveFeed?): List<ArrivalRow> {
        val stopId = selection.stopId
        val departures = timetable.departures[stopId].orEmpty()
        val wanted = { route: String -> selection.routes == null || route in selection.routes }
        val candidates = ArrayList<Candidate>()
        val today = Dates.of(now)

        // Yesterday's service day still covers buses that run after midnight.
        for (date in listOf(Dates.plusDays(today, -1), today, Dates.plusDays(today, 1))) {
            val dayStart = Dates.serviceDayStart(date)
            for (d in departures) {
                if (!wanted(d.routeId) || !timetable.calendar.runsOn(d.serviceId, date)) continue
                val arrival = arrivalOf(d, date, dayStart, live) ?: continue
                candidates += Candidate(d.routeId, d.direction, d.headsign, arrival)
            }
        }

        // Extra trips that run today but are not in the timetable.
        val known = departures.mapTo(HashSet()) { it.tripId }
        known += timetable.dropOffs[stopId].orEmpty()
        for (trip in live?.trips.orEmpty()) {
            if (trip.cancelled || trip.tripId in known || !wanted(trip.routeId)) continue
            for (stop in trip.stops) {
                if (stop.stopId != stopId || stop.skipped || stop.epochMs == null) continue
                candidates += Candidate(trip.routeId, trip.direction, null, Arrival(stop.epochMs, true))
            }
        }

        return candidates
            .filter { it.arrival.epochMs in (now - GRACE_MS)..(now + HORIZON_MS) }
            .groupBy { it.route to it.direction }
            .toList()
            .sortedWith(compareBy({ it.first.first.toIntOrNull() ?: Int.MAX_VALUE }, { it.first.first }, { it.first.second }))
            .map { (key, group) ->
                val sorted = group.sortedBy { it.arrival.epochMs }
                val route = timetable.routes[key.first]
                ArrivalRow(
                    stopId = stopId,
                    stopName = timetable.stops[stopId]?.name ?: stopId,
                    route = route?.shortName ?: key.first,
                    color = route?.color.orEmpty(),
                    headsign = sorted.firstNotNullOfOrNull { it.headsign }.orEmpty(),
                    arrivals = sorted.take(KEEP_PER_ROW).map { it.arrival },
                    direction = key.second,
                )
            }
    }

    /** The live prediction if there is one, otherwise the scheduled time. Null when the bus won't stop here. */
    private fun arrivalOf(d: Departure, date: Int, dayStart: Long, live: LiveFeed?): Arrival? {
        val scheduled = Arrival(dayStart + d.seconds * 1000L, false)
        val trip = live?.trip(d.tripId, date) ?: return scheduled
        if (trip.cancelled) return null
        val stop = trip.stops.firstOrNull { it.stopId == d.stopId && it.sequence == d.sequence }
        return when {
            stop == null -> if (trip.firstSequence != null && trip.firstSequence > d.sequence) null else scheduled
            stop.skipped -> null
            stop.epochMs != null -> Arrival(stop.epochMs, true, scheduled.epochMs)
            else -> scheduled
        }
    }
}

data class NightSchedule(val enabled: Boolean, val startMinute: Int, val endMinute: Int) {
    fun isNight(minuteOfDay: Int): Boolean = when {
        !enabled || startMinute == endMinute -> false
        startMinute < endMinute -> minuteOfDay in startMinute until endMinute
        else -> minuteOfDay >= startMinute || minuteOfDay < endMinute
    }
}
