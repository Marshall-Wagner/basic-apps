package dev.montb.basicphone.incall

import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.VideoProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Observable snapshot of the current call for the in-call UI. */
data class CallUiState(
    val active: Boolean = false,
    val callState: Int = Call.STATE_NEW,
    val displayName: String = "",
    val muted: Boolean = false,
    val route: Int = CallAudioState.ROUTE_EARPIECE,
    val supportedRouteMask: Int = 0,
    val accountId: String? = null,       // which SIM the call is on (PhoneAccountHandle id)
    val verificationStatus: Int = -1     // STIR/SHAKEN result (Connection.VERIFICATION_STATUS_*)
)

/**
 * Bridges the [CallService] (system-owned) and the [InCallActivity] UI. Holds the live calls,
 * the [CallService] reference (for mute/audio routing) and each call's resolved contact name
 * (looked up off the main thread by the service).
 *
 * Every live call is tracked, not just the latest. With call waiting there are two: the one you
 * are on and one ringing (or on hold). Tracking only one meant the first caller hanging up while
 * a second was ringing cleared the ringing screen and its Answer notification, so the second call
 * couldn't be answered; and a caller's name could carry over onto the next caller.
 */
object CallManager {

    private val _state = MutableStateFlow(CallUiState())
    val state: StateFlow<CallUiState> = _state

    var service: CallService? = null
    private val calls = ArrayList<Call>()
    private val names = HashMap<Call, String>()
    // Whether the current call was already auto-routed to a connected Bluetooth device (e.g. the
    // car). Done once per call so a later manual route change (earpiece/speaker) sticks.
    private var autoRoutedBt = false

    /**
     * The call the screen is about: a ringing call first (so a waiting call can be answered),
     * then the one you are talking on, then one being placed, then one on hold.
     */
    @Suppress("DEPRECATION")
    private val call: Call?
        get() {
            fun latest(vararg states: Int) = calls.lastOrNull { it.state in states }
            return latest(Call.STATE_RINGING)
                ?: latest(Call.STATE_ACTIVE)
                ?: latest(Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_SELECT_PHONE_ACCOUNT, Call.STATE_NEW)
                ?: latest(Call.STATE_HOLDING)
                ?: calls.lastOrNull()
        }

    private val callback = object : Call.Callback() {
        override fun onStateChanged(c: Call, newState: Int) = refresh()
        override fun onDetailsChanged(c: Call, details: Call.Details) = refresh()
    }

    fun addCall(c: Call) {
        if (c in calls) return
        if (calls.isEmpty()) autoRoutedBt = false
        calls += c
        c.registerCallback(callback)
        refresh()
    }

    /**
     * A call ended. Only that call goes: a call still ringing or on hold carries on. A call left
     * on hold is resumed once it is the only one, so you are back with the first caller instead
     * of a silent screen.
     */
    @Suppress("DEPRECATION")
    fun removeCall(c: Call) {
        c.unregisterCallback(callback)
        calls.remove(c)
        names.remove(c)
        val left = calls.singleOrNull()
        if (left != null && left.state == Call.STATE_HOLDING) left.unhold()
        refresh()
    }

    /** Whether any call is still ringing (so its incoming-call notification must stay). */
    @Suppress("DEPRECATION")
    fun hasRingingCall(): Boolean = calls.any { it.state == Call.STATE_RINGING }

    /** [c]'s contact name, resolved off the main thread by CallService. Kept per call. */
    fun setContactName(c: Call, name: String) {
        if (c !in calls) return
        names[c] = name
        refresh()
    }

    fun onAudioChanged(audio: CallAudioState) {
        _state.update {
            it.copy(
                muted = audio.isMuted,
                route = audio.route,
                supportedRouteMask = audio.supportedRouteMask
            )
        }
        // Auto-route to a connected Bluetooth device (e.g. the car) the first time it becomes
        // available, so a call placed or answered in the car goes to the car stereo instead of
        // the phone earpiece. Only once per call, after that, a manual route change sticks.
        // (No-op if the system already routed to Bluetooth, since route == ROUTE_BLUETOOTH.)
        if (!autoRoutedBt &&
            (audio.supportedRouteMask and CallAudioState.ROUTE_BLUETOOTH) != 0 &&
            audio.route != CallAudioState.ROUTE_BLUETOOTH
        ) {
            autoRoutedBt = true
            route(CallAudioState.ROUTE_BLUETOOTH)
        }
    }

    fun answer() {
        call?.answer(VideoProfile.STATE_AUDIO_ONLY)
    }

    fun hangup() {
        val c = call ?: return
        @Suppress("DEPRECATION")
        if (c.state == Call.STATE_RINGING) c.reject(false, null) else c.disconnect()
    }

    fun toggleMute() {
        service?.setMuted(!_state.value.muted)
    }

    @Suppress("DEPRECATION")
    fun route(route: Int) {
        service?.setAudioRoute(route)
    }

    /**
     * Sends a DTMF touch-tone for the given key (0-9, *, #) on the live call. Used for
     * voicemail PINs and "press 1 for…" IVR menus. We play then immediately stop the
     * tone, which is the standard tap behavior.
     */
    fun playDtmf(digit: Char) {
        val c = call ?: return
        c.playDtmfTone(digit)
        c.stopDtmfTone()
    }

    /**
     * Sends a whole DTMF string (e.g. a saved voicemail PIN like "1234#") on demand,
     * the reliable manual alternative to post-dial ",,,PIN#" auto-send, which Telecom
     * doesn't always replay. The user taps "Send PIN" once the greeting is done, so
     * timing is never a problem. A short gap between tones keeps them distinct.
     */
    fun sendDtmfSequence(digits: String) {
        val c = call ?: return
        for (ch in digits) {
            if (ch == ',') { Thread.sleep(300); continue }  // optional pause in the string
            c.playDtmfTone(ch)
            c.stopDtmfTone()
            Thread.sleep(120)
        }
    }

    @Suppress("DEPRECATION")
    private fun refresh() {
        val c = call
        if (c == null) {
            _state.update { it.copy(active = false, callState = Call.STATE_DISCONNECTED) }
            return
        }
        val details = c.details
        val number = details.handle?.schemeSpecificPart
        val name = names[c]?.takeIf { it.isNotBlank() }
            ?: details.callerDisplayName?.takeIf { it.isNotBlank() }   // carrier label (e.g. "Scam Likely") arrives here
            ?: number
            ?: "Unknown"
        val accountId = details.accountHandle?.id
        val verification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            details.callerNumberVerificationStatus
        } else -1
        _state.update {
            it.copy(
                active = true,
                callState = c.state,
                displayName = name,
                accountId = accountId,
                verificationStatus = verification
            )
        }
    }
}
