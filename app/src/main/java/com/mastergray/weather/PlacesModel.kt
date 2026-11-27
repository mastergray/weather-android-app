package com.mastergray.weather

import android.app.Application  // Supplies application context for the location model
import android.content.Context  // Provides access to Android services and resources
import android.net.ConnectivityManager  // Observes network availability for retrying requests
import android.net.Network  // Identifies the network reported by a connectivity callback
import androidx.datastore.preferences.core.booleanPreferencesKey  // Identifies a persisted true-or-false preference
import androidx.datastore.preferences.core.edit  // Updates DataStore preferences atomically
import androidx.datastore.preferences.core.stringPreferencesKey  // Identifies a persisted text preference
import androidx.datastore.preferences.preferencesDataStore  // Creates the shared preference store on the Android context
import androidx.lifecycle.AndroidViewModel  // Provides model lifecycle and application context
import androidx.lifecycle.viewModelScope  // Cancels model coroutines when the model is cleared
import kotlinx.coroutines.CancellationException  // Preserves coroutine cancellation through error handling
import kotlinx.coroutines.flow.MutableStateFlow  // Holds observable state that can be updated
import kotlinx.coroutines.flow.SharingStarted  // Controls when a shared flow begins collecting
import kotlinx.coroutines.flow.combine  // Builds state from the latest values of several flows
import kotlinx.coroutines.flow.first  // Reads a single snapshot from a flow
import kotlinx.coroutines.flow.map  // Transforms each emitted value
import kotlinx.coroutines.flow.stateIn  // Shares a flow's latest value as observable state
import kotlinx.coroutines.launch  // Starts lifecycle- or operation-scoped coroutine work
import kotlinx.coroutines.sync.Mutex  // Serializes competing operations in coroutines
import kotlinx.coroutines.sync.withLock  // Releases the coroutine lock when its operation finishes

internal val Context.settings by preferencesDataStore("settings")
internal val defaultKey = stringPreferencesKey("default_zip")
internal val metricKey = booleanPreferencesKey("metric_units")
private val radarSourceKey = stringPreferencesKey("radar_source")

// CONSTRUCTOR :: [place], place?, STRING?, radarSource -> placesState
// Combines the ordered places, current selection, startup default, and radar preference.
data class PlacesState(
    val places: List<Place>,
    val selected: Place?,
    val defaultZip: String?,
    val radarSource: RadarSource = RadarSource.Mesonet,
)

// CONSTRUCTOR :: BOOL, [weatherKind] -> weatherRefresh
// Carries refresh progress and the products that failed for one ZIP.
data class WeatherRefresh(val loading: Boolean = false, val failures: List<WeatherKind> = emptyList())

// CONSTRUCTOR :: application -> placesModel
// Coordinates persisted places, preferences, and per-ZIP repository updates for the UI.
class PlacesModel(app: Application) : AndroidViewModel(app) {
    private val dao = WeatherDatabase.open(app).places()
    private val repository = WeatherRepository(WeatherDatabase.open(app).weather(), Nws.api)
    private val alertRepository = AlertRepository(WeatherDatabase.open(app).alerts(), Nws.api)
    val alertChecks = MutableStateFlow<Map<String, AlertCheck>>(emptyMap())
    val refreshStates = MutableStateFlow<Map<String, WeatherRefresh>>(emptyMap())
    val metric = app.settings.data.map { it[metricKey] ?: false }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val lookup = ZipLookup(app)
    private val settings = app.settings
    private val selection = MutableStateFlow<String?>(null)
    private val edits = Mutex()
    val message = MutableStateFlow<String?>(null)
    val saving = MutableStateFlow(false)
    val pointStatus = MutableStateFlow<Map<String, String>>(emptyMap())
    private val pending = mutableSetOf<String>()

