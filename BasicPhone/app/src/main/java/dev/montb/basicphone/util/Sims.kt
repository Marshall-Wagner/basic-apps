package dev.montb.basicphone.util

import android.content.Context
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager

/** One active SIM: its subscription id, physical slot, and carrier name. */
data class SimInfo(val subId: Int, val slotIndex: Int, val carrier: String)

/** SIM/carrier lookups via SubscriptionManager + TelecomManager. Needs READ_PHONE_STATE. */
object Sims {

    fun active(context: Context): List<SimInfo> {
        val sm = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
        return try {
            sm.activeSubscriptionInfoList?.map { info ->
                SimInfo(
                    subId = info.subscriptionId,
                    slotIndex = info.simSlotIndex,
                    carrier = info.carrierName?.toString()?.takeIf { it.isNotBlank() }
                        ?: "SIM ${info.simSlotIndex + 1}"
                )
            } ?: emptyList()
        } catch (e: SecurityException) {
            emptyList()
        }
    }

    fun carrierForSub(context: Context, subId: Int): String? =
        active(context).firstOrNull { it.subId == subId }?.carrier

    /**
     * The SIM (subId) a phone account belongs to: a call-log PHONE_ACCOUNT_ID, or a call's
     * PhoneAccountHandle id. That id is the subId on most builds, but the SIM's ICCID on Android 8
     * to 10 and some OEM builds, which treating it as a subId never matched: calls went out on the
     * default SIM, carrier labels were missing, and "Send PIN" used the wrong SIM's PIN.
     */
    fun subIdForAccount(context: Context, accountId: String?): Int? {
        accountId ?: return null
        val subs = subscriptions(context)
        accountId.toIntOrNull()?.let { id -> if (subs.any { it.subscriptionId == id }) return id }
        subs.firstOrNull { info ->
            runCatching { info.iccId }.getOrNull()?.takeIf { it.isNotEmpty() } == accountId
        }?.let { return it.subscriptionId }
        // Last resort (Android 10 hides the ICCID): the account's place among this phone's SIM
        // accounts matches the SIM's slot order.
        val handles = phoneAccounts(context)
        val index = handles.indexOfFirst { it.id == accountId }
        val bySlot = subs.sortedBy { it.simSlotIndex }
        return if (index >= 0 && handles.size == bySlot.size) bySlot[index].subscriptionId else null
    }

    fun carrierForAccount(context: Context, accountId: String?): String? =
        subIdForAccount(context, accountId)?.let { carrierForSub(context, it) }

    /** Carrier names keyed by every account id form in use (subId and the handles' own ids), so
     *  a long call log can label its rows without a lookup per row. */
    fun carriersByAccount(context: Context): Map<String, String> {
        val sims = active(context)
        val out = HashMap<String, String>()
        sims.forEach { out[it.subId.toString()] = it.carrier }
        phoneAccounts(context).forEach { h ->
            val sub = subIdForAccount(context, h.id)
            sims.firstOrNull { it.subId == sub }?.let { out[h.id] = it.carrier }
        }
        return out
    }

    /** PhoneAccountHandle for placing a call on a specific SIM (subId). */
    fun handleForSub(context: Context, subId: Int): PhoneAccountHandle? =
        phoneAccounts(context).firstOrNull { subIdForAccount(context, it.id) == subId }

    private fun phoneAccounts(context: Context): List<PhoneAccountHandle> = try {
        context.getSystemService(TelecomManager::class.java)?.callCapablePhoneAccounts.orEmpty()
    } catch (e: SecurityException) {
        emptyList()
    }

    private fun subscriptions(context: Context) = try {
        context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty()
    } catch (e: SecurityException) {
        emptyList()
    }
}
