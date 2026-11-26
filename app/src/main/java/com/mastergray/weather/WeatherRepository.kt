package com.mastergray.weather

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException

enum class WeatherKind(val label: String) {
    CURRENT("Current conditions"), HOURLY("Hourly forecast"), DAILY("Seven-day forecast")
}

@Entity(tableName = "forecast_cache", primaryKeys = ["zip", "kind"],
    foreignKeys = [ForeignKey(entity = Place::class, parentColumns = ["zip"], childColumns = ["zip"],
        onDelete = ForeignKey.CASCADE)])
data class WeatherRecord(val zip: String, val kind: WeatherKind, val payload: String, val fetchedAt: Long)

@Dao
abstract class WeatherDao {
    @Query("SELECT * FROM forecast_cache WHERE zip = :zip")
    abstract fun observe(zip: String): Flow<List<WeatherRecord>>

    @Query("SELECT * FROM forecast_cache WHERE zip = :zip")
    abstract suspend fun records(zip: String): List<WeatherRecord>

    @Query("SELECT EXISTS(SELECT 1 FROM location WHERE zip = :zip)")
    protected abstract suspend fun exists(zip: String): Boolean

    @Upsert
    protected abstract suspend fun store(record: WeatherRecord)

    @Transaction
    open suspend fun storeIfSaved(record: WeatherRecord) {
        if (exists(record.zip)) store(record)
    }
}

data class PlaceWeather(
    val current: Observation? = null,
    val hourly: Forecast? = null,
    val daily: Forecast? = null,
)

data class RefreshFailure(val kind: WeatherKind, val mappingExpired: Boolean = false)

class WeatherRepository(private val dao: WeatherDao, private val api: Nws) {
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

    suspend fun refresh(place: Place, force: Boolean): List<RefreshFailure> =
        refreshLocks.computeIfAbsent(place.zip) { Mutex() }.withLock { refreshWeather(place, force) }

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
