package it.caldo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.*
import java.time.format.DateTimeFormatter

internal class TimerUi(val book: Sessions, val exact: Boolean, val autoOff: Int,
    val schedule: (Long,Int,Int)->Unit, val edit: (Long,Int,Int)->Unit, val cancel: ()->Unit,
    val setAutoOff: (Int)->Unit, val offNow: ()->Unit, val fixAlarms: ()->Unit)

private val Well = Color(0xff2b2c2f)
private val Selected = Color(0xff38281f)

private fun hm(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
private fun day(millis: Long): String {
    val d = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
    return when (d) {
        LocalDate.now() -> "Today"
        LocalDate.now().plusDays(1) -> "Tomorrow"
        else -> d.format(DateTimeFormatter.ofPattern("EEE d"))
    }
}

/** The value shown on the Heat timer row, in the same "value ›" form as Sleep timer. */
internal fun timerValue(s: Session?) = when (s?.state) {
    null -> "Off"
    Session.State.SCHEDULED -> "${day(s.startAt)} ${hm(s.startAt)}"
    Session.State.PROMPTED -> "Waiting"
    Session.State.RUNNING -> "Off ${hm(s.endAt)}"
    else -> "Turning off"
}

/** Same shape as the Sleep timer row. */
@Composable internal fun TimerRow(timers: TimerUi, create: (() -> Unit)? = null, edit: (Session) -> Unit) {
    val s = timers.book.current
    val live = s?.state == Session.State.RUNNING || s?.state == Session.State.ENDING
    Row(Modifier.fillMaxWidth().clickable(enabled = s != null || create != null) { if (s != null) edit(s) else create?.invoke() }
        .padding(horizontal = 20.dp).height(55.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph("Timer", if (live) Orange else Dim)
        Text("Heat timer", Modifier.padding(start = 16.dp).weight(1f))
        Text(timerValue(s) + "  ›", color = if (live) Orange else Dim, maxLines = 1, softWrap = false)
    }
}

/** A tile in the style of the mode buttons. */
@Composable internal fun Tile(label: String, selected: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val style = RoundedCornerShape(19.dp)
    Box(modifier.clip(style).background(if (selected) Selected else Well)
        .then(if (selected) Modifier.border(1.dp, Orange.copy(.7f), style) else Modifier)
        .clickable(enabled = enabled && !selected, onClick = onClick).padding(vertical = 13.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = if (selected) Orange else if (enabled) Dim else Dim.copy(.4f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/** A value between round − and + buttons, as on the dial. */
@Composable private fun Stepper(label: String, value: String, minus: Boolean, plus: Boolean, down: () -> Unit, up: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Text(label, color = Dim, fontSize = 13.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Step("−", minus, Well, down)
            Text(value, Modifier.weight(1f), color = Paper, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 1, softWrap = false)
            Step("+", plus, Well, up)
        }
    }
}

private fun less(m: Int, none: Boolean) = when { m == 0 -> 0; m <= Plan.MINUTES.first -> if (none) 0 else m; m > 60 -> m - 15; else -> m - 5 }
private fun more(m: Int) = when { m == 0 -> 30; m >= 60 -> m + 15; else -> m + 5 }.coerceAtMost(Plan.MINUTES.last)

@Composable internal fun MinutesStepper(label: String, minutes: Int, allowNone: Boolean = false, change: (Int) -> Unit) =
    Stepper(label, if (minutes == 0) "Never" else duration(minutes), minutes > 0 && (allowNone || minutes > Plan.MINUTES.first),
        minutes < Plan.MINUTES.last, { change(less(minutes, allowNone)) }, { change(more(minutes)) })

@Composable internal fun MonitorLimit(minutes: Int) {
    val limit = LocalContext.current.devicePrefs().getInt("monitor_limit", 0)
    if (limit > 0 && (minutes == 0 || minutes > limit))
        Text("The home monitor stops it after ${duration(limit)}.", color = Dim, fontSize = 13.sp)
}

@Composable internal fun PlanDialog(session: Session?, heater: Heater?, canStartNow: Boolean, timers: TimerUi,
    startNow: (Int,Int) -> Unit, close: () -> Unit) {
    val running = session?.state == Session.State.RUNNING
    val zone = ZoneId.systemDefault()
    var now by remember { mutableStateOf(session == null && canStartNow) }
    var at by remember { mutableLongStateOf(session?.startAt ?: ((System.currentTimeMillis() / 900_000L + 2) * 900_000L)) }
    var minutes by remember { mutableIntStateOf(session?.minutes ?: timers.autoOff.takeIf { it > 0 } ?: 120) }
    var target by remember { mutableIntStateOf(session?.target ?: heater?.target ?: 20) }
    val clock = Instant.ofEpochMilli(at).atZone(zone)
    fun dayShift(days: Long) { at = LocalDate.now(zone).plusDays(days).atTime(clock.toLocalTime()).atZone(zone).toInstant().toEpochMilli() }
    val past = !now && !running && at < System.currentTimeMillis() - 60_000
    val endsAt = if (running) session.confirmedAt + minutes * 60_000L else System.currentTimeMillis() + minutes * 60_000L
    AlertDialog(onDismissRequest = close,
        title = { Text(if (running) "Heating to ${targetText(session.target, LocalF.current)}" else "Heat timer") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (!running) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tile("Now", now, Modifier.weight(1f), enabled = session == null && canStartNow) { now = true }
                    Tile("Later", !now, Modifier.weight(1f)) { now = false }
                }
                if (!now) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val today = clock.toLocalDate() == LocalDate.now(zone)
                        Tile("Today", today, Modifier.weight(1f)) { dayShift(0) }
                        Tile("Tomorrow", clock.toLocalDate() == LocalDate.now(zone).plusDays(1), Modifier.weight(1f)) { dayShift(1) }
                    }
                    Stepper("Start", hm(at), true, true, { at -= 15 * 60_000L }, { at += 15 * 60_000L })
                }
            }
            MinutesStepper(if (running) "Total" else "Heat for", minutes) { minutes = it }
            if (!running) Stepper("Auto target", targetText(target, LocalF.current), target > Plan.TARGETS.first, target < Plan.TARGETS.last, { target-- }, { target++ })
            Text(when {
                past -> "That time has passed."
                now || running -> "Off at ${hm(endsAt)}"
                else -> "Asks at ${hm(at)} · off ${duration(minutes)} after Start"
            }, color = if (past) Orange else Dim, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            MonitorLimit(minutes)
            if (!timers.exact) TextButton(timers.fixAlarms) { Text("Allow exact alarms") }
            if (session != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ timers.cancel(); close() }) { Text(if (running) "Remove timer" else "Delete") }
                if (running) TextButton({ timers.offNow(); close() }) { Text("Turn off now") }
            }
        } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
        confirmButton = { Button({
            when {
                now && session == null -> startNow(minutes, target)
                session != null -> timers.edit(if (running) session.startAt else at, minutes, target)
                else -> timers.schedule(at, minutes, target)
            }
            close()
        }, enabled = !past && Plan.valid(minutes, target)) { Text(if (now && session == null) "Start" else "Save") } })
}
