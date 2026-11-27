package com.mastergray.weather

import android.content.Context  // Provides access to Android services and resources
import androidx.compose.runtime.*  // Tracks composition state and manages effects
import androidx.compose.ui.Modifier  // Configures layout, drawing, and interaction
import androidx.compose.ui.platform.LocalContext  // Obtains the Android context inside a composable
import androidx.compose.ui.viewinterop.AndroidView  // Embeds a native map view in Compose
import androidx.lifecycle.Lifecycle  // Identifies lifecycle events and active states
import androidx.lifecycle.LifecycleEventObserver  // Forwards lifecycle changes to the native map
import androidx.lifecycle.compose.LocalLifecycleOwner  // Obtains the lifecycle hosting a composable
import java.time.Instant  // Represents an absolute observation, issue, or scan time
import org.maplibre.android.MapLibre  // Initializes the native map SDK
import org.maplibre.android.camera.CameraUpdateFactory  // Builds camera moves for the saved ZIP
import org.maplibre.android.geometry.LatLng  // Supplies geographic coordinates to the map
import org.maplibre.android.maps.MapLibreMap  // Controls the active native map
import org.maplibre.android.maps.MapView  // Hosts the native map renderer
import org.maplibre.android.maps.Style  // Configures the map's layers and sources
import org.maplibre.android.style.layers.BackgroundLayer  // Identifies the basemap background layer
import org.maplibre.android.style.layers.CircleLayer  // Renders the saved ZIP marker
import org.maplibre.android.style.layers.Layer  // Represents a layer in the map style
import org.maplibre.android.style.layers.Property  // Supplies map style constants
import org.maplibre.android.style.layers.PropertyFactory.*  // Sets visual properties on map layers
import org.maplibre.android.style.layers.RasterLayer  // Displays a radar tile mosaic
import org.maplibre.android.style.layers.SymbolLayer  // Identifies map labels when ordering radar layers
import org.maplibre.android.style.sources.GeoJsonSource  // Supplies geographic features for the marker
import org.maplibre.android.style.sources.RasterSource  // Supplies raster imagery for a radar frame
import org.maplibre.android.style.sources.TileSet  // Describes tile URLs, geographic bounds, and attribution
import org.maplibre.android.tile.TileOperation  // Identifies renderer tile operations
import org.maplibre.geojson.Point  // Creates a GeoJSON point for the saved ZIP

// Describes whether the current map can display usable radar imagery.
internal enum class MapStatus { Loading, Ready, TimedOut, MissingTiles, OutsideCoverage, BaseError }

// :: instant, radarSource -> tileSet
// Builds a MapLibre tile source description with CONUS bounds and provider attribution.
internal fun radarTiles(frame: Instant, source: RadarSource = RadarSource.Mesonet) = TileSet("2.2.0", radarTileUrl(frame, source)).apply {
    maxZoom = 9f
    // The four-scalar overload in MapLibre 11.13.5 calls itself. Use the vararg overload.
    setBounds(*floatArrayOf(-126f, 23f, -65f, 50f))
    attribution = if (source == RadarSource.NOAA) "<a href='https://radar.weather.gov/'>NOAA / NWS</a>"
        else "<a href='https://mesonet.agron.iastate.edu/docs/nexrad_mosaic/'>Iowa Environmental Mesonet</a>"
}

// CONSTRUCTOR :: context, place, radarSource, (mapStatus -> UNIT) -> frameMap
// Owns the native map, visible radar layer, and one-frame lookahead for a place.
private class FrameMap(context: Context, val place: Place, val source: RadarSource, val report: (MapStatus) -> Unit) {
    val view: MapView
    private var map: MapLibreMap? = null
    var style: Style? = null
        private set
    private val center = LatLng(place.latitude, place.longitude)
    private val layers = mutableMapOf<Instant, RasterLayer>()
    private var nextFrame: Instant? = null
    private var warming: Instant? = null
    private var visible: Instant? = null
    private var tileError = false
    private var destroyed = false
    private var outside = false

    init {
        MapLibre.getInstance(context.applicationContext)
        view = MapView(context)
        view.onCreate(null)
        view.addOnDidFailLoadingMapListener { if (!destroyed && style == null) report(MapStatus.BaseError) }
        view.addOnTileActionListener { op, _, _, _, _, _, source ->
            if (!destroyed && op == TileOperation.Error && source == sourceId(visible) && !outside) {
                tileError = true
                report(MapStatus.MissingTiles)
            }
        }
        view.addOnDidBecomeIdleListener {
            if (!destroyed && style != null && visible != null && !outside && !tileError) {
                report(MapStatus.Ready)
                warmNext()
            }
        }
    }

