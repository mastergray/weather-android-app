package com.mastergray.weather

import android.appwidget.AppWidgetHostView  // Inflates widget layouts as a launcher would
import android.appwidget.AppWidgetManager  // Reads widget IDs and sizes and sends launcher updates
import android.content.ComponentName  // Identifies the widget provider to Android
import android.graphics.Bitmap  // Holds decoded pixels for sampling or rendering
import android.graphics.Canvas  // Draws views into a bitmap for inspection
import android.graphics.Rect  // Describes pixel bounds for drawing or measurement
import android.os.Build  // Selects widget APIs supported by the device version
import android.view.View  // Provides Android view measurement and visibility APIs
import android.widget.LinearLayout  // Groups child views in the widget host layout
import android.widget.TextView  // Exposes text and layout metrics for widget assertions
import androidx.room.Room  // Builds the app or test database
import kotlinx.coroutines.runBlocking  // Runs suspending calls from a synchronous test
import androidx.test.ext.junit.runners.AndroidJUnit4  // Runs JUnit tests on Android
import androidx.test.platform.app.InstrumentationRegistry  // Accesses the instrumentation environment and arguments
import java.time.Instant  // Represents an absolute observation, issue, or scan time
import java.time.temporal.ChronoUnit  // Selects the unit for time arithmetic
import kotlin.math.roundToInt  // Rounds calculated values to whole numbers
import org.junit.Assert.*  // Checks expected outcomes in tests
import org.junit.Test  // Marks a runnable test case
import org.junit.runner.RunWith  // Selects the test runner

