package com.mastergray.weather

import android.graphics.BitmapFactory  // Decodes raster data into pixels
import java.io.IOException  // Represents failures reading remote data
import java.io.StringReader  // Supplies in-memory XML to the parser
import javax.xml.parsers.DocumentBuilderFactory  // Creates the XML parser for WMS capabilities
import org.w3c.dom.Element  // Reads XML elements in provider metadata
import org.xml.sax.InputSource  // Supplies XML content to the WMS parser
import org.xml.sax.SAXException  // Handles invalid XML in provider metadata
import okhttp3.OkHttpClient  // Configures the HTTP transport
import java.time.Duration  // Computes elapsed time and refresh intervals
import java.time.Instant  // Represents an absolute observation, issue, or scan time
import java.time.LocalDate  // Identifies a forecast day in local time
import java.time.LocalDateTime  // Represents a provider timestamp before assigning a zone
import java.time.ZoneOffset  // Supplies a fixed offset for UTC timestamps
import java.time.format.DateTimeFormatter  // Parses or displays provider timestamps
import java.util.Locale  // Fixes locale-sensitive formatting or matching
import kotlinx.coroutines.Dispatchers  // Selects a dispatcher for background operations
import kotlinx.coroutines.withContext  // Switches coroutine context for the enclosed operation
import okhttp3.ResponseBody  // Provides the raw bytes or text of an HTTP response
import retrofit2.Response  // Exposes response bodies and HTTP status codes
import retrofit2.Retrofit  // Creates a typed client for service requests
import retrofit2.http.GET  // Declares an HTTP GET endpoint
import retrofit2.http.Url  // Follows an endpoint supplied at request time
import kotlin.math.PI  // Supplies the circle constant for map projection
import kotlin.math.asinh  // Projects latitude to a Mercator ordinate
import kotlin.math.tan  // Converts latitude for the Mercator projection

private val archiveDate = DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.US)
private val frameStamp = DateTimeFormatter.ofPattern("yyyyMMddHHmm", Locale.US)
private val frameLink = Regex("""href="n0q_([0-9]{12})\.png"""")
private const val iem = "https://mesonet.agron.iastate.edu/"

// CONSTRUCTOR :: STRING -> radarSource
// Identifies the provider used for both map tiles and the ZIP sample.
enum class RadarSource(val label: String) { Mesonet("Iowa State Mesonet"), NOAA("NOAA") }

private const val noaa = "https://opengeo.ncep.noaa.gov/geoserver/conus/conus_bref_qcd/ows"
private const val capabilities = "$noaa?service=WMS&version=1.3.0&request=GetCapabilities"

// :: instant, radarSource, radarPixel? -> STRING
// Builds a provider-specific request for the exact scan and tile footprint.
internal fun radarTileUrl(time: Instant, source: RadarSource = RadarSource.Mesonet, pixel: RadarPixel? = null): String {
    if (source == RadarSource.NOAA) {
        val bounds = pixel?.mercatorBounds() ?: "{bbox-epsg-3857}"
        return "$noaa?service=WMS&version=1.3.0&request=GetMap&layers=conus_bref_qcd&styles=" +
            "&format=image/png&transparent=true&crs=EPSG:3857&width=256&height=256&time=$time&bbox=$bounds"
    }
    val stamp = frameStamp.withZone(ZoneOffset.UTC).format(time)
    return "${iem}c/tile.py/1.0.0/ridge::USCOMP-N0Q-$stamp/${pixel?.tile ?: "{z}/{x}/{y}"}.png"
}

// CONSTRUCTOR :: STRING, INT, INT -> radarPixel
// Identifies the tile and pixel used to sample the map overlay at the saved ZIP.
internal data class RadarPixel(val tile: String, val x: Int, val y: Int) {
    /*
     * Instance Methods
     */
    // :: VOID -> STRING
    // Computes the projected bounding box for a WMS request in EPSG:3857.
    fun mercatorBounds(): String {
        val (zoom, col, row) = tile.split('/').map(String::toInt)
        val limit = PI * 6378137
        val span = 2 * limit / (1 shl zoom)
        return "${col * span - limit},${limit - (row + 1) * span},${(col + 1) * span - limit},${limit - row * span}"
    }
}

// :: DOUBLE, DOUBLE -> radarPixel?
// Locates a CONUS point in a zoom-eight tile and returns its pixel offsets.
internal fun radarPixel(latitude: Double, longitude: Double): RadarPixel? {
    if (latitude !in 23.0..50.0 || longitude !in -126.0..-65.0) return null
    val zoom = 8
    val world = 256 * (1 shl zoom)
    val x = ((longitude + 180) / 360 * world).toInt()
    val y = ((1 - asinh(tan(Math.toRadians(latitude))) / PI) / 2 * world).toInt()
    return RadarPixel("$zoom/${x / 256}/${y / 256}", x % 256, y % 256)
}

// :: STRING -> [instant]
// Extracts UTC scan times from published Mesonet image links.
internal fun archiveFrames(index: String): List<Instant> = frameLink.findAll(index).mapNotNull {
    runCatching { LocalDateTime.parse(it.groupValues[1], frameStamp).toInstant(ZoneOffset.UTC) }.getOrNull()
}.toList()

// :: STRING -> [instant]
// Reads the time dimension in NOAA's WMS capabilities document.
internal fun noaaFrames(xml: String): List<Instant> {
    val builder = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = false
    }.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
    val dimensions = try {
        builder.parse(InputSource(StringReader(xml))).getElementsByTagNameNS("*", "Dimension")
    } catch (e: SAXException) {
        throw IOException("Invalid NOAA radar timeline", e)
    }
    for (i in 0 until dimensions.length) {
        val dimension = dimensions.item(i) as Element
        if (dimension.getAttribute("name") == "time") {
            return dimension.textContent.split(',').mapNotNull { runCatching { Instant.parse(it.trim()) }.getOrNull() }
        }
    }
    return emptyList()
}

