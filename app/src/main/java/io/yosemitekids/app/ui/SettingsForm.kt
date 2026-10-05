package io.yosemitekids.app.ui

import io.yosemitekids.app.data.AiConfig
import io.yosemitekids.app.data.ConfigStore
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.PairingToken
import io.yosemitekids.app.data.Pin
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import io.yosemitekids.app.data.screeningJudgmentChanged

/**
 * The settings form's state as one plain value.
 *
 * `AdminScreen` holds each of these in its own Compose state so a page can
 * edit one without recomposing the rest. This is the same twenty fields with
 * no Compose in them, so the shaping a save does — and the save itself,
 * [saveForm] — runs in a JVM test with no Context. The properties are named
 * exactly as the [Whitelist] fields they feed: guard 1 reads the constructor
 * call in `buildCurrentConfig` to check every field the form writes is
 * claimed by a settings group, and `SettingsFormSaveTest` pins the naming
 * that check now rests on.
 */
internal data class SettingsForm(
    val sources: List<WhitelistEntry>,
    val blockedVideoIds: Set<String>,
    val limits: Limits,
    val ai: AiConfig,
    val aiAllowedVideoIds: Set<String>,
    val profiles: List<Profile>,
    val blockedFor: Map<String, Set<String>>,
    val allowedFor: Map<String, Set<String>>,
    val deviceProfiles: Map<PairingToken, String>,
    /** Which screens are turned off. See `Whitelist.devicePaused`. */
    val devicePaused: Map<PairingToken, Long>,
    val masterDeviceToken: String?,
    val sponsorSkip: Boolean,
    val autoplayNext: Boolean,
    val suggestSimilar: Boolean,
    val channelLayout: String,
    val channelOrder: String,
    val listenPercent: Int?,
    val qualityTv: Int?,
    val qualityPhone: Int?,
    val pageSize: Int?,
    val showVideoAge: Boolean,
    /**
     * The pinned hero — every kid's row in one list, the way [Whitelist]
     * holds it. Whole rather than per kid because the stamper diffs it per
     * card: a row this session never opened is carried through untouched
     * rather than re-stamped, exactly as a channel the parent did not edit is.
     */
    val pins: List<Pin>,
    /** The home screens' rows — every kid's in one list, carried whole for the reason [pins] is. */
    val homeRows: List<io.yosemitekids.app.data.HomeRow> = emptyList(),
    /**
     * The family's clock, as the Kids page shows and changes it (the
     * home-zone control). Null is a form that never knew one: ConfigStore.save
     * reads that as "keep the disk's", never as a clear.
     */
    val homeZone: String? = null
) {
    /**
     * The form as a config, shaped for saving. [baseline] is what disk holds
     * as far as the form knows — the open-time snapshot until the first save,
     * then whatever was last written — so a second judging change after a
     * save gets its own version bump, and building twice between saves yields
     * the same version, not two.
     */
    fun toConfig(baseline: Whitelist): Whitelist {
        // Changed rules/age/model mean old verdicts no longer apply — bumping
        // the version makes every device re-screen its catalog against the
        // new rules.
        val judgingChanged = ai.rules != baseline.ai.rules ||
            ai.childAge != baseline.ai.childAge ||
            ai.model != baseline.ai.model ||
            ai.baseUrl != baseline.ai.baseUrl ||
            // Flipping the hold changes what an unfinishable check leaves
            // behind, so the verdicts stored under the old answer have to go:
            // without the bump, videos held while it was on stay held after a
            // parent turns it off, and only a tap in the queue frees each one.
            ai.reviewIncompleteChecks != baseline.ai.reviewIncompleteChecks ||
            screeningJudgmentChanged(baseline.profiles, profiles)
        val finalAi = if (judgingChanged) ai.copy(rulesVersion = baseline.ai.rulesVersion + 1) else ai
        // A removed kid's references are resolved by ConfigStamp.stamped
        // through KidRefs, in the same write: the channels only they could
        // see become Reserved, never everyone (guard 85), and their rulings
        // and device assignment go. This used to intersect each list with the
        // kids left, which turned a reserved channel into everyone on the
        // first tap after the merge reserved it - and that answer won.
        // baseline.copy, never a fresh Whitelist(...). A positional constructor
        // silently defaults out any field this form does not name, and the form
        // does not name the sync blob — so every autosave, every close and
        // every Push would have shipped a config with its bookkeeping erased,
        // and the merge would never have run on the primary path. Copying
        // inherits whatever the model grows next, too.
        return baseline.copy(
            sources = sources,
            blockedVideoIds = blockedVideoIds,
            limits = limits,
            // The form's own copy. Filling in this phone's zone used to happen
            // here, from the form's baseline, which is as old as the form: a
            // zone the console set while Settings was open was overwritten on
            // the next save, and just opening the page saved. ConfigStore.save
            // decides it now, under the file lock against the disk as it is:
            // it never lets a form clear the zone, and names this phone's only
            // when the family needs one and nothing names one.
            homeZone = homeZone,
            ai = finalAi,
            aiAllowedVideoIds = aiAllowedVideoIds,
            profiles = profiles,
            blockedFor = blockedFor,
            allowedFor = allowedFor,
            deviceProfiles = deviceProfiles,
            // Not resolved against the kids anywhere: a freeze is about a
            // SCREEN and outlives any child who happens to be assigned to it -
            // filtering it by profile would quietly thaw a television when a
            // kid was removed.
            devicePaused = devicePaused,
            masterDeviceToken = masterDeviceToken,
            sponsorSkip = sponsorSkip,
            autoplayNext = autoplayNext,
            suggestSimilar = suggestSimilar,
            channelLayout = channelLayout,
            channelOrder = channelOrder,
            listenPercent = listenPercent,
            qualityTv = qualityTv,
            qualityPhone = qualityPhone,
            pageSize = pageSize,
            showVideoAge = showVideoAge,
            // Passed through, unlike the overlays above, and deliberately.
            // A card whose kid or whose source this save removed is dropped
            // and tombstoned by `ConfigStamp.stamped`, in the same write and
            // coupled to the removal that caused it — so a scrub here would
            // be a second, blinder copy of that rule. The one thing it could
            // add is dropping a card whose channel was just restricted to a
            // sibling, and that card is worth keeping: the channel may be
            // widened again tomorrow, and until then `resolvePins` refuses
            // to draw it. Fail closed at the render, and at the moment of
            // pinning (`Pins.withRow`) — not on every unrelated save.
            pins = pins,
            homeRows = homeRows
        )
    }

    companion object {
        /** The form a config opens as — and what it becomes after adopting a save. */
        fun of(c: Whitelist) = SettingsForm(
            sources = c.sources,
            blockedVideoIds = c.blockedVideoIds,
            limits = c.limits,
            ai = c.ai,
            aiAllowedVideoIds = c.aiAllowedVideoIds,
            profiles = c.profiles,
            blockedFor = c.blockedFor,
            allowedFor = c.allowedFor,
            deviceProfiles = c.deviceProfiles,
            devicePaused = c.devicePaused,
            masterDeviceToken = c.masterDeviceToken,
            sponsorSkip = c.sponsorSkip,
            autoplayNext = c.autoplayNext,
            suggestSimilar = c.suggestSimilar,
            channelLayout = c.channelLayout,
            channelOrder = c.channelOrder,
            listenPercent = c.listenPercent,
            qualityTv = c.qualityTv,
            qualityPhone = c.qualityPhone,
            pageSize = c.pageSize,
            showVideoAge = c.showVideoAge,
            pins = c.pins,
            homeRows = c.homeRows,
            homeZone = c.homeZone
        )
    }
}

