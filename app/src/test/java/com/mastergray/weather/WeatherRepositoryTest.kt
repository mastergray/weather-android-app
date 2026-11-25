package com.mastergray.weather

import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response

class WeatherRepositoryTest {
    private val place = Place("68818", 40.82, -98.0, "Home",
        hourlyUrl = "hourly", forecastUrl = "daily", stationsUrl = "stations")
    private val zone = ZoneId.of("America/Chicago")
    private val night = Period("Tonight", "2026-11-26T00:00:00Z", "2026-11-26T12:00:00Z", false, 30.0)
    private val forecast = Forecast("2026-11-25T18:30:00Z", listOf(night))

    @Test fun cachedProductsSurvivePartialAndOfflineRefreshes() = runBlocking {
        val records = MemoryDao()
        var offline = false
        var dailyDown = false
        val stationsQueried = mutableListOf<String>()
        val api = object : Nws {
            override suspend fun activeAlerts(coordinates: String): AlertCollection = error("Unexpected alert request")
            override suspend fun point(coordinates: String): PointResult = error("Point already resolved")

            override suspend fun forecast(url: String): ForecastResult {
                if (offline || (dailyDown && url == "daily")) throw IOException()
                return ForecastResult(forecast)
            }

            override suspend fun stations(url: String): Stations {
                if (offline) throw IOException()
                return Stations(listOf(
                    StationFeature(Station("KGRI"), Coordinates(listOf(-98.31, 40.96))),
                    StationFeature(Station("KAUH"), Coordinates(listOf(-97.99, 40.89))),
                ))
            }

            override suspend fun observation(station: String): Response<ObservationResult> {
                stationsQueried += station
                val temp = if (station == "KAUH") null else Measurement(0.0, "wmoUnit:degC")
                return Response.success(ObservationResult(Observation(Instant.now().toString(), station, temp)))
            }
        }
        val repo = WeatherRepository(records, api)
        assertTrue(repo.refresh(place, false).isEmpty())
        assertEquals(listOf("KAUH", "KGRI"), stationsQueried)
        assertEquals("32°F", repo.observe(place.zip).first().current!!.temperature?.fahrenheit().degrees(false))
        val before = records.records(place.zip)
        offline = true
        assertTrue(repo.refresh(place, false).isEmpty())
        assertEquals(3, repo.refresh(place, true).size)
        assertEquals(before, records.records(place.zip))
        assertEquals(forecast, WeatherRepository(records, api).observe(place.zip).first().daily)
        offline = false
        dailyDown = true
        assertEquals(listOf(WeatherKind.DAILY), repo.refresh(place, true).map { it.kind })
        assertEquals(before.single { it.kind == WeatherKind.DAILY }, records.records(place.zip).single { it.kind == WeatherKind.DAILY })
    }

    @Test fun nightFirstAndExpiredForecastsRemainReadable() {
        val tomorrow = night.copy(name = "Thursday", startTime = night.endTime, endTime = "2026-11-27T00:00:00Z", isDaytime = true)
        val periods = listOf(night, tomorrow)
        val data = forecast.copy(periods = periods)
        assertEquals(listOf("Tonight", "Thursday"), periods.byDay(zone).values.map { it.first().name })
        assertEquals(listOf(tomorrow), data.visiblePeriods(Instant.parse(night.endTime)))
        assertEquals(periods, data.visiblePeriods(Instant.parse("2026-11-28T00:00:00Z")))
        assertEquals("0°C", 32.0.degrees(true))
        assertEquals("Calm", Observation(night.startTime, "KAUH", windSpeed = Measurement(0.0, "wmoUnit:km_h-1")).wind(false))
    }

    private class MemoryDao : WeatherDao() {
        private val rows = MutableStateFlow<List<WeatherRecord>>(emptyList())
        override fun observe(zip: String): Flow<List<WeatherRecord>> = rows
        override suspend fun records(zip: String) = rows.value.filter { it.zip == zip }
        override suspend fun exists(zip: String) = true
        override suspend fun store(record: WeatherRecord) {
            rows.value = rows.value.filterNot { it.kind == record.kind && it.zip == record.zip } + record
        }
    }
}
