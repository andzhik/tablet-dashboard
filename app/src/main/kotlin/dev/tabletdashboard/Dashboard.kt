package dev.tabletdashboard

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class DashboardState(
    val rows: List<ArrivalRow> = emptyList(),
    val weather: Weather? = null,
    val hasStops: Boolean = false,
    /** Progress or failure of the timetable import. */
    val timetableStatus: String? = null,
    /** Why arrivals are not live, if they aren't. */
    val liveStatus: String? = null,
)

/** Fetches everything the dashboard shows and applies changes made in the admin panel. */
class Dashboard(private val context: Context) : AdminBackend {
    val settings = Settings(context)

    /** Called on the main thread whenever [state] changes. */
    var onChange: (() -> Unit)? = null

    @Volatile
    var state = DashboardState(hasStops = settings.stops.isNotEmpty())
        private set

    private val main = Handler(Looper.getMainLooper())
    private val live = Executors.newSingleThreadScheduledExecutor()
    private val weatherWorker = Executors.newSingleThreadScheduledExecutor()
    private val timetableWorker = Executors.newSingleThreadScheduledExecutor()

    private val store = GtfsStore(context)
    private val zip = File(context.filesDir, "gtfs.zip")
    private val weatherFile = File(context.filesDir, "weather.json")

    @Volatile private var timetable = Timetable.EMPTY
    @Volatile private var feed: LiveFeed? = null
    @Volatile private var liveRetryAt = 0L
    @Volatile private var liveError: String? = null
    @Volatile private var timetableFailedAt = 0L

    fun start() {
        weatherWorker.execute { safely("weather cache") { loadWeather() } }
        timetableWorker.execute { safely("timetable load") { timetable = store.load(); publishArrivals() } }
        live.scheduleWithFixedDelay({ safely("live arrivals") { refreshArrivals() } }, 1, LIVE_SECONDS, TimeUnit.SECONDS)
        weatherWorker.scheduleWithFixedDelay({ safely("weather") { refreshWeather() } }, 0, 60, TimeUnit.SECONDS)
        timetableWorker.scheduleWithFixedDelay({ safely("timetable") { refreshTimetable() } }, 0, 60, TimeUnit.SECONDS)
    }

    // region Arrivals

    private fun refreshArrivals() {
        val now = System.currentTimeMillis()
        val stops = settings.stops
        val key = settings.stmKey
        // Skipping calls that nobody sees keeps the daily quota for the day.
        val asleep = settings.night.isNight(Dates.minuteOfDay(now)) && now > awakeUntil
        if (key.isNotEmpty() && stops.isNotEmpty() && now >= liveRetryAt && !asleep) {
            try {
                val ids = stops.mapTo(HashSet()) { it.stopId }
                feed = Http.get(TRIP_UPDATES, mapOf("apiKey" to key)) { _, input ->
                    RealtimeParser.parse(input.buffered(1 shl 16), ids)
                }
                liveError = null
            } catch (e: HttpException) {
                Log.w(TAG, "Live arrivals failed: ${e.message}")
                val badKey = e.code == 401 || e.code == 403 || "API Key" in e.message.orEmpty()
                liveError = when {
                    badKey -> "STM rejected the API key"
                    e.code == 429 -> "STM request limit reached"
                    else -> "STM live data unavailable"
                }
                // Don't use up the quota on calls that will keep failing. A new key clears this.
                if (badKey || e.code == 429) liveRetryAt = now + 5 * 60_000
            } catch (e: IOException) {
                Log.w(TAG, "Live arrivals failed", e)
                liveError = "STM live data unavailable"
            }
        }
        publishArrivals()
    }

    @Volatile private var awakeUntil = 0L

    /** The user tapped the dark screen, so arrivals matter for a while. */
    fun wake(untilMs: Long) {
        awakeUntil = untilMs
        live.execute { safely("live arrivals") { refreshArrivals() } }
    }

    @Synchronized
    private fun publishArrivals() {
        val now = System.currentTimeMillis()
        val current = feed?.takeIf { Math.abs(now - it.epochMs) < LIVE_MAX_AGE_MS }
        val stops = settings.stops
        val rows = Arrivals.compute(now, timetable, stops, current)
        val status = when {
            settings.stmKey.isEmpty() -> "No STM API key: scheduled times only"
            liveError != null && current == null -> "$liveError: scheduled times only"
            liveError != null -> "$liveError: last update ${age(now - current!!.epochMs)} ago"
            else -> null
        }
        update { it.copy(rows = rows, hasStops = stops.isNotEmpty(), liveStatus = status) }
    }

