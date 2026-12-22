package dev.tabletdashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenMeteoTest {
    private val weather = OpenMeteo.parse(
        """{"current":{"temperature_2m":-0.4,"apparent_temperature":-5.6,"weather_code":71,"is_day":0,
             "wind_speed_10m":14.6,"wind_direction_10m":350,"wind_gusts_10m":30.2},
           "hourly":{"time":["2026-12-22T22:00","2026-12-22T23:00","2026-12-23T00:00","2026-12-23T01:00"],
             "temperature_2m":[-1.2,-2.0,-3.4,-4.0],"weather_code":[3,71,66,3],"is_day":[0,0,0,0],
             "precipitation_probability":[0,40,80,null],"rain":[0,0,0.4,0],"showers":[0,0,0.2,0],"snowfall":[0,1.25,0,0],
             "wind_speed_10m":[10,20,5,5],"wind_direction_10m":[0,45,180,180]},
           "daily":{"time":["2026-12-22","2026-12-23"],"weather_code":[71,3],"temperature_2m_max":[1.2,-3.0],
             "temperature_2m_min":[-7.5,-12.6],"precipitation_probability_max":[80,null],
             "rain_sum":[0.6,0],"showers_sum":[0,0],"snowfall_sum":[12.4,0],
             "wind_speed_10m_max":[20.4,8],"wind_direction_10m_dominant":[225,90]}}""", 5,
    )

    @Test
    fun `parses current weather and days with a missing rain chance`() {
        assertEquals(0, weather.temperature)
        assertEquals(-6, weather.feelsLike)
        assertEquals("N 15 km/h", OpenMeteo.describe(weather.wind))
        assertEquals(30, weather.gusts)
        val day = weather.days[0]
        assertEquals(listOf(20261222, 71, 1, -7, 80), listOf(day.date, day.code, day.high, day.low, day.chance))
        assertEquals("SW 20 km/h", OpenMeteo.describe(day.wind))
        assertEquals("0.6 mm freezing rain\n12 cm snow", OpenMeteo.precipitation(day))
        assertNull(weather.days[1].chance)
        assertEquals("", OpenMeteo.precipitation(weather.days[1]))
    }

    @Test
    fun `an hour gets the precipitation stamped with its end`() {
        assertEquals(3, weather.hours.size)
        val (first, second) = weather.hours
        assertEquals(listOf(22, -1, 71, 40), listOf(first.hour, first.high, first.code, first.chance))
        assertEquals("1.3 cm snow", OpenMeteo.precipitation(first))
        assertEquals("0.6 mm freezing rain", OpenMeteo.precipitation(second))
    }

    @Test
    fun `parts of the day start with what is left of the current one`() {
        val all = OpenMeteo.partsOfDay(weather.hoursFrom(20261222, 22))
        assertEquals(listOf("Evening", "Night"), all.map { OpenMeteo.partName(it.hour) })
        val evening = all[0]
        assertEquals(listOf(-1, -2, 71, 80), listOf(evening.high, evening.low, evening.code, evening.chance))
        assertEquals(Wind(20, 45), evening.wind)
        assertTrue(evening.freezing)
        assertEquals("0.6 mm freezing rain\n1.3 cm snow", OpenMeteo.precipitation(evening))

        val later = OpenMeteo.partsOfDay(weather.hoursFrom(20261222, 23))[0]
        assertEquals("0.6 mm freezing rain", OpenMeteo.precipitation(later))
    }
}
