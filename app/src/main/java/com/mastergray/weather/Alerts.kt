package com.mastergray.weather

import androidx.room.Dao  // Declares Room database access operations
import androidx.room.Embedded  // Includes the parent row in a related Room result
import androidx.room.Entity  // Declares a persistent Room table
import androidx.room.ForeignKey  // Links cache rows to their saved place
import androidx.room.Insert  // Declares an insert operation for stored rows
import androidx.room.Query  // Associates SQL with a Room access method
import androidx.room.Relation  // Fetches child rows associated with a saved place
import androidx.room.Transaction  // Groups dependent database operations atomically
import kotlinx.coroutines.ExperimentalCoroutinesApi  // Opts in to experimental coroutine APIs
import kotlinx.coroutines.delay  // Waits without blocking the running thread
import kotlinx.coroutines.flow.Flow  // Streams changes to saved data
import kotlinx.coroutines.flow.transformLatest  // Cancels the previous transformation when a new value arrives
import kotlinx.serialization.Serializable  // Generates serializers for weather response models
import kotlinx.serialization.SerializationException  // Handles malformed cached or remote data
import retrofit2.HttpException  // Exposes HTTP failures for refresh and fallback decisions
import retrofit2.http.GET  // Declares an HTTP GET endpoint
import retrofit2.http.Query as HttpQuery  // Sends a named HTTP query parameter
import java.util.concurrent.ConcurrentHashMap  // Stores per-key state across concurrent requests
import kotlinx.coroutines.sync.Mutex  // Serializes competing operations in coroutines
import kotlinx.coroutines.sync.withLock  // Releases the coroutine lock when its operation finishes
import java.io.IOException  // Represents failures reading remote data
import java.time.Instant  // Represents an absolute observation, issue, or scan time
import java.time.format.DateTimeParseException  // Handles malformed provider timestamps

// Defines the point-based lookup shared by foreground and background alert checks.
fun interface AlertFeed {
    /*
     * Instance Methods
     */
    // :: STRING -> SUSPEND(alertCollection)
    // Requests active NWS messages covering the supplied latitude and longitude.
    @GET("alerts/active?status=actual")
    suspend fun activeAlerts(@HttpQuery("point") coordinates: String): AlertCollection
}

// CONSTRUCTOR :: [alertFeature] -> alertCollection
// Holds the GeoJSON features returned by an active-alert lookup.
@Serializable data class AlertCollection(val features: List<AlertFeature>)
// CONSTRUCTOR :: alertMessage -> alertFeature
// Exposes the CAP message carried by one NWS feature.
@Serializable data class AlertFeature(val properties: AlertMessage)
// CONSTRUCTOR :: STRING -> alertReference
// Identifies a prior CAP message referenced by an update or cancellation.
@Serializable data class AlertReference(val identifier: String)
// CONSTRUCTOR :: STRING, STRING, STRING, STRING, STRING, STRING, STRING, STRING?, STRING, STRING?, STRING?, STRING, [alertReference] -> alertMessage
// Carries the issue, expiry, severity, and instructions supplied by NWS.
@Serializable
data class AlertMessage(
    val id: String,
    val event: String,
    val severity: String,
    val status: String,
    val messageType: String,
    val sent: String,
    val expires: String,
    val ends: String? = null,
    val description: String,
    val instruction: String? = null,
    val headline: String? = null,
    val areaDesc: String = "",
    val references: List<AlertReference> = emptyList(),
)

// CONSTRUCTOR :: STRING, STRING, STRING, STRING, LONG, LONG, LONG?, STRING, STRING?, STRING?, STRING, STRING -> alertRecord
// Stores one alert for a saved ZIP with times in epoch milliseconds.
@Entity(tableName = "alert_seen", primaryKeys = ["zip", "id"],
    foreignKeys = [ForeignKey(entity = Place::class, parentColumns = ["zip"], childColumns = ["zip"],
        onDelete = ForeignKey.CASCADE)])
data class AlertRecord(
    val zip: String, val id: String, val event: String, val severity: String,
    val issuedAt: Long, val expiresAt: Long, val endsAt: Long?, val description: String,
    val instruction: String?, val headline: String?, val area: String, val referencesJson: String,
) {
    /*
     * Instance Methods
     */
    // :: VOID -> LONG
    // Chooses the earlier of the announced end and the bulletin expiry.
    fun activeUntil() = minOf(expiresAt, endsAt ?: expiresAt)
}

// CONSTRUCTOR :: place, [alertRecord] -> savedAlerts
// Joins a saved place's check metadata with its stored alert records.
data class SavedAlerts(
    @Embedded val place: Place,
    @Relation(parentColumn = "zip", entityColumn = "zip") val records: List<AlertRecord>,
)

// Maintains the last alert lookup and its results in Room.
@Dao
abstract class AlertDao {
    /*
     * Instance Methods
     */
    // :: STRING -> flow<savedAlerts?>
    // Loads the place and its related alerts in a single transaction.
    @Transaction
    @Query("SELECT * FROM location WHERE zip = :zip")
    abstract fun observe(zip: String): Flow<SavedAlerts?>

