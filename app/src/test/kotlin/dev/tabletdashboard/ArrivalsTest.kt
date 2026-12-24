package dev.tabletdashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrivalsTest {
    private val tuesday = 20261222
    private val everyDay = Service(BooleanArray(7) { true }, 20260101, 20271231)
    private val stop = "57455"

    private fun at(date: Int, hour: Int, minute: Int) = Dates.serviceDayStart(date) + (hour * 60 + minute) * 60_000L

    private fun departure(trip: String, time: Int, route: String = "211", direction: Int = 0, service: String = "daily") =
        Departure(stop, trip, route, service, "Est", direction, 36, time * 60)

    private fun timetable(vararg departures: Departure, calendar: ServiceCalendar = calendar()) = Timetable(
        mapOf(stop to Stop(stop, stop, "Carson / Lepage")),
        mapOf("211" to Route("211", "211", "009EE0")),
        mapOf(stop to departures.toList()),
        calendar,
    )

    private fun calendar(added: Set<Pair<String, Int>> = emptySet(), removed: Set<Pair<String, Int>> = emptySet()) =
        ServiceCalendar(mapOf("daily" to everyDay), added, removed)

    private fun live(
        trip: String, time: Long?, date: Int = tuesday, cancelled: Boolean = false, skipped: Boolean = false,
        first: Int = 1, listed: Boolean = true, route: String = "211",
    ) = LiveFeed(0, listOf(LiveTrip(trip, date, route, 0, cancelled, first,
        if (listed) listOf(LiveStop(stop, 36, time, skipped)) else emptyList())))

    private fun arrivals(now: Long, timetable: Timetable, live: LiveFeed? = null, routes: Set<String>? = null) =
        Arrivals.compute(now, timetable, listOf(StopSelection(stop, routes)), live).flatMap { it.arrivals }

    private val now = at(tuesday, 14, 0)

    @Test
    fun `uses the schedule without live data`() {
        val result = arrivals(now, timetable(departure("a", 13 * 60 + 50), departure("b", 14 * 60 + 10)))
        assertEquals(listOf(Arrival(at(tuesday, 14, 10), false), Arrival(at(20261223, 13, 50), false)), result)
    }

    @Test
    fun `prefers the live time and keeps a late bus`() {
        val late = at(tuesday, 14, 4)
        val result = arrivals(now, timetable(departure("a", 13 * 60 + 50)), live("a", late))
        assertEquals(Arrival(late, true, at(tuesday, 13, 50)), result.first())
        assertEquals(14, result.first().delayMinutes)
    }

    @Test
    fun `measures the delay only against a known schedule`() {
        val timetable = timetable(departure("a", 14 * 60 + 10))
        fun delay(trip: String, time: Long) = arrivals(now, timetable, live(trip, time)).first().delayMinutes
        assertEquals(0, delay("a", at(tuesday, 14, 10) + 20_000))
        assertEquals(-3, delay("a", at(tuesday, 14, 7)))
        assertEquals(null, delay("extra", at(tuesday, 14, 7)))
        assertEquals(null, arrivals(now, timetable).first().delayMinutes)
    }

    @Test
    fun `drops cancelled, skipped and already passed buses`() {
        val timetable = timetable(departure("a", 14 * 60 + 10))
        val tomorrow = listOf(Arrival(at(20261223, 14, 10), false)).filter { it.epochMs <= now + 24 * 3_600_000L }
        assertEquals(tomorrow, arrivals(now, timetable, live("a", null, cancelled = true)))
        assertEquals(tomorrow, arrivals(now, timetable, live("a", null, skipped = true)))
        assertEquals(tomorrow, arrivals(now, timetable, live("a", null, first = 40, listed = false)))
    }

    @Test
    fun `falls back to the schedule when the live trip has no time for the stop`() {
        val expected = Arrival(at(tuesday, 14, 10), false)
        val timetable = timetable(departure("a", 14 * 60 + 10))
        assertEquals(expected, arrivals(now, timetable, live("a", null)).first())
        assertEquals(expected, arrivals(now, timetable, live("a", null, first = 30, listed = false)).first())
    }

    @Test
    fun `live data for another day does not apply`() {
        val result = arrivals(now, timetable(departure("a", 14 * 60 + 10)), live("a", null, date = 20261221, cancelled = true))
        assertEquals(at(tuesday, 14, 10), result.first().epochMs)
    }

    @Test
    fun `shows extra trips that are not in the timetable`() {
        val time = at(tuesday, 14, 7)
        val result = arrivals(now, timetable(departure("a", 14 * 60 + 10)), live("extra", time))
        assertEquals(Arrival(time, true), result.first())
    }

    @Test
    fun `hides live buses that only let people off here`() {
        val base = timetable(departure("a", 14 * 60 + 10))
        val timetable = Timetable(base.stops, base.routes, base.departures, base.calendar, mapOf(stop to setOf("ending")))
        val result = arrivals(now, timetable, live("ending", at(tuesday, 14, 7)))
        assertEquals(Arrival(at(tuesday, 14, 10), false), result.first())
    }

    @Test
    fun `after midnight shows the rest of yesterday's service`() {
        val justAfterMidnight = at(20261223, 0, 5)
        val result = arrivals(justAfterMidnight, timetable(departure("a", 24 * 60 + 20)))
        assertEquals(Arrival(at(20261223, 0, 20), false), result.first())
    }

    @Test
    fun `groups by route and direction and honours the route filter`() {
        val timetable = timetable(
            departure("a", 14 * 60 + 10), departure("b", 14 * 60 + 20, direction = 1), departure("c", 14 * 60 + 5, route = "203"),
        )
        val all = Arrivals.compute(now, timetable, listOf(StopSelection(stop, null)), null)
        assertEquals(listOf("203", "211", "211"), all.map { it.route })
        val some = Arrivals.compute(now, timetable, listOf(StopSelection(stop, setOf("203"))), null)
        assertEquals(listOf("203"), some.map { it.route })
    }

    @Test
    fun `calendar honours weekdays, ranges and exceptions`() {
        val weekdays = Service(BooleanArray(7) { it < 5 }, 20261026, 20261230)
        val calendar = ServiceCalendar(mapOf("w" to weekdays), setOf("w" to 20261226), setOf("w" to 20261225))
        assertTrue(calendar.runsOn("w", tuesday))
        assertFalse(calendar.runsOn("w", 20261225)) // Christmas, removed
        assertTrue(calendar.runsOn("w", 20261226)) // Saturday, added
        assertFalse(calendar.runsOn("w", 20261227)) // Sunday
        assertFalse(calendar.runsOn("w", 20261231)) // after the end
        assertFalse(calendar.runsOn("unknown", tuesday))
    }

    @Test
    fun `dates cross months and daylight saving`() {
        assertEquals(20270101, Dates.plusDays(20261231, 1))
        assertEquals(1, Dates.weekday(tuesday))
        // Clocks go forward at 2:00 on 2027-03-14, so 08:00 is 7 h after midnight but still 08:00 on the clock.
        assertEquals(8 * 60, Dates.minuteOfDay(at(20270314, 8, 0)))
        assertEquals(8 * 60, Dates.minuteOfDay(at(20261101, 8, 0)))
    }

    @Test
    fun `calendar months start on Sunday and cross years`() {
        assertEquals(20261201, Dates.monthStart(tuesday, 0))
        assertEquals(20270101, Dates.monthStart(tuesday, 1))
        assertEquals(20251201, Dates.monthStart(tuesday, -12))
        assertEquals(20270201, Dates.monthStart(20270131, 1))

        val december = Dates.monthGrid(20261201)
        assertEquals(42, december.size)
        assertEquals(20261129, december.first())
        assertEquals(20270109, december.last())
        assertEquals(20261101, Dates.monthGrid(20261101).first()) // starts on a Sunday
        assertTrue(20270531 in Dates.monthGrid(20270501)) // starts on a Saturday, so it needs all six weeks
    }

    @Test
    fun `night can cross midnight`() {
        val night = NightSchedule(true, 23 * 60, 6 * 60)
        assertTrue(night.isNight(23 * 60))
        assertTrue(night.isNight(0))
        assertTrue(night.isNight(6 * 60 - 1))
        assertFalse(night.isNight(6 * 60))
        assertFalse(night.isNight(12 * 60))
        assertTrue(NightSchedule(true, 60, 120).isNight(90))
        assertFalse(NightSchedule(false, 23 * 60, 6 * 60).isNight(0))
        assertFalse(NightSchedule(true, 60, 60).isNight(60))
    }
}
