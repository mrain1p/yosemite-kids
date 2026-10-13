package io.yosemitekids.app.data

/** A kid device (TV) this phone administers. */
data class PairedDevice(
    val name: String,
    val host: String,
    val port: Int,
    /**
     * OUR token, presented as X-Token — the credential, not the device's name.
     * For a TV, this phone's own [PairingToken] as a string: its identity,
     * which that TV takes as its credential. For the hub, the
     * [EnrolmentToken] it minted. Two kinds, so it stays a String, and it is
     * never a deviceProfiles key (guard 88 refuses `PairingToken(device.token)`).
     */
    val token: String,
    /**
     * The remote device's own identity token, learned from its /status reply.
     * host:port are just where the device happened to live when the QR was
     * scanned — DHCP re-leases and port drift both invalidate them — so this
     * is the only stable way to recognize "our TV" during re-discovery.
     * Null on entries written by older builds until the first successful
     * sync backfills it.
     */
    val id: String? = null,
    /**
     * Which fingerprint this peer is judged on: true = the keyless form,
     * because this peer holds no API key.
     *
     * **Not** "this peer is a hub" — that is [isHub], and the two stopped
     * meaning the same thing the moment a hub could hold a key of its own
     * (`HubSecrets`). They coincided for as long as a hub was the only
     * keyless peer in the fleet, which is exactly why one flag did both jobs
     * and why reading this one to answer "is this the hub?" now silently
     * re-enables the /24 subnet sweep for a NAS, offers to introduce the hub
     * to itself, and leaves `POST /leave-hub` removing nothing.
     *
     * For a kid device this is recorded at pairing and never moves. For a hub
     * it follows the hub's own `holdsKey` on `/status`, and that is safe in a
     * way the general case is not: claiming `holdsKey = false` only makes
     * this phone compare the keyless hash, which is what it does today, and
     * claiming `true` only makes it compare a hash the liar then has to
     * produce. Neither buys the liar anything, and the phone pushes the key
     * to the hub either way.
     */
    val secretless: Boolean = false,
    /**
     * This peer is the family's hub — a NAS container, not a television.
     *
     * Identity, recorded by this phone at enrolment (`HubEnrolment.join`, or
     * `POST /join-hub` on a device a phone introduced) and never claimed by
     * the peer. Everything that asks "what kind of thing is this?" reads this
     * flag: rediscovery never sweeps a subnet for it, the hub card finds it,
     * the index relay skips it, and unpairing calls it Disconnect.
     */
    val isHub: Boolean = false
) {
    /**
     * Stable list key: the remote identity when known, else the address the
     * device was paired at. Never [token] — every entry carries THIS phone's
     * token, so token-keyed list operations match every entry at once and
     * collapse the list to a single device.
     */
    val key: String get() = id ?: "$host:$port"

    companion object {
        /**
         * The name [io.yosemitekids.app.data.HubEnrolment] gives a hub it joins.
         * A constant because it is load-bearing in two places: the settings
         * screen finds the hub by it, and entries written before [isHub]
         * existed are migrated by it on read.
         */
        const val HUB_NAME = "Yosemite Kids hub"
    }
}

/**
 * Add-or-replace, keyed the same way [PairedDevice.key] is: an entry is the
 * same device if the identities match, or failing that if it lives at the same
 * address — a re-pair of a moved TV (known id, new address) must replace the
 * stale entry, and a re-pair of an id-less legacy entry can only match on
 * where it lives.
 */
internal fun List<PairedDevice>.upsertPaired(device: PairedDevice): List<PairedDevice> =
    filterNot {
        (device.id != null && it.id == device.id) ||
            (it.host == device.host && it.port == device.port)
    } + device

internal fun List<PairedDevice>.removePaired(key: String): List<PairedDevice> =
    filterNot { it.key == key }

internal fun List<PairedDevice>.renamePaired(key: String, newName: String): List<PairedDevice> =
    map { if (it.key == key) it.copy(name = newName) else it }
