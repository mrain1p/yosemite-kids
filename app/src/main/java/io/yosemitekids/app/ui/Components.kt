package io.yosemitekids.app.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The kid-facing chip: a tonal pill, filled from the surface when idle and
 * with the kid's colour when selected, an optional small icon, 36 dp tall.
 * No outline — thin borders on a dark ground read as a wireframe. Used for
 * every sort, filter and shelf chip on the phone and the TV, so the two
 * never drift apart.
 */
@Composable
internal fun YosemiteChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer
    else MaterialTheme.colorScheme.surfaceContainerHigh
    val fg = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
    else MaterialTheme.colorScheme.onSurface
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(36.dp)
            .tvFocusHighlight()
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .clickable(interactionSource = interaction, indication = LocalIndication.current) { onClick() }
            // Snug: these sit three-across above the feed, and the row's own
            // gap does the separating. The 36dp height is untouched — that is
            // the tap target and the television's focus ring.
            .padding(horizontal = if (icon != null) 9.dp else 11.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(
            label,
            color = fg,
            maxLines = 1,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            )
        )
    }
}

/**
 * The phone gutter: how far from the screen edge anything at the top level of
 * a page is drawn.
 *
 * One number, because the three tabs were four numbers. [PhoneTopBar] is the
 * same object on Home, Channels and You, and each page put it at a different
 * distance from the edge by what it wrapped the bar in. Home's grid added 8 to
 * the bar's own 12, so its title sat 20 in while the other two tabs' sat at 12
 * — and on Home the shelf headings UNDER that title sat at 8, with the rail
 * cards beside them at 16. The owner, looking at the three tabs: "the home
 * screen header, vs the you and channel row headers are slightly inconsistent
 * with spacing/padding ... we are looking for consistent feel across the app".
 *
 * 12 because it is the bar's own number, already tightened once on the owner's
 * word ("the space to the left and right of the elements is too much as well"),
 * and the page title is the thing everything under it has to line up with.
 * ChannelShelves carried a comment claiming its 4 dp "puts it at the design's
 * 16 dp gutter once the page's own 12 dp is counted" — there is no outer 12,
 * so that content had been sitting at 4 since it was written.
 *
 * **A lazy container on these pages must not pay it.** Horizontal
 * contentPadding on the container plus a gutter-aware child is how the inset
 * doubled in the first place, so the containers carry none and each child
 * brings this number — which is also what lets a rail bleed its last card off
 * the screen edge while the heading above it lines up.
 */
internal val PhoneGutter = 12.dp

/**
 * The phone's one top bar, in whatever state the page it sits on puts it:
 * the mark, the page name, time left, search, the kid's face.
 *
 * It is one composable and not three because it used to be three. Home drew a
 * logo and a greeting, Channels drew a title and a count, You drew a name and
 * a chip, and the three drifted — different heights, the avatar at three
 * sizes, the time pill on two of them. A kid moving between tabs saw the
 * furniture jump. Anything that belongs to a page goes in [subtitle]; the rest
 * of the bar is the same object on every tab.
 *
 * Leaf, not container: it takes what it draws, so a preview or a test can
 * render any state of it without a view model.
 */
