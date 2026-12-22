# tablet-dashboard

An Android app that turns an old tablet into a home dashboard showing the weather and live STM (Montreal) bus arrivals for selected stops.

> Status: planning. No code yet.

## Target device

- Acer Iconia One 10 (B3-A40), Android 7.0 (API 24), arm64
- 800×1280 screen, density 186 (about 690×1100 dp in portrait)
- 2 GB RAM (about 1.2 GB available), 3.3 GB free storage
- Always on, on the home Wi-Fi

### Setup

- Turn on automatic date and time: with a wrong clock, HTTPS fails
- Connect to the home Wi-Fi
- Install the app over adb; no Google account needed

## Technical constraints

- **Certificates:** Android 7.0 does not trust the Let's Encrypt root (ISRG Root X1), which Open-Meteo's certificate chains to. The app must bundle it:
  - Android 7.0: network security config
  - Android 5.1 (Fire): custom trust manager, as network security config is not supported
  - `api.stm.info` uses DigiCert Global Root G2, which the tablet already trusts
- **Memory:** STM's full GTFS files are large. Import only the selected stops and routes, and do not hold the whole feed in memory.
- **Screen sleep:** the tablet sleeps after 10 minutes, even while charging. The app must keep the screen on outside night mode.
- **Clock:** arrival times depend on it (time zone America/Montreal). The app should warn when the clock is clearly wrong.
- **Old OS:** security patches stop at 2018-08. Do not expose the tablet or the admin panel to the internet.

## Features (first version)

### Dashboard

- Clock and date, readable from across the room
- Current weather and short forecast for the configured location
- Next arrivals for selected bus stops and routes, in real time
  - Falls back to the scheduled time when there is no live prediction, and marks which is which
- Night mode: dims or turns off the screen on a schedule
- When offline, shows the last known data and its age

### Web admin panel

Served by the app itself, opened from any browser on the home network (`http://<tablet-ip>:<port>`).

- Bus stops and routes to display
- Weather location
- Night mode schedule
- STM API key
- PIN

## Security

The panel is for the home network only and is not exposed to the internet, so a PIN is enough. Traffic is plain HTTP.

## Tech

- Native Kotlin, `minSdk 22` (Android 5.1), so the same app can later run on the Fire tablet
- Embedded HTTP server for the admin panel
- No Google Play Services dependency (not available on Fire OS)
- Bus data: STM open data, registered through the [STM developer portal](https://www.stm.info/en/about/developers)
  - GTFS: stops, routes and timetables
  - GTFS-Realtime trip updates: live arrivals (needs an API key; rate and daily quota limits apply)
- Weather: [Open-Meteo](https://open-meteo.com/) (proposed; free for non-commercial use, no API key)

## Roadmap

1. **MVP:** dashboard and admin panel on the Acer
2. **Kitchen dashboard:** recipes
3. **Battery care:** switch a smart power outlet on and off to keep the charge in a healthy range (e.g. 40-80%)
4. **Fire HD 8 (7th gen):** port to Fire OS 5.7.1.0 (Android 5.1 based)

## Open questions

- Should the app start on boot and lock into kiosk mode?
- Screen orientation and layout
- Number of stops and routes to show at once
- UI language: English, French or both
- Which smart outlet (ideally with a local API)
- Where recipes come from, and whether the kitchen dashboard is a separate screen or a separate device
