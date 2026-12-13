package dev.montb.basicclock.data

import dev.montb.basicclock.data.Rearm.Plan
import dev.montb.basicclock.data.Rearm.Slot
import dev.montb.basicclock.data.Rearm.SnoozePlan
import org.junit.Assert.assertEquals
import org.junit.Test

/** Unit tests for [Rearm]: what re-arming does with each alarm and snooze. */
class RearmTest {

    private val now = 1_765_000_000_000L
    private val minute = 60_000L

    private val oneOff = Alarm(hour = 7, minute = 0, zoneId = "UTC")
    private val weekdays = Alarm(hour = 7, minute = 0, zoneId = "UTC", days = setOf(1, 2, 3, 4, 5))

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
        // AlarmManager can deliver a moment late, and the app can open as an alarm fires.
        assertEquals(Slot.FIRING, Rearm.classify(now, now))
        assertEquals(Slot.FIRING, Rearm.classify(now - Rearm.GRACE_MS, now))
    }

    @Test
    fun anInstantPastTheGraceIsMissed() {
        assertEquals(Slot.MISSED, Rearm.classify(now - Rearm.GRACE_MS - 1, now))
        assertEquals(Slot.MISSED, Rearm.classify(now - 90 * minute, now))
    }

    // --- the regular schedule ---

    @Test
    fun aSwitchedOffAlarmIsCancelledWhateverItWasArmedFor() {
        val off = oneOff.copy(enabled = false)
        assertEquals(Plan.CANCEL, Rearm.plan(off, null, now))
        assertEquals(Plan.CANCEL, Rearm.plan(off, now - 90 * minute, now))
    }

    @Test
    fun anAlarmNeverArmedOrArmedForLaterIsArmed() {
        assertEquals("first run after an update: no record yet", Plan.ARM, Rearm.plan(oneOff, null, now))
        assertEquals(Plan.ARM, Rearm.plan(oneOff, now + 30 * minute, now))
    }

    @Test
    fun anAlarmRingingRightNowIsLeftToTheReceiver() {
        assertEquals(Plan.LEAVE, Rearm.plan(weekdays, now - 30_000, now))
    }

    @Test
    fun aOneOffWhoseTimeWentByUnrungIsSwitchedOffNotMovedToTomorrow() {
        // The phone was off from 06:30 to 08:00 across a 07:00 alarm.
        assertEquals(Plan.MISSED_SWITCH_OFF, Rearm.plan(oneOff, now - 60 * minute, now))
    }

    @Test
    fun aRepeatingAlarmWhoseSlotWentByUnrungIsReportedAndArmedForTheNext() {
        assertEquals(Plan.MISSED_ARM_NEXT, Rearm.plan(weekdays, now - 60 * minute, now))
    }

    // --- snoozes ---

    @Test
    fun aSnoozeFromASwitchedOffOneOffSurvivesReArming() {
        // The bug: a one-off rings and switches itself off, the user snoozes, then opens the app.
        // Re-arming cancels the switched-off alarm's schedule but must keep its snooze.
        val rang = oneOff.copy(enabled = false)
        assertEquals(Plan.CANCEL, Rearm.plan(rang, null, now))
        assertEquals(SnoozePlan.ARM, Rearm.planSnooze(now + 9 * minute, now))
    }

    @Test
    fun noSnoozeMeansNothingToDo() {
        assertEquals(SnoozePlan.NONE, Rearm.planSnooze(null, now))
    }

    @Test
    fun aSnoozeRingingNowIsLeftAlone() {
        assertEquals(SnoozePlan.LEAVE, Rearm.planSnooze(now - 10_000, now))
    }

    @Test
    fun aSnoozeThatWentByWhileThePhoneWasOffIsReportedMissed() {
        assertEquals(SnoozePlan.MISSED, Rearm.planSnooze(now - 45 * minute, now))
    }
}
