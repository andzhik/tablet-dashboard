# tablet-dashboard

An Android app that turns an old tablet into a home dashboard showing the weather and live STM (Montreal) bus arrivals for selected stops.

> Status: MVP running on the Acer.

## Target device

- Acer Iconia One 10 (B3-A40), Android 7.0 (API 24), arm64
- 800×1280 screen, density 186 (about 690×1100 dp in portrait)
- 2 GB RAM (about 1.2 GB available), 3.3 GB free storage
- Always on, on the home Wi-Fi

Also runs on a Fire HD 8, 7th gen (Fire OS 5.3, Android 5.1, API 22). To allow adb there: tap the serial number 7 times in Settings → Device Options, then enable ADB under Developer Options.

### Setup

- Turn on automatic date and time: with a wrong clock, HTTPS fails
- Connect to the home Wi-Fi
- Install the app over adb (see [Development](#development)); no Google account needed
- Open the admin panel at the address shown at the bottom of the dashboard, and log in with the PIN shown there
- Add bus stops, the weather location and the STM API key ("API Key / Client ID" in the STM portal), then change the PIN

Long-press the clock to see the address again or to reset the PIN.

## Technical constraints

- **Certificates:** Android 7.0 does not trust the Let's Encrypt root (ISRG Root X1), which Open-Meteo's certificate chains to. The app must bundle it through network security config. Android 5.1 ignores that config, so there the app adds the bundled roots in code.
  - `api.stm.info` uses DigiCert Global Root G2, which the tablet already trusts
- **Memory:** STM's full GTFS files are large. Import only the selected stops and routes, and do not hold the whole feed in memory.
- **Screen sleep:** the tablet sleeps after 10 minutes, even while charging. The app must keep the screen on outside night mode.
- **Clock:** arrival times depend on it (time zone America/Montreal). The app should warn when the clock is clearly wrong.
- **Old OS:** security patches stop at 2018-08. Do not expose the tablet or the admin panel to the internet.

## Development

- Needs JDK 17+ and the Android SDK, with its path in `local.properties` (`sdk.dir=...`)
- Build and test: `./gradlew testDebugUnitTest lintDebug assembleDebug`
- Test the admin page (needs Node.js): `node --test app/src/test/js/admin.test.js`
- Install and start:
  - `adb install -r app/build/outputs/apk/debug/app-debug.apk`
  - `adb shell am start -n dev.tabletdashboard/.MainActivity`
- The Acer hides app logs below error level. To see them: `adb shell setprop log.tag.Dashboard V` (reset on reboot)

## Features (first version)

### Dashboard

- Clock and date
  - Tap for a monthly calendar on the entire screen
- Current weather and the next three parts of the day for the configured location, with wind and the amount and type of precipitation
  - Tap for hourly, part-of-day and 7-day forecasts on the entire screen
  - Wind arrows point where the wind blows; green is below 20 km/h, yellow below 40, orange below 60, then red
  - A drop is rain, a flake is snow, both together are freezing rain
- Next arrivals for selected bus stops and routes, in real time
  - Shows whether a live bus is on time (within 1 min of the timetable), late or early
  - Falls back to the scheduled time when there is no live prediction, and marks which is which
  - Warns when live data is unavailable or out of date, with the admin panel address for the details
  - The timetable is stored on the tablet and checked for updates once a day
  - Tap a bus for its next 12 departures
- Night mode: dims or turns off the screen on a schedule
- When offline, shows the last known data and its age

### Web admin panel (port 8080)

Served by the app itself, opened from any browser on the home network (`http://<tablet-ip>:<port>`).

- Bus stops and routes to display
- Weather location
- Night mode schedule
- STM API key
- PIN

## Security

The panel is for the home network only and is not exposed to the internet, so a PIN is enough. Traffic is plain HTTP.

## Tech

- Native Kotlin, `minSdk 22` (Android 5.1)
- Embedded HTTP server for the admin panel
- No Google Play Services dependency
- Bus data: STM open data, registered through the [STM developer portal](https://www.stm.info/en/about/developers)
  - GTFS: stops, routes and timetables
  - GTFS-Realtime trip updates: live arrivals (needs an API key; rate and daily quota limits apply)
- Weather: [Open-Meteo](https://open-meteo.com/) (free for non-commercial use, no API key)

## MVP choices

- Portrait and landscape (follows the tablet, even when Android's auto-rotate is off), English, 24-hour clock
- Up to 6 rows (one per route and direction), next 3 arrivals each
- Live arrivals refresh every 30 s, but not in night mode, to save STM quota
- Night mode dims to a faint clock (23:00-06:00 by default); a tap wakes the dashboard for a minute
- Starts on boot, no kiosk lock

## Roadmap

1. **MVP:** dashboard and admin panel on the Acer
2. **Kitchen dashboard:** recipes
3. **Battery care:** switch a smart power outlet on and off to keep the charge in a healthy range (e.g. 40-80%)

## Open questions

- Should the app lock into kiosk mode?
- Which smart outlet (ideally with a local API)
- Where recipes come from, and whether the kitchen dashboard is a separate screen or a separate device
