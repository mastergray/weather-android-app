# Personal Weather

The first Android milestone covers saved places. Enter a US ZIP code and the app saves its representative point on the phone. Open **Places** to rename, reorder, remove, or choose the place that opens first. When online, Today shows the National Weather Service forecast grid and zones for the selected ZIP. The [v1 spec](docs/android-weather-app-spec.md) covers the remaining milestones.

## Build the debug APK

Use JDK 17 and an Android SDK with platform 36. Open this directory in Android Studio or run the wrapper from the project root.

```sh
./gradlew :app:assembleDebug
```

The debug package is written to `app/build/outputs/apk/debug/app-debug.apk` and supports Android 8.0 or later. To use a contact email in the NWS User-Agent, set the Gradle property `weatherContact` when building. The default contact is the maintainer’s public GitHub profile. This value is included in the APK.

## First phone check

With the phone offline, save `02108` and `60601`. In **Places**, rename one, reorder them, and choose **Edit → Open first**. Close and reopen the app and check both ZIPs and the initial selection. Reconnect and verify that each place resolves its NWS forecast area. The app should complete the entire flow with device location disabled.

The bundled lookup contains the GEOID, INTPTLAT, and INTPTLONG columns from the 2024 national ZCTA Gazetteer, sorted by the five-character GEOID. [US Census source archive](https://www2.census.gov/geo/docs/maps-data/data/gazetteer/2024_Gazetteer/2024_Gaz_zcta_national.zip)
