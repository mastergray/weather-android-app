package com.mastergray.weather

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path

@Serializable
data class PointResult(val properties: ForecastPoint)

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

@Serializable
data class RelativeLocation(val properties: Locality? = null)

@Serializable
data class Locality(val city: String? = null, val state: String? = null) {
    fun label(): String? = listOfNotNull(city, state).map(String::trim)
        .filter(String::isNotEmpty).joinToString(", ").ifEmpty { null }
}

interface Nws {
    @GET("points/{coordinates}")
    suspend fun point(@Path("coordinates") coordinates: String): PointResult

    companion object {
        val api: Nws by lazy {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header("User-Agent", "PersonalWeather/0.1 (${BuildConfig.NWS_CONTACT})")
                    .header("Accept", "application/geo+json").build()
                chain.proceed(request)
            }.build()
            Retrofit.Builder().baseUrl("https://api.weather.gov/").client(client)
                .addConverterFactory(Json { ignoreUnknownKeys = true }
                    .asConverterFactory("application/geo+json".toMediaType()))
                .build().create(Nws::class.java)
        }
    }
}