@Composable
internal fun PhoneTopBar(
    /** The page's own name: "Hi, Amelia", "Channels", the kid's name on You. */
    title: String,
    profile: io.yosemitekids.app.data.Profile?,
    /** The avatar's destination — the profile hub, and the only door to settings. */
    onOpenHub: (() -> Unit)?,
    onOpenSearch: (() -> Unit)?,
    modifier: Modifier = Modifier,
    /** A page's own line under the title, drawn as a mono micro-label. */
    subtitle: String? = null,
    /**
     * The live time left and the clock it is on, ticking once a second (see
     * `TimeLeft.kt`).
     * Passed as a [androidx.compose.runtime.State] and handed straight on
     * without being read here, so the second-by-second recomposition stops at
     * the pill instead of redrawing the whole bar. [NoTimeLeft] draws nothing.
     */
    timeLeft: androidx.compose.runtime.State<io.yosemitekids.app.data.Remaining?> = NoTimeLeft,
    /** Something is arriving; draws the slow arc round the avatar. */
    busy: Boolean = false
) {
    val tokens = kidTokens
    // Tight. This bar is the first thing on every tab, and on a phone its own
    // padding plus the gap between its five elements was pushing the first
    // shelf heading a third of the way down the screen — the owner's words
    // looking at a real phone were "a lot of wasted space near the top" and
    // "the space to the left and right of the elements is too much as well".
    //
    // The 44 dp hit targets below are untouched: what shrinks is the space
    // around them, not the thing a thumb has to land on.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KidGeometry.HEADER_GAP.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(start = PhoneGutter, end = PhoneGutter, top = KidGeometry.HEADER_GAP.dp, bottom = KidGeometry.HEADER_GAP.dp)
    ) {
        AppMarkTile()
        Column(Modifier.weight(1f)) {
            Text(
                title,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = androidx.compose.ui.unit.TextUnit(
                        19f, androidx.compose.ui.unit.TextUnitType.Sp
                    ),
                    lineHeight = androidx.compose.ui.unit.TextUnit(
                        24f, androidx.compose.ui.unit.TextUnitType.Sp
                    ),
                    fontWeight = FontWeight.Bold
                )
            )
            // Two lines, not one: beside the pill, search and avatar the wide
            // mono label had about twenty characters, and "48 CHANNELS · 2
            // WITH NEW VIDEOS" was cut to "2 WIT…", losing the half that
            // says why a kid came here.
            if (subtitle != null) Text(
                subtitle.uppercase(),
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // The micro-label: mono, wide-tracked, small. It is a count,
                // and counts are the one thing in this app that are read as
                // digits rather than as words.
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = androidx.compose.ui.unit.TextUnit(
                        9.5f, androidx.compose.ui.unit.TextUnitType.Sp
                    ),
                    fontWeight = FontWeight.Bold,
                    letterSpacing = androidx.compose.ui.unit.TextUnit(
                        0.14f, androidx.compose.ui.unit.TextUnitType.Em
                    ),
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                )
            )
        }
        TimeLeftPill(timeLeft)
        if (onOpenSearch != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(KidGeometry.HEADER_BUTTON.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable { onOpenSearch() }
            ) {
                Icon(
                    YosemiteIcons.Search, contentDescription = "Search",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(KidGeometry.HEADER_ICON.dp)
                )
            }
        }
        if (onOpenHub != null) {
            // 40 dp of face inside a 44 dp target: the drawn size is the
            // design's, the hit area is the platform minimum, and the two are
            // deliberately not the same number.
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .clickable { onOpenHub() }
            ) {
                if (busy) BusyRing()
                if (profile != null) ProfileAvatar(profile, size = KidGeometry.HEADER_FACE)
                else Icon(
                    YosemiteIcons.Person,
                    contentDescription = "Profile",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(26.dp)
                )
            }
        }
    }
}

/**
 * The launcher tile at header scale: the action colour, a play triangle, the
 * app's one piece of branding on a kid's screen.
 *
 * The triangle is drawn rather than set as "▶" because the glyph's side
 * bearings and line-height padding put it visibly off-centre in a tile this
 * small. It is [IconSet]'s "mark", whose points are `ic_launcher.xml`'s
 * fractions on the 24-unit grid, so the triangle's centroid — not its bounding
 * box — lands on the middle, which is what the eye reads as centred, and the
 * browser's header draws the same tile from the same path.
 */
@Composable
internal fun AppMarkTile(
    size: Dp = KidGeometry.MARK_SIZE.dp,
    radius: Dp = KidGeometry.MARK_RADIUS.dp
) {
    val tokens = kidTokens
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(size).background(tokens.action, RoundedCornerShape(radius))
    ) {
        Icon(YosemiteIcons.Mark, contentDescription = null, tint = tokens.onAction, modifier = Modifier.size(size))
    }
}

/** A bare icon in a header — search, back — sized for a thumb and a remote. */
@Composable
internal fun HeaderIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    IconButton(onClick = onClick, modifier = modifier.size(46.dp).tvFocusHighlight()) {
        Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(26.dp))
    }
}

/**
 * A channel's face as a rounded square. YouTube crops avatars to circles,
 * but the art families add is usually a square logo, and a circle cuts its
 * corners off (the black dot on a diamond, a wordmark losing its ends). A
 * squircle keeps the whole picture and still reads as "channel".
 */
@Composable
internal fun ChannelArt(
    url: String?,
    name: String,
    size: Dp,
    modifier: Modifier = Modifier,
    radius: Dp = size / 4,
    fallback: Color = MaterialTheme.colorScheme.surfaceVariant
) {
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(radius))
            .background(fallback),
        contentAlignment = Alignment.Center
    ) {
        // No picture yet: the channel's letter (channelInitial in :core), the
        // one the browser's tile and the home rail's chip wear too.
        if (url.isNullOrBlank()) Text(
            channelInitial(name),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        ) else PosterImage(url, name, Modifier.fillMaxSize())
    }
}

