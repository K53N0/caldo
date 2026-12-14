package it.caldo

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import kotlinx.serialization.json.Json
import kotlin.concurrent.thread

/** Runs one exchange with the heater under a hard deadline, so a broadcast never outlives its time slot. */
internal fun <T> Context.withHeater(key: String, deadline: Long = 8500, block: (Local, String, String, Boolean) -> T): T? {
    val p = devicePrefs(key)
    val ip = p.getString("ip","").orEmpty()
    val id = p.getString("id","").orEmpty()
    val path = routeTo(ip) ?: return null
    if (id.isEmpty()) return null
    return Local().use { link ->
        val watchdog = java.util.Timer(true).apply { schedule(object : java.util.TimerTask() { override fun run() = link.close() }, deadline) }
        try { block(link, ip, id, path == Via.WIFI) } catch (_: Exception) { null } finally { watchdog.cancel() }
    }
}

internal fun Context.sendOff(key: String): OffResult =
    withHeater(key) { link, ip, id, multicast -> link.turnOff(ip,id,multicast) } ?: OffResult.UNREACHABLE

/** Starts Auto at [target]. Returns the heater's own report, only when it shows it running. */
internal fun Context.sendStart(key: String, target: Int): Heater? =
    withHeater(key) { link, ip, id, multicast ->
        link.once(ip,id,multicast,Mode.AUTO.values + mapOf("D03102" to 1, "D0310E" to target))?.takeIf { it.on }
    }

internal object HeatTimer {
    private const val PREFS = "timer"
    private const val PROMPT = 21
    private const val RUNNING = 22
    private const val RESULT = 23
    const val ACTION = "it.caldo.session"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()

    /** Each heater has its own timer file; the auto-off default lives in the first one. */
    fun prefs(ctx: Context, key: String) = ctx.getSharedPreferences(prefsName(PREFS, key), Context.MODE_PRIVATE)

    fun load(ctx: Context, key: String): Sessions = runCatching {
        json.decodeFromString<Sessions>(prefs(ctx, key).getString("book", null)!!)
    }.getOrDefault(Sessions())

    private fun save(ctx: Context, key: String, book: Sessions) {
        prefs(ctx, key).edit().putString("book", json.encodeToString(Sessions.serializer(), book)).commit()
    }

    /** Notification ids and alarm request codes are spread by heater. */
    private fun slot(key: String) = (key.toIntOrNull() ?: 0) * 100

