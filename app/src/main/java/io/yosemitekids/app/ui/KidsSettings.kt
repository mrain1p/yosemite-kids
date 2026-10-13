package io.yosemitekids.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.yosemitekids.app.data.FirstKid
import io.yosemitekids.app.data.KidRefs
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.PROFILE_COLORS
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.SettingsLines

// ---------------------------------------------------------------------------
// The "Kids" list of the parent settings, plus the small per-kid widgets
// (toggle chips, who-for dialog) reused by channels, folders and the AI queue.
// ---------------------------------------------------------------------------

/**
 * The family's kids. Each row opens that kid's page ([KidPage]); adding one
 * opens the page on a fresh profile from [FirstKid.newKid], which starts with
 * the first kid's rules - or, for the first kid, the rules the family still
 * holds ([familyLimits]). A new install has no kid until a parent adds one,
 * here or on the root's card, so the add row says "Add your first kid" then;
 * nothing invents one any more.
 *
 * Rendered inside an unpadded [SettingsCard]: one row per kid, a divider,
 * then "+ Add a kid" as a row of the same card rather than a button below it.
 * See docs/design/parent-settings/screens/raw-kids.png.
 */
@Composable
fun KidsSection(
    profiles: List<Profile>,
    familyLimits: Limits,
    onOpen: (profile: Profile, isNew: Boolean) -> Unit
) {
    profiles.forEach { profile ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            // heightIn before the padding, so 68dp is the row's outer height
            // whether the summary takes one line or wraps to two.
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 68.dp)
                .tvFocusHighlight()
                .clickable { onOpen(profile, false) }
                .padding(horizontal = 12.dp, vertical = 11.dp)
        ) {
            ProfileAvatar(profile, size = 38)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    profile.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                // Wraps rather than ellipsising: all three facts are the point
                // of the line, and the last one is the one most often missing.
                Text(
                    kidSummary(profile),
                    style = MaterialTheme.typography.bodySmall
                        .copy(fontSize = 12.5.sp, lineHeight = 17.5.sp),
                    color = SettingsTextTertiary
                )
            }
            Spacer(Modifier.width(12.dp))
            Icon(
                YosemiteIcons.ChevronRight, contentDescription = null,
                tint = SettingsPlaceholder,
                modifier = Modifier.size(18.dp)
            )
        }
        SettingsDivider()
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .tvFocusHighlight()
            .clickable { onOpen(FirstKid.newKid(profiles, familyLimits), true) }
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        // Centred under the avatars above, so the column of icons reads as one.
        Box(Modifier.width(38.dp), contentAlignment = Alignment.Center) {
            Icon(
                Icons.Filled.Add, contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                // 20dp of box for an 11dp glyph: Material's Add fills 14 of
                // its 24dp viewport, so the drawn plus is the design's size.
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            if (profiles.isEmpty()) "Add your first kid" else "Add a kid",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

/**
 * "Add your first kid" - the Settings root of a family with no kid yet.
 *
 * It replaced a kid called "Kid" that the first Settings open invented on a
 * new install, with a name nobody chose. The parent names the first kid
 * here, where they land; rules, bedtimes and bonus time are on the kid's own
 * page once they exist. [onAdd] hands the kid over and the form runs
 * [FirstKid.adopt], so any rules the family still holds move onto them.
 */
@Composable
internal fun FirstKidCard(onAdd: (Profile) -> Unit) {
    var name by remember { mutableStateOf("") }
    var age by remember { mutableStateOf<Int?>(null) }
    var color by remember { mutableStateOf(PROFILE_COLORS.first()) }
    var editingAge by remember { mutableStateOf(false) }
    SettingsCard {
        Text("Add your first kid", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(4.dp))
        Text(
            "Their name, age and color. Rules, bedtimes and bonus time live on " +
                "their page once they are added.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            singleLine = true,
            label = { Text("Name") },
            modifier = Modifier.fillMaxWidth()
        )
        // The kid page's own age row and keypad, so the first kid is asked
        // the same way every later one is.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .tvFocusHighlight()
                .clickable { editingAge = true }
                .padding(vertical = 6.dp)
        ) {
            Text("Age", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(
                age?.toString() ?: "Not set",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (editingAge) {
            ExactMinutesDialog(
                title = "Age", initial = age ?: 7, min = SettingsLines.KID_AGES.first, max = SettingsLines.KID_AGES.last, allowOff = true,
                onDismiss = { editingAge = false },
                onPick = { editingAge = false; age = it },
                unit = "", hint = "${SettingsLines.KID_AGES.first}–${SettingsLines.KID_AGES.last} years", offLabel = "Not set"
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp)
        ) {
            PROFILE_COLORS.forEach { argb ->
                val picked = argb == color
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(
                            if (picked) 2.dp else 1.dp,
                            if (picked) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                            CircleShape
                        )
                        .tvFocusHighlight()
                        .clickable { color = argb }
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = name.isNotBlank(),
            onClick = {
                onAdd(Profile(id = Profile.newId(), name = name.trim(), age = age, colorArgb = color))
            }
        ) { Text("Add") }
    }
}

/** The screen-time rules a kid's page can set, each one either set or not. */
internal const val KID_RULE_COUNT = 7

/**
 * How many of the per-kid rules are set. Blocked windows and the pause are not
 * rules in this sense — a window is a schedule, the pause is today's state
 * — so the count ignores them whatever else the kid has.
 *
 * The list is the whole of [KID_RULE_COUNT]: a rule added to the card and not
 * to this list makes a fully configured kid read "5 of 7", which looks like an
 * unfinished setup to the parent who has just finished it.
 */
internal fun rulesSet(l: Limits): Int = listOf(
    l.weekdayMinutes, l.weekendMinutes,
    l.sessionMinutes, l.weekdaySessions, l.weekendSessions, l.breakMinutes, l.minVideoMinutes
).count { it != null }

/**
 * "Age 7 · 2 of 5 rules set · no profile code" — the three things a parent
 * checks a kid's row for, always all three, so the rows line up and a missing
 * one reads as a gap to fill rather than as nothing to say.
 *
 * With no rule set at all the middle segment says what that *means* rather
 * than counting to zero: "Age 7 · No limits set — unlimited watching · no
 * profile code". "0 of 5" reads as a setup step not yet reached, and
 * unlimited watching is the one state a parent should not scroll past.
 */
internal fun kidSummary(p: Profile): String = listOf(
    p.age?.let { "Age $it" } ?: "No age set",
    rulesSet(p.limits).let {
        if (it == 0) "No limits set — unlimited watching"
        else "$it of $KID_RULE_COUNT rules set"
    },
    if (p.pin != null) "profile code set" else "no profile code"
).joinToString(" \u00B7 ")

// ---------------------------------------------------------------------------
// Reusable per-kid widgets
// ---------------------------------------------------------------------------

/**
 * The kids a chip row draws as on for [selected]: every kid for the empty
 * set (everyone), otherwise only the kids of [selected] who exist. A reserved
 * list (`KidRefs.PROFILE_NONE`) or a stale id draws no chip as on.
 */
internal fun kidChipsOn(profiles: List<Profile>, selected: Set<String>): Set<String> {
    val ids = profiles.map { it.id }.toSet()
    return if (selected.isEmpty()) ids else KidRefs.live(selected, ids)
}

/**
 * What tapping [tapped] makes of [selected]: null when it would leave no kid
 * (a channel visible to no one just looks broken), the empty set - everyone,
 * so kids added later are included - once every kid is on, and the kids on
 * otherwise. Counted over the kids who exist, which is the point: a reserved
 * list used to count its sentinel as a kid, so picking one of two kids for a
 * reserved channel made two, matched the family's size, and collapsed to
 * everyone.
 */
internal fun kidChipsToggle(profiles: List<Profile>, selected: Set<String>, tapped: String): Set<String>? {
    val on = kidChipsOn(profiles, selected)
    val next = if (tapped in on) on - tapped else on + tapped
    return when {
        next.isEmpty() -> null
        next == profiles.map { it.id }.toSet() -> emptySet()
        else -> next
    }
}

/**
 * What tapping the "Who is this for?" row makes of [selected]: Everyone
 * ([tapped] null) is the empty set; a kid tapped while Everyone is on picks
 * that kid alone; after that a tap toggles the kid by [kidChipsToggle]'s
 * rule - the arithmetic the channel's own chips run, so every kid on is
 * everyone (kids added later included) and only kids who exist count.
 * Untapping the last kid is Everyone again rather than nobody: an add for
 * no one is not an answer this row can give.
 */
internal fun audienceTap(profiles: List<Profile>, selected: Set<String>, tapped: String?): Set<String> = when {
    tapped == null || profiles.size < 2 -> emptySet()
    selected.isEmpty() -> setOf(tapped)
    else -> kidChipsToggle(profiles, selected, tapped) ?: emptySet()
}

/**
 * The add flow's "Who is this for?" row: an Everyone chip, then one per kid,
 * scrolling sideways like [KidToggleChips]. Unlike those, Everyone is a chip
 * of its own and the kid chips stay off under it: this row asks a question,
 * and "Everyone" is one of its answers, not every kid happening to be ticked.
 */
@Composable
fun AudienceChips(
    profiles: List<Profile>,
    selected: Set<String>,
    onChanged: (Set<String>) -> Unit
) {
    val picked = KidRefs.live(selected, profiles.map { it.id }.toSet())
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState())
    ) {
        FilterChip(
            modifier = Modifier.tvFocusHighlight(),
            selected = selected.isEmpty(),
            onClick = { onChanged(audienceTap(profiles, selected, null)) },
            label = { Text("Everyone") }
        )
        profiles.forEach { profile ->
            FilterChip(
                modifier = Modifier.tvFocusHighlight(),
                selected = profile.id in picked,
                onClick = { onChanged(audienceTap(profiles, selected, profile.id)) },
                label = { Text(profile.name) }
            )
        }
    }
}

/**
 * One row of name chips showing which kids something applies to — scrolls
 * sideways so a big family never wraps into a broken layout. Tap toggles a
 * kid; the empty set means "everyone" (matching the config convention), so
 * the last remaining kid can't be toggled off — a channel visible to no one
 * just looks broken. Avatars stay in the Kids section; everywhere else in the
 * parent settings, names alone read faster.
 *
 * A reserved or stale list draws no chip as on, and the first kid picked
 * replaces the sentinel ([kidChipsToggle]).
 */
@Composable
fun KidToggleChips(
    profiles: List<Profile>,
    selectedIds: Set<String>,
    onChanged: (Set<String>) -> Unit
) {
    val effective = kidChipsOn(profiles, selectedIds)
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState())
    ) {
        profiles.forEach { profile ->
            FilterChip(
                modifier = Modifier.tvFocusHighlight(),
                selected = profile.id in effective,
                onClick = { kidChipsToggle(profiles, selectedIds, profile.id)?.let(onChanged) },
                label = { Text(profile.name) }
            )
        }
    }
}

/** Selector row (exactly one kid active) — screen-time editor, grants. */
@Composable
fun KidSelectorChips(
    profiles: List<Profile>,
    selectedId: String,
    onSelect: (String) -> Unit
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState())
    ) {
        profiles.forEach { profile ->
            FilterChip(
                modifier = Modifier.tvFocusHighlight(),
                selected = profile.id == selectedId,
                onClick = { onSelect(profile.id) },
                label = { Text(profile.name) }
            )
        }
    }
}

