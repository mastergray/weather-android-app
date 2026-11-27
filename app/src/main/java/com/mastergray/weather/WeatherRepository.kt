package com.mastergray.weather

import androidx.room.Dao  // Declares Room database access operations
import androidx.room.Entity  // Declares a persistent Room table
import androidx.room.ForeignKey  // Links cache rows to their saved place
import androidx.room.Query  // Associates SQL with a Room access method
import androidx.room.Transaction  // Groups dependent database operations atomically
import androidx.room.Upsert  // Inserts or replaces the values of an existing row
import kotlinx.coroutines.sync.Mutex  // Serializes competing operations in coroutines
import kotlinx.coroutines.sync.withLock  // Releases the coroutine lock when its operation finishes
import java.util.concurrent.ConcurrentHashMap  // Stores per-key state across concurrent requests
import kotlinx.coroutines.async  // Starts concurrent work with a deferred result
import kotlinx.coroutines.awaitAll  // Waits for all concurrent results
import kotlinx.coroutines.coroutineScope  // Scopes child jobs to their calling operation
import kotlinx.coroutines.flow.Flow  // Streams changes to saved data
import kotlinx.coroutines.flow.map  // Transforms each emitted value
import kotlinx.serialization.SerializationException  // Handles malformed cached or remote data
import retrofit2.HttpException  // Exposes HTTP failures for refresh and fallback decisions
import java.io.IOException  // Represents failures reading remote data
import java.time.Duration  // Computes elapsed time and refresh intervals
import java.time.Instant  // Represents an absolute observation, issue, or scan time
import java.time.format.DateTimeParseException  // Handles malformed provider timestamps

// CONSTRUCTOR :: STRING -> weatherKind
// Identifies the three independently refreshed cache products.
enum class WeatherKind(val label: String) {
    CURRENT("Current conditions"), HOURLY("Hourly forecast"), DAILY("Seven-day forecast")
}

// CONSTRUCTOR :: STRING, weatherKind, STRING, LONG -> weatherRecord
// Keeps one serialized product and fetch time for a ZIP.
@Entity(tableName = "forecast_cache", primaryKeys = ["zip", "kind"],
    foreignKeys = [ForeignKey(entity = Place::class, parentColumns = ["zip"], childColumns = ["zip"],
        onDelete = ForeignKey.CASCADE)])
data class WeatherRecord(val zip: String, val kind: WeatherKind, val payload: String, val fetchedAt: Long)

// Provides reactive reads and transactional writes for the weather cache.
@Dao
abstract class WeatherDao {
    /*
     * Instance Methods
     */
    // :: STRING -> flow<[weatherRecord]>
    // Streams all cached products for one saved ZIP.
    @Query("SELECT * FROM forecast_cache WHERE zip = :zip")
    abstract fun observe(zip: String): Flow<List<WeatherRecord>>

    // :: STRING -> SUSPEND([weatherRecord])
    // Reads the current rows to decide which products need refreshing.
    @Query("SELECT * FROM forecast_cache WHERE zip = :zip")
    abstract suspend fun records(zip: String): List<WeatherRecord>

    /*
     * Protected Methods
     */
    // :: STRING -> SUSPEND(BOOL)
    // Checks whether the parent location still exists before storing an asynchronous result.
    @Query("SELECT EXISTS(SELECT 1 FROM location WHERE zip = :zip)")
    protected abstract suspend fun exists(zip: String): Boolean

    // :: weatherRecord -> SUSPEND(UNIT)
    // Upserts a single product under its ZIP and kind.
    @Upsert
    protected abstract suspend fun store(record: WeatherRecord)

    /*
     * Instance Methods
     */
    // :: weatherRecord -> SUSPEND(UNIT)
    // Writes the response only if the ZIP survived the network request.
    @Transaction
    open suspend fun storeIfSaved(record: WeatherRecord) {
        if (exists(record.zip)) store(record)
    }
}

// CONSTRUCTOR :: observation?, forecast?, forecast? -> placeWeather
// Combines independently available current, hourly, and daily data for display.
data class PlaceWeather(
    val current: Observation? = null,
    val hourly: Forecast? = null,
    val daily: Forecast? = null,
)

// CONSTRUCTOR :: weatherKind, BOOL -> refreshFailure
// Identifies a failed product and whether its cached endpoint may have expired.
data class RefreshFailure(val kind: WeatherKind, val mappingExpired: Boolean = false)

