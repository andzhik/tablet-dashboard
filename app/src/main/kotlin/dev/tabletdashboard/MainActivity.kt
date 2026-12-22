package dev.tabletdashboard

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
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
import android.widget.ImageView
import android.widget.LinearLayout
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
    private val dayFormat = format("EEE")

    private lateinit var clock: TextView
    private lateinit var night: View
    private lateinit var nightClock: TextView
    private var awakeUntil = 0L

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
        text(R.id.date).setTextIfChanged(dateFormat.format(Date(now)))
        text(R.id.warning).visibility = if (Http.clockIsWrong()) View.VISIBLE else View.GONE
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

    private fun renderWeather(weather: Weather?, now: Long) {
        val forecast = findViewById<LinearLayout>(R.id.forecast)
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
            val feels = "Feels like ${weather.feelsLike}°"
            setTextIfChanged(if (stale) "$feels\nUpdated ${Dashboard.age(age)} ago" else feels)
            setTextColor(getColor(if (stale) R.color.warning else R.color.muted))
        }
        val today = Dates.of(now)
        val days = weather.days.filter { it.date >= today }
        forecast.fill(days, R.layout.item_day) { view, day ->
            val name = if (day.date == today) "Today" else dayFormat.format(Date(Dates.serviceDayStart(day.date) + NOON_MS))
            view.text(R.id.dayName).setTextIfChanged(name)
            view.findViewById<ImageView>(R.id.dayIcon).setImageResource(OpenMeteo.icon(day.code))
            view.text(R.id.dayRange).setTextIfChanged("${day.high}° / ${day.low}°")
            view.text(R.id.dayRain).setTextIfChanged(day.rainChance?.let { "$it%" }.orEmpty())
        }
    }

    private fun renderBuses(state: DashboardState, now: Long) {
        val container = findViewById<LinearLayout>(R.id.buses)
        val rows = state.rows.map { it.copy(arrivals = Arrivals.upcoming(it.arrivals, now).take(TIMES_PER_ROW)) }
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
            val color = runCatching { Color.parseColor("#${row.color}") }.getOrDefault(getColor(R.color.route))
            backgroundTintList = ColorStateList.valueOf(color)
        }
        view.text(R.id.headsign).setTextIfChanged(row.headsign)
        view.findViewById<LinearLayout>(R.id.times).fill(row.arrivals, R.layout.item_time) { item, arrival ->
            val color = getColor(if (arrival.live) R.color.live else R.color.text)
            item.text(R.id.time).run { setTextIfChanged(until(arrival.epochMs, now)); setTextColor(color) }
            item.text(R.id.source).run {
                setTextIfChanged(if (arrival.live) "live" else "scheduled")
                setTextColor(if (arrival.live) color else getColor(R.color.muted))
            }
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
            !state.hasStops -> "Admin panel: $address"
            else -> null
        }
        text(R.id.footer).setTextIfChanged(listOfNotNull(state.timetableStatus, state.liveStatus, setup).joinToString("\n"))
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

    private fun text(id: Int): TextView = findViewById(id)
    private fun View.text(id: Int): TextView = findViewById(id)

    private fun TextView.setTextIfChanged(value: CharSequence) {
        if (text.toString() != value.toString()) text = value
    }

    /** Reuses the child views, so a tick only touches what changed. */
    private fun <T> ViewGroup.fill(items: List<T>, layout: Int, bind: (View, T) -> Unit) {
        while (childCount > items.size) removeViewAt(childCount - 1)
        while (childCount < items.size) layoutInflater.inflate(layout, this, true)
        items.forEachIndexed { i, item -> bind(getChildAt(i), item) }
    }

    private fun format(pattern: String) = SimpleDateFormat(pattern, Locale.CANADA).apply { timeZone = MONTREAL }

    private companion object {
        const val TICK_MS = 1000L
        const val AWAKE_MS = 60_000L
        const val TIMES_PER_ROW = 3
        const val WEATHER_STALE_MS = 45 * 60_000L
        const val NOON_MS = 12 * 3_600_000L
    }
}
