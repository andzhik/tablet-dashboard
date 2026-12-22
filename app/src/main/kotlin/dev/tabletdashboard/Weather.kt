package dev.tabletdashboard

import org.json.JSONObject
import java.net.URLEncoder

data class Place(val name: String, val latitude: Double, val longitude: Double)

data class DayForecast(val date: Int, val code: Int, val high: Int, val low: Int, val rainChance: Int?)

data class Weather(
    val fetchedAt: Long,
    val temperature: Int,
    val feelsLike: Int,
    val code: Int,
    val isDay: Boolean,
    val days: List<DayForecast>,
)

object OpenMeteo {
    fun fetch(place: Place): String = Http.get(
        "https://api.open-meteo.com/v1/forecast?latitude=${place.latitude}&longitude=${place.longitude}" +
            "&current=temperature_2m,apparent_temperature,weather_code,is_day" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
            "&forecast_days=5&timezone=America%2FMontreal"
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
        val daily = root.getJSONObject("daily")
        val dates = daily.getJSONArray("time")
        val chance = daily.getJSONArray("precipitation_probability_max")
        return Weather(
            fetchedAt = fetchedAt,
            temperature = Math.round(current.getDouble("temperature_2m")).toInt(),
            feelsLike = Math.round(current.getDouble("apparent_temperature")).toInt(),
            code = current.getInt("weather_code"),
            isDay = current.getInt("is_day") == 1,
            days = List(dates.length()) { i ->
                DayForecast(
                    date = dates.getString(i).replace("-", "").toInt(),
                    code = daily.getJSONArray("weather_code").getInt(i),
                    high = Math.round(daily.getJSONArray("temperature_2m_max").getDouble(i)).toInt(),
                    low = Math.round(daily.getJSONArray("temperature_2m_min").getDouble(i)).toInt(),
                    rainChance = if (chance.isNull(i)) null else chance.getInt(i),
                )
            },
        )
    }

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
