package dev.tabletdashboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan

/** Draws icons over the words in the weather texts. The words stay in the text itself. */
object WeatherText {
    /** Turns the direction of [wind] in [text] into an arrow that points where the wind blows, colored by its speed. */
    fun wind(context: Context, text: CharSequence, wind: Wind): CharSequence {
        val description = OpenMeteo.describe(wind)
        val start = text.indexOf(description)
        val color = context.getColor(windColor(wind.speed))
        val arrow = context.getDrawable(R.drawable.ic_wind)!!.mutate().apply { setTint(color) }
        return SpannableString(text).apply {
            set(IconSpan(arrow, OpenMeteo.compass(wind) * 45f + 180), start, start + description.indexOf(' '))
            set(ForegroundColorSpan(color), start, start + description.length)
        }
    }

    /** Turns "rain" into a blue drop, "snow" into a white flake and "freezing rain" into both. */
    fun precipitation(context: Context, text: CharSequence) = SpannableString(text).apply {
        for (word in Regex("freezing|rain|snow").findAll(text)) {
            val icon = if (word.value == "rain") R.drawable.ic_drop else R.drawable.ic_flake
            set(IconSpan(context.getDrawable(icon)!!), word.range.first, word.range.last + 1)
        }
        for (line in Regex(".*snow").findAll(text)) {
            set(ForegroundColorSpan(Color.WHITE), line.range.first, line.range.last + 1)
        }
    }

    private fun windColor(speed: Int): Int = when {
        speed < 20 -> R.color.wind_light
        speed < 40 -> R.color.wind_moderate
        speed < 60 -> R.color.wind_strong
        else -> R.color.wind_severe
    }

    private fun SpannableString.set(span: Any, start: Int, end: Int) =
        setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
}

/** An icon as tall as the text around it. */
private class IconSpan(private val icon: Drawable, private val degrees: Float = 0f) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
        paint.textSize.toInt()

    override fun draw(
        canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        val size = paint.textSize.toInt()
        icon.setBounds(0, 0, size, size)
        canvas.save()
        // Centered on the capitals and digits, which are about 0.7 of the text size.
        canvas.translate(x, y - size * 0.85f)
        canvas.rotate(degrees, size / 2f, size / 2f)
        icon.draw(canvas)
        canvas.restore()
    }
}
