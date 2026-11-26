package com.mastergray.weather

import android.graphics.BitmapFactory
import java.io.IOException
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import okhttp3.OkHttpClient
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Url
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.tan

private val archiveDate = DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.US)
private val frameStamp = DateTimeFormatter.ofPattern("yyyyMMddHHmm", Locale.US)
private val frameLink = Regex("""href="n0q_([0-9]{12})\.png"""")
private const val iem = "https://mesonet.agron.iastate.edu/"

enum class RadarSource(val label: String) { Mesonet("Iowa State Mesonet"), NOAA("NOAA") }

private const val noaa = "https://opengeo.ncep.noaa.gov/geoserver/conus/conus_bref_qcd/ows"
private const val capabilities = "$noaa?service=WMS&version=1.3.0&request=GetCapabilities"

internal fun radarTileUrl(time: Instant, source: RadarSource = RadarSource.Mesonet, pixel: RadarPixel? = null): String {
    if (source == RadarSource.NOAA) {
        val bounds = pixel?.mercatorBounds() ?: "{bbox-epsg-3857}"
        return "$noaa?service=WMS&version=1.3.0&request=GetMap&layers=conus_bref_qcd&styles=" +
            "&format=image/png&transparent=true&crs=EPSG:3857&width=256&height=256&time=$time&bbox=$bounds"
    }
    val stamp = frameStamp.withZone(ZoneOffset.UTC).format(time)
    return "${iem}c/tile.py/1.0.0/ridge::USCOMP-N0Q-$stamp/${pixel?.tile ?: "{z}/{x}/{y}"}.png"
}

// Sample the same XYZ mosaic as the overlay, at the saved ZIP's representative point.
internal data class RadarPixel(val tile: String, val x: Int, val y: Int) {
    fun mercatorBounds(): String {
        val (zoom, col, row) = tile.split('/').map(String::toInt)
        val limit = PI * 6378137
        val span = 2 * limit / (1 shl zoom)
        return "${col * span - limit},${limit - (row + 1) * span},${(col + 1) * span - limit},${limit - row * span}"
    }
}

internal fun radarPixel(latitude: Double, longitude: Double): RadarPixel? {
    if (latitude !in 23.0..50.0 || longitude !in -126.0..-65.0) return null
    val zoom = 8
    val world = 256 * (1 shl zoom)
    val x = ((longitude + 180) / 360 * world).toInt()
    val y = ((1 - asinh(tan(Math.toRadians(latitude))) / PI) / 2 * world).toInt()
    return RadarPixel("$zoom/${x / 256}/${y / 256}", x % 256, y % 256)
}

internal fun archiveFrames(index: String): List<Instant> = frameLink.findAll(index).mapNotNull {
    runCatching { LocalDateTime.parse(it.groupValues[1], frameStamp).toInstant(ZoneOffset.UTC) }.getOrNull()
}.toList()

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

internal fun radarHour(published: List<Instant>, now: Instant, source: RadarSource = RadarSource.Mesonet): List<Instant> {
    val valid = published.filter { it <= now && (source == RadarSource.NOAA || it.epochSecond % 300 == 0L) }.distinct().sorted()
    val latest = valid.lastOrNull() ?: return emptyList()
    return valid.filter { it >= latest.minus(Duration.ofHours(1)) }
}

private interface RadarArchive {
    @GET suspend fun get(@Url path: String): Response<ResponseBody>
}

internal object RadarTimeline {
    private val api = Retrofit.Builder().baseUrl(iem).client(OkHttpClient.Builder().addInterceptor { chain ->
        chain.proceed(chain.request().newBuilder()
            .header("User-Agent", "RetroWeather95/${BuildConfig.VERSION_NAME} (${BuildConfig.NWS_CONTACT})").build())
    }.build()).build().create(RadarArchive::class.java)

    private suspend fun published(day: LocalDate): List<Instant> {
        val result = api.get("archive/data/${day.format(archiveDate)}/GIS/uscomp/?F=0&P=n0q_*.png")
        if (result.code() == 404) { result.errorBody()?.close(); return emptyList() }
        if (!result.isSuccessful) {
            result.errorBody()?.close()
            throw IOException("Radar index returned HTTP ${result.code()}")
        }
        return result.body()?.use { archiveFrames(it.string()) }.orEmpty()
    }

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
