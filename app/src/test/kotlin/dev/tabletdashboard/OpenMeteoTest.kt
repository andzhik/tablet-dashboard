package dev.tabletdashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenMeteoTest {
    @Test
    fun `parses a forecast with a missing rain chance`() {
        val weather = OpenMeteo.parse(
            """{"current":{"temperature_2m":-0.4,"apparent_temperature":-5.6,"weather_code":71,"is_day":0},
               "daily":{"time":["2026-12-22","2026-12-23"],"weather_code":[71,3],"temperature_2m_max":[1.2,-3.0],
               "temperature_2m_min":[-7.5,-12.6],"precipitation_probability_max":[80,null]}}""", 5,
        )
        assertEquals(0, weather.temperature)
        assertEquals(-6, weather.feelsLike)
        assertEquals(DayForecast(20261222, 71, 1, -7, 80), weather.days[0])
        assertNull(weather.days[1].rainChance)
    }
}
