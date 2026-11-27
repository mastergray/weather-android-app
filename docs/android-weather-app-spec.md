# RetroWeather '95

Version 1 · Draft for discussion · November 25, 2026

Based on Joe’s November 22 product brief.

## Purpose

On one or two personal Android phones, answer three questions for a saved US ZIP code. What is the weather now? What is coming over the next week? Has the National Weather Service (NWS) issued an alert for this place?

The app costs $0 to run. Each phone stores its own places and settings and contacts the data providers directly. Setup requires no account, API key, backend, or Play Store listing. Display temperatures in °F, wind in mph, and precipitation in inches by default.

## Places and navigation

On first launch, offer **Add a place** and prompt for a five-digit US ZIP code. Look up the ZIP’s representative point in the bundled US Census ZIP Code Tabulation Area (ZCTA) file. After a successful **Lookup**, show the result and offer **Add** or **Cancel**. Cancel clears the input and keeps the dialog open. Add saves the ZIP as text in Room, preserving leading zeros, along with its coordinates. The saved region is available on subsequent launches, even offline. If the ZIP has no entry, explain that coverage is unavailable and allow another entry. [Census Gazetteer files](https://www.census.gov/geographies/reference-files/time-series/geo/gazetteer-files.html)

Manually entered ZIP codes are the only source of location. Forecasts, radar, and alerts use the saved coordinates for each region. The app uses no GPS and requests no Android location permissions.

Today and Saved places show the nearby city and state returned by NWS for the ZIP’s representative point. Cache this label for offline use and keep any user-assigned place name.

In **Locations…**, add or delete a ZIP, reorder the list, or highlight a saved ZIP and tap **Set default**. The current default shows a recessed indicator with a yellow star. Close Locations using the title-bar × or Back. Launch on the default place’s Today tab. If it is deleted, open the first remaining place in the saved order. Deleting the last place returns to **Add a place**. The location dropdown switches the displayed ZIP and keeps the selected tab. Adding a second ZIP or changing the default keeps the current place on screen. Show a red button beside the selected place when it has active alerts. Its count opens Alerts for that ZIP. Horizontal gestures within forecast strips scroll the forecast, and gestures on the radar map move the map.

| Tab | What the user sees and can do |
| --- | --- |
| Today | Show the place name, current temperature, feels-like temperature, sky conditions, wind, humidity, and the observation time. Below Current Conditions, show the remaining NWS periods for today in the saved location’s time zone, including any overnight period still in progress. Show a red or orange banner for active alerts that opens Alerts. A horizontal strip shows the next 12 hours. |
| Forecast | Show the next 48 hours and up to seven published days starting tomorrow, with daytime highs, nighttime lows, and precipitation chances. Tapping a day reveals the full NWS text for its available day and night periods. |
| Radar | Open a map centered on the selected place. Show the latest available frame, its valid time, a reflectivity legend, and attribution. Support pinch to zoom, recenter, and play/pause and scrubbing across published scans in the past hour. Scrubbing pauses playback at the selected scan. Label gaps or unavailable coverage so a missing image cannot be mistaken for clear skies. |
| Alerts | Show active alerts covering the place’s representative point, most severe first. A single alert opens expanded. Multiple alerts start collapsed. Each entry has a red accordion header with white text and gives the event, issue and expiry times, full text, and any NWS instructions. Show the last successful check time, including when the result contains zero alerts. |

The **Options…** dialog saves app-wide radar source and unit selections immediately. **Add widget…** is the third menu item and opens home-screen widget setup. Notification settings control alerts per place and the background check interval. Times on the weather screens use the selected place’s time zone. Missing measurements display as unavailable. A value of zero remains a valid reading.

## Visual design

Use one fixed Windows 95 theme across the app and home-screen widget. Use a teal desktop around a beveled silver window with a navy RetroWeather '95 title bar. Lock the app to portrait. Below the menu bar, show the saved place picker, current weather icon and temperature, high and low, humidity, and wind. Bold the four measurement labels and use regular weight for their values. Put the four tabs above the content panel. Forecast uses horizontally scrollable day and hour cells with pixel weather icons. A tap opens the period details. Use matching Windows-style dialogs to add and manage saved ZIPs. Give buttons square corners and beveled edges that appear pressed when tapped. Carry the title bar and temperature treatment into the widget so the place and reading are recognizable at a glance.

Keep forecast descriptions and alert instructions in a readable, scalable system font. Pair alert colors with the event name on screen and a labeled badge on the widget. Preserve Android touch target sizes even when the visible controls look compact.

## Home-screen widget

The widget defaults to five columns and one row, with active alerts in the title bar. A taller placement uses a separate alert strip. The widget shows the default saved place’s name, latest observed temperature in the selected units, and observation time. Inset the square silver weather panel equally on all sides with a matching grey margin. Span the top with a navy title bar. In the one-row layout, give the observed condition icon a dedicated slot beside the current temperature, with the saved place name in navy. Show three daily or hourly periods beside it. Taller layouts show five periods. Switching uses the cache and saves the selection per widget. Two equal-width bottom buttons refresh the weather and switch forecast modes. The red alert strip names the event, gives its end time, and opens Alerts for the same ZIP. Wider widgets with an alert also show the local high, low, humidity, and wind. Show an alert badge while an active alert covers that ZIP, even if phone notifications for the place are off. Changing the default place switches the widget to that ZIP. If there are no saved places, the widget offers **Add a place**.

While the widget is installed, include its place in scheduled alert checks and refresh its conditions when the 30-minute weather cache expires and a network connection is available. Use the same stored results as Today. On a failed check, keep the observation time visible and mark alert status as unknown.

## Weather data and offline behavior

| Need | Source and retrieval |
| --- | --- |
| Forecast and station discovery | Resolve the ZIP point with `GET /points/{lat},{lon}` at `api.weather.gov`. Cache the returned forecast and hourly URLs, observation-stations URL, grid, zones, and time zone. Resolve again if the cached mapping stops working. |
| Current conditions | Follow the observation-stations URL, select the closest reporting station, and request `/stations/{id}/observations/latest`. Use the observation timestamp for Today and the supplied heat index or wind chill when applicable. |
| Hourly and seven-day forecasts | Follow the forecast URLs from the point response. Preserve period start/end times, precipitation probabilities, and NWS wording. |
| Active alerts | Request `/alerts/active?point={lat},{lon}` as GeoJSON. Both the screens and the background worker use this point query. |
| Base map | Use OpenFreeMap’s public vector tiles in MapLibre for streets and place labels beneath the radar. Keep the map’s attribution control accessible so users can see the OpenMapTiles and OpenStreetMap credits. [OpenFreeMap attribution](https://openfreemap.org/#attribution) |
| Radar | Overlay Iowa Environmental Mesonet NEXRAD reflectivity tiles on the base map. IEM documents the latest mosaic as `ridge::USCOMP-N0Q-0` and archived frames as `ridge::USCOMP-N0Q-YYYYMMDDHHMI` using UTC. Use Mesonet by default. Users can also select NOAA’s contiguous-US, quality-controlled base reflectivity mosaic in **Options**. Fetch the scan times advertised by the layer and use the same timestamp for the map and ZIP marker reading. [NOAA radar services](https://opengeo.ncep.noaa.gov/geoserver/www/index.html) |

Identify the app by name and version in the `User-Agent` on every NWS request. Append a public contact only when the builder sets `weatherContact`. Use the point and station metadata to discover endpoints. [NWS API](https://www.weather.gov/documentation/services-web-api) · [IEM tile services](https://mesonet.agron.iastate.edu/ogc/)

Show cached conditions and forecasts as soon as a place opens. Refresh each missing or more-than-30-minute-old weather record. Pull to refresh requests fresh data immediately. A failed request preserves the last good result and its timestamp. On a first visit with no cached data, show which data could not load and offer retry. Opening a tab also refreshes alerts for the selected ZIP, including for places with notifications disabled. If that check fails, label any saved result with the last successful check and indicate that current alert status is unknown.

## Alert delivery

1. When notifications are first enabled, request the Android 13+ notification permission if needed. A denial leaves in-app alerts available. Settings explains how to enable notifications later and where to review battery optimization if checks are delayed.
2. Schedule one network-constrained periodic WorkManager job. The default and minimum interval is 15 minutes. Check each enabled place independently. Android scheduling, battery restrictions, and connectivity can delay delivery beyond one interval. Explain this in alert settings and identify Wireless Emergency Alerts as the phone’s separate emergency notification service. [WorkManager scheduling](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work)
3. Store alert identity separately from notification delivery state. Reading the Alerts tab must never consume a pending notification. A newly discovered alert for an enabled place posts once. Repeated checks and app restarts reuse the same notification identity. Use NWS message references to match updates and cancellations. Two warnings with the same event name may be separate incidents.
4. Update an existing notification in place when a referenced alert is revised. Remove expired or cancelled alerts from the active list and dismiss their notifications. A failed check cannot clear the active list. Tapping a notification opens Alerts for its saved place.

| Android notification channel | Default behavior |
| --- | --- |
| Warnings | High importance with sound and lock-screen display, subject to device settings |
| Watches | Default importance |
| Advisories and statements | Low importance, silent |

## Android implementation

Use Kotlin, a single activity, Jetpack Compose, Material 3, and screen ViewModels. Support Android 8.0 (API 26) and later. Use Retrofit or Ktor with kotlinx.serialization for NWS data, MapLibre Android for the map, Room for persisted weather, and DataStore for settings. Install from Android Studio over USB debugging with ADB.

The screens observe saved data through repositories. The foreground refresh and WorkManager job share the NWS repository so a successful background fetch is visible the next time the phone opens the app. The ZIP lookup reads local data. The map loads tiles directly from its providers.

| Storage | Data and lifetime |
| --- | --- |
| Room `location` | Stable ID, ZIP, display name, coordinates, sort order, notification preference, and cached NWS discovery metadata including selected station. Track the last successful alert check even for an empty result. |
| Room `forecast_cache` | One row per place and kind (current, hourly, or daily), containing the response and fetch time. Keep observation and forecast valid times inside the payload. |
| Room `alert_seen` | Persist alert ID, place ID, NWS references, event, severity, issue/expiry, text, instructions, and notification identity/state. Keep the current version available offline. Retire ended alerts and their delivery records once they can no longer recur in an active response. |
| Bundled `zcta` lookup | Read-only ZIP, latitude, and longitude from a dated Census Gazetteer release. |
| DataStore | Display units, default place ID, and alert check interval. |

Deleting a place removes its forecast and alert records and dismisses its notifications. Reordering a place preserves its records and notification preferences.

## Build milestones and acceptance

Each milestone ends with a check on a USB-installed build.

| Milestone | Acceptance check |
| --- | --- |
| 1. Places | With device location off and the phone offline, enter two supported ZIPs, including one with a leading zero. Reorder them, choose the second as default, then close and reopen the app. Verify both ZIPs persist exactly as entered, the default opens, and no location permission prompt appears. Reconnect and verify the selected ZIP’s grid and zones resolve. |
| 2. Conditions and forecasts | Compare Today’s 12-hour strip with Forecast’s first 12 hours. Expand a day for its written forecast. Refresh, switch to airplane mode, and reopen the app. The saved weather and its original timestamps remain visible. |
| 3. Radar | Center on each place, zoom, recenter, then play and pause the hour loop. Verify that streets and place labels remain readable, map credits are accessible, timestamps track the displayed frames, and a missing frame is identified. |
| 4. In-app alerts | Using a known alert response, verify banner, severity order, full text, and expiry for the matching place. A successful empty response clears the banner. A network failure shows the last check time and the refresh failure. |
| 5. Notifications | Run the worker repeatedly against a new warning, a repeat, an update, and a cancellation. Verify one initial notification per affected enabled place, an in-place update, and dismissal. Check channel, tap destination, and the permission-denied path. |
| 6. Home-screen widget | Add the widget and compare its place, temperature, units, and observation time with Today. With notifications off, verify a new alert shows the badge and a successful empty alert check clears it. Change the default ZIP and verify the widget switches places. |
