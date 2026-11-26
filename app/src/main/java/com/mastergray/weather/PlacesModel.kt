package com.mastergray.weather

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val Context.settings by preferencesDataStore("settings")
internal val defaultKey = stringPreferencesKey("default_zip")
internal val metricKey = booleanPreferencesKey("metric_units")
private val radarSourceKey = stringPreferencesKey("radar_source")
private val useLastKey = booleanPreferencesKey("open_last_place")
private val lastZipKey = stringPreferencesKey("last_zip")

data class PlacesState(
    val places: List<Place>,
    val selected: Place?,
    val defaultZip: String?,
    val useLast: Boolean,
    val radarSource: RadarSource = RadarSource.Mesonet,
)

data class WeatherRefresh(val loading: Boolean = false, val failures: List<WeatherKind> = emptyList())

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
        val useLast = preferences[useLastKey] ?: false
        val startup = if (useLast) preferences[lastZipKey] else null
        val selected = places.find { it.zip == (zip ?: startup) } ?: default
        val source = RadarSource.entries.find { it.name == preferences[radarSourceKey] } ?: RadarSource.Mesonet
        PlacesState(places, selected, default?.zip, useLast, source)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val networkListener = object : ConnectivityManager.NetworkCallback() {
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

    fun alerts(zip: String) = alertRepository.observe(zip)

    fun refreshAlerts(place: Place) {
        if (alertChecks.value[place.zip] == AlertCheck.Checking) return
        alertChecks.value += place.zip to AlertCheck.Checking
        viewModelScope.launch {
            val result = alertRepository.refresh(place)
            alertChecks.value += place.zip to result
        }
    }

    fun weather(zip: String) = repository.observe(zip)

    fun setRadarSource(source: RadarSource) = viewModelScope.launch { settings.edit { it[radarSourceKey] = source.name } }

    fun setMetric(enabled: Boolean) = viewModelScope.launch { settings.edit { it[metricKey] = enabled } }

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

    fun select(zip: String) {
        selection.value = zip
        if (state.value?.useLast == true) viewModelScope.launch { settings.edit { it[lastZipKey] = zip } }
    }

    fun useLastPlace(enabled: Boolean) = viewModelScope.launch {
        settings.edit { prefs ->
            prefs[useLastKey] = enabled
            state.value?.selected?.zip?.let { prefs[lastZipKey] = it }
        }
    }

    suspend fun lookupZip(zip: String) = lookup.lookup(zip)

    suspend fun previewLocality(place: Place): String? = try {
        Nws.api.point("${place.latitude},${place.longitude}").properties.relativeLocation?.properties?.label()
    } catch (e: java.io.IOException) {
        null
    } catch (e: retrofit2.HttpException) {
        null
    } catch (e: kotlinx.serialization.SerializationException) {
        null
    }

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
                        select(zip)
                        resolve(place)
                    } else {
                        select(zip)
                        message.value = "$zip is already saved."
                    }
                }
            } finally { saving.value = false }
        }
    }

    fun rename(zip: String, name: String) = viewModelScope.launch {
        edits.withLock { dao.rename(zip, name.trim().ifBlank { zip }) }
    }

    fun move(zip: String, offset: Int) = viewModelScope.launch {
        edits.withLock { dao.move(zip, offset) }
    }

    fun makeDefault(zip: String) = viewModelScope.launch {
        edits.withLock { settings.edit { it[defaultKey] = zip } }
    }

    fun remove(zip: String) = viewModelScope.launch {
        edits.withLock {
            val next = dao.observe().first().firstOrNull { it.zip != zip }?.zip
            settings.edit {
                if (it[lastZipKey] == zip) it.remove(lastZipKey)
                if (it[defaultKey] == zip) {
                    if (next == null) it.remove(defaultKey) else it[defaultKey] = next
                }
            }
            dao.delete(zip)
            if (selection.value == zip) selection.value = null
        }
    }

    fun resolve(place: Place) {
        if (!pending.add(place.zip)) return
        viewModelScope.launch {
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

    override fun onCleared() {
        connectivity.unregisterNetworkCallback(networkListener)
        super.onCleared()
    }
}