    val state = combine(dao.observe(), selection, settings.data) { places, zip, preferences ->
        val default = places.find { it.zip == preferences[defaultKey] } ?: places.firstOrNull()
        val selected = places.find { it.zip == zip } ?: default
        val source = RadarSource.entries.find { it.name == preferences[radarSourceKey] } ?: RadarSource.Mesonet
        PlacesState(places, selected, default?.zip, source)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val networkListener = object : ConnectivityManager.NetworkCallback() {
        /*
         * Overrides
         */
        // :: network -> UNIT
        // Retries incomplete location discovery and refreshes the selected ZIP after connectivity returns.
        override fun onAvailable(network: Network) {
            viewModelScope.launch {
                state.value?.places?.filter { it.office == null || it.locality == null }?.forEach(::resolve)
                state.value?.selected?.let { refresh(it); refreshAlerts(it) }
            }
        }
    }

    init {
        connectivity.registerDefaultNetworkCallback(networkListener)
        viewModelScope.launch {
            var previousZip: String? = null
            combine(dao.observe(), settings.data, refreshStates) { places, prefs, _ ->
                places.find { it.zip == prefs[defaultKey] } ?: places.firstOrNull()
            }.collect { place ->
                if (WeatherWidget.installed(app)) {
                    WeatherWidget.render(app)
                    if (previousZip != place?.zip) WeatherWidget.refreshSoon(app)
                }
                previousZip = place?.zip
            }
        }
        viewModelScope.launch {
            var previous = emptySet<String>()
            dao.observe().collect { places ->
                val unresolved = places.filter { it.office == null || it.locality == null }
                unresolved.filter { it.zip !in previous }.forEach(::resolve)
                previous = unresolved.map { it.zip }.toSet()
            }
        }
    }

    /*
     * Instance Methods
     */
    // :: STRING -> flow<alertSnapshot>
    // Observes the selected ZIP's cached alerts and their expiry.
    fun alerts(zip: String) = alertRepository.observe(zip)

    // :: place -> UNIT
    // Tracks an in-flight alert check per ZIP and publishes its outcome.
    fun refreshAlerts(place: Place) {
        if (alertChecks.value[place.zip] == AlertCheck.Checking) return
        alertChecks.value += place.zip to AlertCheck.Checking
        viewModelScope.launch {
            val result = alertRepository.refresh(place)
            alertChecks.value += place.zip to result
        }
    }

    // :: STRING -> flow<placeWeather>
    // Observes the cached current, hourly, and daily products together.
    fun weather(zip: String) = repository.observe(zip)

    // :: radarSource -> job
    // Saves the radar provider for all places.
    fun setRadarSource(source: RadarSource) = viewModelScope.launch { settings.edit { it[radarSourceKey] = source.name } }

    // :: BOOL -> job
    // Persists the unit preference shared by the screens and widget.
    fun setMetric(enabled: Boolean) = viewModelScope.launch { settings.edit { it[metricKey] = enabled } }

    // :: place, BOOL -> UNIT
    // Refreshes available endpoints and requests new grid metadata when a mapping expires.
    fun refresh(place: Place, force: Boolean = false) {
        if (place.forecastUrl == null) {
            if (force) resolve(place)
            return
        }
        if (refreshStates.value[place.zip]?.loading == true) return
        refreshStates.value += place.zip to WeatherRefresh(loading = true)
        viewModelScope.launch {
            val failures = repository.refresh(place, force)
            refreshStates.value += place.zip to WeatherRefresh(failures = failures.map { it.kind })
            if (failures.any { it.mappingExpired }) resolve(place)
        }
    }

    // :: STRING -> UNIT
    // Changes the displayed ZIP for the current session.
    fun select(zip: String) {
        selection.value = zip
    }

    // :: STRING -> SUSPEND(place?)
    // Resolves ZIP coordinates from the local gazetteer for the add dialog.
    suspend fun lookupZip(zip: String) = lookup.lookup(zip)

    // :: place -> SUSPEND(STRING?)
    // Attempts to resolve a city and state for the lookup preview.
    suspend fun previewLocality(place: Place): String? = try {
        Nws.api.point("${place.latitude},${place.longitude}").properties.relativeLocation?.properties?.label()
    } catch (e: java.io.IOException) {
        null
    } catch (e: retrofit2.HttpException) {
        null
    } catch (e: kotlinx.serialization.SerializationException) {
        null
    }

    // :: STRING -> UNIT
    // Saves a valid ZIP, establishes the first default, and starts forecast discovery.
    fun add(zip: String) {
        if (saving.value) return
        saving.value = true
        viewModelScope.launch {
            try {
                edits.withLock {
                    val place = lookup.lookup(zip)
                    if (place == null) {
                        message.value = "No weather region is available for ZIP $zip."
                    } else if (dao.append(place)) {
                        if (settings.data.map { it[defaultKey] }.first() == null) {
                            settings.edit { it[defaultKey] = zip }
                        }
                        resolve(place)
                    } else {
                        message.value = "$zip is already saved."
                    }
                }
            } finally { saving.value = false }
        }
    }

    // :: STRING, INT -> job
    // Persists a relative move in the saved-place list under the edit lock.
    fun move(zip: String, offset: Int) = viewModelScope.launch {
        edits.withLock { dao.move(zip, offset) }
    }

    // :: STRING -> job
    // Changes the startup and widget ZIP while preserving the current view.
    fun makeDefault(zip: String) = viewModelScope.launch {
        edits.withLock {
            // The startup preference can change while the user keeps viewing the current place.
            selection.compareAndSet(null, state.value?.selected?.zip)
            settings.edit { it[defaultKey] = zip }
        }
    }

    // :: STRING -> job
    // Updates the default and session selection around deletion of a place.
    fun remove(zip: String) = viewModelScope.launch {
        edits.withLock {
            val next = dao.observe().first().firstOrNull { it.zip != zip }?.zip
            settings.edit {
                if (it[defaultKey] == zip) {
                    if (next == null) it.remove(defaultKey) else it[defaultKey] = next
                }
            }
            dao.delete(zip)
            if (selection.value == zip) selection.value = null
        }
    }

    // :: place -> UNIT
    // Suppresses duplicate discovery requests and publishes lookup progress for the ZIP.
    fun resolve(place: Place) {
        if (!pending.add(place.zip)) return
        viewModelScope.launch {
            // :: STRING -> UNIT
            // Sets the discovery message for the place being resolved.
            fun status(text: String) { pointStatus.value = pointStatus.value + (place.zip to text) }
            status("Looking up forecast area…")
            try {
                dao.resolvePoint(place)
                pointStatus.value = pointStatus.value - place.zip
            } catch (e: CancellationException) {
                throw e
            } catch (e: retrofit2.HttpException) {
                status(if (e.code() == 404) "NWS has no forecast area for this point." else "NWS could not return the forecast area.")
            } catch (e: java.io.IOException) {
                status("Couldn’t reach NWS. Your ZIP is saved.")
            } catch (e: kotlinx.serialization.SerializationException) {
                status("NWS returned incomplete forecast area data.")
            } finally { pending.remove(place.zip) }
        }
    }

    /*
     * Overrides
     */
    // :: VOID -> UNIT
    // Unregisters the connectivity listener when the model is released.
    override fun onCleared() {
        connectivity.unregisterNetworkCallback(networkListener)
        super.onCleared()
    }
}
