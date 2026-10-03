package io.yosemitekids.app.data

/**
 * A family's kids from the first one on: what a first run does, what the
 * first kid takes from the family, and what a new kid starts with - on both
 * faces that add a kid, the phone's Settings and the hub's console.
 *
 * Rules live on a kid once one exists. `Whitelist.limitsFor` reads a kid's
 * own limits as soon as the profile resolves, and the family block is then
 * dead except for its pause. So the first kid takes the family's rules with
 * them, or the rules would be stranded where nothing reads them; and a new
 * kid starts with the first kid's rules, where "No limits set - unlimited
 * watching" used to be the default nobody chose. The phone's form and the
 * hub's patch path both call this, so a kid added on either face starts the
 * same way.
 *
 * What it does not do any more: invent a kid. A new install has no kid
 * until a parent adds one ("Add your first kid" on the phone's Settings
 * root, or the console's Kids page). Only a kid-less config that already
 * holds something a kid must carry is migrated, once, as before.
 */
object FirstKid {

    /**
     * [l]'s rules without its running state: a pause, a break pass and a
     * skipped window ("skip tonight's bedtime") are today's, not rules - so a
     * kid added while a sibling's bedtime is skipped does not have tonight's
     * skipped too. The kid notices set the same three aside (`KidNotices`).
     */
    fun rulesOf(l: Limits): Limits = l.copy(
        pausedUntilMillis = null,
        breakPassUntilMillis = null,
        windows = l.windows.map { it.copy(passUntilMillis = null) }
    )

    /** Whether [l] sets any rule or blocked time at all. */
    fun holdsRules(l: Limits): Boolean = rulesOf(l) != Limits()

    /**
     * [from]'s rules on a kid who keeps their own pause and break pass ([own]).
     * Not their own window skips: the windows are [from]'s now, and window
     * ids repeat across kids ("w1" on each), so matching a skip by id could
     * move a skipped school morning onto a copied bedtime.
     */
    fun withRulesOf(own: Limits, from: Limits): Limits =
        rulesOf(from).copy(pausedUntilMillis = own.pausedUntilMillis, breakPassUntilMillis = own.breakPassUntilMillis)

    /** What the family block keeps once a kid exists: only "pause everyone". */
    fun familyAfter(family: Limits): Limits = Limits(pausedUntilMillis = family.pausedUntilMillis)

    /**
     * A kid-less config holding something only a kid can carry now: a rule
     * or a blocked time, or a screening age. That is a family from before
     * kids existed (or one whose co-parent set the console's house rules), and
     * it is migrated; a new install holds none of these, and is asked.
     */
    fun hasLegacyRules(c: Whitelist): Boolean =
        c.profiles.isEmpty() && (holdsRules(c.limits) || c.ai.childAge != null)

    /**
     * The one-time migration of a kid-less config with rules: its setup
     * becomes one kid called "Kid" - "what you had, now with a name" - with
     * the family's rules and screening age, and the family keeps only its
     * pause. Null when there is nothing to migrate.
     *
     * The id is derived from the config being migrated, not random: two
     * parent phones that each open Settings on the same kid-less config must
     * mint the *same* kid, or a merge keeps both and the family finds two
     * copies of their child. Same 8-hex shape as [Profile.newId]; the config
     * has no profiles yet, so it cannot collide with one.
     */
    fun migrate(c: Whitelist): Whitelist? {
        if (!hasLegacyRules(c)) return null
        val kid = Profile(
            id = ConfigJson.fingerprint(c),
            name = "Kid",
            age = c.ai.childAge,
            limits = c.limits.copy(pausedUntilMillis = null)
        )
        return c.copy(profiles = listOf(kid), limits = familyAfter(c.limits))
    }

    /**
     * The first kid, added by hand: they take the family's rules when they
     * hold none of their own, and the family keeps only its pause.
     */
    fun adopt(kid: Profile, family: Limits): Pair<Profile, Limits> {
        val k = if (holdsRules(kid.limits)) kid else kid.copy(limits = withRulesOf(kid.limits, family))
        return k to familyAfter(family)
    }

    /** The rules a new kid starts with: the first kid's, or the family's while there is no kid. */
    fun newKidLimits(profiles: List<Profile>, family: Limits): Limits =
        rulesOf(profiles.firstOrNull()?.limits ?: family)

    /** A new, unnamed kid for [profiles], with the next colour and avatar and [newKidLimits]. */
    fun newKid(profiles: List<Profile>, family: Limits): Profile = Profile(
        id = Profile.newId(),
        name = "",
        colorArgb = PROFILE_COLORS[profiles.size % PROFILE_COLORS.size],
        avatar = PROFILE_AVATARS[profiles.size % PROFILE_AVATARS.size],
        limits = newKidLimits(profiles, family)
    )

    /**
     * [after] with every kid it adds over [before] given their starting
     * rules: in a family that had no kid, each new kid holding no rules takes
     * the family's and the family keeps its pause ([adopt]); in one that had,
     * a new kid holding no rules takes the first kid's. A kid that arrives
     * with rules of its own keeps them. The hub's patch path runs this,
     * because the console sends a new kid with no limits at all.
     */
    fun seated(before: Whitelist, after: Whitelist): Whitelist {
        val had = before.profiles.mapTo(HashSet()) { it.id }
        if (after.profiles.none { it.id !in had }) return after
        if (had.isEmpty()) {
            return after.copy(
                profiles = after.profiles.map { adopt(it, after.limits).first },
                limits = familyAfter(after.limits)
            )
        }
        val first = after.profiles.firstOrNull { it.id in had } ?: return after
        return after.copy(
            profiles = after.profiles.map { p ->
                if (p.id in had || holdsRules(p.limits)) p else p.copy(limits = withRulesOf(p.limits, first.limits))
            }
        )
    }
}
