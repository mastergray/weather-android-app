package com.mastergray.weather

import java.io.IOException  // Represents failures reading remote data
import java.time.Instant  // Represents an absolute observation, issue, or scan time
import java.time.ZoneId  // Applies the saved place's time zone
import kotlinx.coroutines.flow.Flow  // Streams changes to saved data
import kotlinx.coroutines.flow.MutableStateFlow  // Holds observable state that can be updated
import kotlinx.coroutines.flow.first  // Reads a single snapshot from a flow
import kotlinx.coroutines.runBlocking  // Runs suspending calls from a synchronous test
import org.junit.Assert.*  // Checks expected outcomes in tests
import org.junit.Test  // Marks a runnable test case
import retrofit2.Response  // Exposes response bodies and HTTP status codes

// Exercises weather caching and period selection with in-memory responses.
class WeatherRepositoryTest {
    private val place = Place("68818", 40.82, -98.0, "Home",
        hourlyUrl = "hourly", forecastUrl = "daily", stationsUrl = "stations")
    private val zone = ZoneId.of("America/Chicago")
    private val night = Period("Tonight", "2026-11-26T00:00:00Z", "2026-11-26T12:00:00Z", false, 30.0)
    private val forecast = Forecast("2026-11-25T18:30:00Z", listOf(night))

    /*
     * Instance Methods
     */
    // :: VOID -> UNIT
    // Checks independent cache writes and retention across partial and offline failures.
    @Test fun cachedProductsSurvivePartialAndOfflineRefreshes() = runBlocking {
        val records = MemoryDao()
        var offline = false
        var dailyDown = false
        val stationsQueried = mutableListOf<String>()
        val api = object : Nws {
            /*
             * Overrides
             */
            // :: STRING -> SUSPEND(alertCollection)
            // Fails the test if a weather refresh unexpectedly queries alerts.
            override suspend fun activeAlerts(coordinates: String): AlertCollection = error("Unexpected alert request")
            // :: STRING -> SUSPEND(pointResult)
            // Fails the test if a resolved place triggers a point lookup.
            override suspend fun point(coordinates: String): PointResult = error("Point already resolved")

            // :: STRING -> SUSPEND(forecastResult)
            // Supplies the forecast fixture or simulates the requested endpoint failure.
            override suspend fun forecast(url: String): ForecastResult {
                if (offline || (dailyDown && url == "daily")) throw IOException()
                return ForecastResult(forecast)
            }

            // :: STRING -> SUSPEND(stations)
            // Supplies candidate stations for exercising observation fallback.
            override suspend fun stations(url: String): Stations {
                if (offline) throw IOException()
                return Stations(listOf(
                    StationFeature(Station("KGRI"), Coordinates(listOf(-98.31, 40.96))),
                    StationFeature(Station("KAUH"), Coordinates(listOf(-97.99, 40.89))),
                ))
            }

            // :: STRING -> SUSPEND(response<observationResult>)
            // Returns the test station response for the requested identifier.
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

    // :: VOID -> UNIT
    // Checks local-date grouping and removal of completed forecast periods.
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

    // :: VOID -> UNIT
    // Checks the local midnight split, overnight expiry, and the seventh future date.
    @Test fun todayAndUpcomingForecastsFollowTheSavedTimeZone() {
        val evening = Instant.parse(night.startTime)
        val today = evening.atZone(zone).toLocalDate()
        val days = (1L..8L).map { offset ->
            val start = today.plusDays(offset).atTime(6, 0).atZone(zone)
            night.copy(name = "Day $offset", isDaytime = true,
                startTime = start.toInstant().toString(), endTime = start.plusHours(12).toInstant().toString())
        }
        val earlier = night.copy(name = "Today", isDaytime = true,
            startTime = evening.minusSeconds(12 * 3600L).toString(), endTime = night.startTime)
        val daily = forecast.copy(periods = listOf(earlier, night) + days)
        assertEquals(listOf(earlier, night), daily.dailyOutlook(evening.minusSeconds(1), zone)[today])
        val outlook = daily.dailyOutlook(evening, zone)
        assertEquals(listOf(night), outlook[today])
        assertEquals(days.take(7), (outlook - today).values.flatten())

        val tomorrow = today.plusDays(1)
        val midnight = tomorrow.atStartOfDay(zone).toInstant()
        assertEquals(listOf(night, days.first()), daily.dailyOutlook(midnight, zone)[tomorrow])
        assertEquals(listOf(days.first()), daily.dailyOutlook(Instant.parse(night.endTime), zone)[tomorrow])
        assertTrue(forecast.dailyOutlook(Instant.parse(night.endTime), zone).isEmpty())
    }

    // Stores weather rows in a state flow for the repository tests.
    private class MemoryDao : WeatherDao() {
        private val rows = MutableStateFlow<List<WeatherRecord>>(emptyList())
        /*
         * Overrides
         */
        // :: STRING -> flow<[weatherRecord]>
        // Exposes the in-memory rows as a flow for test assertions.
        override fun observe(zip: String): Flow<List<WeatherRecord>> = rows
        // :: STRING -> SUSPEND([weatherRecord])
        // Filters the in-memory cache to the requested ZIP.
        override suspend fun records(zip: String) = rows.value.filter { it.zip == zip }
        // :: STRING -> SUSPEND(BOOL)
        // Treats the test place as saved for transactional writes.
        override suspend fun exists(zip: String) = true
        // :: weatherRecord -> SUSPEND(UNIT)
        // Replaces an existing row for the same ZIP and product.
        override suspend fun store(record: WeatherRecord) {
            rows.value = rows.value.filterNot { it.kind == record.kind && it.zip == record.zip } + record
        }
    }
}
