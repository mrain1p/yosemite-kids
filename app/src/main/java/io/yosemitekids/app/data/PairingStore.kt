package io.yosemitekids.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/**
 * Both roles: the TV's own pairing token, and the phone's list of paired devices.
 *
 * Rides Google backup and a device-to-device transfer, credentials and all,
 * so a restored phone keeps its TVs and its hub. What that costs when two live
 * phones are restored from one backup is written on [DeviceStores.PAIRING],
 * and it is the owner's open decision (ROADMAP 10.13).
 */
class PairingStore(context: Context) {

    private val prefs = DeviceStores.PAIRING.prefs(context)

    /**
     * What this device IS in the family: a parent administers kid devices, a
     * kid device is administered. Explicit rather than inferred from the
     * paired/approved lists — a freshly reinstalled parent phone has an empty
     * paired list and must not start behaving like a kid device (its search
     * index and master claim ride on this). Set by the first pairing act in
     * either direction; TV hardware defaults to kid.
     */
    enum class Role { PARENT, KID }

    fun role(): Role? =
        prefs.getString("role", null)?.let { runCatching { Role.valueOf(it) }.getOrNull() }

    fun setRole(role: Role) {
        if (role() == null) prefs.edit().putString("role", role.name).apply()
    }

    /**
     * The one deliberate role change: a parent dedicating this phone/tablet to
     * a kid (the no-TV household — nothing else ever shows a pairing QR on a
     * non-TV device). Bypasses [setRole]'s first-writer-wins guard because it
     * is an explicit, confirmed parent action, not an inference. One-way by
     * design: the admin editor never comes back without a reinstall, same as
     * a TV.
     */
    fun dedicateAsKid() {
        prefs.edit().putString("role", Role.KID.name).apply()
    }

    /**
     * This device's stable identity token (a phone presents it when pairing).
     * The one place a device resolves its own identity, so it is typed here:
     * every `deviceProfiles`/`devicePaused` lookup and `limitsFor` call that
     * names this device takes a [PairingToken] (guard 88). What is stored is
     * wrapped as written, so an install keeps the identity it has.
     */
    fun deviceToken(): PairingToken {
        val token = prefs.getString("device_token", null)?.let(::PairingToken)
            ?: PairingToken.mint(SecureRandom())
                .also { prefs.edit().putString("device_token", it.value).apply() }
        // Published for LanClient, which has no Context and stamps this on
        // every outbound call (X-Device-Id). Here rather than at the call
        // sites because this is the one place the identity is resolved, so
        // nothing that reaches a peer can forget to say who it is — the
        // background worker has no Activity to be told by.
        LanClient.selfId = token.value
        return token
    }

    /**
     * This device's short identity in the change log. Derived from the pairing
     * token rather than the name, because names collide: two parents both
     * carrying a Pixel 7 Pro would otherwise be indistinguishable, and a log
     * whose whole purpose is attribution would credit one for the other's
     * edits. Eight hex is plenty to tell two phones in a house apart, and the
     * config travels the LAN so there is no reason to put more of the token
     * in it than that.
     */
    fun by(): String = deviceToken().value.take(8)

    /**
     * What the change log calls this device. Defaults to the model name and is
     * editable in Settings, because "Pixel 7 Pro" is no help when both parents
     * have one and "Dad's phone" is exactly what a co-parent needs to read.
     */
    fun myName(): String = prefs.getString("my_name", null)?.takeIf { it.isNotBlank() }
        ?: android.os.Build.MODEL.orEmpty().ifBlank { "This phone" }

    fun setMyName(name: String) {
        val clean = name.trim().take(40)
        prefs.edit().apply {
            if (clean.isBlank()) remove("my_name") else putString("my_name", clean)
        }.apply()
    }

    // --- TV role: which phones may administer this device -------------------

