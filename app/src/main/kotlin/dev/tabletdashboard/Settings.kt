package dev.tabletdashboard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

class Settings(context: Context) : TimetableMemory {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var stops: List<StopSelection>
        get() {
            val array = JSONArray(prefs.getString("stops", "[]"))
            return List(array.length()) { i ->
                val item = array.getJSONObject(i)
                StopSelection(item.getString("id"), item.optJSONArray("routes")?.strings()?.toSet())
            }
        }
        set(value) {
            val array = JSONArray()
            for (stop in value) {
                array.put(JSONObject().put("id", stop.stopId).put("routes", stop.routes?.let { JSONArray(it) }))
            }
            put("stops", array.toString())
        }

    var place: Place
        get() = prefs.getString("place", null)?.let {
            val json = JSONObject(it)
            Place(json.getString("name"), json.getDouble("lat"), json.getDouble("lon"))
        } ?: Place("Montreal", 45.5019, -73.5674)
        set(value) = put(
            "place",
            JSONObject().put("name", value.name).put("lat", value.latitude).put("lon", value.longitude).toString(),
        )

    var night: NightSchedule
        get() = NightSchedule(
            prefs.getBoolean("nightEnabled", true),
            prefs.getInt("nightStart", 23 * 60),
            prefs.getInt("nightEnd", 6 * 60),
        )
        set(value) = prefs.edit()
            .putBoolean("nightEnabled", value.enabled)
            .putInt("nightStart", value.startMinute)
            .putInt("nightEnd", value.endMinute)
            .apply()

    var stmKey: String
        get() = prefs.getString("stmKey", "").orEmpty()
        set(value) = put("stmKey", value)

    /** The generated PIN, shown on the tablet until the user picks their own. */
    var initialPin: String?
        get() = prefs.getString("initialPin", null)
        private set(value) = put("initialPin", value)

    init {
        if (initialPin == null && prefs.getString("pinHash", null) == null) resetPin()
    }

    fun resetPin() {
        initialPin = "%06d".format(SecureRandom().nextInt(1_000_000))
        put("pinHash", null)
    }

    fun setPin(pin: String) {
        put("pinHash", Pins.hash(pin))
        initialPin = null
    }

    fun checkPin(pin: String): Boolean {
        val hash = prefs.getString("pinHash", null)
        return if (hash != null) Pins.verify(pin, hash) else Pins.same(pin.toByteArray(), initialPin.orEmpty().toByteArray())
    }

    override var gtfsEtag: String?
        get() = prefs.getString("gtfsEtag", null)
        set(value) = put("gtfsEtag", value)
    override var gtfsCheckedAt: Long
        get() = prefs.getLong("gtfsCheckedAt", 0)
        set(value) = prefs.edit().putLong("gtfsCheckedAt", value).apply()
    override var importedStops: Set<String>?
        get() = prefs.getStringSet("importedStops", null)
        set(value) = prefs.edit().putStringSet("importedStops", value).apply()
    override var importVersion: Int
        get() = prefs.getInt("importVersion", 1)
        set(value) = prefs.edit().putInt("importVersion", value).apply()

    private fun put(key: String, value: String?) = prefs.edit().putString(key, value).apply()
}

fun JSONArray.strings(): List<String> = List(length()) { getString(it) }