    /*
     * Protected Methods
     */
    // :: STRING, LONG -> SUSPEND(INT)
    // Returns the number of matching places after recording success and clearing the failure time.
    @Query("UPDATE location SET lastAlertCheck = :checked, lastAlertFailure = NULL WHERE zip = :zip")
    protected abstract suspend fun markChecked(zip: String, checked: Long): Int

    /*
     * Instance Methods
     */
    // :: STRING, LONG -> SUSPEND(UNIT)
    // Records the failed check while preserving the last successful alert set.
    @Query("UPDATE location SET lastAlertFailure = :failed WHERE zip = :zip")
    abstract suspend fun markFailed(zip: String, failed: Long)

    /*
     * Protected Methods
     */
    // :: STRING -> SUSPEND(UNIT)
    // Removes the previous alert set for one ZIP.
    @Query("DELETE FROM alert_seen WHERE zip = :zip")
    protected abstract suspend fun clear(zip: String)

    // :: [alertRecord] -> SUSPEND(UNIT)
    // Writes the alert rows from a successful point lookup.
    @Insert
    protected abstract suspend fun insert(rows: List<AlertRecord>)

    /*
     * Instance Methods
     */
    // :: STRING, LONG, [alertRecord] -> SUSPEND(UNIT)
    // Commits the successful check and its complete alert set together.
    @Transaction
    open suspend fun replace(zip: String, checked: Long, records: List<AlertRecord>) {
        if (markChecked(zip, checked) == 0) return
        clear(zip)
        insert(records)
    }
}

private val severityOrder = listOf("Extreme", "Severe", "Moderate", "Minor", "Unknown")
// :: STRING -> INT
// Orders severity labels from extreme to unknown, putting unfamiliar labels last.
private fun rank(severity: String): Int = severityOrder.indexOf(severity).let { if (it < 0) severityOrder.size else it }

// :: alertCollection.(STRING, LONG) -> [alertRecord]
// Resolves references and keeps distinct, unexpired alerts and updates for this ZIP.
internal fun AlertCollection.records(zip: String, now: Long): List<AlertRecord> {
    val actual = features.map { it.properties }.filter { it.status == "Actual" }
    val superseded = actual.filter { it.messageType == "Update" || it.messageType == "Cancel" }
        .flatMap { it.references }.mapTo(mutableSetOf()) { it.identifier }
    return actual.filter { it.messageType in listOf("Alert", "Update") && it.id !in superseded }
        .map { a ->
            AlertRecord(zip, a.id, a.event, a.severity, Instant.parse(a.sent).toEpochMilli(),
                Instant.parse(a.expires).toEpochMilli(), a.ends?.let { Instant.parse(it).toEpochMilli() },
                a.description, a.instruction, a.headline, a.areaDesc,
                weatherJson.encodeToString(a.references.map { it.identifier }))
        }.filter { it.activeUntil() > now }.distinctBy { it.id }
}

// CONSTRUCTOR :: LONG?, [alertRecord] -> alertSnapshot
// Holds the last successful check time and the active alerts for display.
data class AlertSnapshot(val checkedAt: Long? = null, val active: List<AlertRecord> = emptyList())

// :: savedAlerts?.(LONG) -> alertSnapshot
// Filters alerts at the supplied time and sorts by severity, issue time, and identifier.
internal fun SavedAlerts?.snapshot(now: Long): AlertSnapshot = AlertSnapshot(this?.place?.lastAlertCheck,
    this?.records.orEmpty().filter { it.activeUntil() > now }.sortedWith(
        compareBy<AlertRecord> { rank(it.severity) }.thenByDescending { it.issuedAt }.thenBy { it.id }))

// Tracks whether a lookup is idle, underway, or failed.
enum class AlertCheck { Idle, Checking, Failed }

// CONSTRUCTOR :: alertDao, alertFeed, (VOID -> LONG) -> alertRepository
// Coordinates alert refreshes and expiry for the app and widget.
class AlertRepository(private val dao: AlertDao, private val feed: AlertFeed,
                      private val now: () -> Long = System::currentTimeMillis) {
    /*
     * Instance Methods
     */
    // :: STRING -> flow<alertSnapshot>
    // Emits again at the next expiry even when the database has not changed.
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(zip: String): Flow<AlertSnapshot> = dao.observe(zip).transformLatest { saved ->
        while (true) {
            val current = saved.snapshot(now())
            emit(current)
            val nextExpiry = current.active.minOfOrNull { it.activeUntil() } ?: break
            delay((nextExpiry - now()).coerceAtLeast(1))
        }
    }

    companion object {
        private val refreshLocks = ConcurrentHashMap<String, Mutex>()
    }

    // :: place -> SUSPEND(alertCheck)
    // Serializes checks for the same ZIP and preserves the cache when the feed fails.
    suspend fun refresh(place: Place): AlertCheck = refreshLocks.computeIfAbsent(place.zip) { Mutex() }.withLock {
        val rows = try {
            feed.activeAlerts("${place.latitude},${place.longitude}").records(place.zip, now())
        } catch (e: IOException) {
            null
        } catch (e: HttpException) {
            null
        } catch (e: SerializationException) {
            null
        } catch (e: DateTimeParseException) {
            null
        }
        if (rows == null) {
            dao.markFailed(place.zip, now())
            return@withLock AlertCheck.Failed
        }
        dao.replace(place.zip, now(), rows)
        AlertCheck.Idle
    }
}