    private fun readMap(key: String): Map<String, String> = runCatching {
        val o = JSONObject(prefs.getString(key, "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())

    private fun writeMap(key: String, map: Map<String, String>) {
        prefs.edit().putString(key, JSONObject(map).toString()).apply()
    }

    /** token → phone name. Empty until the first phone is approved. */
    fun approvedPhones(): Map<String, String> = readMap("approved")

    fun isApproved(token: String): Boolean = approvedPhones().containsKey(token)

    fun approvePhone(token: String, name: String) {
        writeMap("approved", approvedPhones() + (token to name))
        writeMap("pending", pendingRequests() - token)
    }

    /**
     * Requests still waiting on a parent, minus any that have sat longer than
     * [PENDING_TTL_MS]. Five slots is all there are, and without expiry anyone
     * on the LAN could fill them once and lock a real new phone out until an
     * admin came along to deny each one by hand.
     */
    fun pendingRequests(): Map<String, String> {
        val pending = readMap("pending")
        if (pending.isEmpty()) return pending
        val at = readMap("pending_at")
        val live = prunePending(pending, at, System.currentTimeMillis())
        if (live.size != pending.size) {
            writeMap("pending", live)
            writeMap("pending_at", at.filterKeys { it in live })
        }
        return live
    }

    fun addPendingRequest(token: String, name: String) {
        var pending = pendingRequests()
        if (token in pending) return
        val at = readMap("pending_at").toMutableMap()
        if (pending.size >= MAX_PENDING) {
            // Full: the oldest request gives way — it has had its chance, and
            // the phone in the parent's hand right now is the one that matters.
            val oldest = pending.keys.minByOrNull { at[it]?.toLongOrNull() ?: 0L } ?: return
            pending = pending - oldest
            at.remove(oldest)
        }
        // The name is attacker-supplied and lands in SharedPreferences —
        // bound it so a request can't bloat the prefs file.
        writeMap("pending", pending + (token to name.take(40)))
        at[token] = System.currentTimeMillis().toString()
        writeMap("pending_at", at)
    }

    fun denyRequest(token: String) {
        writeMap("pending", pendingRequests() - token)
        writeMap("pending_at", readMap("pending_at") - token)
    }

    companion object {
        const val MAX_PENDING = 5
        const val PENDING_TTL_MS = 10 * 60_000L

        /** `pairing` prefs: device keys still to be told to leave a hub. */
        private const val HUB_LEAVE_OWED = "hub_leave_owed"

        /**
         * The stored form of the paired list. Pure and in the companion so a
         * JVM test can reach it without a Context — the migration below is
         * exactly the kind of thing that is written once, never exercised,
         * and quietly wrong.
         */
        internal fun parsePaired(stored: String?): List<PairedDevice> = runCatching {
            val arr = JSONArray(stored ?: "[]")
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val name = o.getString("name")
                // Whether this entry was written by a build that tells the two
                // flags apart. Before the split there was one flag meaning
                // both things, and the name was the only record of a hub that
                // predated even that — so the fallbacks below apply to those
                // entries and to nothing else. Reading the name for an entry
                // that states `isHub` would put a hub holding an API key back
                // on the keyless fingerprint every time the list was loaded.
                val split = o.has("isHub")
                PairedDevice(
                    name, o.getString("host"), o.getInt("port"),
                    o.getString("token"), o.optString("id").ifEmpty { null },
                    // A hub is the only peer this phone ever named HUB_NAME,
                    // and it wrote that name itself at enrolment, so the name
                    // is this phone's own record rather than the peer's claim.
                    o.optBoolean("secretless", !split && name == PairedDevice.HUB_NAME),
                    // Pre-split entries carry only `secretless`, and back then
                    // it meant both things — so one that was keyless was a
                    // hub. The name covers the entries that predate both.
                    o.optBoolean(
                        "isHub",
                        o.optBoolean("secretless", false) || name == PairedDevice.HUB_NAME
                    )
                )
            }
        }.getOrDefault(emptyList())

        internal fun serializePaired(list: List<PairedDevice>): String {
            val arr = JSONArray()
            list.forEach { d ->
                arr.put(JSONObject().apply {
                    put("name", d.name); put("host", d.host)
                    put("port", d.port); put("token", d.token)
                    d.id?.let { put("id", it) }
                    // Both written only when true, so a family with no hub
                    // keeps the bytes it already had on disk.
                    if (d.secretless) put("secretless", true)
                    if (d.isHub) put("isHub", true)
                })
            }
            return arr.toString()
        }

        /**
         * The expiry rule on its own: a request with no stamp (written by an
         * older build) is kept — it predates the rule and there is no honest
         * age for it; anything stamped older than the TTL is gone.
         */
        internal fun prunePending(
            pending: Map<String, String>,
            stampedAt: Map<String, String>,
            now: Long,
            ttlMs: Long = PENDING_TTL_MS
        ): Map<String, String> = pending.filterKeys { token ->
            val at = stampedAt[token]?.toLongOrNull() ?: return@filterKeys true
            now - at < ttlMs
        }
    }

    fun revokePhone(token: String) {
        writeMap("approved", approvedPhones() - token)
    }

    /** Phone role: devices this phone administers. */
    fun paired(): List<PairedDevice> = parsePaired(prefs.getString("paired", "[]"))

    // Adding a hub leaves any debt below alone. Clearing it here forgot the
    // TV that was off when the family moved to a new hub: it kept the old
    // one, its /status said hub:true, and "Connect my TVs" skipped it for
    // ever. Connect settles the debt itself before handing a device a hub
    // (HubEnrolment.hubAfterDebt), which is what stops the sweep telling it
    // to drop the new one.
    fun addPaired(device: PairedDevice) = savePaired(paired().upsertPaired(device))

    fun removePaired(key: String) = savePaired(paired().removePaired(key))

    // --- devices still to be told to leave a hub ---------------------------
    //
    // "Stop using it everywhere" tells every device this phone manages to
    // leave the hub (LanClient.clearHub). One that was off at the time is
    // owed it, by [PairedDevice.key], and ConfigSync's sweep, which already
    // talks to every device, tells it when it next answers. Without the debt
    // "told 2 of 3" would leave the third pointed at the hub for ever.

    fun hubLeaveOwed(): Set<String> = prefs.getStringSet(HUB_LEAVE_OWED, null)?.toSet().orEmpty()

    fun oweHubLeave(keys: Collection<String>) {
        if (keys.isEmpty()) return
        prefs.edit().putStringSet(HUB_LEAVE_OWED, hubLeaveOwed() + keys).apply()
    }

    fun settleHubLeave(keys: Collection<String>) {
        val left = hubLeaveOwed() - keys.toSet()
        prefs.edit().apply { if (left.isEmpty()) remove(HUB_LEAVE_OWED) else putStringSet(HUB_LEAVE_OWED, left) }.apply()
    }

    /** Parent-chosen display name ("Living room TV"); identity stays [PairedDevice.key]. */
    fun renamePaired(key: String, newName: String) = savePaired(paired().renamePaired(key, newName))

    /**
     * Re-point an entry after re-discovery or an identity backfill. Matched on
     * the old host:port (the only stable key an id-less legacy entry has);
     * everything else about the entry is replaced.
     */
    fun replacePaired(old: PairedDevice, new: PairedDevice) = savePaired(
        paired().map { if (it.host == old.host && it.port == old.port) new else it }
    )

    private fun savePaired(list: List<PairedDevice>) {
        prefs.edit().putString("paired", serializePaired(list)).apply()
        PairingEvents.notifyChanged()
    }
}

/**
 * Bumped after any change to the paired list, so a screen holding a snapshot
 * of it can re-read. The pairing dialog lives in the activity, above every
 * page: a TV paired while Settings was open landed in the store and nowhere
 * on screen until Settings was left and reopened. Process-local, like
 * [DownloadEvents]; the store itself is the truth.
 */
object PairingEvents {
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0)
    fun notifyChanged() { changes.value = changes.value + 1 }
}