// CONSTRUCTOR :: weatherDao, nws -> weatherRepository
// Shares weather reads and refreshes across the app and widget.
class WeatherRepository(private val dao: WeatherDao, private val api: Nws) {
    /*
     * Instance Methods
     */
    // :: STRING -> flow<placeWeather>
    // Decodes cached products independently so partially populated locations can render.
    fun observe(zip: String): Flow<PlaceWeather> = dao.observe(zip).map { records ->
        val rows = records.associateBy { it.kind }
        PlaceWeather(
            rows[WeatherKind.CURRENT]?.let { weatherJson.decodeFromString<Observation>(it.payload) },
            rows[WeatherKind.HOURLY]?.let { weatherJson.decodeFromString<Forecast>(it.payload) },
            rows[WeatherKind.DAILY]?.let { weatherJson.decodeFromString<Forecast>(it.payload) },
        )
    }

    companion object {
        private val refreshLocks = ConcurrentHashMap<String, Mutex>()
    }

    // :: place, BOOL -> SUSPEND([refreshFailure])
    // Serializes refreshes for the same ZIP across repository instances.
    suspend fun refresh(place: Place, force: Boolean): List<RefreshFailure> =
        refreshLocks.computeIfAbsent(place.zip) { Mutex() }.withLock { refreshWeather(place, force) }

    /*
     * Private Methods
     */
    // :: place, BOOL -> SUSPEND([refreshFailure])
    // Fetches stale or forced products concurrently, retaining cached data on individual failures.
    private suspend fun refreshWeather(place: Place, force: Boolean): List<RefreshFailure> = coroutineScope {
        val cached = dao.records(place.zip).associateBy { it.kind }
        val cutoff = Instant.now().minus(Duration.ofMinutes(30)).toEpochMilli()
        WeatherKind.entries.filter { force || (cached[it]?.fetchedAt ?: 0) <= cutoff }.map { kind ->
            async {
                try {
                    val payload = when (kind) {
                        WeatherKind.CURRENT -> {
                            val obs = current(place)
                            val old = cached[kind]?.let { weatherJson.decodeFromString<Observation>(it.payload) }
                            if (old != null && Instant.parse(old.timestamp) > Instant.parse(obs.timestamp)) {
                                throw IOException("Observation is older than cached reading")
                            }
                            weatherJson.encodeToString(obs)
                        }
                        WeatherKind.HOURLY, WeatherKind.DAILY -> {
                            val url = if (kind == WeatherKind.HOURLY) place.hourlyUrl else place.forecastUrl
                            val forecast = api.forecast(url ?: throw IOException("Missing forecast URL")).properties
                            if (forecast.periods.isEmpty()) throw IOException("No forecast periods")
                            Instant.parse(forecast.updateTime)
                            forecast.periods.forEach { Instant.parse(it.startTime); Instant.parse(it.endTime) }
                            weatherJson.encodeToString(forecast)
                        }
                    }
                    dao.storeIfSaved(WeatherRecord(place.zip, kind, payload, System.currentTimeMillis()))
                    null
                } catch (e: HttpException) {
                    RefreshFailure(kind, e.code() == 404 || e.code() == 410)
                } catch (e: IOException) {
                    RefreshFailure(kind)
                } catch (e: SerializationException) {
                    RefreshFailure(kind)
                } catch (e: DateTimeParseException) {
                    RefreshFailure(kind)
                }
            }
        }.awaitAll().filterNotNull()
    }

    // :: place -> SUSPEND(observation)
    // Prefers a recent temperature from a nearby station, then the best available fallback reading.
    private suspend fun current(place: Place): Observation {
        val stations = api.stations(place.stationsUrl ?: throw IOException("Missing stations URL"))
        val recent = Instant.now().minus(Duration.ofHours(3))
        var best: Observation? = null
        for (id in stations.nearest(place.latitude, place.longitude).take(5)) {
            val obs = try {
                val response = api.observation(id)
                if (response.code() == 404) continue
                if (!response.isSuccessful) throw HttpException(response)
                response.body()?.properties ?: continue
            } catch (e: SerializationException) {
                continue
            }
            val time = try { Instant.parse(obs.timestamp) } catch (e: DateTimeParseException) { continue }
            val hasTemp = obs.temperature?.fahrenheit() != null
            if (hasTemp && time >= recent) return obs
            val previous = best
            if (previous == null || (hasTemp && previous.temperature?.fahrenheit() == null) ||
                (hasTemp == (previous.temperature?.fahrenheit() != null) && time > Instant.parse(previous.timestamp))) {
                best = obs
            }
        }
        return best ?: throw IOException("No nearby station has an observation")
    }
}
