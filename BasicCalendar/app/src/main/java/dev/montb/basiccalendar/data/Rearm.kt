package dev.montb.basiccalendar.data

/**
 * What to do with each event's reminder when everything is re-armed: after a reboot, after the
 * ROM force-stopped the app (which wipes its pending alarms), on a clock or time-zone change, and
 * every time the app opens. Pure, no Android, so it is unit-tested (RearmTest).
 */
internal object Rearm {

    /**
     * How long after its time a reminder still counts as ringing now rather than missed. Covers
     * AlarmManager delivering a moment late and the app being opened just as a reminder fires;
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
        /** Reminder switched off, or a silent event: make sure nothing is armed. */
        CANCEL,
        /** Armed for a time still to come: arm that same instant again. Recomputing could lose a
         *  reminder that was deliberately moved to the event's start (see CalendarEvent.nextTrigger). */
        KEEP,
        /** Nothing armed yet: work out the next reminder and arm it. */
        ARM,
        /** Ringing right now: leave it to EventReceiver. */
        LEAVE,
        /** Its time went by unrung (phone off, app force-stopped): report it, then arm what comes
         *  next, the event's own start if that is still ahead. */
        MISSED
    }

    /** The reminder of [event], last armed for [armedFor]. */
    fun plan(event: CalendarEvent, armedFor: Long?, now: Long): Plan {
        if (!event.enabled || !event.notify) return Plan.CANCEL
        return when (classify(armedFor, now)) {
            Slot.NONE -> Plan.ARM
            Slot.PENDING -> Plan.KEEP
            Slot.FIRING -> Plan.LEAVE
            Slot.MISSED -> Plan.MISSED
        }
    }

    enum class SnoozePlan { NONE, ARM, LEAVE, MISSED }

    /** A snooze due at [at], kept apart from the event's own schedule. */
    fun planSnooze(at: Long?, now: Long): SnoozePlan = when (classify(at, now)) {
        Slot.NONE -> SnoozePlan.NONE
        Slot.PENDING -> SnoozePlan.ARM
        Slot.FIRING -> SnoozePlan.LEAVE
        Slot.MISSED -> SnoozePlan.MISSED
    }
}
