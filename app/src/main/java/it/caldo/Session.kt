package it.caldo

import kotlinx.serialization.Serializable

/**
 * A one-off heat session: a target held for a number of minutes, then off.
 * A scheduled session never starts heat by itself: at its start time the phone asks,
 * and the countdown runs from the moment the person confirms.
 * Pure logic, times in epoch milliseconds, so it can be tested without Android.
 */
@Serializable
internal data class Session(
    val id: Long,
    val startAt: Long,
    val minutes: Int,
    val target: Int,
    val state: State = State.SCHEDULED,
    val confirmedAt: Long = 0,
    val endAt: Long = 0,
    val retryAt: Long = 0,
    val attempts: Int = 0,
    val note: String = "",
) {
    enum class State { SCHEDULED, PROMPTED, RUNNING, ENDING, DONE, FAILED, CANCELLED, SKIPPED }
    val active get() = state in setOf(State.SCHEDULED, State.PROMPTED, State.RUNNING, State.ENDING)
}

@Serializable
internal data class Sessions(val current: Session? = null, val past: List<Session> = emptyList())

internal object Plan {
    const val MINUTE = 60_000L
    /** How long a start prompt stays open before the session counts as skipped. */
    const val WINDOW = 30 * MINUTE
    /** A heater report this soon after confirming may predate the start command. */
    const val GRACE = MINUTE
    val RETRIES = listOf(1L, 3L, 10L)
    val MINUTES = 5..480
    val TARGETS = 1..37

    fun valid(minutes: Int, target: Int) = minutes in MINUTES && target in TARGETS

    fun schedule(book: Sessions, now: Long, startAt: Long, minutes: Int, target: Int): Sessions {
        require(valid(minutes, target) && startAt >= now - MINUTE)
        require(book.current?.active != true) { "A session is already planned." }
        return book.copy(current = Session(now, startAt, minutes, target))
    }

    /** Heat was started and confirmed by the heater while the person was present. */
    fun startedNow(book: Sessions, now: Long, minutes: Int, target: Int): Sessions {
        require(valid(minutes, target))
        val prior = book.current?.takeIf { it.active }?.let { it.copy(state = Session.State.CANCELLED, note = "Replaced") }
        return archive(book.copy(current = Session(now, now, minutes, target, Session.State.RUNNING, now, now + minutes * MINUTE)), prior)
    }

    fun edit(book: Sessions, now: Long, startAt: Long, minutes: Int, target: Int): Sessions {
        val s = book.current ?: return book
        require(valid(minutes, target))
        val next = when (s.state) {
            Session.State.SCHEDULED, Session.State.PROMPTED -> {
                require(startAt >= now - MINUTE)
                s.copy(startAt = startAt, minutes = minutes, target = target,
                    state = Session.State.SCHEDULED)
            }
            Session.State.RUNNING -> {
                val end = s.confirmedAt + minutes * MINUTE
                if (end <= now) s.copy(minutes = minutes, target = target, endAt = now, state = Session.State.ENDING, retryAt = now)
                else s.copy(minutes = minutes, target = target, endAt = end)
            }
            else -> s
        }
        return book.copy(current = next)
    }

    fun extend(book: Sessions, now: Long, add: Int): Sessions {
        val s = book.current?.takeIf { it.state == Session.State.RUNNING } ?: return book
        return edit(book, now, s.startAt, (s.minutes + add).coerceAtMost(MINUTES.last), s.target)
    }

    /** Removes the plan. A running heater keeps running without an automatic off. */
    fun cancel(book: Sessions): Sessions = finish(book, Session.State.CANCELLED, "Cancelled")

    fun skip(book: Sessions): Sessions =
        if (book.current?.state in setOf(Session.State.SCHEDULED, Session.State.PROMPTED)) finish(book, Session.State.SKIPPED, "Skipped") else book

    fun offNow(book: Sessions, now: Long): Sessions {
        val s = book.current?.takeIf { it.state == Session.State.RUNNING || it.state == Session.State.ENDING } ?: return book
        return book.copy(current = s.copy(state = Session.State.ENDING, endAt = minOf(s.endAt, now), retryAt = now))
    }

    fun confirm(book: Sessions, now: Long): Sessions {
        val s = book.current ?: return book
        if (s.state != Session.State.SCHEDULED && s.state != Session.State.PROMPTED) return book
        if (now < s.startAt - MINUTE || now > s.startAt + WINDOW) return book
        return book.copy(current = s.copy(state = Session.State.RUNNING, confirmedAt = now, endAt = now + s.minutes * MINUTE))
    }

    /** The heater reported its power. Any off that came first wins: the session ends and never restarts heat. */
    fun report(book: Sessions, on: Boolean, at: Long): Sessions {
        val s = book.current ?: return book
        if (on || at < s.confirmedAt + GRACE) return book
        return when (s.state) {
            Session.State.RUNNING -> finish(book, Session.State.DONE, "Turned off before the timer")
            Session.State.ENDING -> finish(book, Session.State.DONE, "Off confirmed")
            else -> book
        }
    }

    fun offResult(book: Sessions, now: Long, result: OffResult): Sessions {
        val s = book.current?.takeIf { it.state == Session.State.ENDING } ?: return book
        if (result == OffResult.CONFIRMED) return finish(book, Session.State.DONE, "Off confirmed")
        val wait = RETRIES.getOrNull(s.attempts)
        if (wait == null) return finish(book, Session.State.FAILED,
            if (result == OffResult.UNSEEN) "Off sent, no confirmation" else "Heater unreachable")
        return book.copy(current = s.copy(attempts = s.attempts + 1, retryAt = now + wait * MINUTE,
            note = if (result == OffResult.UNSEEN) "Off sent, waiting for confirmation" else "Heater unreachable, retrying"))
    }

    /** Moves a session forward to where it should be at [now]. Safe to call any time, for example after a reboot. */
    fun reconcile(book: Sessions, now: Long): Sessions {
        val s = book.current ?: return book
        return when (s.state) {
            Session.State.SCHEDULED, Session.State.PROMPTED -> when {
                now > s.startAt + WINDOW -> finish(book, Session.State.SKIPPED, "Not confirmed in time")
                now >= s.startAt -> book.copy(current = s.copy(state = Session.State.PROMPTED))
                else -> book
            }
            Session.State.RUNNING -> if (now >= s.endAt) book.copy(current = s.copy(state = Session.State.ENDING, retryAt = now)) else book
            else -> book
        }
    }

    /** When the phone has to wake next for this session, or null. */
    fun nextAlarm(book: Sessions): Long? {
        val s = book.current ?: return null
        return when (s.state) {
            Session.State.SCHEDULED -> s.startAt
            Session.State.PROMPTED -> s.startAt + WINDOW + 1
            Session.State.RUNNING -> s.endAt
            Session.State.ENDING -> s.retryAt
            else -> null
        }
    }

    /** Off is due now. */
    fun offDue(book: Sessions, now: Long) = book.current?.let { it.state == Session.State.ENDING && it.retryAt <= now } == true

    private fun finish(book: Sessions, state: Session.State, note: String): Sessions {
        val s = book.current?.takeIf { it.active } ?: return book
        return archive(book.copy(current = null), s.copy(state = state, note = note))
    }

    private fun archive(book: Sessions, done: Session?) =
        if (done == null) book else book.copy(past = (listOf(done) + book.past).take(20))
}
