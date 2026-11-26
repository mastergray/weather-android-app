package com.mastergray.weather

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

@Entity(tableName = "location")
data class Place(
    @PrimaryKey val zip: String,
    val latitude: Double,
    val longitude: Double,
    val name: String,
    val sortOrder: Int = 0,
    val office: String? = null,
    val gridX: Int? = null,
    val gridY: Int? = null,
    val forecastZone: String? = null,
    val countyZone: String? = null,
    val timeZone: String? = null,
    val forecastUrl: String? = null,
    val hourlyUrl: String? = null,
    val stationsUrl: String? = null,
    val locality: String? = null,
    val lastAlertCheck: Long? = null,
    val lastAlertFailure: Long? = null,
)

@Dao
abstract class PlacesDao {
    @Query("SELECT * FROM location ORDER BY sortOrder, zip")
    abstract fun observe(): Flow<List<Place>>

    @Query("SELECT zip FROM location ORDER BY sortOrder, zip")
    protected abstract suspend fun orderedZips(): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insert(place: Place): Long

    @Query("UPDATE location SET name = :name WHERE zip = :zip")
    abstract suspend fun rename(zip: String, name: String)

    @Query("DELETE FROM location WHERE zip = :zip")
    abstract suspend fun delete(zip: String)

    @Query("UPDATE location SET sortOrder = :position WHERE zip = :zip")
    protected abstract suspend fun position(zip: String, position: Int)

    @Query("SELECT COALESCE(MAX(sortOrder), -1) + 1 FROM location")
    protected abstract suspend fun nextPosition(): Int

    @Transaction
    open suspend fun append(place: Place): Boolean =
        insert(place.copy(sortOrder = nextPosition())) != -1L

    @Transaction
    open suspend fun move(zip: String, offset: Int) {
        val zips = orderedZips().toMutableList()
        val from = zips.indexOf(zip)
        val to = from + offset
        if (from < 0 || to !in zips.indices) return
        zips.add(to, zips.removeAt(from))
        zips.forEachIndexed { index, id -> position(id, index) }
    }

    @Query("""UPDATE location SET office = :office, gridX = :x, gridY = :y,
        forecastZone = :zone, countyZone = :county, timeZone = :timeZone,
        forecastUrl = :forecast, hourlyUrl = :hourly, stationsUrl = :stations,
        locality = COALESCE(:locality, locality) WHERE zip = :zip""")
    abstract suspend fun cachePoint(zip: String, office: String, x: Int, y: Int, zone: String?,
        county: String?, timeZone: String?, forecast: String, hourly: String, stations: String, locality: String?)
}

internal suspend fun PlacesDao.resolvePoint(place: Place): Place {
    val p = Nws.api.point("${place.latitude},${place.longitude}").properties
    val locality = p.relativeLocation?.properties?.label()
    cachePoint(place.zip, p.gridId, p.gridX, p.gridY, p.forecastZone, p.county,
        p.timeZone, p.forecast, p.forecastHourly, p.observationStations, locality)
    return place.copy(forecastUrl = p.forecast, hourlyUrl = p.forecastHourly, stationsUrl = p.observationStations)
}

@Database(entities = [Place::class, WeatherRecord::class, AlertRecord::class], version = 5,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5)])
abstract class WeatherDatabase : RoomDatabase() {
    abstract fun places(): PlacesDao
    abstract fun weather(): WeatherDao
    abstract fun alerts(): AlertDao

    companion object {
        @Volatile private var instance: WeatherDatabase? = null

        fun open(context: Context): WeatherDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, WeatherDatabase::class.java, "weather.db")
                .build().also { instance = it }
        }
    }
}

class ZipLookup(private val context: Context) {
    // Sorted by the five-character ZIP. Read only until the requested ZIP or its successor.
    suspend fun lookup(zip: String): Place? = withContext(Dispatchers.IO) {
        context.assets.open("zcta-2024.tsv").bufferedReader().useLines { findZip(it, zip) }
    }
}

internal fun findZip(lines: Sequence<String>, zip: String): Place? {
    val row = lines.firstOrNull { it.take(5) >= zip }?.split('\t')
    return if (row?.get(0) == zip) Place(zip, row[1].toDouble(), row[2].toDouble(), zip) else null
}
