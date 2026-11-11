package io.yosemitekids.hub

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.EnrolmentToken
import io.yosemitekids.app.data.KidPassword
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.Pin
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.SyncMeta
import io.yosemitekids.app.data.Video
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import java.io.File

/**
 * A hub with a family in it, started in this JVM for the browser smoke test.
 *
 * ### Why not the real entry point
 *
 * `Main` wires the master election and the crawl, and both reach YouTube. A
 * check that runs on every push must not, so this builds the same [HubServer]
 * with those two left null — which is what the constructor's own defaults are
 * for — and seeds a family through the real serializers. A page driven against
 * it is driven against the hub the family runs, minus the two things that talk
 * to the internet.
 *
 * It is in the TEST source set deliberately: nothing here ships in the image,
 * and no environment variable exists in production that could start a hub with
 * its rules half-wired.
 *
 * ### What it seeds, and why each piece
 *
 * Three children, because a catalogue with nothing hidden from anybody proves
 * no filter. One channel is Sam's alone, so a request for its video as Ada is
 * the smoke test's proof that the play gate runs **before** anything is
 * resolved: the answer must be a 403 with a policy reason, and a 502 would mean
 * the hub went looking for a stream. Ada has a web password, so the sign-in the
 * test drives is the one a family uses; Mia has one too, so the picker has two
 * faces to draw, and Sam has none, so the page's one sentence for whoever is
 * not listed is on screen. A home timezone, because without one the hub fails
 * closed for any kid with a time rule.
 *
 * Six more shared channels with no art and no posters at all, so a 1024 px
 * feed has enough cards to show its columns and the Channels tab draws the
 * initials a channel wears when the crawl found no picture. An empty poster
 * is also a fetch the page never makes: nothing here adds a request toward
 * i.ytimg.com, even a refused one.
 *
 * One DEVICE enrolment, minted through the same two calls `/enrol` makes,
 * with its token written to `device.token` beside the data. The runner posts
 * a television's heart to `/watchstate` with it and reads the browser's back,
 * which is the only check of the hub as a peer on that wire from outside.
 *
 * Prints one line the runner parses:
 *
 *     SMOKE port=<n> kid=<id> password=<word> hidden=<videoId>
 */
object SmokeHub {

    private const val ADMIN = "smoke-admin-token"
    private const val KID_ADA = "ada00001"
    private const val KID_SAM = "sam00001"
    private const val KID_MIA = "mia00001"
    private const val ADA_PASSWORD = "otter"
    private const val MIA_PASSWORD = "heron"
    private const val HIDDEN_VIDEO = "sam0000000a"

    /** The shared channels with no art: name, and the stem of their ids. */
    private val ARTLESS = listOf(
        "Birds" to "birds", "Trains" to "trains", "Space" to "space",
        "Oceans" to "oceans", "Dinosaurs" to "dinos", "Music" to "music"
    )

    @JvmStatic
    fun main(args: Array<String>) {
        val dir = File(args.getOrNull(0) ?: "build/smoke-hub").apply {
            deleteRecursively()
            mkdirs()
        }
        val port = args.getOrNull(1)?.toIntOrNull() ?: 0
        // Fixed, so a run at 23:59 is the same run as one at noon.
        val now = 1_780_000_000_000L

        val store = HubStore(dir)
        val index = ChannelIndex(File(dir, "search-index"))
        seedFamily(store, now)
        seedIndex(index)
        // One video Ada finished, through the history's own write path, so the
        // walk meets a finished card: dimmed, its length kept on the poster,
        // and WATCHED beside its channel line as the app's tile draws it.
        HubKidHistory(dir) { now }.save(KID_ADA, Video.watchUrl("share00000c"), 180_000L, 180_000L)

        // A real clock, not the seeded `now`: the countdown is the one thing
        // here that only means something if time passes. The seeded document
        // keeps its fixed stamps, so what a page DRAWS stays deterministic.
        val tokens = HubTokens(dir)
        File(dir, "device.token").writeText(enrolDevice(tokens, now).value)
        val server = HubServer(store, tokens, port, ADMIN, index = index)
        val bound = server.start()
        println("SMOKE port=$bound kid=$KID_ADA password=$ADA_PASSWORD hidden=$HIDDEN_VIDEO")
        System.out.flush()
        // The runner kills this process when the browser is done with it.
        Thread.currentThread().join()
    }