// :: [instant], instant, radarSource -> [instant]
// Selects distinct published scans in the hour ending at the latest available scan.
internal fun radarHour(published: List<Instant>, now: Instant, source: RadarSource = RadarSource.Mesonet): List<Instant> {
    val valid = published.filter { it <= now && (source == RadarSource.NOAA || it.epochSecond % 300 == 0L) }.distinct().sorted()
    val latest = valid.lastOrNull() ?: return emptyList()
    return valid.filter { it >= latest.minus(Duration.ofHours(1)) }
}

// Fetches the raw provider response for a timeline or raster request.
private interface RadarArchive {
    /*
     * Instance Methods
     */
    // :: STRING -> SUSPEND(response<responseBody>)
    // Retrieves the resource at a relative archive path or absolute provider URL.
    @GET suspend fun get(@Url path: String): Response<ResponseBody>
}

// Discovers published imagery and samples a ZIP from the same mosaic shown on the map.
internal object RadarTimeline {
    private val api = Retrofit.Builder().baseUrl(iem).client(OkHttpClient.Builder().addInterceptor { chain ->
        chain.proceed(chain.request().newBuilder()
            .header("User-Agent", "RetroWeather95/${BuildConfig.VERSION_NAME} (${BuildConfig.NWS_CONTACT})").build())
    }.build()).build().create(RadarArchive::class.java)

    /*
     * Private Methods
     */
    // :: localDate -> SUSPEND([instant])
    // Reads one UTC archive day, treating a missing directory as an empty day.
    private suspend fun published(day: LocalDate): List<Instant> {
        val result = api.get("archive/data/${day.format(archiveDate)}/GIS/uscomp/?F=0&P=n0q_*.png")
        if (result.code() == 404) { result.errorBody()?.close(); return emptyList() }
        if (!result.isSuccessful) {
            result.errorBody()?.close()
            throw IOException("Radar index returned HTTP ${result.code()}")
        }
        return result.body()?.use { archiveFrames(it.string()) }.orEmpty()
    }

    /*
     * Instance Methods
     */
    // :: instant, radarPixel, radarSource -> SUSPEND(BOOL)
    // Tests the alpha channel at the ZIP pixel in the requested scan.
    suspend fun hasReturn(frame: Instant, pixel: RadarPixel, source: RadarSource): Boolean = withContext(Dispatchers.IO) {
        val response = api.get(radarTileUrl(frame, source, pixel))
        if (!response.isSuccessful) {
            response.errorBody()?.close()
            throw IOException("ZIP radar tile returned HTTP ${response.code()}")
        }
        val bitmap = response.body()?.use { BitmapFactory.decodeStream(it.byteStream()) }
            ?: throw IOException("Invalid ZIP radar tile")
        try {
            if (bitmap.width != 256 || bitmap.height != 256) throw IOException("Unexpected radar tile size")
            bitmap.getPixel(pixel.x, pixel.y) ushr 24 != 0
        } finally {
            bitmap.recycle()
        }
    }

    // :: instant, radarSource -> SUSPEND([instant])
    // Loads the provider timeline, checking the preceding Mesonet day when the hour crosses midnight.
    suspend fun load(now: Instant, source: RadarSource): List<Instant> = withContext(Dispatchers.IO) {
        if (source == RadarSource.NOAA) {
            val result = api.get(capabilities)
            if (!result.isSuccessful) {
                result.errorBody()?.close()
                throw IOException("NOAA radar index returned HTTP ${result.code()}")
            }
            return@withContext radarHour(result.body()?.use { noaaFrames(it.string()) }.orEmpty(), now, source)
        }
        val today = now.atZone(ZoneOffset.UTC).toLocalDate()
        val frames = published(today)
        val latest = frames.filter { it <= now }.maxOrNull()
        val crossMidnight = latest == null || latest.minusSeconds(3600).atZone(ZoneOffset.UTC).toLocalDate() < today
        radarHour(if (crossMidnight) frames + published(today.minusDays(1)) else frames, now)
    }
}