/**
 * What one save hands back to the form. [form] and [baseline] are the same
 * stamped result seen two ways, and the form must take both: see [saveForm].
 * [json] is the wire copy the save wrote — null when the write failed, in
 * which case there is nothing worth pushing.
 */
internal data class FormSave(val form: SettingsForm, val baseline: Whitelist, val json: String?)

/**
 * One save from the settings form. The auto-save, Back and Push all run this,
 * and so does `SettingsFormSaveTest`, three times over on an unchanged form.
 *
 * [current] is `form.toConfig(baseline)`, built by the caller because the
 * composition already holds it. The result is the stamped document, not
 * [current]: stamping carries forward anything a co-parent's push landed
 * under the open form and keeps the disk's copy of any section the editor
 * left alone. Adopting the form's own value as the baseline would read the
 * carried units as fresh adds on the next save, clearing their tombstones;
 * adopting the stamped result as the baseline but not into the form reads
 * them as deletions on the next save and tombstones them. Both halves of the
 * result come from the same document so neither can happen.
 */
internal fun saveForm(
    store: ConfigStore,
    current: Whitelist,
    baseline: Whitelist,
    who: String,
    by: String,
    /**
     * This phone's own zone, which the save names for the family only when
     * a rule needs one and neither the form nor the disk names one. A
     * parameter so a test can be in any zone.
     */
    zoneHere: String? = java.util.TimeZone.getDefault().id
): FormSave {
    val saved = store.save(current, base = baseline, who = who, by = by, homeZoneHere = zoneHere)
    val adopted = saved?.config ?: current
    return FormSave(SettingsForm.of(adopted), adopted, saved?.json)
}
