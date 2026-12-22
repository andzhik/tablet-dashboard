package dev.tabletdashboard

import org.json.JSONObject
import java.net.URLEncoder

data class Place(val name: String, val latitude: Double, val longitude: Double)

/** [degrees] is where the wind comes from. */
data class Wind(val speed: Int, val degrees: Int)

/** The weather over an hour, a part of a day or a whole day, starting at [hour]. */
data class Forecast(
    val date: Int,
    val hour: Int,
    val isDay: Boolean,
    val code: Int,
    val high: Int,
    val low: Int,
    val wind: Wind,
    val chance: Int?,
    val rainMm: Double,
    val snowCm: Double,
    val freezing: Boolean,
)

data class Weather(
    val fetchedAt: Long,
    val temperature: Int,
    val feelsLike: Int,
    val code: Int,
    val isDay: Boolean,
    val wind: Wind,
    val gusts: Int,
    val hours: List<Forecast>,
    val days: List<Forecast>,
) {
    /** The rest of the current hour and everything after it. */
    fun hoursFrom(date: Int, hour: Int): List<Forecast> =
        hours.filter { it.date > date || (it.date == date && it.hour >= hour) }
}

object OpenMeteo {
    fun fetch(place: Place): String = Http.get(
        "https://api.open-meteo.com/v1/forecast?latitude=${place.latitude}&longitude=${place.longitude}" +
            "&current=temperature_2m,apparent_temperature,weather_code,is_day,wind_speed_10m,wind_direction_10m,wind_gusts_10m" +
            "&hourly=temperature_2m,weather_code,is_day,precipitation_probability,rain,showers,snowfall," +
            "wind_speed_10m,wind_direction_10m" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max," +
            "rain_sum,showers_sum,snowfall_sum,wind_speed_10m_max,wind_direction_10m_dominant" +
            "&forecast_days=7&timezone=America%2FMontreal"
    ) { _, input -> input.bufferedReader().readText() }

    fun search(query: String): List<Place> {
        val url = "https://geocoding-api.open-meteo.com/v1/search?count=8&language=en&name=" +
            URLEncoder.encode(query, "UTF-8")
        val results = JSONObject(Http.get(url) { _, input -> input.bufferedReader().readText() }).optJSONArray("results")
            ?: return emptyList()
        return List(results.length()) { i ->
            val item = results.getJSONObject(i)
            val name = listOf(item.optString("name"), item.optString("admin1"), item.optString("country"))
                .filter { it.isNotEmpty() }.distinct().joinToString(", ")
            Place(name, item.getDouble("latitude"), item.getDouble("longitude"))
        }
    }

    fun parse(json: String, fetchedAt: Long): Weather {
        val root = JSONObject(json)
        val current = root.getJSONObject("current")
        val hours = parseHours(root.getJSONObject("hourly"))
        return Weather(
            fetchedAt = fetchedAt,
            temperature = current.getDouble("temperature_2m").rounded(),
            feelsLike = current.getDouble("apparent_temperature").rounded(),
            code = current.getInt("weather_code"),
            isDay = current.getInt("is_day") == 1,
            wind = Wind(current.getDouble("wind_speed_10m").rounded(), current.getInt("wind_direction_10m")),
            gusts = current.getDouble("wind_gusts_10m").rounded(),
            hours = hours,
            days = parseDays(root.getJSONObject("daily"), hours),
        )
    }

    /**
     * Open-Meteo stamps precipitation, and the weather code that goes with it, with the end of the hour it fell in.
     * Those come from the next entry, so that each [Forecast] describes the hour that starts at its time.
     */
    private fun parseHours(hourly: JSONObject): List<Forecast> {
        val times = hourly.getJSONArray("time")
        return (0 until times.length() - 1).mapNotNull { i ->
            val temperature = hourly.number("temperature_2m", i)?.rounded() ?: return@mapNotNull null
            val code = hourly.number("weather_code", i + 1)?.toInt() ?: return@mapNotNull null
            Forecast(
                date = date(times.getString(i)),
                hour = times.getString(i).substring(11, 13).toInt(),
                isDay = hourly.number("is_day", i) == 1.0,
                code = code,
                high = temperature,
                low = temperature,
                wind = hourly.wind("wind_speed_10m", "wind_direction_10m", i),
                chance = hourly.number("precipitation_probability", i + 1)?.toInt(),
                rainMm = (hourly.number("rain", i + 1) ?: 0.0) + (hourly.number("showers", i + 1) ?: 0.0),
                snowCm = hourly.number("snowfall", i + 1) ?: 0.0,
                freezing = code in FREEZING,
            )
        }
    }

