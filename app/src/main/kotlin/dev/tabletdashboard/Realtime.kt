package dev.tabletdashboard

import com.google.protobuf.CodedInputStream
import java.io.InputStream

class LiveStop(val stopId: String, val sequence: Int, val epochMs: Long?, val skipped: Boolean)

class LiveTrip(
    val tripId: String,
    val startDate: Int,
    val routeId: String,
    val direction: Int,
    val cancelled: Boolean,
    /** Sequence of the next stop the bus will serve. Stops it already passed are not in the feed. */
    val firstSequence: Int?,
    /** Only the stops asked for. */
    val stops: List<LiveStop>,
)

class LiveFeed(val epochMs: Long, trips: List<LiveTrip>) {
    private val byKey = trips.associateBy { it.tripId to it.startDate }
    val trips: Collection<LiveTrip> get() = byKey.values

    fun trip(tripId: String, startDate: Int): LiveTrip? = byKey[tripId to startDate]

    /** STM can keep answering with old data, which is no better than the timetable. */
    fun isFresh(now: Long) = Math.abs(now - epochMs) < MAX_AGE_MS

    private companion object {
        const val MAX_AGE_MS = 5 * 60_000L
    }
}

/** Why arrivals are not live, or null when nothing is wrong. [error] is what went wrong with the last call. */
fun liveStatus(hasKey: Boolean, error: String?, feed: LiveFeed?, now: Long): String? = when {
    !hasKey -> "No STM API key: scheduled times only"
    error == null -> null
    feed != null && feed.isFresh(now) -> "$error: last update ${Dashboard.age(now - feed.epochMs)} ago"
    else -> "$error: scheduled times only"
}

/** Reads GTFS-Realtime trip updates field by field and keeps only what the dashboard needs. */
object RealtimeParser {
    private const val TRIP_CANCELED = 3
    private const val TRIP_DELETED = 7
    private const val STOP_SKIPPED = 1

    fun parse(input: InputStream, stopIds: Set<String>): LiveFeed {
        val stream = CodedInputStream.newInstance(input)
        var timestamp = 0L
        val trips = ArrayList<LiveTrip>()
        stream.fields { field ->
            when (field) {
                1 -> message { if (it == 3) timestamp = readUInt64() else return@message false; true }
                2 -> message { if (it == 3) trip(stopIds)?.let(trips::add) else return@message false; true }
                else -> return@fields false
            }
            true
        }
        return LiveFeed(timestamp * 1000, trips)
    }

    private fun CodedInputStream.trip(stopIds: Set<String>): LiveTrip? {
        var tripId = ""
        var routeId = ""
        var startDate = 0
        var direction = 0
        var relationship = 0
        var first: Int? = null
        val stops = ArrayList<LiveStop>(1)
        message { field ->
            when (field) {
                1 -> message { tripField ->
                    when (tripField) {
                        1 -> tripId = readString()
                        3 -> startDate = readString().toIntOrNull() ?: 0
                        4 -> relationship = readEnum()
                        5 -> routeId = readString()
                        6 -> direction = readUInt32()
                        else -> return@message false
                    }
                    true
                }
                2 -> {
                    val stop = stop()
                    if (first == null) first = stop.sequence
                    if (stop.stopId in stopIds) stops += stop
                }
                else -> return@message false
            }
            true
        }
        if (tripId.isEmpty()) return null
        val cancelled = relationship == TRIP_CANCELED || relationship == TRIP_DELETED
        return LiveTrip(tripId, startDate, routeId, direction, cancelled, first, stops)
    }

    private fun CodedInputStream.stop(): LiveStop {
        var sequence = 0
        var stopId = ""
        var arrival = 0L
        var departure = 0L
        var relationship = 0
        message { field ->
            when (field) {
                1 -> sequence = readUInt32()
                2 -> arrival = eventTime()
                3 -> departure = eventTime()
                4 -> stopId = readString()
                5 -> relationship = readEnum()
                else -> return@message false
            }
            true
        }
        val time = if (departure > 0) departure else arrival
        return LiveStop(stopId, sequence, if (time > 0) time * 1000 else null, relationship == STOP_SKIPPED)
    }

    private fun CodedInputStream.eventTime(): Long {
        var time = 0L
        message { if (it == 2) { time = readInt64(); true } else false }
        return time
    }

    /** Reads one length-delimited message. [onField] returns false for fields it did not consume. */
    private fun CodedInputStream.message(onField: CodedInputStream.(Int) -> Boolean) {
        val limit = pushLimit(readRawVarint32())
        fields(onField)
        popLimit(limit)
    }

    private fun CodedInputStream.fields(onField: CodedInputStream.(Int) -> Boolean) {
        while (true) {
            val tag = readTag()
            if (tag == 0) return
            if (!onField(tag ushr 3)) skipField(tag)
        }
    }
}
