package com.mastergray.weather

import kotlinx.serialization.Serializable  // Generates serializers for weather response models
import java.time.Instant  // Represents an absolute observation, issue, or scan time
import java.time.LocalDate  // Identifies a forecast day in local time
import java.time.ZoneId  // Applies the saved place's time zone
import java.time.format.DateTimeFormatter  // Parses or displays provider timestamps
import java.util.Locale  // Fixes locale-sensitive formatting or matching
import kotlin.math.*  // Supplies coordinate and weather calculations

// CONSTRUCTOR :: DOUBLE?, STRING -> measurement
// Pairs a nullable observation value with its NWS unit code.
@Serializable
data class Measurement(val value: Double? = null, val unitCode: String = "") {
    /*
     * Instance Methods
     */
    // :: VOID -> DOUBLE?
    // Converts supported temperature readings to Fahrenheit.
    fun fahrenheit(): Double? = when (unitCode.substringAfter(':')) {
        "degC" -> value?.let { it * 1.8 + 32 }
        "degF" -> value
        else -> null
    }

    // :: VOID -> DOUBLE?
    // Converts supported wind-speed readings to miles per hour.
    fun mph(): Double? = when (unitCode.substringAfter(':')) {
        "km_h-1" -> value?.div(1.609344)
        "m_s-1" -> value?.times(2.236936)
        "kn", "kt" -> value?.times(1.150779)
        "mi_h-1" -> value
        else -> null
    }
}

// CONSTRUCTOR :: observation -> observationResult
// Unwraps observation properties from the NWS station response.
@Serializable
data class ObservationResult(val properties: Observation)

// CONSTRUCTOR :: STRING, STRING, measurement?, measurement?, measurement?, measurement?, measurement?, measurement?, STRING -> observation
// Holds station conditions and their observation timestamp independently of fetch time.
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

// CONSTRUCTOR :: [stationFeature] -> stations
// Holds the candidate observation stations for a forecast point.
@Serializable data class Stations(val features: List<StationFeature>)
// CONSTRUCTOR :: station, coordinates? -> stationFeature
// Associates a station identifier with its optional GeoJSON geometry.
@Serializable data class StationFeature(val properties: Station, val geometry: Coordinates? = null)
// CONSTRUCTOR :: STRING -> station
// Identifies the NWS station used to request an observation.
@Serializable data class Station(val stationIdentifier: String)
// CONSTRUCTOR :: [DOUBLE] -> coordinates
// Stores GeoJSON ordinates in longitude, latitude order.
@Serializable data class Coordinates(val coordinates: List<Double>)

// :: stations.(DOUBLE, DOUBLE) -> [STRING]
// Returns distinct station IDs ordered by distance from the saved ZIP.
fun Stations.nearest(latitude: Double, longitude: Double): List<String> {
    // :: stationFeature -> DOUBLE
    // Computes a haversine ordering key, sorting stations without coordinates last.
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

// CONSTRUCTOR :: forecast -> forecastResult
// Wraps the forecast properties returned for a grid endpoint.
@Serializable data class ForecastResult(val properties: Forecast)
// CONSTRUCTOR :: STRING, [period] -> forecast
// Pairs the NWS forecast update time with its published periods.
@Serializable data class Forecast(val updateTime: String, val periods: List<Period>)

// CONSTRUCTOR :: STRING, STRING, STRING, BOOL, DOUBLE?, STRING, STRING, STRING, measurement? -> period
// Represents an hourly or day/night interval and its available predictions.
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
    /*
     * Instance Methods
     */
    // :: VOID -> DOUBLE?
    // Normalizes a forecast temperature to Fahrenheit before formatting.
    fun degreesF(): Double? = when (temperatureUnit) {
        "F" -> temperature
        "C" -> temperature?.let { it * 1.8 + 32 }
        else -> null
    }
}

// :: forecast.(instant) -> [period]
// Returns unexpired periods, falling back to the full forecast when every period has ended.
fun Forecast.visiblePeriods(now: Instant): List<Period> =
    periods.filter { Instant.parse(it.endTime) > now }.ifEmpty { periods }

// :: [period].(zoneId) -> ARRAY<localDate, [period]>
// Groups periods by local start date and keeps the first seven days.
fun List<Period>.byDay(zone: ZoneId): Map<LocalDate, List<Period>> =
    groupBy { Instant.parse(it.startTime).atZone(zone).toLocalDate() }.entries.take(7).associate { it.toPair() }

// :: forecast.(instant, zoneId) -> ARRAY<localDate, [period]>
// Groups the remaining daily periods into today and the next seven local dates.
internal fun Forecast.dailyOutlook(now: Instant, zone: ZoneId): Map<LocalDate, List<Period>> {
    val lastDay = now.atZone(zone).toLocalDate().plusDays(7)
    return periods.filter { Instant.parse(it.endTime) > now }.groupBy { period ->
        // An overnight period already in progress belongs in Today until it ends.
        maxOf(Instant.parse(period.startTime), now).atZone(zone).toLocalDate()
    }.filterKeys { it <= lastDay }
}

// :: DOUBLE?.(BOOL) -> STRING
// Formats a temperature in the selected units or shows a dash for a missing value.
fun Double?.degrees(metric: Boolean): String = this?.let {
    if (metric) "${((it - 32) / 1.8).roundToInt()}°C" else "${it.roundToInt()}°F"
} ?: "Unavailable"

// :: observation.(BOOL) -> STRING
// Formats observed wind speed and available compass direction in the selected units.
fun Observation.wind(metric: Boolean): String {
    val speed = windSpeed?.mph() ?: return "Unavailable"
    if (speed == 0.0) return "Calm"
    val compass = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    val direction = windDirection?.value?.let { compass[Math.floorMod((it / 45).roundToInt(), 8)] }
    val reading = if (metric) "${(speed * 1.609344).roundToInt()} km/h" else "${speed.roundToInt()} mph"
    return listOfNotNull(direction, reading).joinToString(" ")
}

// :: STRING, zoneId, STRING -> STRING
// Formats a provider timestamp for display in the supplied zone.
fun localTime(timestamp: String, zone: ZoneId, pattern: String): String =
    DateTimeFormatter.ofPattern(pattern, Locale.US).withZone(zone).format(Instant.parse(timestamp))