    /*
     * Instance Methods
     */
    // :: (VOID -> UNIT) -> UNIT
    // Loads the street style and adds the saved ZIP marker before the first scan.
    fun load(onStyle: () -> Unit) {
        view.getMapAsync { loaded ->
            if (destroyed) return@getMapAsync
            map = loaded
            loaded.uiSettings.isRotateGesturesEnabled = false
            loaded.uiSettings.isTiltGesturesEnabled = false
            recenter()
            loaded.addOnCameraMoveStartedListener {
                if (visible != null) {
                    tileError = false
                    report(MapStatus.Loading)
                }
            }
            loaded.addOnCameraIdleListener {
                val target = loaded.cameraPosition.target ?: center
                outside = target.latitude !in 23.0..50.0 || target.longitude !in -126.0..-65.0
                if (outside) report(MapStatus.OutsideCoverage)
            }
            loaded.setStyle(Style.Builder().fromUri("https://tiles.openfreemap.org/styles/positron")) { base ->
                if (destroyed) return@setStyle
                style = base
                base.addSource(GeoJsonSource("saved-zip", Point.fromLngLat(place.longitude, place.latitude)))
                base.addLayer(CircleLayer("zip-marker", "saved-zip").withProperties(
                    circleRadius(5f), circleColor("#000080"), circleStrokeColor("#ffffff"), circleStrokeWidth(2f)))
                onStyle()
            }
        }
    }

    // :: VOID -> UNIT
    // Returns the camera to the saved ZIP at its initial zoom.
    fun recenter() { map?.moveCamera(CameraUpdateFactory.newLatLngZoom(center, 7.0)) }

    /*
     * Private Methods
     */
    // :: instant? -> STRING
    // Names a raster source by provider and scan time.
    private fun sourceId(time: Instant?) = "${source.name}-${time?.epochSecond}"

    // :: VOID -> UNIT
    // Prepares tiles for the next scan after the displayed map becomes idle.
    // NOTE: The opaque basemap hides the preload layer until playback reuses its raster source.
    private fun warmNext() {
        val base = style ?: return
        val next = nextFrame ?: return
        if (warming == next || next in layers) return
        val background = base.layers.firstOrNull { it is BackgroundLayer } ?: return
        clearWarmLayer(base)
        base.addSource(RasterSource(sourceId(next), radarTiles(next, source), 256))
        base.addLayerBelow(RasterLayer("radar-preload", sourceId(next)), background.id)
        warming = next
    }

    // :: style -> UNIT
    // Removes the preload layer and releases its source when no displayed layer uses it.
    private fun clearWarmLayer(base: Style) {
        val old = warming ?: return
        base.removeLayer("radar-preload")
        if (old !in layers) base.removeSource(sourceId(old))
        warming = null
    }

    /*
     * Instance Methods
     */
    // :: instant?, [instant] -> UNIT
    // Switches the visible scan and discards layers outside the available timeline.
    fun show(frame: Instant?, available: List<Instant>) {
        val base = style ?: return
        val index = available.indexOf(frame)
        nextFrame = if (available.size > 1 && index >= 0) available[(index + 1) % available.size] else null
        if (frame != visible) {
            layers[visible]?.setProperties(visibility(Property.NONE))
            visible = frame
            tileError = false
            if (frame != null) {
                report(if (outside) MapStatus.OutsideCoverage else MapStatus.Loading)
                val layer = layers.getOrPut(frame) {
                    val id = sourceId(frame)
                    if (frame != warming) base.addSource(RasterSource(id, radarTiles(frame, source), 256))
                    val overlay = RasterLayer("layer-$id", id).withProperties(rasterOpacity(0.78f), rasterFadeDuration(0f))
                    val anchor: Layer? = base.layers.firstOrNull { it is SymbolLayer }
                    base.addLayerBelow(overlay, anchor?.id ?: "zip-marker")
                    overlay
                }
                layer.setProperties(visibility(Property.VISIBLE))
            }
        }
        if (warming != nextFrame) clearWarmLayer(base)
        for (old in layers.keys.toList() - available.toSet()) {
            base.removeLayer(layers.remove(old)!!.id)
            base.removeSource(sourceId(old))
        }
    }

    // :: VOID -> UNIT
    // Releases native map resources and suppresses further callbacks.
    fun destroy() {
        destroyed = true
        style = null
        map = null
        layers.clear()
        view.onDestroy()
    }
}

// :: place, instant?, [instant], INT, (mapStatus -> UNIT), modifier, radarSource -> UNIT
// Connects the native renderer to the Compose and activity lifecycles.
@Composable
internal fun RadarMap(place: Place, frame: Instant?, available: List<Instant>, recenter: Int,
                      onStatus: (MapStatus) -> Unit, modifier: Modifier, source: RadarSource = RadarSource.Mesonet) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val callback by rememberUpdatedState(onStatus)
    val renderer = remember(context, place.zip, owner, source) { FrameMap(context, place, source) { callback(it) } }
    var ready by remember(renderer) { mutableStateOf(false) }
    AndroidView(factory = { renderer.view }, modifier = modifier)
    DisposableEffect(renderer) {
        val lifecycle = owner.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> renderer.view.onStart()
                Lifecycle.Event.ON_RESUME -> renderer.view.onResume()
                Lifecycle.Event.ON_PAUSE -> renderer.view.onPause()
                Lifecycle.Event.ON_STOP -> renderer.view.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        renderer.load { ready = true }
        onDispose {
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) renderer.view.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) renderer.view.onStop()
            renderer.destroy()
        }
    }
    LaunchedEffect(ready, recenter) { if (ready && recenter > 0) renderer.recenter() }
    LaunchedEffect(ready, frame, available) { if (ready) renderer.show(frame, available) }
}