/** "NEW", as a small pill beside a name — never over the picture. */
@Composable
internal fun NewPill(modifier: Modifier = Modifier) {
    Text(
        "NEW",
        color = MaterialTheme.colorScheme.onPrimary,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
        modifier = modifier
            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    )
}

// `metaLine` and `relativeAge` live in :core (VideoMeta.kt) since 1.9.0: the hub
// composes the same line for the browser, and three faces need one spelling.

/**
 * The parent's "show when a video came out" switch, read wherever a tile
 * draws its meta line. A local rather than a parameter: every grid, row and
 * card would otherwise have to thread one boolean through call sites that
 * have nothing else to do with it.
 */
internal val LocalShowVideoAge = androidx.compose.runtime.staticCompositionLocalOf { false }

/** The meta line for a video tile, honouring the setting and an unknown date. */
@Composable
internal fun videoMeta(channel: String, publishedAt: Long?): String =
    metaLine(channel, if (LocalShowVideoAge.current) relativeAge(publishedAt) else null)

/**
 * The age half alone, for a row that has already named the channel — the
 * newest-video line on a channel row. Through [videoMeta] rather than
 * [relativeAge] directly, so the parent's switch governs this line too and
 * there is still exactly one place that reads it.
 */
@Composable
internal fun videoAgeMeta(publishedAt: Long?): String = videoMeta(channel = "", publishedAt = publishedAt)

/**
 * The right end of every page header: search, then the kid's face. The
 * avatar is the door to their corner — switch, change my look, the locked
 * parent settings — and it is on every screen except the player, so a kid
 * never has to find their way home to restyle themselves.
 */
@Composable
internal fun HeaderActions(
    profile: io.yosemitekids.app.data.Profile?,
    onOpenHub: (() -> Unit)?,
    onOpenSearch: (() -> Unit)?,
    /**
     * Something is arriving — new videos being fetched, settings syncing, the
     * search index crawling. Draws a slow arc around the avatar.
     *
     * The app already did all of this silently: a settings edit fans out to
     * every device about a second and a half after the last tap, and nothing
     * anywhere said so. A parent watching a TV that had not changed yet had no
     * way to tell "it is coming" from "it did not work", and pressed Push
     * again to find out.
     */
    busy: Boolean = false
) {
    if (onOpenSearch != null) {
        HeaderIconButton(YosemiteIcons.Search, "Search", onOpenSearch)
    }
    if (onOpenHub != null) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(46.dp)
                .tvFocusHighlight()
                .clip(androidx.compose.foundation.shape.CircleShape)
                .clickable { onOpenHub() }
        ) {
            if (busy) BusyRing()
            if (profile != null) ProfileAvatar(profile, size = 34)
            else Icon(
                YosemiteIcons.Person,
                contentDescription = "Profile",
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

/**
 * A slow arc travelling round the avatar while the app is fetching something.
 *
 * Deliberately quiet: a thin arc at partial opacity, three seconds a turn, no
 * colour change and no movement of the avatar itself. A kid should be able to
 * ignore it completely — it is there so a parent glancing at the screen can
 * tell the difference between working and stuck, not to ask anyone for
 * attention.
 */
@Composable
internal fun BusyRing() {
    val spin = rememberInfiniteTransition(label = "busy")
    val angle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = 3000,
                easing = LinearEasing
            )
        ),
        label = "angle"
    )
    val color = MaterialTheme.colorScheme.primary
    androidx.compose.foundation.Canvas(Modifier.size(44.dp)) {
        val stroke = 2.5.dp.toPx()
        drawArc(
            color = color.copy(alpha = 0.9f),
            startAngle = angle,
            // A quarter turn, so it reads as motion rather than as a
            // progress value it cannot honestly report.
            sweepAngle = 90f,
            useCenter = false,
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = stroke,
                cap = androidx.compose.ui.graphics.StrokeCap.Round
            ),
            topLeft = androidx.compose.ui.geometry.Offset(stroke, stroke),
            size = androidx.compose.ui.geometry.Size(size.width - stroke * 2, size.height - stroke * 2)
        )
    }
}

/**
 * A screen that must not have a video floating over it ends a live
 * picture-in-picture window as it opens: the parent settings (a PIN pad
 * under a corner video is a PIN pad a child is watching over), the
 * who's-watching picker and the profile hub (both hand the device to a
 * child, perhaps another one, whose time the window would go on spending).
 * Kid dialogs deliberately do not call it: a child keeps watching small
 * while they open a hold menu. Guard 97 names the callers.
 */
@Composable
internal fun YieldPip() {
    androidx.compose.runtime.LaunchedEffect(Unit) { PlayerActivity.finishLivePip() }
}
