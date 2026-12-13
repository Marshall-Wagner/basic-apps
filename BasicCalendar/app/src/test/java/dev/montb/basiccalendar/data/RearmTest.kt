package dev.montb.basiccalendar.data

import dev.montb.basiccalendar.data.Rearm.Plan
import dev.montb.basiccalendar.data.Rearm.Slot
import dev.montb.basiccalendar.data.Rearm.SnoozePlan
import org.junit.Assert.assertEquals
import org.junit.Test

/** Unit tests for [Rearm]: what re-arming does with each event's reminder and snooze. */
class RearmTest {

    private val now = 1_765_000_000_000L
    private val minute = 60_000L

    private val event = CalendarEvent(year = 2026, month = 6, day = 15, hour = 10, minute = 0, zoneId = "UTC")

    // --- where an instant stands ---

    @Test
    fun nothingStoredIsNone() {
        assertEquals(Slot.NONE, Rearm.classify(null, now))
    }

    @Test
    fun aFutureInstantIsPending() {
        assertEquals(Slot.PENDING, Rearm.classify(now + 1, now))
    }

    @Test
    fun anInstantJustPassedIsStillFiringNotMissed() {
        assertEquals(Slot.FIRING, Rearm.classify(now, now))
        assertEquals(Slot.FIRING, Rearm.classify(now - Rearm.GRACE_MS, now))
    }

    @Test
    fun anInstantPastTheGraceIsMissed() {
        assertEquals(Slot.MISSED, Rearm.classify(now - Rearm.GRACE_MS - 1, now))
    }

    // --- the reminder ---

    @Test
    fun aReminderSwitchedOffOrASilentEventIsCancelled() {
        assertEquals(Plan.CANCEL, Rearm.plan(event.copy(enabled = false), now + minute, now))
        assertEquals(Plan.CANCEL, Rearm.plan(event.copy(notify = false), now + minute, now))
    }

    @Test
    fun aReminderNeverArmedIsWorkedOutAndArmed() {
        assertEquals(Plan.ARM, Rearm.plan(event, null, now))
    }

    @Test
    fun aReminderStillToComeIsReArmedForTheSameInstantNotRecomputed() {
        // Recomputing would lose a reminder deliberately moved to the event's start.
        assertEquals(Plan.KEEP, Rearm.plan(event, now + 15 * minute, now))
    }

    @Test
    fun aReminderRingingRightNowIsLeftToTheReceiver() {
        assertEquals(Plan.LEAVE, Rearm.plan(event, now - 30_000, now))
    }

    @Test
    fun aReminderWhoseTimeWentByUnrungIsReportedMissed() {
        assertEquals(Plan.MISSED, Rearm.plan(event, now - 60 * minute, now))
    }

    // --- snoozes ---

    @Test
    fun aSnoozeSurvivesReArmingEvenWhenTheReminderIsCancelled() {
        assertEquals(Plan.CANCEL, Rearm.plan(event.copy(enabled = false), null, now))
        assertEquals(SnoozePlan.ARM, Rearm.planSnooze(now + 9 * minute, now))
    }

    @Test
    fun aSnoozeRingingNowIsLeftAloneAndOneThatWentByIsMissed() {
        assertEquals(SnoozePlan.NONE, Rearm.planSnooze(null, now))
        assertEquals(SnoozePlan.LEAVE, Rearm.planSnooze(now - 10_000, now))
        assertEquals(SnoozePlan.MISSED, Rearm.planSnooze(now - 45 * minute, now))
    }
}
