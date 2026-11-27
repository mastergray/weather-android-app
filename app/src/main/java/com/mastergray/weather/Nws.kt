package com.mastergray.weather

import kotlinx.serialization.Serializable  // Generates serializers for weather response models
import kotlinx.serialization.json.Json  // Encodes or decodes serialized weather data
import okhttp3.MediaType.Companion.toMediaType  // Declares the media type handled by the converter
import okhttp3.OkHttpClient  // Configures the HTTP transport
import retrofit2.Retrofit  // Creates a typed client for service requests
import retrofit2.converter.kotlinx.serialization.asConverterFactory  // Adapts Kotlin serialization to the HTTP client
import retrofit2.http.GET  // Declares an HTTP GET endpoint
import retrofit2.http.Url  // Follows an endpoint supplied at request time
import retrofit2.http.Path  // Substitutes a parameter into the endpoint path

// CONSTRUCTOR :: forecastPoint -> pointResult
// Unwraps forecast discovery metadata for a latitude and longitude.
@Serializable
data class PointResult(val properties: ForecastPoint)

// CONSTRUCTOR :: STRING, INT, INT, STRING, STRING, STRING, STRING?, STRING?, STRING?, relativeLocation? -> forecastPoint
// Carries the NWS grid, zones, and endpoint URLs resolved for a point.
@Serializable
data class ForecastPoint(
    val gridId: String,
    val gridX: Int,
    val gridY: Int,
    val forecast: String,
    val forecastHourly: String,
    val observationStations: String,
    val forecastZone: String? = null,
    val county: String? = null,
    val timeZone: String? = null,
    val relativeLocation: RelativeLocation? = null,
)

// CONSTRUCTOR :: locality? -> relativeLocation
// Wraps the optional locality supplied by NWS.
@Serializable
data class RelativeLocation(val properties: Locality? = null)

// CONSTRUCTOR :: STRING?, STRING? -> locality
// Stores the city and state used to label a ZIP.
@Serializable
data class Locality(val city: String? = null, val state: String? = null) {
    /*
     * Instance Methods
     */
    // :: VOID -> STRING?
    // Joins the available nonblank city and state components for display.
    fun label(): String? = listOfNotNull(city, state).map(String::trim)
        .filter(String::isNotEmpty).joinToString(", ").ifEmpty { null }
}

internal val weatherJson = Json { ignoreUnknownKeys = true }

// Defines forecast discovery, station, and alert requests for the NWS service.
interface Nws : AlertFeed {
    /*
     * Instance Methods
     */
    // :: STRING -> SUSPEND(forecastResult)
    // Follows a discovered daily or hourly forecast URL.
    @GET
    suspend fun forecast(@Url url: String): ForecastResult

    // :: STRING -> SUSPEND(stations)
    // Follows the observation-stations URL for the forecast grid.
    @GET
    suspend fun stations(@Url url: String): Stations

    // :: STRING -> SUSPEND(response<observationResult>)
    // Fetches the latest reading and exposes the HTTP status for station fallback.
    @GET("stations/{id}/observations/latest")
    suspend fun observation(@Path("id") station: String): retrofit2.Response<ObservationResult>

    // :: STRING -> SUSPEND(pointResult)
    // Resolves saved coordinates to forecast endpoints and local metadata.
    @GET("points/{coordinates}")
    suspend fun point(@Path("coordinates") coordinates: String): PointResult

    companion object {
        val api: Nws by lazy {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header("User-Agent", "RetroWeather95/${BuildConfig.VERSION_NAME} (${BuildConfig.NWS_CONTACT})")
                    .header("Accept", "application/geo+json").build()
                chain.proceed(request)
            }.build()
            Retrofit.Builder().baseUrl("https://api.weather.gov/").client(client)
                .addConverterFactory(weatherJson.asConverterFactory("application/geo+json".toMediaType()))
                .build().create(Nws::class.java)
        }
    }
}
