package io.yosemitekids.app.data

/**
 * The three 32-character tokens that name things in a household, as three
 * types.
 *
 * A device's pairing token, a hub enrolment token and the hub's self token
 * are all 32 characters, and for a season they were all `String`. So the hub
 * filed "this device is for Emma" under the enrolment token it had minted -
 * a key no device has ever heard of - and nothing failed: a map lookup that
 * misses looks exactly like a device nobody assigned. Fixed in 1.0.7 by
 * reading the device's own id off `X-Device-Id`; since ROADMAP 10.3 the
 * mix-up is a compile error instead of a convention.
 *
 * The types sit only where two identities meet, which is where that bug
 * lived: `Whitelist.deviceProfiles`, `devicePaused` and `limitsFor`;
 * `HubTokens.Device` and `noteSeen`; the hub's one read of each identity
 * header (`HubServer.enrolmentOf`, `announcedId`); `HubWeb.assignDevice` and
 * `pauseDevice`; `PairingStore.deviceToken()`; and the typed ways into the
 * master slot (`MasterElection.decide`, `MasterToken.heldBy`). Guard 88
 * keeps those declarations typed.
 *
 * **[toString] is the wire form, on purpose.** A string template,
 * `JSONObject(map)`, `put(key, Any)` and `StringBuilder.append` all still
 * compile after a field changes type, and Kotlin's default would write
 * `PairingToken(value=...)`. The fingerprint, `config.json`'s keys and the
 * stamper's `dev|<token>` unit names would all move, and every old/new pair
 * of peers would read "out of sync" for ever. So a missed `.value` is
 * harmless, `.value` is written at every wire site anyway, and
 * `IdentityWireTest` pins the bytes.
 *
 * **Constructors take any string; [PairingToken.parse] and friends are strict.**
 * A `config.json` key or a `devices.json` field written by any older or newer
 * peer must round-trip byte for byte, so what is already stored is wrapped as
 * written. Junk is refused only where it arrives from the network.
 *
 * Left as `String`, deliberately: `Whitelist.masterDeviceToken` (a pairing
 * token or a self token - a union on the wire), `UsageLedger` cell ids (the
 * hub writes browser cells under `web:` ids beside device cells),
 * `PairedDevice.token` (this phone's own pairing token for a TV, an
 * enrolment token for a hub) and `LanClient.DeviceStatus.deviceToken` (a
 * self token when the peer is a hub). Typing a union as one kind would be a
 * lie the compiler then enforces.
 *
 * One thing the types cannot fix: a phone's [PairingToken] is also its
 * `X-Token` at every television that approved it, so there an identity is a
 * credential (ROADMAP 10.3).
 */

/** Every token any build has minted for a device or an enrolment: 16 bytes as lowercase hex. */
private val HEX32 = Regex("^[0-9a-f]{32}$")

private const val HEX = "0123456789abcdef"

/**
 * A device's own identity: minted once per install by `PairingStore`, sent
 * as `X-Device-Id`, and the key of `deviceProfiles` and `devicePaused`.
 * Names a screen. Never a credential at the hub.
 */
@JvmInline
value class PairingToken(val value: String) {
    override fun toString(): String = value

    companion object {
        /** Off the wire: exactly 32 lowercase hex, or no identity at all. */
        fun parse(raw: String?): PairingToken? = raw?.takeIf { HEX32.matches(it) }?.let(::PairingToken)

        /** The shape every build since the first has minted: 16 random bytes, lowercase hex. */
        fun mint(random: java.util.Random): PairingToken =
            PairingToken(ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) })
    }
}

/**
 * A hub's credential for one enrolled device: minted by `HubTokens.approve`,
 * presented as `X-Token` at the hub. Names nothing in the config, and no
 * device-keyed map takes one.
 */
@JvmInline
value class EnrolmentToken(val value: String) {
    override fun toString(): String = value

    companion object {
        /** Off the wire: exactly 32 lowercase hex, which is all the hub has ever minted. */
        fun parse(raw: String?): EnrolmentToken? = raw?.takeIf { HEX32.matches(it) }?.let(::EnrolmentToken)

        fun mint(random: java.util.Random): EnrolmentToken =
            EnrolmentToken((1..32).map { HEX[random.nextInt(16)] }.joinToString(""))
    }
}

/**
 * The hub's own identity: [PREFIX] plus 28 lowercase hex, 32 characters like
 * a device token so nothing that takes the first eight or assumes the length
 * breaks. It names the hub in `masterDeviceToken`, and no route accepts it.
 * Never a [PairingToken]: `.`, `h` and `u` are not hex, so it cannot parse as
 * one and a hub's row stays out of `deviceProfiles` without a check.
 */
@JvmInline
value class HubSelfToken(val value: String) {
    override fun toString(): String = value

    companion object {
        const val PREFIX = ".hub"

        /** The rule `HubTokens` has always kept `self` by, so an existing hub never re-mints. */
        fun parse(raw: String?): HubSelfToken? =
            raw?.takeIf { it.startsWith(PREFIX) && it.length == 32 }?.let(::HubSelfToken)

        fun mint(random: java.util.Random): HubSelfToken =
            HubSelfToken(PREFIX + (1..28).map { HEX[random.nextInt(16)] }.joinToString(""))
    }
}

/**
 * This map without what a hub before 1.0.7 filed under [enrolment]. The one
 * place an enrolment token meets a pairing-token map, and it can only remove:
 * those entries name no device and are inert, but each is a `dev|` unit in
 * the sync blob for ever otherwise, carried to the whole fleet.
 */
fun <V> Map<PairingToken, V>.withoutMisfiled(enrolment: EnrolmentToken): Map<PairingToken, V> =
    filterKeys { it.value != enrolment.value }