// Checks shared weather data and the layouts inflated by an Android widget host.
@RunWith(AndroidJUnit4::class)
class WeatherWidgetTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val now = Instant.parse("2026-11-23T17:00:00Z")
    private val place = Place("98101", 47.6, -122.33, "98101", locality = "Seattle, WA", timeZone = "America/Los_Angeles")
    private val observation = Observation(now.toString(), "KSEA", Measurement(52.0, "degF"),
        relativeHumidity = Measurement(68.0), windSpeed = Measurement(7.0, "mi_h-1"),
        windDirection = Measurement(270.0), textDescription = "Partly Cloudy")
    private val conditions = listOf("Partly Cloudy", "Sunny", "Rain", "Rain", "Partly Cloudy")
    private val daily = Forecast(now.toString(), (0 until 10).map { i ->
        val start = now.plus(i * 12L, ChronoUnit.HOURS)
        Period(startTime = start.toString(), endTime = start.plus(12, ChronoUnit.HOURS).toString(),
            isDaytime = i % 2 == 0, shortForecast = conditions[i / 2],
            temperature = if (i % 2 == 0) listOf(56.0, 58.0, 54.0, 52.0, 55.0)[i / 2] else 45.0)
    })
    private val hours = Forecast(now.toString(), (-1..5).map { offset ->
        Period(startTime = now.plus(offset.toLong(), ChronoUnit.HOURS).toString(),
            endTime = now.plus(offset + 1L, ChronoUnit.HOURS).toString(), isDaytime = true,
            shortForecast = "Sunny", temperature = 52.0 + offset)
    })
    private val reading = WidgetReading(place, PlaceWeather(observation, hourly = hours, daily = daily), AlertSnapshot(now.toEpochMilli()))
    private val warning = AlertRecord(place.zip, "test-id", "Heavy Rain", "Severe",
        now.toEpochMilli(), now.plus(4, ChronoUnit.HOURS).toEpochMilli(), null, "", null, null, "", "[]")

    /*
     * Instance Methods
     */
    // :: VOID -> UNIT
    // Exercises ZIP fallback, alert persistence, and units against the widget's database reader.
    @Test fun widgetReadsDefaultZipAndSharedCache(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, WeatherDatabase::class.java).build()
        try {
            db.places().append(place)
            val other = place.copy(zip = "68818", locality = "Aurora, NE", name = "68818")
            db.places().append(other)
            db.weather().storeIfSaved(WeatherRecord(place.zip, WeatherKind.CURRENT,
                weatherJson.encodeToString(observation), now.toEpochMilli()))
            db.alerts().replace(place.zip, now.toEpochMilli(), listOf(warning))
            val first = widgetReading(db, place.zip, true, now)
            assertEquals(observation, first.weather.current)
            assertTrue(first.metric)
            assertEquals(warning, first.alerts.active.single())
            db.alerts().markFailed(place.zip, now.toEpochMilli())
            val failed = widgetReading(db, place.zip, true, now)
            assertNotNull(failed.place?.lastAlertFailure)
            assertEquals(warning, failed.alerts.active.single())
            db.alerts().replace(place.zip, now.toEpochMilli(), emptyList())
            val cleared = widgetReading(db, place.zip, false, now)
            assertNull(cleared.place?.lastAlertFailure)
            assertTrue(cleared.alerts.active.isEmpty())
            val second = widgetReading(db, other.zip, false, now)
            assertEquals(other.zip, second.place?.zip)
            assertNull(second.weather.current)
            assertFalse(second.metric)
            db.places().delete(other.zip)
            assertEquals(place.zip, widgetReading(db, other.zip, false, now).place?.zip)
            db.places().delete(place.zip)
            assertNull(widgetReading(db, place.zip, false, now).place)
        } finally { db.close() }
    }

    // :: VOID -> UNIT
    // Renders representative widget sizes and checks their content, visibility, and bounds.
    @Test fun launcherRendersForecastAlertExpiryAndUnavailableStates() {
        val info = AppWidgetManager.getInstance(context).installedProviders.single {
            it.provider == ComponentName(context, WeatherWidget::class.java)
        }
        if (Build.VERSION.SDK_INT >= 31) {
            assertEquals(5, info.targetCellWidth)
            assertEquals(1, info.targetCellHeight)
        }
        instrumentation.runOnMainSync {
            val host = AppWidgetHostView(context)
            host.setAppWidget(1, info)
            host.setPadding(0, 0, 0, 0)
            // :: widgetReading, widgetSize, BOOL -> UNIT
            // Applies the supplied reading to the host and lays it out at the test dimensions.
            fun render(data: WidgetReading, size: WidgetSize = WidgetSize.Row, hourly: Boolean = false) {
                host.updateAppWidget(widgetViews(context, data, now, size, 1, hourly))
                val density = context.resources.displayMetrics.density
                // :: INT -> INT
                // Converts a dp dimension into an exact pixel measure spec for the widget host.
                fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec((dp * density).roundToInt(), View.MeasureSpec.EXACTLY)
                host.measure(exact(if (size == WidgetSize.Wide) 560 else 340), exact(when (size) { WidgetSize.Row -> 48; WidgetSize.RoomyRow -> 68; WidgetSize.Tall -> 175; else -> 160 }))
                host.layout(0, 0, host.measuredWidth, host.measuredHeight)
            }
            // :: INT -> STRING
            // Reads the text actually displayed by a widget child.
            fun label(id: Int) = host.findViewById<TextView>(id).text.toString()
            // :: INT -> BOOL
            // Checks the visibility flag applied by RemoteViews.
            fun shown(id: Int) = host.findViewById<View>(id).visibility == View.VISIBLE
            // :: view -> UNIT
            // Checks child bounds and detects clipped or ellipsized readings.
            fun assertFits(view: View) {
                val bounds = Rect(0, 0, view.width, view.height)
                assertTrue("Widget child has no visible content", !bounds.isEmpty)
                host.offsetDescendantRectToMyCoords(view, bounds)
                assertTrue("Clipped widget child: $bounds", Rect(0, 0, host.width, host.height).contains(bounds))
                if (view is TextView) {
                    assertTrue("Clipped text: ${view.text}, needs ${view.layout.height}px, has ${view.height}px", view.layout.height <= view.height)
                    for (line in 0 until view.lineCount) assertEquals("Truncated text: ${view.text}", 0, view.layout.getEllipsisCount(line))
                }
            }
            // :: STRING -> UNIT
            // Writes a PNG of the host when the instrumentation run requests screenshots.
            fun capture(name: String) {
                if (InstrumentationRegistry.getArguments().getString("capture") != "true") return
                val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
                host.draw(Canvas(bitmap))
                context.cacheDir.resolve("widget-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            render(reading)
            assertEquals("Seattle, WA", label(R.id.widget_place))
            assertEquals("52°F", label(R.id.widget_temp))
            assertTrue(label(R.id.widget_time).contains("9:00 AM"))
            val days = host.findViewById<LinearLayout>(R.id.widget_days)
            assertEquals(3, days.childCount)
            assertTrue((0 until 3).all { days.getChildAt(it).width > 0 })
            assertFalse(shown(R.id.widget_alert))
            assertFits(host.findViewById(R.id.widget_temp))
            assertFits(host.findViewById(R.id.widget_time))
            for (index in 0 until days.childCount) {
                val day = days.getChildAt(index)
                assertFits(day.findViewById(R.id.widget_weekday))
                assertFits(day.findViewById(R.id.widget_day_icon))
                assertFits(day.findViewById(R.id.widget_range))
            }
            val currentIcon = host.findViewById<android.widget.ImageView>(R.id.widget_icon)
            assertTrue(shown(R.id.widget_icon))
            assertFits(currentIcon)
            assertNotNull(currentIcon.drawable)
            val iconSlotWidth = currentIcon.width
            assertTrue(iconSlotWidth >= 26 * context.resources.displayMetrics.density)
            assertEquals(observation.textDescription, currentIcon.contentDescription)
            assertTrue(host.findViewById<TextView>(R.id.widget_temp).textSize > host.findViewById<TextView>(R.id.widget_place).textSize)
            capture("forecast")
            assertEquals("Hourly forecast", label(R.id.widget_mode))
            val panel = host.findViewById<View>(R.id.widget_window)
            assertTrue(panel.left > 0)
            assertEquals(panel.left, panel.top)
            assertEquals(panel.left, host.width - panel.right)
            assertEquals(panel.top, host.height - panel.bottom)
            val mode = host.findViewById<View>(R.id.widget_mode)
            val refresh = host.findViewById<View>(R.id.widget_refresh)
            val title = host.findViewById<View>(R.id.widget_title)
            val footer = mode.parent as LinearLayout
            assertEquals(panel.width - panel.paddingLeft - panel.paddingRight, title.width)
            assertEquals(panel.paddingTop, title.top)
            assertEquals(panel.height - panel.paddingBottom, footer.bottom)
            assertEquals(refresh.right, mode.left)
            assertTrue(kotlin.math.abs(mode.width - refresh.width) <= 1)
            assertEquals(title.width, mode.width + refresh.width)
            assertFits(mode)
            assertFits(host.findViewById(R.id.widget_refresh_label))
            val border = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
            host.draw(Canvas(border))
            assertEquals(0, android.graphics.Color.alpha(border.getPixel(0, 0)))
            assertEquals(0xff000080.toInt(), border.getPixel(panel.left + title.width / 2, panel.top + title.top + 1))
            border.recycle()
            assertTrue(refresh.isClickable)
            render(reading, hourly = true)
            assertEquals("Weekly forecast", label(R.id.widget_mode))
            assertTrue(host.findViewById<View>(R.id.widget_mode).isClickable)
            assertFits(host.findViewById(R.id.widget_mode))
            assertEquals(3, days.childCount)
            assertEquals("9 AM", days.getChildAt(0).findViewById<TextView>(R.id.widget_weekday).text)
            assertEquals("52°", days.getChildAt(0).findViewById<TextView>(R.id.widget_range).text)
            assertEquals("11 AM", days.getChildAt(2).findViewById<TextView>(R.id.widget_weekday).text)
            for (index in 0 until days.childCount) {
                val cell = days.getChildAt(index)
                for (id in listOf(R.id.widget_weekday, R.id.widget_day_icon, R.id.widget_range)) {
                    val child = cell.findViewById<View>(id)
                    assertFits(child)
                    val bounds = Rect(0, 0, child.width, child.height)
                    (cell as LinearLayout).offsetDescendantRectToMyCoords(child, bounds)
                    assertTrue("Hourly content extends outside cell: $bounds", Rect(0, 0, cell.width, cell.height).contains(bounds))
                }
            }
            capture("hourly")
            render(reading.copy(weather = reading.weather.copy(hourly = null)), hourly = true)
            assertEquals("Hourly forecast unavailable", label(R.id.widget_note))
            render(reading, WidgetSize.Wide, hourly = true)
            assertFalse(shown(R.id.widget_low))
            assertEquals("52°", label(R.id.widget_high))
            val active = reading.copy(alerts = reading.alerts.copy(active = listOf(warning)))
            render(active)
            assertTrue(shown(R.id.widget_alert))
            assertTrue(label(R.id.widget_alert_text).contains("Heavy Rain"))
            assertTrue(label(R.id.widget_alert_text).contains("Until"))
            assertTrue(host.findViewById<View>(R.id.widget_alert).isClickable)
            assertTrue(shown(R.id.widget_icon))
            assertFits(host.findViewById(R.id.widget_alert_text))
            assertFits(host.findViewById(R.id.widget_time))
            capture("alert")
            render(reading, WidgetSize.RoomyRow)
            assertEquals(3, host.findViewById<LinearLayout>(R.id.widget_days).childCount)
            capture("roomy")
            render(reading.copy(weather = reading.weather.copy(current = null)))
            assertFalse(shown(R.id.widget_icon))
            assertEquals(iconSlotWidth, host.findViewById<View>(R.id.widget_icon).width)
            render(active, WidgetSize.Tall)
            assertEquals(5, host.findViewById<LinearLayout>(R.id.widget_days).childCount)
            assertTrue(shown(R.id.widget_compact_stats))
            render(active, WidgetSize.Wide)
            assertTrue(shown(R.id.widget_stats))
            for (id in listOf(R.id.widget_time, R.id.widget_condition, R.id.widget_low, R.id.widget_high)) {
                assertFits(host.findViewById(id))
            }
            capture("wide-alert")
            render(active.copy(place = place.copy(lastAlertFailure = now.toEpochMilli()), metric = true))
            assertTrue(label(R.id.widget_alert_text).contains("unknown"))
            assertEquals("11°C", label(R.id.widget_temp))
            render(reading.copy(alerts = reading.alerts.copy(active = listOf(warning.copy(endsAt = now.toEpochMilli())))))
            assertFalse(shown(R.id.widget_alert))
            render(reading.copy(place = place.copy(zip = "68818", locality = "Aurora, NE", name = "68818")))
            assertEquals("Aurora, NE", label(R.id.widget_place))
            render(WidgetReading(null))
            assertTrue(shown(R.id.widget_empty))
            assertFalse(shown(R.id.widget_body))
            assertFalse(shown(R.id.widget_alert))
        }
    }
}