    fun autoOff(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("auto_off", 120)
    fun setAutoOff(ctx: Context, minutes: Int) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("auto_off", minutes).apply()

    /** Applies a pure change, then re-arms alarms and refreshes notifications. */
    fun update(ctx: Context, key: String, change: (Sessions, Long) -> Sessions): Sessions = synchronized(lock) {
        val now = System.currentTimeMillis()
        val book = Plan.reconcile(change(Plan.reconcile(load(ctx, key), now), now), now)
        save(ctx, key, book)
        render(ctx, key, book, now)
        book
    }

    /** A heater was removed: cancel its alarm and notifications. */
    fun forget(ctx: Context, key: String) {
        ctx.getSystemService(AlarmManager::class.java).cancel(intent(ctx, key, "alarm", 40))
        val nm = ctx.getSystemService(NotificationManager::class.java)
        listOf(PROMPT, RUNNING, RESULT).forEach { nm.cancel(it + slot(key)) }
        prefs(ctx, key).edit().clear().commit()
    }

    /** The full step for an alarm or a notification action. Does network work: call off the main thread. */
    fun step(ctx: Context, key: String, action: String?) {
        var book = update(ctx, key) { b, now ->
            when (action) {
                "skip" -> Plan.skip(b)
                "off" -> Plan.offNow(b, now)
                "extend" -> Plan.extend(b, now, 15)
                else -> b
            }
        }
        if (action == "confirm" && book.current?.state == Session.State.PROMPTED) {
            val target = book.current!!.target
            val state = ctx.sendStart(key, target)
            book = update(ctx, key) { b, now -> if (state != null) Plan.confirm(b, now) else b }
            if (state != null) {
                ctx.record(key, state.room, true, "Auto", target)
                ctx.updateReading(key, state.room, "Auto", System.currentTimeMillis() / 1000)
            } else notify(ctx, key, RESULT, true, Heaters.prefix(ctx, key) + "Heat not started", "Caldo couldn’t reach the heater. Open Caldo to retry.")
        }
        if (Plan.offDue(book, System.currentTimeMillis())) {
            val result = ctx.sendOff(key)
            if (result == OffResult.CONFIRMED) {
                val p = ctx.devicePrefs(key)
                p.edit().putString("mode","Standby").apply()
                if (p.contains("room_c")) ctx.record(key, p.getFloat("room_c", 0f), false, "Standby", 0)
            }
            update(ctx, key) { b, now -> Plan.offResult(b, now, result) }
        }
    }

    /** Svegliapp, the widget or the app turned the heater off: close any session. */
    fun heaterOff(ctx: Context, key: String) = update(ctx, key) { b, now -> Plan.report(Plan.offNow(b, now), false, now) }

    fun report(ctx: Context, key: String, on: Boolean) {
        val s = load(ctx, key).current ?: return
        if (!on && (s.state == Session.State.RUNNING || s.state == Session.State.ENDING)) update(ctx, key) { b, now -> Plan.report(b, false, now) }
    }

    private fun intent(ctx: Context, key: String, action: String, code: Int) = PendingIntent.getBroadcast(ctx, code + slot(key),
        Intent(ctx, SessionReceiver::class.java).setAction("$ACTION.$action").putExtra("key", key),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun open(ctx: Context) = PendingIntent.getActivity(ctx, 30,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun exact(ctx: Context) = Build.VERSION.SDK_INT < 31 || ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun render(ctx: Context, key: String, book: Sessions, now: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val alarm = intent(ctx, key, "alarm", 40)
        val name = Heaters.prefix(ctx, key)
        val f = Choices.fahrenheit(ctx)
        val at = Plan.nextAlarm(book)
        when {
            at == null -> am.cancel(alarm)
            exact(ctx) -> am.setAlarmClock(AlarmManager.AlarmClockInfo(maxOf(at, now + 1000), open(ctx)), alarm)
            else -> am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(at, now + 1000), alarm)
        }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val s = book.current
        if (s?.state == Session.State.PROMPTED) {
            val n = builder(ctx, true).setContentTitle(name + "Start heating?")
                .setContentText("Auto at ${targetText(s.target, f)} for ${duration(s.minutes)}, off when it ends. Unlock to start.")
                .setTimeoutAfter(maxOf(1L, s.startAt + Plan.WINDOW - now)).setOngoing(false)
                .addAction(NotificationCompat.Action.Builder(0, "Start", intent(ctx, key, "confirm", 41)).setAuthenticationRequired(true).build())
                .addAction(0, "Skip", intent(ctx, key, "skip", 42))
            post(ctx, PROMPT + slot(key), n)
        } else nm.cancel(PROMPT + slot(key))
        if (s?.state == Session.State.RUNNING || s?.state == Session.State.ENDING) {
            val n = builder(ctx, false).setOngoing(true).setOnlyAlertOnce(true)
                .setContentTitle(if (s.state == Session.State.ENDING) "${name}Turning off…" else "${name}Heating to ${targetText(s.target, f)} · off at ${clock(s.endAt / 1000)}")
                .setContentText(if (s.state == Session.State.ENDING) s.note.ifEmpty { "Sending off to the heater" } else "Timer started ${clock(s.confirmedAt / 1000)}")
                .setWhen(s.endAt).setShowWhen(true).setUsesChronometer(s.state == Session.State.RUNNING).setChronometerCountDown(true)
                .addAction(0, "Turn off now", intent(ctx, key, "off", 43))
            if (s.state == Session.State.RUNNING) n.addAction(0, "+15 min", intent(ctx, key, "extend", 44))
            post(ctx, RUNNING + slot(key), n)
        } else nm.cancel(RUNNING + slot(key))
        val last = book.past.firstOrNull()
        val p = prefs(ctx, key)
        if (s == null && last != null && p.getLong("told", 0) != last.id) {
            p.edit().putLong("told", last.id).apply()
            when {
                last.state == Session.State.FAILED -> notify(ctx, key, RESULT, true, name + "Check the heater", "${last.note}. The timer could not confirm it is off.")
                last.state == Session.State.DONE && last.note == "Off confirmed" -> notify(ctx, key, RESULT, false, name + "Heater off", "Timer ended at ${clock(last.endAt / 1000)}. Off confirmed by the heater.")
                last.state == Session.State.SKIPPED && last.note != "Skipped" -> notify(ctx, key, RESULT, false, name + "Timer skipped", "Heating at ${clock(last.startAt / 1000)} wasn’t confirmed.")
            }
        }
        ControlsWidget.render(ctx)
    }

    private fun builder(ctx: Context, urgent: Boolean): NotificationCompat.Builder {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("alerts", "Timer prompts and problems", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel("running", "Running timer", NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(ctx, if (urgent) "alerts" else "running").setSmallIcon(R.drawable.ic_heat)
            .setContentIntent(open(ctx)).setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(if (urgent) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
    }

    private fun notify(ctx: Context, key: String, id: Int, urgent: Boolean, title: String, text: String) =
        post(ctx, id + slot(key), builder(ctx, urgent).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true))

    private fun post(ctx: Context, id: Int, n: NotificationCompat.Builder) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        ctx.getSystemService(NotificationManager::class.java).notify(id, n.build())
    }
}

internal fun duration(minutes: Int) = when {
    minutes < 60 -> "$minutes\u00A0min"
    minutes % 60 == 0 -> "${minutes / 60}\u00A0h"
    else -> "${minutes / 60}\u00A0h ${minutes % 60}\u00A0min"
}

class SessionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action.orEmpty().removePrefix(HeatTimer.ACTION + ".")
        val ctx = context.applicationContext
        // Boot and clock changes carry no heater: reconcile every one.
        val keys = intent.getStringExtra("key")?.let { listOf(it) } ?: Heaters.keys(ctx)
        val pending = goAsync()
        thread {
            try { keys.forEach { HeatTimer.step(ctx, it, action) } } finally { pending.finish() }
        }
    }
}
