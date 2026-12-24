package dev.tabletdashboard

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private val app get() = application as App
    private val dashboard get() = app.dashboard
    private val handler = Handler(Looper.getMainLooper())

    private val clockFormat = format("HH:mm")
    private val dateFormat = format("EEEE, MMMM d")
    private val stackedDateFormat = format("EEEE\nMMMM d")
    private val dayFormat = format("EEE")
    private val monthFormat = format("MMMM yyyy")
    private val shortDateFormat = format("MMM, d", Locale.US) // en_CA may write "Dec."

    private lateinit var clock: TextView
    private lateinit var night: View
    private lateinit var nightClock: TextView
    private var awakeUntil = 0L

    /** What the user opened: [WEATHER], [CALENDAR], the key of a bus row, or nothing. */
    private var expanded: String? = null

    /** The month shown in the calendar, counted from the current one. */
    private var monthOffset = 0

    private val tick = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, TICK_MS - System.currentTimeMillis() % TICK_MS)
        }
    }

    @Suppress("DEPRECATION") // The replacements need a newer Android than the tablet has.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(
            LayoutParams.FLAG_KEEP_SCREEN_ON or LayoutParams.FLAG_TURN_SCREEN_ON or
                LayoutParams.FLAG_SHOW_WHEN_LOCKED or LayoutParams.FLAG_DISMISS_KEYGUARD
        )
        setContentView(R.layout.activity_main)
        clock = findViewById(R.id.clock)
        night = findViewById(R.id.night)
        nightClock = findViewById(R.id.nightClock)
        clock.setOnLongClickListener { showAdminDialog(); true }
        night.setOnClickListener {
            awakeUntil = System.currentTimeMillis() + AWAKE_MS
            dashboard.wake(awakeUntil)
            render()
        }
        // The clock's long press takes taps away from the header, so it needs its own listener.
        for (id in listOf(R.id.header, R.id.clock, R.id.calendar)) {
            findViewById<View>(id).setOnClickListener { toggle(CALENDAR) }
        }
        findViewById<View>(R.id.previousMonth).setOnClickListener { showMonth(monthOffset - 1) }
        findViewById<View>(R.id.nextMonth).setOnClickListener { showMonth(monthOffset + 1) }
        findViewById<View>(R.id.currentMonth).setOnClickListener { showMonth(0) }
        // The scrolling strips take taps away from the card, so they need their own listeners.
        for (id in STRIPS + R.id.weather) {
            findViewById<View>(id).setOnClickListener { toggle(WEATHER) }
        }
        arrangePanes()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        arrangePanes()
    }

    /**
     * Weather above the buses in portrait, next to them in landscape.
     * Open weather takes the entire screen, and scrolls.
     */
    private fun arrangePanes() {
        val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val weatherOpen = expanded == WEATHER
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        findViewById<LinearLayout>(R.id.panes).orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        findViewById<View>(R.id.header).visibility = if (weatherOpen) View.GONE else View.VISIBLE
        findViewById<ScrollView>(R.id.weatherPane).run {
            isFillViewport = weatherOpen
            layoutParams = when {
                wide -> LinearLayout.LayoutParams(0, match, 3f)
                weatherOpen -> LinearLayout.LayoutParams(match, 0, 1f)
                else -> LinearLayout.LayoutParams(match, wrap)
            }
        }
        findViewById<View>(R.id.busPane).run {
            visibility = if (weatherOpen) View.GONE else View.VISIBLE
            layoutParams =
                if (wide) LinearLayout.LayoutParams(0, match, 4f).apply { leftMargin = dp(24) }
                else LinearLayout.LayoutParams(match, 0, 1f).apply { topMargin = dp(12) }
        }
    }

    private fun toggle(section: String) {
        expanded = if (expanded == section) null else section
        if (section == WEATHER) {
            findViewById<View>(R.id.weatherPane).scrollTo(0, 0)
            for (id in STRIPS) (findViewById<View>(id).parent as View).scrollTo(0, 0)
        }
        if (section == CALENDAR) monthOffset = 0
        arrangePanes()
        render()
    }

    private fun showMonth(offset: Int) {
        monthOffset = offset
        render()
    }

    override fun onStart() {
        super.onStart()
        dashboard.onChange = ::render
        tick.run()
    }

    override fun onStop() {
        dashboard.onChange = null
        handler.removeCallbacks(tick)
        super.onStop()
    }

    @Suppress("DEPRECATION")
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    private fun render() {
        val now = System.currentTimeMillis()
        val time = clockFormat.format(Date(now))
        val dark = now > awakeUntil && dashboard.settings.night.isNight(Dates.minuteOfDay(now))
        showNight(dark, time, now)
        if (dark) return

        val state = dashboard.state
        clock.setTextIfChanged(time)
        // Next to the big clock, a long date does not fit on one line in portrait.
        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        text(R.id.date).setTextIfChanged((if (portrait) stackedDateFormat else dateFormat).format(Date(now)))
        text(R.id.warning).visibility = if (Http.clockIsWrong()) View.VISIBLE else View.GONE
        renderCalendar(now)
        renderWeather(state.weather, now)
        renderBuses(state, now)
        renderFooter(state)
    }

    private fun showNight(dark: Boolean, time: String, now: Long) {
        night.visibility = if (dark) View.VISIBLE else View.GONE
        val brightness = if (dark) 0f else LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (window.attributes.screenBrightness != brightness) {
            window.attributes = window.attributes.apply { screenBrightness = brightness }
        }
        if (dark) {
            nightClock.setTextIfChanged(time)
            // Moves a little every minute so the digits don't burn in.
            val step = (now / 60_000 % 9).toInt()
            nightClock.translationX = (step % 3 - 1) * 60f
            nightClock.translationY = (step / 3 - 1) * 120f
        }
    }

    private fun renderCalendar(now: Long) {
        val open = expanded == CALENDAR
        findViewById<View>(R.id.calendar).visibility = if (open) View.VISIBLE else View.GONE
        if (!open) return
        val weeks = findViewById<LinearLayout>(R.id.weeks)
        val today = Dates.of(now)
        val month = Dates.monthStart(today, monthOffset)
        // Nothing changes between ticks, except at midnight.
        val shown = today to month
        if (weeks.tag == shown) return
        weeks.tag = shown
        fun noon(date: Int) = Date(Dates.serviceDayStart(date) + NOON_MS)
        val days = Dates.monthGrid(month)
        text(R.id.month).text = monthFormat.format(noon(month))
        findViewById<LinearLayout>(R.id.weekdays).fill(days.take(7), R.layout.item_weekday) { view, date ->
            (view as TextView).text = dayFormat.format(noon(date))
        }
        weeks.fill(days.chunked(7), R.layout.item_week) { week, dates ->
            (week as LinearLayout).fill(dates, R.layout.item_day) { view, date ->
                (view as TextView).text = "${date % 100}"
                view.setTextColor(colorOf(if (date / 100 == month / 100 || date == today) R.color.text else R.color.other_month))
                if (date == today) view.setBackgroundResource(R.drawable.badge) else view.background = null
            }
        }
    }

    private fun renderWeather(weather: Weather?, now: Long) {
        val forecast = findViewById<LinearLayout>(R.id.forecast)
        val open = expanded == WEATHER && weather != null
        forecast.visibility = if (open) View.GONE else View.VISIBLE
        findViewById<View>(R.id.weatherMore).visibility = if (open) View.VISIBLE else View.GONE
        val icon = findViewById<ImageView>(R.id.weatherIcon)
        if (weather == null) {
            icon.setImageDrawable(null)
            text(R.id.temperature).setTextIfChanged("--°")
            text(R.id.conditions).setTextIfChanged("Waiting for the weather")
            text(R.id.weatherDetail).setTextIfChanged("")
            forecast.removeAllViews()
            return
        }
        val age = now - weather.fetchedAt
        icon.setImageResource(OpenMeteo.icon(weather.code, weather.isDay))
        text(R.id.temperature).setTextIfChanged("${weather.temperature}°")
        text(R.id.conditions).setTextIfChanged(OpenMeteo.describe(weather.code))
        text(R.id.weatherDetail).run {
            val stale = age > WEATHER_STALE_MS
            val detail = "Feels like ${weather.feelsLike}°\n" +
                "Wind ${OpenMeteo.describe(weather.wind)}\nGusts ${weather.gusts}"
            setTextIfChanged(if (stale) "$detail\nUpdated ${Dashboard.age(age)} ago" else detail) {
                WeatherText.wind(context, it, weather.wind)
            }
            setTextColor(colorOf(if (stale) R.color.warning else R.color.muted))
        }
        val today = Dates.of(now)
        val hours = weather.hoursFrom(today, Dates.minuteOfDay(now) / 60)
        val parts = OpenMeteo.partsOfDay(hours)
        if (!open) {
            forecast.fill(parts.take(PARTS), R.layout.item_forecast) { view, part ->
                renderForecast(view, part, OpenMeteo.partName(part.hour))
            }
            return
        }
        fun day(date: Int) =
            if (date == today) "Today" else dayFormat.format(Date(Dates.serviceDayStart(date) + NOON_MS))
        strip(R.id.hourly, 112, hours.take(24)) { "%02d:00".format(it.hour) }
        strip(R.id.parts, 148, parts.take(PARTS_EXPANDED)) {
            val name = OpenMeteo.partName(it.hour)
            // The night after Tuesday evening is Tuesday night, although it falls on Wednesday.
            val date = if (it.hour < 6) Dates.plusDays(it.date, -1) else it.date
            if (date == today) name else "${day(date)} ${name.lowercase()}"
        }
        strip(R.id.daily, 112, weather.days.filter { it.date >= today }) {
            "${day(it.date)}\n${shortDateFormat.format(Date(Dates.serviceDayStart(it.date) + NOON_MS))}"
        }
    }

    private fun strip(id: Int, width: Int, forecasts: List<Forecast>, name: (Forecast) -> String) {
        findViewById<LinearLayout>(id).fill(forecasts, R.layout.item_forecast) { view, forecast ->
            if (view.layoutParams.width == 0) view.layoutParams = LinearLayout.LayoutParams(dp(width), ViewGroup.LayoutParams.WRAP_CONTENT)
            renderForecast(view, forecast, name(forecast))
        }
    }

    private fun renderForecast(view: View, forecast: Forecast, name: String) {
        view.text(R.id.period).setTextIfChanged(name)
        view.findViewById<ImageView>(R.id.icon).setImageResource(OpenMeteo.icon(forecast.code, forecast.isDay))
        view.text(R.id.range).setTextIfChanged(
            if (forecast.high == forecast.low) "${forecast.high}°" else "${forecast.high}° / ${forecast.low}°"
        )
        view.text(R.id.wind).setTextIfChanged(OpenMeteo.describe(forecast.wind)) {
            WeatherText.wind(this, it, forecast.wind)
        }
        view.text(R.id.chance).setTextIfChanged(forecast.chance?.let { "$it%" }.orEmpty())
        view.text(R.id.amount).run {
            setTextIfChanged(OpenMeteo.precipitation(forecast)) { WeatherText.precipitation(context, it) }
            visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun renderBuses(state: DashboardState, now: Long) {
        val container = findViewById<LinearLayout>(R.id.buses)
        val rows = state.rows.map { it.copy(arrivals = Arrivals.upcoming(it.arrivals, now)) }
            .filter { it.arrivals.isNotEmpty() }
        val message = when {
            rows.isNotEmpty() -> null
            !state.hasStops -> "Add a bus stop in the admin panel"
            state.timetableStatus != null -> null
            else -> "No buses in the next 24 hours"
        }
        val items: List<Any> = if (message != null) listOf(message)
            else rows.groupBy { it.stopId }.flatMap { (_, group) -> listOf<Any>(group.first().stopName) + group }

        val layouts = items.map { if (it is ArrivalRow) R.layout.item_arrival else R.layout.item_stop }
        if (container.tag != layouts) {
            container.removeAllViews()
            layouts.forEach { layoutInflater.inflate(it, container, true) }
            container.tag = layouts
        }
        items.forEachIndexed { i, item ->
            val view = container.getChildAt(i)
            if (item is ArrivalRow) renderRow(view, item, now) else (view as TextView).setTextIfChanged(item as String)
        }
    }

    private fun renderRow(view: View, row: ArrivalRow, now: Long) {
        view.text(R.id.route).run {
            setTextIfChanged(row.route)
            val color = runCatching { Color.parseColor("#${row.color}") }.getOrDefault(colorOf(R.color.route))
            backgroundTintList = ColorStateList.valueOf(color)
        }
        view.text(R.id.headsign).setTextIfChanged(row.headsign)
        view.findViewById<LinearLayout>(R.id.times).fill(row.arrivals.take(TIMES_PER_ROW), R.layout.item_time) { item, arrival ->
            renderArrival(item, arrival, until(arrival.epochMs, now), "scheduled")
        }
        view.setOnClickListener { toggle(row.key) }
        val more = view.findViewById<GridLayout>(R.id.more)
        val open = expanded == row.key
        more.visibility = if (open) View.VISIBLE else View.GONE
        if (!open) return
        val today = Dates.of(now)
        more.fill(row.arrivals.take(TIMES_EXPANDED), R.layout.item_departure) { item, arrival ->
            val planned = if (Dates.of(arrival.epochMs) == today) "scheduled" else "tomorrow"
            renderArrival(item, arrival, clockFormat.format(Date(arrival.epochMs)), planned)
        }
    }

    /** [planned] is the label for a bus without live data. */
    private fun renderArrival(view: View, arrival: Arrival, time: CharSequence, planned: String) {
        val delay = arrival.delayMinutes
        val onTime = delay == null || delay in -1..1
        val color = colorOf(if (!arrival.live) R.color.text else if (onTime) R.color.live else R.color.warning)
        view.text(R.id.time).run { setTextIfChanged(time); setTextColor(color) }
        view.text(R.id.source).run {
            setTextIfChanged(when {
                !arrival.live -> planned
                delay == null -> "live"
                onTime -> "on time"
                delay > 0 -> "$delay min late"
                else -> "${-delay} min early"
            })
            setTextColor(if (arrival.live) color else colorOf(R.color.muted))
        }
    }

    private fun until(epochMs: Long, now: Long): CharSequence {
        val minutes = Math.floorDiv(epochMs - now, 60_000L)
        return when {
            minutes < 1 -> "now"
            minutes < 60 -> SpannableString("$minutes min").apply {
                setSpan(RelativeSizeSpan(0.6f), length - 3, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            else -> clockFormat.format(Date(epochMs))
        }
    }

    private fun renderFooter(state: DashboardState) {
        val pin = dashboard.settings.initialPin
        val address = adminAddress()
        val setup = when {
            address == null -> "No Wi-Fi connection"
            pin != null -> "Admin panel: $address   PIN: $pin"
            !state.hasStops || state.liveStatus != null -> "Admin panel: $address"
            else -> null
        }
        text(R.id.footer).run {
            setTextIfChanged(listOfNotNull(state.timetableStatus, state.liveStatus, setup).joinToString("\n"))
            setTextColor(colorOf(if (state.liveStatus != null) R.color.warning else R.color.muted))
            textSize = if (state.liveStatus != null) 20f else 16f
            visibility = if (text.isEmpty() || expanded == WEATHER) View.GONE else View.VISIBLE
        }
    }

    private fun showAdminDialog() {
        val pin = dashboard.settings.initialPin
        AlertDialog.Builder(this)
            .setTitle("Admin panel")
            .setMessage("Address: ${adminAddress() ?: "no Wi-Fi connection"}" + if (pin != null) "\nPIN: $pin" else "")
            .setPositiveButton("Close", null)
            .setNeutralButton("Reset PIN") { _, _ ->
                dashboard.settings.resetPin()
                app.admin.clearSessions()
                showAdminDialog()
            }
            .show()
    }

    private fun adminAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.let { "http://${it.hostAddress}:${AdminServer.PORT}" }
    }.getOrNull()

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun text(id: Int): TextView = findViewById(id)
    private fun View.text(id: Int): TextView = findViewById(id)

    /** [style] may change how the text looks, but not the text itself. */
    private fun TextView.setTextIfChanged(value: CharSequence, style: (CharSequence) -> CharSequence = { it }) {
        if (text.toString() != value.toString()) text = style(value)
    }

    /** Reuses the child views, so a tick only touches what changed. */
    private fun <T> ViewGroup.fill(items: List<T>, layout: Int, bind: (View, T) -> Unit) {
        while (childCount > items.size) removeViewAt(childCount - 1)
        while (childCount < items.size) layoutInflater.inflate(layout, this, true)
        items.forEachIndexed { i, item -> bind(getChildAt(i), item) }
    }

    private fun format(pattern: String, locale: Locale = Locale.CANADA) =
        SimpleDateFormat(pattern, locale).apply { timeZone = MONTREAL }

    private companion object {
        const val TICK_MS = 1000L
        const val AWAKE_MS = 60_000L
        const val WEATHER = "weather"
        const val CALENDAR = "calendar"
        val STRIPS = listOf(R.id.hourly, R.id.parts, R.id.daily)
        const val TIMES_PER_ROW = 3
        const val TIMES_EXPANDED = 12
        const val PARTS = 3
        const val PARTS_EXPANDED = 8
        const val WEATHER_STALE_MS = 45 * 60_000L
        const val NOON_MS = 12 * 3_600_000L
    }
}
