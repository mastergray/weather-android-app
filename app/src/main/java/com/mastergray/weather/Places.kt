package com.mastergray.weather

import android.content.Context  // Provides access to Android services and resources
import androidx.room.AutoMigration  // Declares automatic Room schema upgrades
import androidx.room.Dao  // Declares Room database access operations
import androidx.room.Database  // Declares the Room schema and its version
import androidx.room.Entity  // Declares a persistent Room table
import androidx.room.Insert  // Declares an insert operation for stored rows
import androidx.room.OnConflictStrategy  // Selects how Room handles duplicate keys
import androidx.room.PrimaryKey  // Identifies the key for a saved row
import androidx.room.Query  // Associates SQL with a Room access method
import androidx.room.Room  // Builds the app or test database
import androidx.room.RoomDatabase  // Supplies the base for the generated weather database
import androidx.room.Transaction  // Groups dependent database operations atomically
import kotlinx.coroutines.Dispatchers  // Selects a dispatcher for background operations
import kotlinx.coroutines.flow.Flow  // Streams changes to saved data
import kotlinx.coroutines.withContext  // Switches coroutine context for the enclosed operation

// CONSTRUCTOR :: STRING, DOUBLE, DOUBLE, STRING, INT, STRING?, INT?, INT?, STRING?, STRING?, STRING?, STRING?, STRING?, STRING?, STRING?, LONG?, LONG? -> place
// Stores the saved ZIP, ordering, NWS discovery metadata, and alert-check timestamps.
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

// Reads and maintains the ordered list of saved ZIPs.
@Dao
abstract class PlacesDao {
    /*
     * Instance Methods
     */
    // :: VOID -> flow<[place]>
    // Streams places in display order with ZIP as a stable tie breaker.
    @Query("SELECT * FROM location ORDER BY sortOrder, zip")
    abstract fun observe(): Flow<List<Place>>

    /*
     * Protected Methods
     */
    // :: VOID -> SUSPEND([STRING])
    // Reads the ZIP order used when moving a list entry.
    @Query("SELECT zip FROM location ORDER BY sortOrder, zip")
    protected abstract suspend fun orderedZips(): List<String>

    // :: place -> SUSPEND(LONG)
    // Inserts a place while ignoring an already saved ZIP.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insert(place: Place): Long

    /*
     * Instance Methods
     */
    // :: STRING -> SUSPEND(UNIT)
    // Deletes the saved location identified by ZIP.
    // WARNING: Room also deletes this ZIP's cached weather and alerts.
    @Query("DELETE FROM location WHERE zip = :zip")
    abstract suspend fun delete(zip: String)

    /*
     * Protected Methods
     */
    // :: STRING, INT -> SUSPEND(UNIT)
    // Writes a place's position in the saved order.
    @Query("UPDATE location SET sortOrder = :position WHERE zip = :zip")
    protected abstract suspend fun position(zip: String, position: Int)

    // :: VOID -> SUSPEND(INT)
    // Finds the next available position at the end of the list.
    @Query("SELECT COALESCE(MAX(sortOrder), -1) + 1 FROM location")
    protected abstract suspend fun nextPosition(): Int

    /*
     * Instance Methods
     */
    // :: place -> SUSPEND(BOOL)
    // Adds a ZIP at the end and reports whether a new row was inserted.
    @Transaction
    open suspend fun append(place: Place): Boolean =
        insert(place.copy(sortOrder = nextPosition())) != -1L

    // :: STRING, INT -> SUSPEND(UNIT)
    // Reorders a ZIP by the requested offset within one transaction.
    @Transaction
    open suspend fun move(zip: String, offset: Int) {
        val zips = orderedZips().toMutableList()
        val from = zips.indexOf(zip)
        val to = from + offset
        if (from < 0 || to !in zips.indices) return
        zips.add(to, zips.removeAt(from))
        zips.forEachIndexed { index, id -> position(id, index) }
    }

    // :: STRING, STRING, INT, INT, STRING?, STRING?, STRING?, STRING, STRING, STRING, STRING? -> SUSPEND(UNIT)
    // Stores discovered grid endpoints and retains the existing locality when necessary.
    @Query("""UPDATE location SET office = :office, gridX = :x, gridY = :y,
        forecastZone = :zone, countyZone = :county, timeZone = :timeZone,
        forecastUrl = :forecast, hourlyUrl = :hourly, stationsUrl = :stations,
        locality = COALESCE(:locality, locality) WHERE zip = :zip""")
    abstract suspend fun cachePoint(zip: String, office: String, x: Int, y: Int, zone: String?,
        county: String?, timeZone: String?, forecast: String, hourly: String, stations: String, locality: String?)
}

// :: placesDao.(place) -> SUSPEND(place)
// Resolves NWS endpoints, caches the point metadata, and returns a place ready for forecast requests.
internal suspend fun PlacesDao.resolvePoint(place: Place): Place {
    val p = Nws.api.point("${place.latitude},${place.longitude}").properties
    val locality = p.relativeLocation?.properties?.label()
    cachePoint(place.zip, p.gridId, p.gridX, p.gridY, p.forecastZone, p.county,
        p.timeZone, p.forecast, p.forecastHourly, p.observationStations, locality)
    return place.copy(forecastUrl = p.forecast, hourlyUrl = p.forecastHourly, stationsUrl = p.observationStations)
}

// Owns the Room schema shared by screens, widget workers, and cached data.
@Database(entities = [Place::class, WeatherRecord::class, AlertRecord::class], version = 5,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5)])
abstract class WeatherDatabase : RoomDatabase() {
    /*
     * Instance Methods
     */
    // :: VOID -> placesDao
    // Provides access to ordered locations and their discovery metadata.
    abstract fun places(): PlacesDao
    // :: VOID -> weatherDao
    // Provides access to cached weather products.
    abstract fun weather(): WeatherDao
    // :: VOID -> alertDao
    // Provides access to saved alert records and check times.
    abstract fun alerts(): AlertDao

    companion object {
        @Volatile private var instance: WeatherDatabase? = null

        // Static Factory Method :: context -> weatherDatabase
        // Opens the process-wide Room database using the application context.
        fun open(context: Context): WeatherDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, WeatherDatabase::class.java, "weather.db")
                .build().also { instance = it }
        }
    }
}

// CONSTRUCTOR :: context -> zipLookup
// Resolves ZIPs offline from the bundled Census gazetteer.
class ZipLookup(private val context: Context) {
    /*
     * Instance Methods
     */
    // :: STRING -> SUSPEND(place?)
    // Reads the bundled gazetteer on the I/O dispatcher.
    // NOTE: The gazetteer is sorted by five-character ZIP, so the search can stop at the first larger entry.
    suspend fun lookup(zip: String): Place? = withContext(Dispatchers.IO) {
        context.assets.open("zcta-2024.tsv").bufferedReader().useLines { findZip(it, zip) }
    }
}

// :: sequence<STRING>, STRING -> place?
// Searches sorted gazetteer rows while preserving leading zeros in ZIP codes.
internal fun findZip(lines: Sequence<String>, zip: String): Place? {
    val row = lines.firstOrNull { it.take(5) >= zip }?.split('\t')
    return if (row?.get(0) == zip) Place(zip, row[1].toDouble(), row[2].toDouble(), zip) else null
}