    // endregion
    // region Weather

    private fun loadWeather() {
        if (!weatherFile.exists()) return
        val weather = OpenMeteo.parse(weatherFile.readText(), weatherFile.lastModified())
        update { it.copy(weather = weather) }
    }

    private fun refreshWeather(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val fetchedAt = state.weather?.fetchedAt ?: 0
        if (!force && now - fetchedAt in 0 until WEATHER_MS) return
        val json = OpenMeteo.fetch(settings.place)
        val weather = OpenMeteo.parse(json, now)
        weatherFile.writeText(json)
        update { it.copy(weather = weather) }
    }

    // endregion
    // region Timetable

    private fun refreshTimetable() {
        val now = System.currentTimeMillis()
        val wanted = settings.stops.mapTo(HashSet()) { it.stopId }
        val stopsChanged = settings.importedStops != wanted
        val checkDue = !zip.exists() || now - settings.gtfsCheckedAt !in 0 until TIMETABLE_MS
        if (!stopsChanged && !checkDue) return
        if (now - timetableFailedAt in 0 until TIMETABLE_RETRY_MS && !stopsChanged) return

        try {
            val downloaded = if (checkDue) download() else null
            if (downloaded != null || stopsChanged) {
                timetableStatus("Reading the timetable…")
                val source = downloaded?.first ?: zip
                store.rebuild(source, wanted)
                if (downloaded != null) {
                    check(source.renameTo(zip)) { "Could not save the timetable" }
                    settings.gtfsEtag = downloaded.second
                }
                settings.importedStops = wanted
                timetable = store.load()
            }
            if (checkDue) settings.gtfsCheckedAt = now
            timetableFailedAt = 0
            timetableStatus(null)
            publishArrivals()
        } catch (e: Exception) {
            timetableFailedAt = now
            Log.e(TAG, "Timetable update failed", e)
            timetableStatus(
                if (zip.exists()) "Timetable update failed, using the previous one" else "Timetable download failed, will retry"
            )
        }
    }

