package io.yosemitekids.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.yosemitekids.app.data.HomeRow
import io.yosemitekids.app.data.HomeRows
import io.yosemitekids.app.data.Pins
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.WhitelistEntry

/**
 * One row a parent may add to a home: its HomeRowKind [id], the [label] the
 * editor shows (a channel's name, or "Playlist · Channel"), and the entry it
 * belongs to ([sourceId]) — which is what decides whose home may have it.
 */
internal data class RowOption(val id: String, val label: String, val sourceId: String)

/**
 * The rows the add list offers [kidId]: not already on [sections], and only
 * those whose channel that kid can see — `Pins.candidates`, the rule the
 * pins editor offers by. `HomeRows.withOrder` refuses the rest on the way
 * in, and an offer it then dropped would be a row that saved and never
 * appeared.
 */
internal fun addableRows(
    options: List<RowOption>,
    sections: List<HomeSection>,
    entries: List<WhitelistEntry>,
    kidId: String?
): List<RowOption> {
    val mine = Pins.candidates(entries, kidId).mapTo(HashSet()) { it.id }
    val have = sections.mapTo(HashSet()) { it.id }
    return options.filter { it.id !in have && it.sourceId in mine }
}

/**
 * Why a saved row will not draw on [kidId]'s home, or null when it may: its
 * channel has left the list, or that kid can no longer see it. Known only
 * for a row whose channel the editor can name — a channel row, or a playlist
 * whose option says whose it is.
 */
internal fun rowNotShown(
    id: String,
    options: List<RowOption>,
    entries: List<WhitelistEntry>,
    kidId: String?
): String? {
    val src = HomeRows.namedSource(id) ?: options.firstOrNull { it.id == id }?.sourceId ?: return null
    // The pins editor's words for the same state, and the console's.
    val entry = entries.firstOrNull { it.id == src } ?: return "That channel is no longer on the list"
    return if (entry.visibleTo(kidId)) null else "Not shown — this kid can’t see it any more"
}

/**
 * The home-screen row editor: which shelves one kid's home shows, and in
 * what order.
 *
 * The pinned hero's editor one card down, and the same shape for the same
 * reasons: **every edit goes through [HomeRows.withOrder]** rather than
 * building a [HomeRow] here, so the rank spacing, the catalogue check and
 * "the default, everything on, is no rows at all" are one set of rules the
 * phone and the hub's console agree on (guard 70). The hub's page is the
 * other writer — both declared once, as `listing-rows` in `SettingsSurface`.
 *
 * What a parent sees is what the kid will see: [HomeRows.sections] is the
 * same reconcile the home screen draws from, so a shelf this build has and
 * the saved order never named is already in its place here, switched on.
 *
 * There is no Save. Like every other control on these pages the edit lands
 * in the form's state and the screen's debounced auto-save writes it,
 * stamps it per row, and pushes it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeRowsEditor(
    profiles: List<Profile>,
    /** The family's channels and playlists: what a parent-added row may name, and who may see each. */
    entries: List<WhitelistEntry>,
    homeRows: List<HomeRow>,
    onRows: (List<HomeRow>) -> Unit,
    /** What a parent may add as a row: the family's channels and the playlists this phone has listed. */
    rowOptions: List<RowOption> = emptyList()
) {
    // Whose home. Resolved rather than trusted, and remembered without a key,
    // for the reason PinnedHeroEditor gives.
    var kidId by remember { mutableStateOf<String?>(null) }
    val who = profiles.firstOrNull { it.id == kidId } ?: profiles.firstOrNull()
    val forKid = who?.id

    val sections = HomeRows.sections(homeRows, forKid)
    val isDefault = HomeRows.rowsOf(homeRows, forKid).isEmpty()
    // A parent-added row by its name, never its raw id: "playlist:PL..." told
    // a parent nothing, and these labels were already built for the add list.
    val labels = rowOptions.associate { it.id to it.label }
    var adding by remember { mutableStateOf(false) }

    // The entries go in so the rows fail closed the way the cards do: a row
    // for a channel this kid cannot see is not stored (guard 70).
    fun set(order: List<HomeSection>) =
        onRows(HomeRows.withOrder(homeRows, forKid, order, entries))

    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(ctl("listing-rows").label, style = MaterialTheme.typography.bodyMedium)
        Text(
            ctl("listing-rows").sub,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (profiles.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                profiles.forEach { p ->
                    SegmentChip(p.name, selected = p.id == forKid, onClick = { kidId = p.id })
                }
            }
        }

        // One save per drop, menu pick or accessibility action (Reorder.kt).
        ReorderableColumn(
            sections,
            { it.id },
            { labels[it.id] ?: homeShelfLabel(it.id) },
            { f, t -> set(sections.moved(f, t)) }
        ) { section, i, handle ->
            val label = labels[section.id] ?: homeShelfLabel(section.id)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
            ) {
                handle()
                Text(
                    "${i + 1}.",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = SettingsPlaceholder,
                    modifier = Modifier.width(20.dp)
                )
                Column(Modifier.weight(1f).padding(end = 4.dp)) {
                    val notShown = if (HomeRowKind.isCustom(section.id)) rowNotShown(section.id, rowOptions, entries, forKid) else null
                    Text(
                        label,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                        color = if (section.enabled && notShown == null) MaterialTheme.colorScheme.onSurface else SettingsPlaceholder,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    // Listed and labelled rather than dropped: the home already
                    // refuses to draw it (HomeRows.rowSource), and the next edit
                    // of this home will not store it again.
                    if (notShown != null) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            notShown,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = SettingsPlaceholder
                        )
                    } else if (!section.enabled) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "Hidden on this home",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = SettingsPlaceholder
                        )
                    }
                }
                // A switch, not a Hide/Show button: the button said what a tap
                // would do, and a parent scanning the list had to invert every
                // label to read what the home shows now.
                Switch(
                    modifier = Modifier
                        .tvFocusHighlight()
                        .semantics { contentDescription = "Show $label on ${who?.let { "${it.name}'s" } ?: "this"} home" },
                    checked = section.enabled,
                    onCheckedChange = { on ->
                        set(sections.map { if (it.id == section.id) it.copy(enabled = on) else it })
                    },
                    colors = settingsSwitchColors()
                )
                // A row the parent added can go entirely; a shelf can only be hidden.
                if (HomeRowKind.isCustom(section.id)) {
                    CompactButton(onClick = { set(sections.filterNot { it.id == section.id }) }) {
                        Text("Remove", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        // Add a row: a channel, or a playlist this phone has listed, at the
        // bottom and on; its handle moves it. Every face draws it.
        val addable = addableRows(rowOptions, sections, entries, forKid)
        if (addable.isNotEmpty()) {
            TextButton(modifier = Modifier.tvFocusHighlight(), onClick = { adding = true }) {
                Text("Add a row…")
            }
        }
        if (adding) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { adding = false },
                title = { Text("Add a row") },
                text = {
                    androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(addable.size) { i ->
                            val option = addable[i]
                            TextButton(
                                modifier = Modifier.fillMaxWidth().tvFocusHighlight(),
                                onClick = { set(sections + HomeSection(option.id)); adding = false }
                            ) { Text(option.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } }
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                if (isDefault) "This is the default: every shelf, in this order."
                else "The default is every shelf, all shown, in the order a new install gets.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            if (!isDefault) {
                TextButton(modifier = Modifier.tvFocusHighlight(), onClick = { set(emptyList()) }) {
                    Text("Reset to default")
                }
            }
        }
    }
}
