package it.caldo

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** A heater report the phone saw: epoch seconds, room °C, power, mode label, Auto target. */
internal data class Reading(val ts: Long, val temp: Float, val on: Boolean, val mode: String, val target: Int) {
    fun line() = "$ts,$temp,${if (on) 1 else 0},$mode,$target"
    companion object {
        fun parse(line: String) = runCatching {
            val f = line.split(',')
            Reading(f[0].toLong(), f[1].toFloat(), f[2] == "1", f[3], f[4].toInt())
        }.getOrNull()
    }
}

internal object Energy {
    /** A gap longer than this between two reports is not counted: the phone simply wasn't watching. */
    const val MAX_GAP = 15 * 60L

    /**
     * Estimated kWh between [from] and [until]: time spent on in a heating mode, at the model's rated power.
     * Auto cycles the element once the room reaches the target, so the figure is an upper bound.
     */
    fun kwh(points: List<Reading>, from: Long, until: Long, kw: Double): Double {
        var seconds = 0L
        points.sortedBy { it.ts }.zipWithNext().forEach { (a, b) ->
            if (!a.on || a.mode == "Fan") return@forEach
            val start = maxOf(a.ts, from)
            val end = minOf(b.ts, until, a.ts + MAX_GAP)
            if (end > start) seconds += end - start
        }
        return seconds / 3600.0 * kw
    }
}

/** Readings the phone itself saw, kept 31 days. Needs no PC. */
internal object Readings {
    private const val KEEP = 31 * 86400L
    private val lock = Any()
    fun all(ctx: Context, key: String): List<Reading> = synchronized(lock) {
        val f = ctx.readingsFile(key)
        if (!f.isFile) emptyList() else f.readLines().mapNotNull(Reading::parse)
    }

    fun forget(ctx: Context, key: String) = synchronized(lock) { ctx.readingsFile(key).delete() }

    fun add(ctx: Context, key: String, r: Reading) = synchronized(lock) {
        val f = ctx.readingsFile(key)
        val last = if (f.isFile) f.readLines().lastOrNull()?.let(Reading::parse) else null
        // One point a minute is plenty, but a change of power or mode is always kept.
        if (last != null && r.ts - last.ts < 60 && last.on == r.on && last.mode == r.mode) return@synchronized
        f.appendText(r.line() + "\n")
        if (f.length() > 400_000) {
            val cut = r.ts - KEEP
            f.writeText(f.readLines().filter { (Reading.parse(it)?.ts ?: 0) >= cut }.joinToString("\n", postfix = "\n"))
        }
    }

    /** The same shape as the home monitor's /v1/status, so one screen shows either. */
    fun summary(ctx: Context, key: String): JSONObject? {
        val now = System.currentTimeMillis() / 1000
        val every = all(ctx, key)
        val points = every.filter { it.ts >= now - 86400 }
        val latest = every.lastOrNull() ?: return null
        val midnight = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }.timeInMillis / 1000
        val kw = ctx.devicePrefs(key).getFloat("kw", 1.6f).toDouble()
        return JSONObject().apply {
            put("local", true)
            put("now", now)
            put("today", Energy.kwh(every.filter { it.ts >= midnight - Energy.MAX_GAP } + latest.copy(ts = now), midnight, now, kw))
            put("history", JSONArray().apply { points.forEach { put(JSONArray().put(it.ts).put(it.temp.toDouble())) } })
            put("latest", JSONObject().put("ts", latest.ts).put("temp", latest.temp.toDouble()).put("on", latest.on).put("mode", latest.mode))
        }
    }
}

internal fun Context.record(key: String, temp: Float?, on: Boolean, mode: String, target: Int) {
    if (temp == null) return
    Readings.add(this, key, Reading(System.currentTimeMillis() / 1000, temp, on, mode, target))
}