    private fun parseDays(daily: JSONObject, hours: List<Forecast>): List<Forecast> {
        val times = daily.getJSONArray("time")
        return (0 until times.length()).mapNotNull { i ->
            val date = date(times.getString(i))
            Forecast(
                date = date,
                hour = 0,
                isDay = true,
                code = daily.number("weather_code", i)?.toInt() ?: return@mapNotNull null,
                high = daily.number("temperature_2m_max", i)?.rounded() ?: return@mapNotNull null,
                low = daily.number("temperature_2m_min", i)?.rounded() ?: return@mapNotNull null,
                wind = daily.wind("wind_speed_10m_max", "wind_direction_10m_dominant", i),
                chance = daily.number("precipitation_probability_max", i)?.toInt(),
                rainMm = (daily.number("rain_sum", i) ?: 0.0) + (daily.number("showers_sum", i) ?: 0.0),
                snowCm = daily.number("snowfall_sum", i) ?: 0.0,
                freezing = hours.any { it.date == date && it.freezing },
            )
        }
    }

    /** Groups hours into nights, mornings, afternoons and evenings of six hours each. */
    fun partsOfDay(hours: List<Forecast>): List<Forecast> =
        hours.groupBy { it.date to it.hour / 6 }.map { (key, group) ->
            Forecast(
                date = key.first,
                hour = key.second * 6,
                isDay = group[group.size / 2].isDay,
                // Higher codes are more severe, and Open-Meteo picks the code for a day the same way.
                code = group.maxOf { it.code },
                high = group.maxOf { it.high },
                low = group.minOf { it.low },
                wind = group.map { it.wind }.maxByOrNull { it.speed }!!,
                chance = group.mapNotNull { it.chance }.maxOrNull(),
                rainMm = group.sumOf { it.rainMm },
                snowCm = group.sumOf { it.snowCm },
                freezing = group.any { it.freezing },
            )
        }

    fun partName(hour: Int): String = listOf("Night", "Morning", "Afternoon", "Evening")[hour / 6]

    /** Amount and type, such as "2.5 cm snow". Empty when it stays dry. */
    fun precipitation(forecast: Forecast): String = listOfNotNull(
        amount(forecast.rainMm)?.let { "$it mm ${if (forecast.freezing) "freezing rain" else "rain"}" },
        amount(forecast.snowCm)?.let { "$it cm snow" },
    ).joinToString("\n")

    fun describe(wind: Wind): String {
        val names = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return "${names[compass(wind)]} ${wind.speed} km/h"
    }

    /** Where the wind comes from, in eighths of a turn clockwise from north. */
    fun compass(wind: Wind): Int = (wind.degrees / 45.0).rounded() % 8

    /** One decimal below 10, none above. Null when it rounds to nothing. */
    private fun amount(value: Double): String? {
        val tenths = (value * 10).rounded()
        return when {
            tenths == 0 -> null
            tenths >= 100 || tenths % 10 == 0 -> "${value.rounded()}"
            else -> "${tenths / 10}.${tenths % 10}"
        }
    }

    private val FREEZING = setOf(56, 57, 66, 67)

    private fun date(time: String) = time.take(10).replace("-", "").toInt()

    private fun JSONObject.number(name: String, i: Int): Double? =
        getJSONArray(name).let { if (it.isNull(i)) null else it.getDouble(i) }

    private fun JSONObject.wind(speed: String, direction: String, i: Int) =
        Wind(number(speed, i)?.rounded() ?: 0, number(direction, i)?.toInt() ?: 0)

    private fun Double.rounded(): Int = Math.round(this).toInt()

    /** WMO weather codes, as documented by Open-Meteo. */
    fun describe(code: Int): String = when (code) {
        0 -> "Clear"
        1 -> "Mostly clear"
        2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Fog"
        51, 53, 55 -> "Drizzle"
        56, 57, 66, 67 -> "Freezing rain"
        61 -> "Light rain"
        63 -> "Rain"
        65 -> "Heavy rain"
        71 -> "Light snow"
        73 -> "Snow"
        75 -> "Heavy snow"
        77 -> "Snow grains"
        80, 81, 82 -> "Showers"
        85, 86 -> "Snow showers"
        95, 96, 99 -> "Thunderstorm"
        else -> "Unknown"
    }

    fun icon(code: Int, isDay: Boolean = true): Int = when (code) {
        0, 1 -> if (isDay) R.drawable.ic_sun else R.drawable.ic_moon
        2 -> if (isDay) R.drawable.ic_partly else R.drawable.ic_cloud
        45, 48 -> R.drawable.ic_fog
        in 51..67, in 80..82 -> R.drawable.ic_rain
        in 71..77, 85, 86 -> R.drawable.ic_snow
        in 95..99 -> R.drawable.ic_storm
        else -> R.drawable.ic_cloud
    }
}
