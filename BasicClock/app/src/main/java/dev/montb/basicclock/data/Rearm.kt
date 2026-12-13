package dev.montb.basicclock.data

/**
 * What to do with each alarm when everything is re-armed: after a reboot, after the ROM
 * force-stopped the app (which wipes its pending alarms), on a clock or time-zone change, and
 * every time the app opens. Pure, no Android, so it is unit-tested (RearmTest).
 */
internal object Rearm {

    /**
     * How long after its time an alarm still counts as ringing now rather than missed. Covers
     * AlarmManager delivering a moment late and the app being opened just as an alarm fires;
     * a phone that was off across the time takes far longer than this to boot.
     */
    const val GRACE_MS = 2 * 60_000L

    enum class Slot { NONE, PENDING, FIRING, MISSED }

    /** Where a stored instant [at] stands relative to [now]. */
    fun classify(at: Long?, now: Long): Slot = when {
        at == null -> Slot.NONE
        at > now -> Slot.PENDING
        at + GRACE_MS >= now -> Slot.FIRING
        else -> Slot.MISSED
    }

    enum class Plan {
        /** Switched off: make sure nothing is armed. */
        CANCEL,
        /** Arm (or re-arm) the next occurrence. */
        ARM,
        /** Ringing right now: leave it to AlarmReceiver, which re-arms or switches it off. */
        LEAVE,
        /** A one-off whose time went by unrung: report it and switch it off, never move it to tomorrow. */
        MISSED_SWITCH_OFF,
        /** A repeating alarm whose slot went by unrung: report it, then arm the next one. */
        MISSED_ARM_NEXT
    }

    /** The regular schedule of [alarm], last armed for [armedFor]. */
    fun plan(alarm: Alarm, armedFor: Long?, now: Long): Plan {
        if (!alarm.enabled) return Plan.CANCEL
        return when (classify(armedFor, now)) {
            Slot.FIRING -> Plan.LEAVE
            Slot.MISSED -> if (alarm.days.isEmpty()) Plan.MISSED_SWITCH_OFF else Plan.MISSED_ARM_NEXT
            Slot.NONE, Slot.PENDING -> Plan.ARM
        }
    }

    enum class SnoozePlan { NONE, ARM, LEAVE, MISSED }

    /** A snooze due at [at]. Kept apart from the alarm's own schedule, so switching a one-off
     *  alarm off when it first rang does not cancel the snooze taken from it. */
    fun planSnooze(at: Long?, now: Long): SnoozePlan = when (classify(at, now)) {
        Slot.NONE -> SnoozePlan.NONE
        Slot.PENDING -> SnoozePlan.ARM
        Slot.FIRING -> SnoozePlan.LEAVE
        Slot.MISSED -> SnoozePlan.MISSED
    }
}
