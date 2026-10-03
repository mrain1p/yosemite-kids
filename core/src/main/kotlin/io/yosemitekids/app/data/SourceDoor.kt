package io.yosemitekids.app.data

/**
 * The one door a channel or playlist comes into the family's list through,
 * on every face: who it is for, and the append.
 *
 * Two faces add sources - the phone (search, a pasted link, Suggested
 * channels, Discover with AI, an imported file) and the hub's console (its
 * paste box) - and four of those six used to append on their own with
 * nobody asked, so a bulk import of fifty channels landed on every kid. Both
 * faces now add only through [withAdded] (`rememberSourceAdder` on the phone,
 * `HubWeb.addChannels` on the hub; guard 86), with an [audience] the parent
 * was offered first.
 *
 * An empty audience is **everyone, kids added later included** - the
 * document's own convention for `WhitelistEntry.profileIds`. That has not
 * changed; what changed is that it is now an answer a parent gave, on the
 * sheet or in the dialog, rather than a default nobody chose.
 */
object SourceDoor {

    /**
     * What [picked] means as a source's kid list, given the [kids] who exist:
     * everyone (empty) when nobody was asked (null), nothing was picked, or
     * every kid was; the kids picked who exist otherwise; and null - refuse
     * the add - when every kid picked is gone. A refusal rather than a widen,
     * because an answer naming only a kid deleted while the form was open is
     * not "everyone", and saying it was would show a sibling what was meant
     * for someone else ([KidRefs.live] drops the gone, as a chip row does).
     */
    fun audience(picked: Set<String>?, kids: Collection<String>): Set<String>? {
        if (picked.isNullOrEmpty()) return emptySet()
        val family = kids.toSet()
        val live = KidRefs.live(picked, family)
        return when {
            live.isEmpty() -> null
            live.size == family.size -> emptySet()
            else -> live
        }
    }

    /**
     * [existing] with what [found] adds, appended in the order found, each
     * new one for [audience]. Appended, never merged in place: an entry the
     * family already has keeps its label, its position and who it is for, so
     * re-adding a list is a no-op rather than a reshuffle every device has to
     * adopt, and a channel named twice in one add lands once.
     */
    fun withAdded(existing: List<WhitelistEntry>, found: List<WhitelistEntry>, audience: Set<String>): List<WhitelistEntry> {
        val have = existing.mapTo(HashSet()) { it.id }
        return existing + found.distinctBy { it.id }.filter { it.id !in have }.map { it.copy(profileIds = audience) }
    }
}
