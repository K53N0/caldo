package it.caldo

import it.caldo.Session.State
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class SessionTest {
    private val m = Plan.MINUTE
    private val t0 = 1_800_000_000_000L
    private fun planned(start: Long = t0 + 60 * m, minutes: Int = 90) = Plan.schedule(Sessions(), t0, start, minutes, 21)

    @Test fun scheduleWaitsForStart() {
        val b = planned()
        assertEquals(State.SCHEDULED, b.current!!.state)
        assertEquals(t0 + 60 * m, Plan.nextAlarm(b))
        assertEquals(State.SCHEDULED, Plan.reconcile(b, t0 + 59 * m).current!!.state)
    }

    @Test fun neverStartsWithoutConfirmation() {
        val b = Plan.reconcile(planned(), t0 + 60 * m)
        assertEquals(State.PROMPTED, b.current!!.state)
        assertFalse(Plan.offDue(b, t0 + 60 * m))
        val missed = Plan.reconcile(b, t0 + 60 * m + Plan.WINDOW + 1)
        assertNull(missed.current)
        assertEquals(State.SKIPPED, missed.past.first().state)
    }

    @Test fun countdownFromConfirmation() {
        val b = Plan.confirm(Plan.reconcile(planned(), t0 + 60 * m), t0 + 72 * m)
        val s = b.current!!
        assertEquals(State.RUNNING, s.state)
        assertEquals(t0 + 72 * m + 90 * m, s.endAt)
        assertEquals(s.endAt, Plan.nextAlarm(b))
    }

    @Test fun confirmOutsideWindowIgnored() {
        assertEquals(State.SCHEDULED, Plan.confirm(planned(), t0).current!!.state)
        val late = Plan.confirm(Plan.reconcile(planned(), t0 + 60 * m), t0 + 60 * m + Plan.WINDOW + m)
        assertNotEquals(State.RUNNING, late.current?.state)
    }

    @Test fun endsThenConfirmsOff() {
        var b = Plan.startedNow(Sessions(), t0, 30, 20)
        b = Plan.reconcile(b, t0 + 30 * m)
        assertTrue(Plan.offDue(b, t0 + 30 * m))
        b = Plan.offResult(b, t0 + 30 * m, OffResult.CONFIRMED)
        assertNull(b.current)
        assertEquals("Off confirmed", b.past.first().note)
    }

    @Test fun unreachableRetriesThenFails() {
        var b = Plan.reconcile(Plan.startedNow(Sessions(), t0, 30, 20), t0 + 30 * m)
        var now = t0 + 30 * m
        for (wait in Plan.RETRIES) {
            b = Plan.offResult(b, now, OffResult.UNREACHABLE)
            assertEquals(State.ENDING, b.current!!.state)
            assertEquals(now + wait * m, Plan.nextAlarm(b))
            assertFalse(Plan.offDue(b, now))
            now += wait * m
            assertTrue(Plan.offDue(b, now))
        }
        b = Plan.offResult(b, now, OffResult.UNREACHABLE)
        assertEquals(State.FAILED, b.past.first().state)
        assertEquals("Heater unreachable", b.past.first().note)
    }

    @Test fun earlierOffWins() {
        var b = Plan.startedNow(Sessions(), t0, 120, 20)
        b = Plan.report(b, false, t0 + 10 * 1000)
        assertEquals("A report from before the start is ignored", State.RUNNING, b.current!!.state)
        b = Plan.report(b, false, t0 + 40 * m)
        assertNull(b.current)
        assertEquals("Turned off before the timer", b.past.first().note)
        assertNull(Plan.nextAlarm(b))
    }

    @Test fun editAndExtendRunning() {
        var b = Plan.startedNow(Sessions(), t0, 60, 20)
        b = Plan.extend(b, t0 + 10 * m, 15)
        assertEquals(t0 + 75 * m, b.current!!.endAt)
        b = Plan.edit(b, t0 + 50 * m, t0, 30, 20)
        assertEquals("Shortening past now turns off at once", State.ENDING, b.current!!.state)
        assertTrue(Plan.offDue(b, t0 + 50 * m))
    }

    @Test fun editScheduledAndCancel() {
        var b = Plan.edit(planned(), t0, t0 + 120 * m, 45, 19)
        assertEquals(t0 + 120 * m, b.current!!.startAt)
        assertEquals(45, b.current!!.minutes)
        b = Plan.cancel(b)
        assertNull(b.current)
        assertNull(Plan.nextAlarm(b))
    }

    @Test fun oneActiveSessionAtATime() {
        assertThrows(IllegalArgumentException::class.java) { Plan.schedule(planned(), t0, t0 + 200 * m, 30, 20) }
        val replaced = Plan.startedNow(planned(), t0, 30, 20)
        assertEquals(State.RUNNING, replaced.current!!.state)
        assertEquals("Replaced", replaced.past.first().note)
    }

    @Test fun rejectsBadValues() {
        assertThrows(IllegalArgumentException::class.java) { Plan.schedule(Sessions(), t0, t0, 0, 20) }
        assertThrows(IllegalArgumentException::class.java) { Plan.schedule(Sessions(), t0, t0, 30, 40) }
        assertThrows(IllegalArgumentException::class.java) { Plan.schedule(Sessions(), t0, t0 - 10 * m, 30, 20) }
    }

    @Test fun rebootAfterEndTurnsOff() {
        val b = Plan.reconcile(Plan.startedNow(Sessions(), t0, 30, 20), t0 + 5 * 60 * m)
        assertTrue(Plan.offDue(b, t0 + 5 * 60 * m))
    }

    @Test fun durationIsRealTimeAcrossDst() {
        val zone = ZoneId.of("Europe/Rome")
        val before = ZonedDateTime.of(2027, 3, 28, 1, 30, 0, 0, zone).toInstant().toEpochMilli()
        val b = Plan.startedNow(Sessions(), before, 60, 20)
        val end = java.time.Instant.ofEpochMilli(b.current!!.endAt).atZone(zone)
        assertEquals("01:30 + 60 min is 03:30 after clocks go forward", 3, end.hour)
        assertEquals(30, end.minute)
    }

    @Test fun historyIsBounded() {
        var b = Sessions()
        repeat(30) { b = Plan.cancel(Plan.schedule(b, t0, t0 + m, 30, 20)) }
        assertEquals(20, b.past.size)
    }
}
