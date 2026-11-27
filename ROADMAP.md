# A Basic Weather App For Android Roadmap

Version 0.7.6 (build 22) implements five of the six v1 milestones. Android weather alert notifications are the remaining feature.

## Implemented

| Milestone | Available in the app |
| --- | --- |
| Saved places | Enter a ZIP, switch locations with the dropdown, and choose a default for startup and the widget. |
| Conditions and forecasts | View current observations, hourly and seven-day forecasts, and cached readings with their original timestamps. |
| Radar | Choose NOAA or Iowa State Mesonet and play or scrub through the past hour of available scans. |
| In-app alerts | See active NWS alerts for the selected ZIP and expand an alert for its timing and instructions. |
| Home-screen widget | View the default location’s weather and alerts, refresh it, and switch between hourly and weekly forecasts. |

## Next milestone — Android notifications

- Let users enable notifications per ZIP and choose a background check interval. Handle the Android notification permission and provide channels for warnings, watches, and advisories.
- Post each new alert once. Update the existing notification when NWS revises it, and dismiss it on cancellation or expiry.
- Open the matching ZIP’s Alerts tab when a notification is tapped.

## Before v1

On a phone, replay a new warning, a repeat, an update, and a cancellation. Verify delivery across an app restart and confirm that in-app alerts still work when notification permission is denied. Then run the remaining on-device checks in the [v1 acceptance checklist](docs/android-weather-app-spec.md#build-milestones-and-acceptance).
