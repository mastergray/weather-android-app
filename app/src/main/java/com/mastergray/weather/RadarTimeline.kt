package com.mastergray.weather

import java.io.IOException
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

private val archiveDate = DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.US)
private val frameStamp = DateTimeFormatter.ofPattern("yyyyMMddHHmm", Locale.US)
private val frameLink = Regex("""href="n0q_([0-9]{12})\.png"""")
private const val iem = "https://mesonet.agron.iastate.edu/"

internal fun radarTileUrl(time: Instant): String {
    val stamp = frameStamp.withZone(ZoneOffset.UTC).format(time)
    return "${iem}c/tile.py/1.0.0/ridge::USCOMP-N0Q-$stamp/{z}/{x}/{y}.png"
}

internal fun archiveFrames(index: String): List<Instant> = frameLink.findAll(index).mapNotNull {
    runCatching { LocalDateTime.parse(it.groupValues[1], frameStamp).toInstant(ZoneOffset.UTC) }.getOrNull()
}.toList()

internal fun radarHour(published: List<Instant>, now: Instant): List<Instant> {
    val valid = published.filter { it <= now && it.epochSecond % 300 == 0L }.distinct().sorted()
    val latest = valid.lastOrNull() ?: return emptyList()
    return valid.filter { it >= latest.minus(Duration.ofHours(1)) }
}

private interface RadarArchive {
    @GET suspend fun index(@Url path: String): Response<ResponseBody>
}

internal object RadarTimeline {
    private val api = Retrofit.Builder().baseUrl(iem).build().create(RadarArchive::class.java)

    private suspend fun published(day: LocalDate): List<Instant> {
        val result = api.index("archive/data/${day.format(archiveDate)}/GIS/uscomp/?F=0&P=n0q_*.png")
        if (result.code() == 404) { result.errorBody()?.close(); return emptyList() }
        if (!result.isSuccessful) {
            result.errorBody()?.close()
            throw IOException("Radar index returned HTTP ${result.code()}")
        }
        return result.body()?.use { archiveFrames(it.string()) }.orEmpty()
    }

    suspend fun load(now: Instant): List<Instant> = withContext(Dispatchers.IO) {
        val today = now.atZone(ZoneOffset.UTC).toLocalDate()
        val frames = published(today)
        val latest = frames.filter { it <= now }.maxOrNull()
        val crossMidnight = latest == null || latest.minusSeconds(3600).atZone(ZoneOffset.UTC).toLocalDate() < today
        radarHour(if (crossMidnight) frames + published(today.minusDays(1)) else frames, now)
    }
}