    private fun seedFamily(store: HubStore, now: Long) {
        val shared = WhitelistEntry(
            "UCshared", "https://www.youtube.com/channel/UCshared", "Nature", SourceKind.CHANNEL
        )
        val samOnly = WhitelistEntry(
            "UCsam", "https://www.youtube.com/channel/UCsam", "Older", SourceKind.CHANNEL,
            profileIds = setOf(KID_SAM)
        )
        val artless = ARTLESS.map { (name, stem) ->
            WhitelistEntry("UC$stem", "https://www.youtube.com/channel/UC$stem", name, SourceKind.CHANNEL)
        }
        val config = Whitelist(
            sources = listOf(shared, samOnly) + artless,
            blockedVideoIds = emptySet(),
            profiles = listOf(
                Profile(
                    id = KID_ADA, name = "Ada", avatar = "🦦",
                    webPassword = KidPassword.record(ADA_PASSWORD, now),
                    // A budget, so the countdown is something the smoke test can
                    // see: a pill that never renders is a pill never checked.
                    limits = Limits(sessionMinutes = 15, weekdaySessions = 2, weekendSessions = 2)
                ),
                Profile(id = KID_SAM, name = "Sam", avatar = "🦊"),
                Profile(
                    id = KID_MIA, name = "Mia", avatar = "🐙",
                    webPassword = KidPassword.record(MIA_PASSWORD, now)
                )
            ),
            // Every kid route that touches the clock needs this; without it the
            // hub refuses to play anything for a kid with a time rule.
            homeZone = "Pacific/Auckland",
            // A pinned card, so the walk meets the hero and its play disc.
            pins = listOf(Pin(kidId = KID_ADA, sourceId = "UCshared", rank = 1000)),
            sync = SyncMeta(docAt = now)
        )
        checkNotNull(store.merge(ConfigJson.toJson(config), "smoke", now)) {
            "the seeded family did not survive the hub's own merge"
        }
    }

    private fun seedIndex(index: ChannelIndex) {
        fun video(source: String, id: String, title: String, seconds: Long) =
            ChannelIndex.IndexedVideo(
                videoId = id, title = title, channelName = source,
                thumbnailUrl = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
                durationSeconds = seconds, sourceId = source,
                publishedAt = 1_779_000_000_000L
            )
        index.addVideos(
            "UCshared",
            listOf(
                video("UCshared", "share00000a", "Otters at the river", 320),
                video("UCshared", "share00000b", "How a nest is built", 540),
                video("UCshared", "share00000c", "Counting to ten", 180)
            ),
            complete = true
        )
        index.setArt("UCshared", avatarUrl = null, bannerUrl = null)
        // Three or four apiece, no poster, and setArt with no avatar: the
        // crawl's own record of a channel it found no picture for.
        val titles = listOf("A first look", "Up close", "How it works", "One more time")
        ARTLESS.forEachIndexed { n, (name, stem) ->
            val source = "UC$stem"
            index.addVideos(
                source,
                titles.take(3 + n % 2).mapIndexed { i, t ->
                    ChannelIndex.IndexedVideo(
                        videoId = stem.padEnd(10, '0') + ('a' + i), title = "$name: $t",
                        channelName = name, thumbnailUrl = null,
                        durationSeconds = 200L + 40 * i, sourceId = source,
                        publishedAt = 1_778_000_000_000L - i
                    )
                },
                complete = true
            )
            index.setArt(source, avatarUrl = null, bannerUrl = null)
        }
        index.addVideos(
            "UCsam",
            listOf(video("UCsam", HIDDEN_VIDEO, "Only Sam may watch this", 400)),
            complete = true
        )
    }

    /**
     * A television's credential, minted the way `/enrol` mints one: a pending
     * code, then the approval a parent gives it. Test source only, like the
     * rest of this file.
     */
    private fun enrolDevice(tokens: HubTokens, now: Long): EnrolmentToken {
        val code = checkNotNull(tokens.startEnrolment("Smoke television", now)) {
            "the smoke hub could not open an enrolment"
        }
        return tokens.approve(code, now, HubTokens.Kind.DEVICE).getOrThrow()
    }
}