    /** Returns the new file and its ETag, or null when the timetable has not changed. */
    private fun download(): Pair<File, String?>? {
        val target = File(context.filesDir, "gtfs.zip.new")
        target.delete()
        val etag = settings.gtfsEtag.takeIf { zip.exists() }
        return Http.getIfChanged(GTFS, etag) { connection, input ->
            val total = connection.contentLength.toLong()
            var done = 0L
            var shown = -1L
            target.outputStream().use { output ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    done += read
                    val percent = if (total > 0) done * 100 / total else 0
                    if (percent != shown) timetableStatus("Downloading the timetable: $percent%")
                    shown = percent
                }
            }
            if (total > 0 && done != total) throw IOException("Timetable download was cut short")
            target to connection.getHeaderField("ETag")
        }
    }

    private fun timetableStatus(text: String?) = update { it.copy(timetableStatus = text) }

    // endregion
    // region Admin panel

    override fun checkPin(pin: String) = settings.checkPin(pin)

    override fun setPin(pin: String) {
        settings.setPin(pin)
        update { it }
    }

    override fun state(): JSONObject {
        val shown = timetable
        val stops = JSONArray()
        for (selection in settings.stops) {
            val stop = shown.stops[selection.stopId] ?: store.stop(selection.stopId)
            val departures = shown.departures[selection.stopId].orEmpty()
            val routes = departures.groupBy { it.routeId }.toSortedMap(compareBy({ it.toIntOrNull() ?: Int.MAX_VALUE }, { it }))
            stops.put(
                JSONObject()
                    .put("id", selection.stopId)
                    .put("code", stop?.code.orEmpty())
                    .put("name", stop?.name ?: selection.stopId)
                    .put("loaded", selection.stopId in settings.importedStops.orEmpty())
                    .put("routes", JSONArray(routes.map { (id, group) ->
                        JSONObject()
                            .put("id", id)
                            .put("name", shown.routes[id]?.shortName ?: id)
                            .put("headsigns", JSONArray(group.map { it.headsign }.distinct()))
                            .put("shown", selection.routes == null || id in selection.routes)
                    }))
            )
        }
        val place = settings.place
        val night = settings.night
        val now = System.currentTimeMillis()
        return JSONObject()
            .put("stops", stops)
            .put("maxRows", Arrivals.MAX_ROWS)
            .put("place", JSONObject().put("name", place.name).put("lat", place.latitude).put("lon", place.longitude))
            .put("night", JSONObject().put("enabled", night.enabled).put("start", night.startMinute).put("end", night.endMinute))
            .put("hasKey", settings.stmKey.isNotEmpty())
            .put("initialPin", settings.initialPin != null)
            .put("timetableStatus", state.timetableStatus.orEmpty())
            .put("liveStatus", state.liveStatus.orEmpty())
            .put("liveAge", feed?.let { age(now - it.epochMs) }.orEmpty())
            .put("weatherAge", state.weather?.let { age(now - it.fetchedAt) }.orEmpty())
            .put("clockWrong", Http.clockIsWrong())
    }

    override fun searchStops(query: String): JSONArray = JSONArray(store.findStops(query.take(100)).map {
        JSONObject().put("id", it.id).put("code", it.code).put("name", it.name)
    })

    override fun searchPlaces(query: String): JSONArray =
        if (query.length < 2) JSONArray() else JSONArray(OpenMeteo.search(query.take(100)).map {
            JSONObject().put("name", it.name).put("lat", it.latitude).put("lon", it.longitude)
        })

    override fun setStops(stops: JSONArray) {
        require(stops.length() <= Arrivals.MAX_ROWS) { "Choose at most ${Arrivals.MAX_ROWS} stops" }
        val selections = List(stops.length()) { i ->
            val item = stops.getJSONObject(i)
            val id = item.getString("id")
            requireNotNull(store.stop(id)) { "Unknown stop $id" }
            StopSelection(id, item.optJSONArray("routes")?.strings()?.toSet())
        }
        settings.stops = selections.distinctBy { it.stopId }
        publishArrivals()
        timetableWorker.execute { safely("timetable") { refreshTimetable() } }
        live.execute { safely("live arrivals") { refreshArrivals() } }
    }

    override fun setPlace(place: JSONObject) {
        val latitude = place.getDouble("lat")
        val longitude = place.getDouble("lon")
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0) { "The coordinates are out of range" }
        settings.place = Place(place.optString("name").trim().take(100), latitude, longitude)
        // The old location's weather would be misleading, even for a moment.
        weatherFile.delete()
        update { it.copy(weather = null) }
        weatherWorker.execute { safely("weather") { refreshWeather(force = true) } }
    }

    override fun setNight(night: JSONObject) {
        val start = night.getInt("start")
        val end = night.getInt("end")
        require(start in 0 until 1440 && end in 0 until 1440) { "The times are out of range" }
        settings.night = NightSchedule(night.getBoolean("enabled"), start, end)
        update { it }
    }

    override fun setStmKey(key: String) {
        require(key.length <= 200 && key.all { it in '!'..'~' }) { "The key contains invalid characters" }
        settings.stmKey = key
        feed = null
        liveError = null
        liveRetryAt = 0
        // Waits for the first call, so the panel can say straight away whether the key works.
        live.submit { safely("live arrivals") { refreshArrivals() } }.get(40, TimeUnit.SECONDS)
    }

    // endregion

    @Synchronized
    private fun update(change: (DashboardState) -> DashboardState) {
        state = change(state)
        main.post { onChange?.invoke() }
    }

    /** A scheduled task that throws never runs again, so failures are logged and retried next time. */
    private fun safely(what: String, action: () -> Unit) = try {
        action()
    } catch (e: Exception) {
        Log.w(TAG, "$what failed", e)
        Unit
    }

    companion object {
        const val TAG = "Dashboard"
        private const val GTFS = "https://www.stm.info/sites/default/files/gtfs/gtfs_stm.zip"
        private const val TRIP_UPDATES = "https://api.stm.info/pub/od/gtfs-rt/ic/v2/tripUpdates"
        private const val LIVE_SECONDS = 30L
        private const val LIVE_MAX_AGE_MS = 5 * 60_000L
        private const val WEATHER_MS = 15 * 60_000L
        private const val TIMETABLE_MS = 24 * 3_600_000L
        private const val TIMETABLE_RETRY_MS = 15 * 60_000L

        fun age(ms: Long): String {
            val minutes = ms.coerceAtLeast(0) / 60_000
            return when {
                minutes < 1 -> "less than a minute"
                minutes < 60 -> "$minutes min"
                minutes < 48 * 60 -> "${minutes / 60} h"
                else -> "${minutes / 1440} days"
            }
        }
    }
}
