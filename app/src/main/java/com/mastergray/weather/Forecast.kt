package com.mastergray.weather

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

@Serializable
data class Measurement(val value: Double? = null, val unitCode: String = "") {
    fun fahrenheit(): Double? = when (unitCode.substringAfter(':')) {
        "degC" -> value?.let { it * 1.8 + 32 }
        "degF" -> value
        else -> null
    }

    fun mph(): Double? = when (unitCode.substringAfter(':')) {
        "km_h-1" -> value?.div(1.609344)
        "m_s-1" -> value?.times(2.236936)
        "kn", "kt" -> value?.times(1.150779)
        "mi_h-1" -> value
        else -> null
    }
}

@Serializable
data class ObservationResult(val properties: Observation)

@Serializable
data class Observation(
    val timestamp: String,
    val station: String,
    val temperature: Measurement? = null,
    val windChill: Measurement? = null,
    val heatIndex: Measurement? = null,
    val relativeHumidity: Measurement? = null,
    val windDirection: Measurement? = null,
    val windSpeed: Measurement? = null,
    val textDescription: String = "",
)

@Serializable data class Stations(val features: List<StationFeature>)
@Serializable data class StationFeature(val properties: Station, val geometry: Coordinates? = null)
@Serializable data class Station(val stationIdentifier: String)
@Serializable data class Coordinates(val coordinates: List<Double>)

fun Stations.nearest(latitude: Double, longitude: Double): List<String> {
    fun distance(feature: StationFeature): Double {
        val coords = feature.geometry?.coordinates ?: return Double.POSITIVE_INFINITY
        if (coords.size < 2) return Double.POSITIVE_INFINITY
        val dy = Math.toRadians(coords[1] - latitude)
        val dx = Math.toRadians(coords[0] - longitude)
        return sin(dy / 2).pow(2) +
            cos(Math.toRadians(latitude)) * cos(Math.toRadians(coords[1])) * sin(dx / 2).pow(2)
    }
    return features.sortedBy(::distance).map { it.properties.stationIdentifier }.distinct()
}

@Serializable data class ForecastResult(val properties: Forecast)
@Serializable data class Forecast(val updateTime: String, val periods: List<Period>)

@Serializable
data class Period(
    val name: String = "",
    val startTime: String,
    val endTime: String,
    val isDaytime: Boolean,
    val temperature: Double? = null,
    val temperatureUnit: String = "F",
    val shortForecast: String = "",
    val detailedForecast: String = "",
    val probabilityOfPrecipitation: Measurement? = null,
) {
    fun degreesF(): Double? = when (temperatureUnit) {
        "F" -> temperature
        "C" -> temperature?.let { it * 1.8 + 32 }
        else -> null
    }
}

fun Forecast.visiblePeriods(now: Instant): List<Period> =
    periods.filter { Instant.parse(it.endTime) > now }.ifEmpty { periods }

fun List<Period>.byDay(zone: ZoneId): Map<LocalDate, List<Period>> =
    groupBy { Instant.parse(it.startTime).atZone(zone).toLocalDate() }.entries.take(7).associate { it.toPair() }

fun Double?.degrees(metric: Boolean): String = this?.let {
    if (metric) "${((it - 32) / 1.8).roundToInt()}°C" else "${it.roundToInt()}°F"
} ?: "Unavailable"

fun Observation.wind(metric: Boolean): String {
    val speed = windSpeed?.mph() ?: return "Unavailable"
    if (speed == 0.0) return "Calm"
    val compass = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    val direction = windDirection?.value?.let { compass[Math.floorMod((it / 45).roundToInt(), 8)] }
    val reading = if (metric) "${(speed * 1.609344).roundToInt()} km/h" else "${speed.roundToInt()} mph"
    return listOfNotNull(direction, reading).joinToString(" ")
}

fun localTime(timestamp: String, zone: ZoneId, pattern: String): String =
    DateTimeFormatter.ofPattern(pattern, Locale.US).withZone(zone).format(Instant.parse(timestamp))