/**
 * "Who is this for?" — checkbox per kid, empty result meaning everyone.
 * Reused by add-channel, folder linking and the AI queue's long-press.
 */
@Composable
fun WhoForDialog(
    title: String,
    profiles: List<Profile>,
    initialIds: Set<String>,
    confirmLabel: String = "OK",
    /** What is in force now and what the answer does to it; the review queue's rulings say it. */
    note: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit
) {
    // Only kids who exist start ticked, so a reserved list opens with none
    // and Add waits for a real kid rather than confirming the sentinel.
    var checked by remember { mutableStateOf(kidChipsOn(profiles, initialIds)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            // Reachable from a hold in the screening log, so the tail of that
            // hold must not tick a kid on the way in.
            Column(modifier = Modifier.ignoreSelectUntilRelease()) {
                if (note != null) {
                    Text(
                        note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
                profiles.forEach { profile ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                checked = if (profile.id in checked) checked - profile.id
                                else checked + profile.id
                            }
                    ) {
                        Checkbox(
                            checked = profile.id in checked,
                            onCheckedChange = { on ->
                                checked = if (on) checked + profile.id else checked - profile.id
                            }
                        )
                        Text(profile.name)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = checked.isNotEmpty(),
                onClick = {
                    onConfirm(if (checked.size == profiles.size) emptySet() else checked)
                },
                // Sits outside the column above, and a ruling confirmed by a
                // stray release is the worst thing this dialog could do.
                modifier = Modifier.ignoreSelectUntilRelease()
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
