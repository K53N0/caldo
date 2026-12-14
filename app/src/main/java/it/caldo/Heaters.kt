package it.caldo

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The heaters Caldo knows. Each one has a small numeric key. Key "0" keeps the file names
 * of the single-heater versions, so an update keeps the paired heater, its timer and its history.
 */
internal object Heaters {
    private fun app(ctx: Context) = ctx.getSharedPreferences("app", Context.MODE_PRIVATE)

    fun keys(ctx: Context): List<String> =
        app(ctx).getString("heaters", "0")!!.split(',').filter { it.toIntOrNull() != null }.ifEmpty { listOf("0") }

    fun selected(ctx: Context): String {
        val keys = keys(ctx)
        return app(ctx).getString("selected", null)?.takeIf { it in keys } ?: keys.first()
    }

    fun select(ctx: Context, key: String) { app(ctx).edit().putString("selected", key).apply() }

    fun add(ctx: Context): String {
        val keys = keys(ctx)
        val key = (keys.maxOf { it.toInt() } + 1).toString()
        app(ctx).edit().putString("heaters", (keys + key).joinToString(",")).putString("selected", key).commit()
        return key
    }

    fun remove(ctx: Context, key: String) {
        val keys = keys(ctx)
        if (keys.size <= 1 || key !in keys) return
        HeatTimer.forget(ctx, key)
        ctx.devicePrefs(key).edit().clear().commit()
        Readings.forget(ctx, key)
        val rest = keys - key
        app(ctx).edit().putString("heaters", rest.joinToString(",")).putString("selected", rest.first()).commit()
    }

    /** The name the user gave, or "Heater n" once there is more than one. Empty for a lone unnamed heater. */
    fun name(ctx: Context, key: String): String {
        val keys = keys(ctx)
        return ctx.devicePrefs(key).getString("name", null)?.takeIf { it.isNotBlank() }
            ?: if (keys.size > 1) "Heater ${keys.indexOf(key) + 1}" else ""
    }

    fun rename(ctx: Context, key: String, name: String) {
        ctx.devicePrefs(key).edit().putString("name", name.trim().take(24)).apply()
    }

    /** Prefix for notifications and toasts, so it is clear which heater they mean. */
    fun prefix(ctx: Context, key: String) = if (keys(ctx).size > 1) name(ctx, key) + " · " else ""
}

internal fun Context.devicePrefs(key: String = Heaters.selected(this)): SharedPreferences =
    getSharedPreferences(if (key == "0") "device" else "device-$key", Context.MODE_PRIVATE)

internal fun prefsName(base: String, key: String) = if (key == "0") base else "$base-$key"

internal fun Context.readingsFile(key: String) = File(filesDir, if (key == "0") "readings.csv" else "readings-$key.csv")

/** App-wide choices: temperature unit and electricity price. */
internal object Choices {
    /** Regions that use °F day to day. */
    val FAHRENHEIT = setOf("US", "LR", "MM", "BS", "BZ", "KY", "PW", "FM", "MH")

    private fun app(ctx: Context) = ctx.getSharedPreferences("app", Context.MODE_PRIVATE)

    fun fahrenheit(ctx: Context) = when (app(ctx).getString("unit", "")) {
        "F" -> true
        "C" -> false
        else -> Locale.getDefault().country in FAHRENHEIT
    }

    /** Price per kWh as on the bill, taxes included. */
    fun rate(ctx: Context): Double {
        val p = app(ctx)
        if (!p.contains("rate")) p.edit().putFloat("rate", BuildConfig.RATE).apply()
        return p.getFloat("rate", BuildConfig.RATE).toDouble()
    }

    fun save(ctx: Context, fahrenheit: Boolean, rate: Double) {
        app(ctx).edit().putString("unit", if (fahrenheit) "F" else "C").putFloat("rate", rate.toFloat()).apply()
    }
}

/** Accepts "0,36", "0.36" or "€ 0.36". Null when it isn't a sensible price. */
internal fun parsePrice(text: String): Double? =
    text.filter { it.isDigit() || it == ',' || it == '.' }.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it < 100 }

internal fun toF(c: Double) = c * 9 / 5 + 32

/** Room temperature: "21.5°" in Celsius, a whole number in Fahrenheit. */
internal fun degrees(c: Float, f: Boolean): String =
    if (f) "${toF(c.toDouble()).roundToInt()}°" else c.toString().removeSuffix(".0") + "°"

/** A target the heater holds in whole °C, shown in the chosen unit. */
internal fun targetText(c: Int, f: Boolean): String = if (f) "${toF(c.toDouble()).roundToInt()}°F" else "$c°C"

internal fun money(amount: Double): String = NumberFormat.getCurrencyInstance().format(amount)

internal fun price(rate: Double): String = NumberFormat.getCurrencyInstance().apply { maximumFractionDigits = 3 }.format(rate)
