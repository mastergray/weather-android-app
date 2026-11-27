# A Basic Weather App For Android

Enter a US ZIP code and tap **Lookup**. After a match, **Add** saves it on the phone and **Cancel** clears the field for another lookup. **Today** shows the latest nearby observation, the remaining forecast for the saved ZIP’s local day, and a 12-hour outlook. **Forecast** shows up to 48 hours of hourly forecasts and up to seven daily forecasts starting tomorrow, as available from the National Weather Service. Swipe the daily and hourly strips or use their left and right arrows to move one period at a time. Tap a day for the full forecast or an hour for rain chances. **Radar** centers an OpenFreeMap street map on the saved ZIP and plays the past hour of published radar scans for the contiguous US. Choose **Iowa State Mesonet** (default) or **NOAA** under **Options → Radar source**. The red count beside the location dropdown opens active NWS alerts for that ZIP from any tab. **Today** also shows an alert banner. Tap the banner or open **Alerts** for issue and expiry times, full text, and instructions. Use the location dropdown to switch ZIPs. Under **Locations…**, highlight a ZIP and tap **Set default** to choose the startup and widget location. The **Options…** dialog also controls weather units for all locations. Changes apply immediately.

See the [roadmap](ROADMAP.md) for milestone status and the [v1 spec](docs/android-weather-app-spec.md) for requirements and acceptance checks.

## Home-screen widget

To add the widget for a basic weather app for android, tap **Add widget…** beside **Options…** and confirm placement, or use the launcher’s widget picker. The widget starts at 5×1 with a full-width navy title bar and a grey outer margin. Use the two bottom controls to refresh or switch views. Tap **Hourly forecast** for the next three forecast hours or **Weekly forecast** for three daily highs and lows. The one-row layout puts the observed condition icon beside the current temperature. Taller widgets show five periods. Each widget remembers its selection and switches using cached forecasts. Its title bar shows active alerts. The widget uses the default ZIP and the app's units. Tap the current reading for Today, a forecast cell for Forecast, or the alert strip for Alerts. The refresh button requests a new reading when the phone is online.

## Build the debug APK

Use JDK 17 and an Android SDK with platform 36. Open this directory in Android Studio or run the wrapper from the project root.

```sh
./gradlew :app:assembleDebug
```

The debug package is written to `app/build/outputs/apk/debug/app-debug.apk` and supports Android 8.0 or later.

### Weather service contact

The National Weather Service requires an identifying `User-Agent`. A website or email is optional and gives NWS a way to reach the maintainer if it detects a problem with requests from the app. [NWS API documentation](https://www.weather.gov/documentation/services-web-api)

Leave `weatherContact` unset for a standard build. The app sends only its name and version (for example, `RetroWeather95/0.7.7`). To include a public contact, pass `-PweatherContact=https://example.org/support` when building. That value is included in the APK and appended to the request header.

## Phone checks

With the phone offline, save `02108` and `60601`. Use the dropdown to view the first ZIP. In **Locations…**, reorder the ZIPs, select the second, and tap **Set default**. Close the dialog and check that the first ZIP is still displayed. Close and relaunch the app and check that the second ZIP opens. Rotate the phone and verify the app stays in portrait. Reconnect and verify that each place resolves its NWS forecast area. The app should complete the entire flow with device location disabled.

With a saved place open, pull to refresh and compare the first 12 hours in Today and Forecast. Expand a day, then reopen the app offline and check that the weather and its original timestamps persist.

Open **Radar**. A spinner appears while the scan loads. Play, the scrub bar, and Recenter become available when the map displays the scan. After a 20-second wait or a load failure, tap **Retry**. Pan or pinch to zoom, then tap **Recenter**. Tap **Play** and check that the local time advances through published scans. Drag the scrub bar to pause at a specific scan, then tap **Play** to resume. The status line reports whether the displayed scan has a colored return at the saved ZIP marker. If the scan or tile is unavailable, it shows that separately. Transparent pixels can also occur in coverage gaps.

Open **Alerts** and check the last successful lookup time. A failed refresh marks current status unknown and retains the last successful result.

The bundled lookup contains the GEOID, INTPTLAT, and INTPTLONG columns from the 2024 national ZCTA Gazetteer, sorted by the five-character GEOID. [US Census source archive](https://www2.census.gov/geo/docs/maps-data/data/gazetteer/2024_Gazetteer/2024_Gaz_zcta_national.zip)

## License

The original code and documentation for a basic weather app for android are licensed under the [MIT License](LICENSE). Third-party components, assets, and data retain their respective licenses and attribution requirements.
