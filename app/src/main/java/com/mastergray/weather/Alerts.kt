package com.mastergray.weather

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformLatest
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import retrofit2.http.GET
import retrofit2.http.Query as HttpQuery
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeParseException

fun interface AlertFeed {
    @GET("alerts/active?status=actual")
    suspend fun activeAlerts(@HttpQuery("point") coordinates: String): AlertCollection
}

@Serializable data class AlertCollection(val features: List<AlertFeature>)
@Serializable data class AlertFeature(val properties: AlertMessage)
@Serializable data class AlertReference(val identifier: String)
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

@Entity(tableName = "alert_seen", primaryKeys = ["zip", "id"],
    foreignKeys = [ForeignKey(entity = Place::class, parentColumns = ["zip"], childColumns = ["zip"],
        onDelete = ForeignKey.CASCADE)])
data class AlertRecord(
    val zip: String, val id: String, val event: String, val severity: String,
    val issuedAt: Long, val expiresAt: Long, val endsAt: Long?, val description: String,
    val instruction: String?, val headline: String?, val area: String, val referencesJson: String,
) {
    fun activeUntil() = minOf(expiresAt, endsAt ?: expiresAt)
}

data class SavedAlerts(
    @Embedded val place: Place,
    @Relation(parentColumn = "zip", entityColumn = "zip") val records: List<AlertRecord>,
)

@Dao
abstract class AlertDao {
    @Transaction
    @Query("SELECT * FROM location WHERE zip = :zip")
    abstract fun observe(zip: String): Flow<SavedAlerts?>

    @Query("UPDATE location SET lastAlertCheck = :checked, lastAlertFailure = NULL WHERE zip = :zip")
    protected abstract suspend fun markChecked(zip: String, checked: Long): Int

    @Query("UPDATE location SET lastAlertFailure = :failed WHERE zip = :zip")
    abstract suspend fun markFailed(zip: String, failed: Long)

    @Query("DELETE FROM alert_seen WHERE zip = :zip")
    protected abstract suspend fun clear(zip: String)

    @Insert
    protected abstract suspend fun insert(rows: List<AlertRecord>)

    @Transaction
    open suspend fun replace(zip: String, checked: Long, records: List<AlertRecord>) {
        if (markChecked(zip, checked) == 0) return
        clear(zip)
        insert(records)
    }
}

private val severityOrder = listOf("Extreme", "Severe", "Moderate", "Minor", "Unknown")
private fun rank(severity: String): Int = severityOrder.indexOf(severity).let { if (it < 0) severityOrder.size else it }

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

data class AlertSnapshot(val checkedAt: Long? = null, val active: List<AlertRecord> = emptyList())

internal fun SavedAlerts?.snapshot(now: Long): AlertSnapshot = AlertSnapshot(this?.place?.lastAlertCheck,
    this?.records.orEmpty().filter { it.activeUntil() > now }.sortedWith(
        compareBy<AlertRecord> { rank(it.severity) }.thenByDescending { it.issuedAt }.thenBy { it.id }))

enum class AlertCheck { Idle, Checking, Failed }

class AlertRepository(private val dao: AlertDao, private val feed: AlertFeed,
                      private val now: () -> Long = System::currentTimeMillis) {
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
