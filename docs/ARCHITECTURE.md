# Yosemite Kids — architecture map

A reading guide for the codebase: what lives where, how data flows, and where
to make which kind of change. Line-level detail is in the code comments; this
is the map.

## One paragraph

A single Android app (Kotlin + Jetpack Compose, `minSdk 26`) installed on both
the **parent's phone** and every **kid device** (Google TV, tablet, phone).
The kid side is a whitelist-only YouTube player: channels come from a
`config.json` the parent edits on their phone and pushes over the home LAN;
streams are resolved with NewPipeExtractor and played by Media3/ExoPlayer.
There is no cloud. The only network services are YouTube itself, SponsorBlock
(optional), the optional AI screening endpoint the parent configures, and a
tiny Cloudflare Worker that turns website/app suggestions into GitHub PRs for
the community channel directory.

Optionally there is a **hub**: the same config, the same merge, in a Docker
container on something that stays powered. It is a peer, not a server — a
family that never runs one sees no difference — and it is administered from a
browser rather than from the phone, which is why `SettingsSurface` exists to
keep the two faces saying the same thing. It holds no credential on any device
by design: it answers, and it nudges. `docs/HUB.md` is the deployment and
parent-facing half.

This file is the map of *where*. `docs/HOW-IT-WORKS.md` is the map of *how*:
it follows a pairing, a credential, a saved setting, a minute of watching, the
crawl and the Docker image across phone, television, hub and browser, and
lists every trigger and what it refreshes. Read it before changing anything
that touches two faces.

## Source layout

Four Gradle modules. `:app` is the Android app. `:core` is the pure config
model and merge (no disk, no clock, no Android; guarded). `:crawl` is the
network layer, the YouTube repository, the search index and its crawler, plain
JVM (no Android; guarded), so the phone's worker and the hub's scheduler run
one crawler. `:hub` is the Docker container: config store, LAN routes, the
admin GUI, and since 1.0.5 the crawl itself (`HubCrawl`) and the election
(`HubMaster`). `:app` and `:hub` depend on `:crawl` and `:core`; `:crawl`
on `:core`; nothing depends on `:app`.

```
app/src/main/java/io/yosemitekids/app/
├── YosemiteKidsApp.kt            Application: OkHttp/NewPipe wiring, Coil image loader
├── data/                     Everything that isn't a screen
│   ├── Whitelist.kt          Domain model: WhitelistEntry, Source, Limits, TimeWindow,
│   │                         Profile visibility, AiConfig. Whitelist = the family config.
│   ├── ConfigStore.kt        config.json on a device, over ConfigFile (:crawl), which
│   │                         holds the lock, the strip and the write; here the last
│   │                         good copy, the Keystore stash and a kid's restyle overlay.
│   ├── Profiles.kt           Kid profiles, ProfileNamespace (per-kid store suffix),
│   │                         ActiveProfileStore (who's watching on this device)
│   ├── KidPrefs.kt           What one kid chose on the chips (sort, order).
│   │                         Device-local and per kid — a choice, not a rule
│   ├── SettingsStore.kt      The parent gate: the PIN, stretched by :core's Pbkdf2,
│   │                         never plaintext. Both legacy formats still verify
│   ├── DeviceLocks.kt        This device's two GuessLocks - each kid's picker door,
│   │                         and the parent PIN (capped at five minutes) - kept in
│   │                         guess_lock prefs across a restart. Never backed up,
│   │                         never in config.json (guard 83)
│   ├── WhitelistRepository.kt  The form-managed config as the one source of truth
│   ├── SessionGuard.kt       The device's screen-time STATE over prefs, per kid
│   │                         (sitting, lock, pass, tallies, grants); the rules
│   │                         are ScreenTime's. Its rules mirror has one writer,
│   │                         mirrorEveryKid (guard 81).
│   ├── PairedDevice.kt       A peer this device administers or syncs with: its
│   │                         token, its identity, isHub vs secretless, and the
│   │                         list operations keyed by it (upsertPaired,
│   │                         removePaired, renamePaired)
│   ├── PairingStore.kt       This device's pairing prefs: role, its own pairing
│   │                         token, the phones it approved or has pending, the
│   │                         paired list; PairingEvents, bumped on every change
│   │                         to that list
│   ├── PairingWindow.kt      The first-admin window, open only while the TV's QR
│   │                         is on screen
│   ├── LanServer.kt          The token-gated HTTP listener every device runs
│   │                         (bounded reads, a whole-request deadline), and
│   │                         ConfigEvents, fired by an accepted push. handle()
│   │                         frames and bounds; Route lists every route and
│   │                         whether it answers before the token; serve()
│   │                         answers (guard 105). See docs/LAN-API.md.
│   ├── LanClient.kt          The phone side of every LAN call (replies read
│   │                         through peekBody), the re-discovery sweep, and
│   │                         LanPushScope, which outlives the settings screen
│   ├── SweepBackoff.kt       How long before the /24 is swept again for a
│   │                         device that has gone missing
│   ├── DeviceKind.kt         tv / tablet / phone as /status reports it (guard
│   │                         31's one exception to FormFactor)
│   ├── ConfigSync.kt         The config reconcile, off the ViewModel: the backstop
│   │                         behind Settings.pushAll; SweepGate, so a nudge that
│   │                         lands mid-sweep is owed a pass (guard 95)
│   ├── ConfigSyncWorker.kt   The same sweep on a schedule, so a device nobody opens
│   │                         still converges
│   ├── CatalogueSweep.kt     A parent's phone screening the hub's catalogue: after the
│   │                         sweep, only where a parent turned it on, one batch of 30
│   │                         a quarter hour at most, through the Screener (guard 91)
│   ├── HubEnrolment.kt       Joining a Docker hub: the device asks, then a human
│   │                         with the admin secret approves the code. docs/HUB.md
│   ├── UsageSync.kt          The half of a shared budget that moves — minutes out
│   │                         to peers, minutes in, folded into what the player
│   │                         enforces. Empty for a family on the default scope
│   ├── WatchSync.kt          Cross-device merge of history + saved lists (LWW),
│   │                         on WatchStateWire; exchange() is a television's own
│   │                         trade with its hub, from ConfigSync's sweep
│   ├── WatchHistory.kt       Resume points per video, per kid
│   ├── SavedListStore.kt     Favorites + Watch later (TSV, tombstones)
│   ├── QueueStore.kt         "Up next" lineup (device-local)
│   ├── UsageStore.kt / ChannelUsage.kt   Per-channel opens/minutes (sorting, stats)
│   ├── WatchLedgerStore.kt   The watch ledger on disk: this device's own cells and
│   │                         what it has learned from peers. Own file, own lock —
│   │                         never config.json (guard 44). Served at GET|POST /usage.
│   ├── Stats.kt              The /stats payload for the parent's dashboard
│   ├── Digest.kt             Weekly digest baselines
│   ├── YouTubeRepository.kt  NewPipeExtractor wrapper: sources, feeds, stream
│   │                         resolution, retry policy
│   ├── ChunkedStreamDataSource.kt  Media3 data source that fetches googlevideo in
│   │                         ranged chunks (defeats throttling)
│   ├── SourceCache.kt / VideoCache.kt   Last-known channel tiles and feed pages;
│   │                         page 1 is only ever merged in (mergePage1), never cut back
│   │                         unless it is the source's whole list
│   ├── ChannelPlaylistsCache.kt  Which playlists a channel has, one fetch a day.
│   │                         A saved empty list is a real answer
│   ├── SourceFirstSeen.kt    When each source first turned up on THIS device, so a
│   │                         channel added minutes ago reads as new, not missing
│   ├── ContentWarm.kt        The worker's page-1 walk, the one-walk-per-device lane
│   │                         both warms share, and the tile a cached channel paints with
│   ├── ContentWarmWorker.kt  the worker that runs it
│   ├── ChannelIndexAndroid.kt  ChannelIndex(context): the app's factory for :crawl's index
│   │                           (no read memo: a television's RAM is not the hub's)
│   ├── IndexCrawlWorker.kt   The 15-minute shell around :crawl's IndexCrawlRun,
│   │                         master-only; every device runs its drop pass
│   ├── IndexPull (in :crawl) Pulling the hub's index, called from ConfigSync.sweep
│   ├── AiScreener.kt / Screening.kt / DeepCheck.kt / Captions.kt
│   │                         Optional AI content screening (title pass, deep check)
│   ├── ScreeningStoreAndroid.kt  The device's verdicts at filesDir/screening.json —
│   │                         a function named like the constructor it replaced
│   ├── Downloads.kt / DownloadService.kt / DownloadChecker.kt / LocalLibrary.kt
│   │                         Offline copies with parent approval; sideloaded files
│   ├── Backup.kt             Full backup/restore bundle (config + watch state + verdicts)
│   ├── Diag.kt               The diagnostic ring: every Log.w/Log.e (guard 68)
│   │                         plus the crash handler, drained into the hub's
│   │                         POST /report by the sweep. Its own file, never config
│   ├── PlaybackBreaker.kt    One failed video is skipped; two in a row is YouTube
│   │                         refusing, and the player stops walking the queue
│   ├── SearchHistoryStore.kt A kid's recent searches on this device; the rules
│   │                         are RecentSearches in :core, shared with the hub
│   ├── KidNotices.kt         In-app pills the kid sees (grants, rule changes)
│   ├── NowPlaying.kt         What's playing (for /stats) + RemotePlayerControl bridge
│   ├── SponsorBlock.kt       Segment lookup by hashed video id
│   ├── Http.kt               The shared internet OkHttpClient (resilient DNS)
│   ├── Updater.kt            Self-update from version.json + GitHub releases
│   ├── Directory.kt / DirectorySubmitter.kt   Community channel directory
│   ├── SecretStore.kt        Keystore-encrypted AI API key, in DeviceStores.SECRETS:
│   │                         excluded from backup and transfer by name (guard 9)
│   ├── DeviceStores.kt       Every store this device keeps and three decisions about
│   │                         each (per kid, backed up, travels). The only door to a
│   │                         prefs file or filesDir; the backup rules are written
│   │                         from its rows (guard 9)
│   └── TimeWindows.kt / Tsv.kt   Pure helpers
└── ui/
    ├── MainActivity.kt       Host: config preload, LanServer start, profile
    │                         resolution, pairing flow, launches PlayerActivity
    ├── MainViewModel.kt      Home/channel/list state, refresh, LAN sync loops,
    │                         hold-menu actions, "Play on TV"
    ├── HomeState.kt          Screen sealed interface + UiState, and the KidSurface each Screen draws (surfaceOf, emptyLineFor)
    ├── FormFactor.kt         Which of the two shapes this app takes. Almost every
    │                         layout decision downstream is really this one
    ├── OnScreen.kt           A screen nobody can see does no work: how an activity sets
    │                         its content (setScreenContent) and how a repeating
    │                         effect waits (screenTick); guard 113
    ├── ChannelShelves.kt     The ten-foot design unit in dp (tvUnits): 960/1280 of
    │                         the handoff's TV frames
    ├── YosemiteScreen.kt     Screen container: transitions, titles, back, errors
    ├── TvNavRail.kt          The television's chrome: the rail, its two widths
    ├── TvScroll.kt           How a television page moves vertically: a whole shelf
    │                         settles at the lead line (TvShelfSnap, TvShelfUnit,
    │                         TvSnapContainer; guard 103)
    ├── HomeShelfCounts.kt    What each shelf has to show. All that stayed when
    │                         the shelf model moved to :core — it reads UiState
    ├── HomeShelves.kt        One home, both shapes: the shelf walk, the hero
    ├── HomeScreens.kt        Shared home pieces: rails, header, Channels tab
    ├── VideoGrid.kt          Poster grid, hold menu, queue list, watched shelf
    ├── SearchField.kt        The kid-facing search field, whitelist-scoped: there is
    │                         no "whole of YouTube" for it to leak into
    ├── TimeLeft.kt           rememberTimeLeft (the binding rule, aged between
    │                         reads), and the pill that draws it
    ├── Tiles.kt              Shared tile pieces: PosterImage, pressScale, chips
    ├── FocusHighlight.kt     TV focus ring + D-pad helpers (hold, throttle), the
    │                         focus edge, the opening focus (TvOpeningFocus)
    ├── ProfilePicker.kt      "Who's watching?" + direction-PIN entry, and the kid's
    │                         browser password as a typed way past it (pickerGate);
    │                         both counted per kid in one lock (DeviceLocks)
    ├── PlayerActivity.kt     The player: gate, resolve, ExoPlayer, kid controls
    │                         overlay, end card, listen mode, remote keys
    ├── PlayerCountdown.kt    PlayClock and the last-five-minutes ring: when the
    │                         countdown shows, and how full it is
    ├── PlayerGestures.kt     How a downward drag becomes "put it in the little
    │                         window" — travel and velocity in dp — and what
    │                         that window may do on its own (PlayerPip, guard 97)
    ├── ListenService.kt      Foreground service for screen-off audio
    ├── LanService.kt         Televisions only: a foreground service that keeps the
    │                         process, and the LAN server in it, alive after the app
    │                         is closed; rebuilds the server if the system restarts it
    ├── LanServers.kt         buildLanServer: the LAN server wired to this device's
    │                         stores, called by MainActivity and by LanService
    ├── Settings.kt           Parent settings: the PIN/biometric gate, the page
    │                         router, the Devices page and its "what went wrong"
    ├── SettingsRows.kt       The two rows every settings page is built from
    ├── SettingsAi.kt         The Screening page's AI connection row and its presets
    ├── SettingsDiscovery.kt  AI discovery, and the community directory section
    ├── SettingsDownloads.kt  What offline downloads are, for the page's "?"
    ├── SettingsHomeRows.kt   The home-row editor: which shelves, in what order —
    │                         every edit through HomeRows.withOrder
    ├── Reorder.kt            The parent editors' drag handle (ReorderableColumn):
    │                         drag, or tap for Move up / down / to top (guard 98)
    ├── SettingsHub.kt        Connecting this household to a self-hosted hub,
    │                         and leaving it (everywhere or just this phone)
    │                         or rejoining it in place
    ├── SettingsImportExport.kt  whitelist.txt in and out, and the directory offer
    ├── SettingsScreenTime.kt The kid's recurring rules, in one card, and the
    │                         family's home time zone (HomeZoneRow)
    ├── KidsSettings.kt       Kid profile editor
    ├── KidStats.kt           The ranges the stats chips offer — only what
    │                         SessionGuard.history can honestly answer
    ├── StatsScreen.kt / DigestScreen.kt   Parent dashboards
    ├── Theme.kt              The Compose binding of :core's DesignTokens (the two
    │                         kid schemes, the type scale), the parent-facing
    │                         palette, formatClock
    └── KidTokens.kt          action / timeWarning / watched / offline, derived
                              per ground from :core's canonical hues
```

The three modules the app shares with the container. `:core` and `:crawl` keep
the app's own package name (`io.yosemitekids.app.data`) because the classes
moved out of it and a package rename would have been a merge conflict in every
file that imports one.

```
core/src/main/kotlin/io/yosemitekids/app/data/     the pure rules: no disk, no clock, no Android
├── Whitelist.kt        The family config model: WhitelistEntry, Source, Limits,
│                       TimeWindow, Profile, AiConfig; KidRefs, the one rule
│                       for what a kid list becomes when a kid is removed
├── ConfigJson.kt       (de)serialization + the fingerprint both faces compare
├── ConfigMerge.kt      Two documents in, one out. Unit by unit, at the JSON
│                       level, and it reads no clock (guard, and the sync skill)
├── ConfigStamp.kt      What a save records: per-unit stamp, tombstone, log line
├── SyncDecision.kt     What the sweep does about one peer
├── SyncCadence.kt      Every timer a sync depends on: the backstop (WorkManager's
│                       floor; the hub's crawl and master tick keep step) and
│                       the in-app sweep. No clock (guard 106)
├── SettingsSurface.kt  The settings manifest: groups, controls, words, and
│                       which face each belongs to. Guards 1-3, 11 and 26 read it
├── SettingsLines.kt    The sentences a parent reads on both faces, built from
│                       state: the pause states, the root rows' lines, the sync
│                       verdict, the rate, age and grant words
├── SettingsScalars.kt  The loose `settings` scalars, one row each: the change
│                       feed's line and code, the diff's noun, the JSON key
├── FamilyDay.kt        One spelling of "what day is it", for everything that
│                       buckets by day — and the ratchet that stops a device's
│                       own day moving backwards (guard 43)
├── UsageLedger.kt      The watch ledger's laws: grow-only cells keyed
│                       (kid, day, device), joined by per-cell max, no clock.
│                       Deliberately NOT part of the config (guard 44)
├── SafeText.kt         What a child may read of stranger-written prose: a
│                       channel's description with every link, bare domain,
│                       @handle and e-mail address taken out. Applied at the
│                       extractor boundary, never at the draw site (guard 52)
├── RecentSearches.kt   Newest first, no repeats, eight, and the × forgets one:
│                       the phone's store and the hub's per-kid list both call it
├── Grants.kt / KidChoices.kt / Profile.kt / TimeWindows.kt / Tsv.kt
├── MasterElection.kt / MasterToken.kt   Who builds the search index (clock passed in)
├── Identities.kt       PairingToken, EnrolmentToken, HubSelfToken: three
│                       32-character tokens as three types, so the seams where
│                       they meet cannot take one for another. Plain strings on
│                       the wire (guard 88)
├── Budget.kt           How many ms a kid's rules allow in a day. Three lines of
│                       arithmetic, shared because two faces now answer it
├── ScreenTime.kt       The one screen-time engine: pause, windows, the sitting
│                       and its break, the day. Both enforcers decide through it
│                       (guard 84); pure, clock passed in
├── HomeRows.kt         One row of a kid's home as the parent arranged it; the
│                       shelves themselves are HOME_SHELVES in ui/. rowSource:
│                       what a parent-added row may draw, fail closed
├── SourceDoor.kt       The one door a channel enters the list by: withAdded is
│                       the only append, audience what "Who is this for?"
│                       becomes. The phone's adder and the hub's paste call it
│                       (guard 86)
├── VideoRulings.kt     Rulings (the four per-video sets) and the one place an
│                       answer about one video becomes them: exact sets, a kid
│                       never both, a family block split per kid (guard 87)
├── FirstKid.kt         What a first run does and what a new kid starts with:
│                       the one-time migration of a kid-less config with rules,
│                       the first kid taking the house rules, a later kid the
│                       first kid's. The phone's form and the hub's patch call it
├── Pins.kt             The pinned hero's ranks: withRow is the ONLY place a
│                       rank is minted, the cap applied, or an invisible
│                       source refused (guard 42). Both editors go through it
├── PasswordRecord.kt   A stored password: never the password, only what verifies
│                       one. Pbkdf2 is here, and the hub's admin password and a
│                       kid's web password both derive through it
├── GuessLock.kt        Wrong guesses at a credential, per key: five close the
│                       door for a minute, doubling to a cap. /kid/claim, the
│                       device picker and the parent PIN all count with it
│                       (guard 83); never in config.json, never HubSessions
├── RateWindow.kt       Attempts in a sliding window, optionally escalating,
│                       optionally per caller: enrolment, the kid's claim,
│                       posters, the admin sign-in, a device's pairing and
│                       sync nudge. GuessLock is the other shape. No clock
│                       (guard 109)
├── BuildSkew.kt        Which of two builds is older, by name (the hub sends no
│                       versionCode), and the stale-hub sentence both faces
│                       show. Neither face blocks a sync on it
└── BackupFile.kt       The backup envelope, so the phone and the hub write one shape

core/src/main/kotlin/io/yosemitekids/app/ui/       what both faces draw, as data
├── HomeSections.kt     The home as data: shelf ids, the catalogue, the saved
│                       order, pinMeta and the fail-closed resolvePins, the
│                       television's opening focus. Guard 47; no Compose in it
├── VideoMeta.kt        "Channel · 3 days ago": relativeAge and metaLine, one
│                       spelling for the phone, the TV and the hub's kid page
├── DesignTokens.kt     The one palette and type scale, as ARGB ints and sp
│                       numbers: KidHues, KID_DARK, KID_LIGHT, KidType, and the
│                       colour maths that derives a signal colour for a ground
├── KidSurface.kt       Every kid-facing surface: which faces draw it, what decides
│                       its contents, where a child reaches it. NOT documentation —
│                       guard 62 reads it and fails the build in both directions
├── KidWords.kt         What a CHILD reads when something will not play, beside
│                       HubPolicy.Decision's detail, which is what a PARENT reads;
│                       time left (timeLeft, ClockWords) in one vocabulary
├── KidState.kt         The page's one state - watching, or resting and why, its
│                       icon and when it lifts - built by KidState.of from the
│                       refusal code on the device and on the hub (guard 96)
├── IconSet.kt          Every icon by name, Material Symbols path data: the app
│                       builds every YosemiteIcons vector from it, kid-tokens.css
│                       carries it as --yk-icon-* masks for the browser (guard 101)
├── KidTokensCss.kt     The same table as CSS custom properties. Run by
│                       :hub:generateKidTokensCss; never checked in (guard 48)
├── ParentTokens.kt     The parent's palette, for the app's Settings and the
│                       console (guard 116)
└── ParentTokensCss.kt  Its stylesheet, by :hub:generateParentTokensCss

crawl/src/main/kotlin/io/yosemitekids/app/data/    network, disk, clock — plain JVM
├── Http.kt             The one OkHttpClient, and restrictTo() — the hub arms it
│                       at startup so the crawler can reach YouTube and nothing else,
│                       at every redirect hop as well as the first
├── YouTubeRepository.kt / Extractor.kt / OkHttpDownloader.kt   NewPipeExtractor
├── SavedListStore.kt / QueueStore.kt   the kid's lists and lineup, here rather
│                                       than in :app since R3 so the hub shares
│                                       the merge (AndroidStores.kt is the
│                                       phone's factory)
├── WatchStateWire.kt   the /watchstate payload a phone, a television and the hub
│                       all speak: one spelling of its keys, each kid's newest 300
│                       history rows, and no queue (guard 102)
├── PlaylistCrawlRun.kt   a channel's playlists, indexed after the index pass; a
│                         listing re-taken on a page-1 move or weekly, a playlist
│                         re-read when its count moves or monthly
├── RefreshRun.kt         the hub's page 1 of every finished source (daily; every
│                         other day with no playlists; weekly for a playlist),
│                         paid for out of the playlist pass's budget
├── WarmPace.kt           the page-1 warm's pace (4 s apart, 12 a walk, nothing under
│                         2 h old) and its loop; both of the app's warm paths walk it
├── CrawlWords.kt         what the faces say about the hub's crawl (standing aside
│                         for a watching child), rendered by HubWeb, called by the phone
├── PlaybackCache.kt / PlaybackBreaker.kt   resolved streams held 20 min, and the
│                                           stop after two failures in a row
├── AtomicWrite.kt        writeAtomically / moveOver - temp file, fsync, atomic
│                         move; bytes a store cannot parse kept as
│                         <name>.unreadable when it asks. The one way a
│                         document a store reads back is written whole (guard
│                         107); thumbnails, subtitles and the APK stream past it
├── ConfigFile.kt         config.json on disk for both faces: the store's lock, the
│                         one strip and write, damaged bytes kept as
│                         config.json.unreadable, the merge's not-a-config and
│                         moved rules (guard 108). ConfigStore and HubStore hold it
├── ChannelIndex.kt / IndexCrawler.kt / IndexCrawlRun.kt / IndexPull.kt
│                       The index keeps each video's date and view count (roadmap
│                       2M); a source YouTube refuses is marked gone, skipped for
│                       a day and never a failed run. ChannelIndex.search is the
│                       one search match, over files on a device, over the
│                       catalogue's rows on the hub; loadSource keeps each
│                       parse on (mtime, length), except on a device
├── PlaybackCache.kt    Resolved streams for twenty minutes, keyed on page URL and
│                       ceiling, forgotten whole on a playback failure
├── AiScreener.kt / ScreeningStore.kt   The screener and the verdict store
├── Screening.kt        "May this child see this video?" — the one predicate,
│                       beside the verdicts it reads, so the app and the hub
│                       answer with the same function (guard 46)
├── KidFilter.kt        The one row rule — the parent's blocks, the minimum
│                       length, screening — that every shelf, both player rows,
│                       search and the hub's catalogue run (guard 46), and
│                       tally/forParent, a channel page's shown, waiting,
│                       held and blocked for a parent; and
│                       KidReach, which of the family's tiles, a channel's
│                       own playlist rows and a shared device's downloads a
│                       kid can reach
├── CatalogueQueue.kt   The hub's catalogue as the rows still waiting for a
│                       verdict (KidFilter.awaits, one note per uploader), the
│                       /index-unscreened wire shape, and CatalogueSpend, what
│                       screening it has cost in calls and tokens, and
│                       CatalogueWords, what both faces say about it (guard 91)
├── SearchMatcher.kt    What a typed word finds: whole words, or the start of
│                       one from three letters, never the middle
├── IndexSourceParam.kt The source= of /index, written and read once for a
│                       device and the hub
├── BoundedCache.kt     The extractor memos, kept to a handful
├── SearchRank.kt / SearchOrder.kt   How good a hit is for this child, and the
│                       orders the results screen can honestly offer, with their
│                       words (label); "Newest" since the index kept its dates
├── KidHome.kt          What a kid's home is made of, for both faces: keep
│                       watching, history, suggestions, interleave,
│                       channelAffinity (search's and suggestions' weight),
│                       FINISHED_FRACTION - the line between "watched" and "in
│                       progress" that the shelves and the end card agree on -
│                       and what plays next (channelAfter, UP_NEXT_SECONDS)
├── StreamChunker.kt    The range arithmetic googlevideo serves at speed, in one
│                       place for everything that fetches a stream
├── ui/KidOrder.kt      orderByPopularity / orderByWatched / orderChannels /
│                       filterVideos: how a shelf is sorted, on every face
└── QualityTargets.kt / PlaylistRef.kt / LocalUrls.kt / CrawlModule.kt

hub/src/main/kotlin/io/yosemitekids/hub/          the Docker container
├── Main.kt             Boot: data dir, arm the host allow-list, wire the store
│                       to the nudge, print (or withhold) the admin token
├── HubServer.kt        The one listener: every console and device route —
│                       see docs/LAN-API.md, and guard 30. The parents'
│                       session is a header, never a cookie (guard 59). It
│                       builds HubKidServer and registers its routes on itself
├── HubDash.kt          The DASH manifest a browser plays HD through
├── HubHttp.kt          The headers (and the CSP) every reply on either face carries
├── HubKidHome.kt       What every kid route answers: home, channels, search, You,
│                       and what plays when a video ends (nextAfter)
├── HubKidHistory.kt    Where a browser got to in each video
├── HubMedia.kt         Ranges, content types, the stream and segment slots
├── HubPolicy.kt        The one answer to "may this child play this video"; its
│                       clock half is ScreenTime.decide over the kid's web sitting
├── HubCatalogue.kt     The catalogue a parent's phone screens for the browser:
│                       rows leased ten minutes at a time, the answer to a
│                       lease adopted over a stale verdict, and the console's
│                       count of what is still hidden (guard 91), and each
│                       channel's tally (bySource)
├── HubQr.kt            The claim QR the console draws
├── HubSavedLists.kt    The kid's four lists, over :crawl's store; three of them
│                       travel, through HubWatchState
├── HubWatchState.kt    The hub's half of /watchstate: a browser's lists and
│                       history traded with devices like any peer, through
│                       WatchStateWire and SavedListStore.merge (guard 102)
├── HubStream.kt        Resolved URLs, the DASH renditions, and the chunk pump;
│                       held as long as PlaybackCache holds them (guard 106)
├── HubWatchMeter.kt    Minutes for a browser, the kid's sitting (one per kid
│                       across their browsers, in memory, moved by
│                       ScreenTime.afterTick), and whether anyone is watching
├── HubKidServer.kt     The kid app: the page at /kid and every route under
│                       /kid/, a JSON 404 for everything else there, and no
│                       CORS header anywhere. The wall between it and the
│                       console is built from credentials — the kid cookie is
│                       scoped to /kid/ and the console never reads it — and
│                       a browser gets in by a parent's QR or the kid's own
│                       password (a per-kid GuessLock from :core throttles
│                       that, the one the device picker counts with). The
│                       claim and posters per browser count with RateWindow.
│                       Guards 57-60
├── HubReports.kt       What the clients said went wrong: POST /report and
│                       POST /kid/report land here, printed to stdout as they
│                       arrive and kept in memory for the console's Device log
├── HubKidSearches.kt   Each kid's recent searches for the browser's search page,
│                       through RecentSearches in :core; the × and Clear all
│                       are POST /kid/search
├── CodeBook.kt         The short-code machine HubTokens and HubBrowsers mint
│                       and redeem through: one alphabet, the sweep, the cap,
│                       redeem once, a try burned on every live code (guards
│                       57, 110)
├── HubBrowsers.kt      browsers.json: the one-shot codes a parent mints (the
│                       QR's payload, a CodeBook of their own) and the
│                       browsers that got in. A
│                       credential that can do nothing but play video, bound
│                       to one kid when it was minted. A copy that will not
│                       parse is kept as browsers.json.unreadable, not lost
├── HubStore.kt         config.json on the volume, over ConfigFile (:crawl), the
│                       core a device's ConfigStore holds too. Stamped writes,
│                       the ring rotated on the write's hook and the edit's own
│                       clock; configOk is answered without the lock. Only a
│                       restore or a device's push writes over a file that will
│                       not parse (its bytes kept aside by the write)
├── HubSecrets.kt       secrets.json: the AI key, served to a parent, never merged
├── HubUsage.kt         usage.json: the watch ledger. Its own file and its own
│                       lock — HubStore, the fingerprint, sync.log and the
│                       version ring are untouched by watch traffic (guard 44).
│                       The one calendar this box reads is the family's own
│                       (Whitelist.homeZone), never the container's (guard 27)
├── HubTokens.kt        devices.json: enrolments, their kind, address, last seen,
│                       and the enrolment codes (a CodeBook).
│                       A hand edit that will not parse is kept as
│                       devices.json.unreadable before anything writes
├── HubPassword.kt      PBKDF2 verify/derive, shared shape with the phone's PIN
├── HubSessions.kt      Browser sessions and the escalating sign-in lockout (a
│                       RateWindow that doubles each fill, to six hours)
├── HubWeb.kt           The GUI's data layer: /api/state, the patch allow-list
│                       (a home zone it cannot read is refused, zoneRefused),
│                       and each channel's tally on demand (channelScreening)
├── HubVersions.kt      The five-snapshot restore ring, and the restore: a
│                       stamped edit, over an unreadable file against the
│                       newest version that still reads
├── HubNudge.kt         POST /sync-now — the only outbound call in this module
├── HubCrawl.kt / HubMaster.kt   The crawl on a timer (index pass, refresh,
│                       playlists, paced from one another; it stands aside for
│                       a watching child, counted and bounded), and claiming
│                       the master slot
└── DataDir.kt
hub/src/main/resources/web/index.html              the whole GUI: one file, no
                                                   build step, nothing from a CDN
hub/src/main/resources/web/kid.html                the kid's page, on the other
                                                   origin: draws what /kid/home
                                                   and each beat send, decides
                                                   nothing (guard 61)
```

Other top-level directories:

| Path | What |
| --- | --- |
| `app/src/test/` | JVM unit tests (pure logic, org.json real impl). The tests marked LIVE-YOUTUBE (`ExtractorSmokeTest`, `SingleChannelProbeTest`, `HubAllowListLiveTest`) hit live YouTube — excluded from the PR gate and both local gates (guard 77); the extractor canary runs the first and the last. |
| `core/src/test/`, `crawl/src/test/`, `hub/src/test/` | The shared rules' tests, each its own gate step. The merge's tests live in `:core` on purpose: in `:app` they would prove it works *on Android* and leave the container's copy uncovered. |
| `worker/` | Cloudflare Worker: suggestion form → PR, contact form → issue/discussion, app whole-list submission. `worker/test/` is `node --test`. |
| `site/` | pickwick.tv static site + `site/directory/*.json` (the community directory the app reads). |
| `whitelists/` | Importable themed channel lists. |
| `scripts/` | Developer harness: `check.ps1`/`check.sh` (the gate: source guards, build, tests), `guard-canary.sh` (proves each guard can fail; CI runs it), `guard-index.sh` (writes `docs/GUARDS.md`), `emu.ps1` (emulator loop), `upstream.*` (what upstream shipped). |
| `.claude/skills/` | Claude Code skills for this repo: `map` (where to start reading), `check`, `emulator`, `lan-api`, `release`, `sync` (config-field invariants), `upstream`. |
| `docs/` | This file, `ROADMAP.md` (the only forward-looking doc), `GUARDS.md` (generated guard index), `LAN-API.md`, `HUB.md`, `DEV.md`, `FORK-NOTES.md` (changelog), `SETUP.md` (end-user), `SCREENS.md`. `docs/archive/` is finished history (never updated; guard 66 keeps plans out of the top level); `docs/design/` the design handoffs for the parent settings and the kid player. |

## The two roles

Role is stored in `pairing.xml` (`PairingStore.role()`):

- **PARENT** — administers kid devices. Has the full settings editor, pushes
  `config.json`, pulls `/stats`, is the courier for the watch-state and
  verdict sync between devices, and (if elected master) crawls the search
  index. ("Courier", not "hub" — that word now names the container.)
- **KID** — a TV, or a phone/tablet the parent dedicated. Shows only a pairing
  QR in settings; everything else is pushed to it.

Both roles run the `LanServer`. A parent phone also has a kid-style home (it is
a full player); the hold menu there gains "Play on <device>".

## Kid-facing flow

```
MainActivity.onCreate
  ├─ ConfigStore.load()  (preloaded on a thread)  → family: Whitelist
  ├─ LanServer.start()   (every device)
  ├─ resolveActive()     dedicated kid | single kid | remembered pick | picker
  ├─ WhosWatchingScreen  (2+ kids on a shared device)
  └─ YosemiteScreen(vm)  keyed per kid: MainViewModel over that kid's stores
        ├─ Home = KidHome (both shapes): greeting header (TimeChip /
        │    BlockedBanner), then UiState.homeSections in order — pinned
        │    hero, Channels, Keep watching, More like what you watch,
        │    Videos (control row + feed), Watched lately. Empty shelves
        │    collapse. Phone draws it as a LazyVerticalGrid whose cells are
        │    the feed; TV as a LazyColumn with the feed three across.
        ├─ Phone: bottom tabs Home / Channels / Favorites / Search
        │    Channels = ChannelsScreen (rounded tiles + shelves)
        │    Favorites = Watchlist with ShelfChips (Watch later / Up next / Downloads)
        │    Search = Screen.Search (field, mic, recents) → SearchResults
        ├─ ChannelVideos / Surprise / WatchLater / Queue / Downloads /
        │  SearchResults / WatchedVideos — VideoGrid (cards on phone, tiles on TV)
        └─ onPlay → Intent(PlayerActivity) with EXTRA_QUEUE(+titles/thumbs/
           durations), EXTRA_CHANNEL(+avatar), EXTRA_PROFILE_SUFFIX/ID,
           EXTRA_TIME_PERCENT

PlayerActivity.onCreate
  ├─ SessionGuard.checkStart(timePercent)  → BlockedCard, or listen-only
  ├─ ExoPlayer(loadControl: 5-min read-ahead, 48 MB cap)
  ├─ playIndex(i): local file? → downloads? → repo.resolvePlayback()
  │     └─ deepCheckBlocks() (AI, once per video per rules version)
  ├─ attachSources(): MergingMediaSource(video, audio) + subtitle configs
  ├─ 5-second tick: saveProgress, NowPlaying.update, SessionGuard.tick,
  │     remaining-time chip, 5/1-minute warnings
  ├─ STATE_ENDED → showEndCard(): same-channel autoplay (config.autoplayNext,
  │     VideoCache of the channel through the row filter, minus watched and
  │     queued, ordered by KidHome.channelAfter - the rule the hub's
  │     /kid/list ended answer uses too) appends to the lineup → Up next
  │     countdown (KidHome.UP_NEXT_SECONDS, KidWords' words) + "More from
  │     <channel>"; last/stop-after → Watch again / All done
  ├─ Layout (phones): portraitLayout ← configuration; PortraitPlayerScaffold
  │     (16:9 slot + title, channel row, Up next, More from <channel>) or the
  │     full-screen stage; PlayerStage is movableContentOf so a turn keeps
  │     the SurfaceView. ⛶ = forceOrientation(); TV: stage only.
  ├─ Picture-in-picture (phones): Back / minimise / Home → enterPip()
  │     (pipEligible: playing, no card); inPip hides every overlay; at a
  │     video's end PlayerPip.atVideoEnd: only the child's own Up next steps
  │     on, the channel appends nothing, otherwise the window finishes; the
  │     window's actions are pause/play and close; ✕ finishes; a second
  │     launch finishes the PiP one (companion `live`); settings, the picker
  │     and the profile hub end it through YieldPip → finishLivePip
  └─ Overlay: PlayerControlsOverlay (phone: avatar→channel, heart→Favorites,
        moon = stop after this, transport + scrubber, PiP + ⛶ buttons;
        compact = the portrait slot; TV: state glyph)
```

### Screen time in one table

| Rule | Where set | Where enforced | Where shown |
| --- | --- | --- | --- |
| Daily budget: the plain cap (weekday/weekend minutes) or session length × sessions/day, whichever is smaller — `Budget.dayMs` | `Limits` in config, per kid | `ScreenTime.decide`, through `SessionGuard.tick`/`checkStart` on a device and `HubPolicy.clock` for a browser, as one day total | TimeChip, "N min left" picker line, player chip, the browser's day bar |
| Break between sittings, and "skip the next break" | `Limits.breakMinutes`, `breakPassUntilMillis` | `ScreenTime.decide`/`afterTick`, over `SessionGuard`'s prefs (lockUntil, breakPassSpent) on a device, and over `HubWatchMeter`'s per-browser sitting on the hub (in memory: a restart is a fresh sitting) | BlockedBanner, BlockedCard; in a browser, the home banner and the paused player's sentence (`KidSurface` "time-block") |
| Blocked windows (bedtime…), and "skip tonight's" | `Limits.windows`, `TimeWindow.passUntilMillis` | `ScreenTime.decide` on both faces, honouring the skip; `allowListening` only for a phone's sound-only mode — a television and a browser are blocked outright | BlockedBanner, BlockedCard, listen-only card; in a browser, the home banner and the You tab's blocked times (`time-block`) |
| Grants (+15/30/60) | `/grant` from a phone (fast) **and** `Whitelist.grants` in the config (durable, for the TV that was asleep); dedup by id, guard 21 | `SessionGuard.applyGrants` → `lift` (bonusMs, windowPassUntil, from when the device hears it); on the hub `Budget.bonusMs` and `Grants.passUntil` (from the tap), and a grant lifts a browser's break by id | KidNotices pill |
| Pause — everyone, this kid, or this device; until midnight or until resumed (`PAUSE_UNTIL_RESUMED`) | `Limits.pausedUntilMillis` (family or kid), `Whitelist.devicePaused` (unit `dev.pause`) | `Whitelist.limitsFor` resolves the three to the latest; `ScreenTime.paused`, first thing on a device, and first thing in `HubPolicy.clock` on the hub (a browser has no device pause) | BlockedBanner, the kid's pill |
| Minimum video length | `Limits.minVideoMinutes`, per kid | a listing filter on a device; a play refusal on the hub | — |
| Per-channel multiplier | `WhitelistEntry.timeMultiplierPercent` | `tick(deltaMs * percent/100)` | Price tag on tiles |

`SessionGuard.checkStart` is a *play attempt*: it keeps the state
`ScreenTime.decide` hands back, so it may spend a break pass, lift a lapsed
lock or start a fresh sitting, and it logs; `blockReason()` is its read-only
twin for screens that only look, the same decision with the state thrown away.

Everything above works from **one number**: `SessionGuard.spentTodayMs()` —
this device's own tally plus whatever peers have reported for the same kid on
the same day. The raw counter has exactly one reader (`ownWatchedMs`) and guard
45 holds it there, because seven enforcement sites and half a dozen screens all
deriving from it is precisely how a home screen ends up promising forty minutes
in front of a player that stops at ten. The peers' half is zero for every family
today unless a parent has shared a budget: `Limits.budgetScope` is the field
that does it (carried and merged since 1.3.0; no face offers the switch yet —
roadmap item J), and `UsageSync` is what carries the peers' halves between
devices (`SessionGuard.peerMs`).

The **day** those counters bucket into is `FamilyDay`'s, read in the family's
`homeZone` when a parent has named one and in the device's own zone otherwise —
the day `UsageSync.today` files the ledger under, a phone dates a grant by, the
stamper expires grants by, and the hub enforces a browser by. `SessionGuard`
keeps the zone as `l_zone`, written beside the rules mirror by its one writer,
and reads its windows and weekend in it too. The day only ever moves forward:
`FamilyDay.rollover` keeps the later of the stored day and the clock's, so a
device whose clock steps backwards no longer zeroes the tally and hands out a
second budget. Guard 43 keeps one spelling of a day in `:core` and in the two
stores that enforce with it.

A parent names that zone on either face (the home-zone control, guard 94):
`HomeZoneRow` on the phone's Kids page, and the console's home-zone card on its
Kids page with a banner on every page while a kid is refused for want of one.
`ConfigStore.save` fills in the phone's own zone the first time a save finds a
rule that needs one, and carries the disk's into a form that holds none, so a
zone set on the console while Settings is open survives the phone's next save.
One predicate decides when it is owed: `Whitelist.needsHomeZone` /
`needsHomeZoneFor`, over `Budget.dayMatters`, which ScreenTime's refusal asks
too.

## Parent-side flow

```
Settings.kt SettingsFlow
  ├─ gate: biometric → PIN (PBKDF2 in SettingsStore)
  └─ AdminScreen: sections in order — Kids, Screen time, Listening, Screen time
     today (grants/pause), Playback, Offline downloads, Videos from this phone,
     Devices & sync (the fleet, one page per device), AI screening, Waiting for your OK, Discover with
     AI, Suggested channels, Channels & playlists, Import/export/backup, App
     Save & close → ConfigStore.save → LanClient.pushConfig to every device
```

The sync has four triggers, and the in-app one is not role-gated:

- `syncConfigState` in `MainViewModel` every 5 minutes
  (`SyncCadence.IN_APP_MS`) while the UI is up, on any screen and on any
  device (a TV sits on its home for hours); `ConfigSyncWorker` every 15
  minutes (`SyncCadence.BACKSTOP_MS`) whether or not the app is open; a
  parent's save, which pushes at once; and the hub's `POST /sync-now` nudge.
  All four run `ConfigSync.reconcile`: between two sectioned peers
  `syncAction` answers only "nothing" or "merge" — it pushes a whole document
  only to a legacy peer with no `syncV`. A device that moved is re-found with
  `LanClient.rediscover` on a doubling per-device backoff. All four rewrite
  every kid's enforcer mirror when they change this device's document: the
  merge runs `ConfigSync.applyArrived` → `SessionGuard.mirrorEveryKid`
  (guard 81). See `docs/HOW-IT-WORKS.md` §4 and §7.
- `syncWatchState` — pull+merge each device's watch state and verdicts, push
  the merged result back, cache stats.
- `syncIndex` — master only: diff per-source index hashes, push changed sources.

## Data on disk (per device)

| File / prefs | Contents | Per kid? |
| --- | --- | --- |
| `files/config.json` | The family config (see `ConfigStore.toJson`) | no (kids inside) |
| `files/config.json.unreadable` | Only after a write displaced a `config.json` that would not parse (a save on the last good copy, a push adopted whole): those bytes, read by nothing and not backed up (`ConfigFile.commit`) | no |
| `files/screening.json` | AI verdict cache | no (per-kid verdicts inside) |
| `files/usage.json` (+ `usage-day.txt`) | The watch ledger: `(kid, day, device) → minutes`, this device's own cells and what it has learned from peers. Its own file and its own lock — a counter is **not** curation and never enters `config.json` (guard 44) | no (kids inside) |
| `files/lists/watchlist{sfx}.tsv`, `watchlater{sfx}.tsv`, `channels{sfx}.tsv`, each with a `<name>_removed{sfx}.tsv` twin | Favorites, Watch later and hearted channels, with their tombstones (`SavedListStore`); a copy at the files root (an older build's, or an old backup's `watchlist.tsv`) is moved in on first open | yes |
| `files/queue{sfx}.tsv` | Up next (`QueueStore`) | yes, device-local |
| `files/video_cache/<source>.tsv` | Feed pages per source (`VideoCache`); page 1 is only ever merged in | no |
| `files/search-index/` | The search index (`ChannelIndex`): built by the elected master, pulled from a hub, its playlists in `playlists/` | no |
| `files/playlist_cache/<source>.tsv` | Which playlists a channel has, refreshed daily (`ChannelPlaylistsCache`) | no |
| `files/stats_cache/<token>.json`, `files/digest/<token>.json` | Parent's phone: each paired device's last stats payload (`StatsCache`), and the daily channel totals the weekly digest diffs against (`DigestStore`) | no |
| `files/downloads/` (`index.tsv`, `<videoId>/`) | Offline downloads (`Downloads`) | no |
| `files/local/` (`index.tsv`, `trees.tsv`, `thumbs/`) | Sideloaded videos, linked not copied (`LocalLibrary`) | no |
| `prefs: limits{sfx}` | The rules mirror the enforcer reads — one key, `l_json`, holding the wire's own limits object (an older build's per-field `l_*` keys are read until the first write removes them) — plus today's counters and 60-day history | yes |
| `prefs: watch_history{sfx}` | url → position/duration/lastWatchedAt | yes |
| `prefs: usage{sfx}` | Tile opens per source (`opens_<id>`, Most watched) and the newest video seen per source (`latest_<id>`, with its upload date in `latestAt_<id>`: the NEW badge). Not minutes (`UsageStore`) | yes |
| `prefs: channel_usage{sfx}` | Seconds watched per channel name, for stats (`ChannelUsage`) | yes |
| `prefs: kid_prefs{sfx}` | The kid's own chip choices and look (`KidPrefs`): a choice, not a rule | yes |
| `prefs: search_history{sfx}` | Recent searches (`SearchHistoryStore`) | yes |
| `prefs: pairing` | role, device_token, approved/pending phones, paired devices, `hub_leave_owed` (devices still to be told to leave a hub) | no |
| `prefs: profile_ns`, `active_profile` | Kid → store suffix; who's on screen | no |
| `prefs: profile_looks` | A kid's restyle waiting for the phone to adopt it (`ProfileLooks`) | no (kids inside) |
| `prefs: settings` | Parent PIN hash | no |
| `prefs: guess_lock` | Wrong guesses at the picker's per-kid door and the parent PIN (`DeviceLocks`). Device-local: never backed up, never in `config.json` (guard 83) | no (kids inside) |
| `prefs: hub_catalogue` | "Also screen the hub's catalogue": the opt-in, when the last batch went, the last week's calls and tokens, and a paid-for batch whose push failed (`CatalogueSweep`). Device-local, a phone volunteering rather than a family policy: never backed up, never in `config.json` | no |
| `prefs: source_cache` | The last home tiles, which the next launch's entries are matched to once the config is read (`SourceCache`); never painted before that read, because it holds every family channel | no |
| `prefs: source_first_seen` | When each source first appeared on this device, behind Just added (`SourceFirstSeen`) | no |
| `prefs: sync_notices` | Merges that went against this phone, for its own screen only (`SyncNotices`) | no |
| `prefs: updater` | The last manifest answer, so the gear's dot shows offline (`Updater`) | no |
| `prefs: downloads` | The download quality ceiling | no |
| `prefs: diag` | The diagnostics ring the next hub contact drains (`Diag`) | no |
| `prefs: backup` | When a backup was last exported | no |
| `prefs: player` | Subtitles on or off | no |
| `prefs: androidx.work.util.preferences`, `androidx.work.util.id` | WorkManager's own, opened only while its database migrates; listed because the registry is the whole of `shared_prefs/` | no |
| `EncryptedSharedPreferences: secrets` (`secrets_plain` when the Keystore is unusable) | AI API key (never backed up) | no |

`{sfx}` is `""` for the first kid a device ever registered (it inherits the
pre-profile stores) and `"_<profileId>"` for the rest — see `ProfileNamespace`.

Which of these ride Google backup and device-to-device transfer is decided
once, store by store, in `DeviceStores.kt`: every row above is a row there
with its decisions and why, and nothing else in the app opens a prefs file or
a path under `filesDir` (guard 9). Guard 9 holds `backup_rules.xml` and both
blocks of `data_extraction_rules.xml` to the rows (`DeviceStores.rules`,
and `DeviceStoresTest` again). Prefs ride whole, the one rule that reaches a
sibling's `_<profileId>` file, with an exclude for each per-device prefs file
that stays (`secrets` and `secrets_plain` among them), so every per-kid prefs
store rides for every kid; files are include-mode: `config.json`,
`screening.json`, `lists/` and the old root `watchlist.tsv` pair, which only
an old backup restores. `cacheDir` holds only what can
be thrown away: Coil's thumbnails and `updates/`, the APK being downloaded.
The hub's volume, and what each loss costs, are `docs/HOW-IT-WORKS.md` §10.

## Where to change what

| I want to… | Start in |
| --- | --- |
| Change how a tile looks | `Tiles.kt` (shared pieces), `HomeScreens.kt` / `VideoGrid.kt` |
| Add a row to the hold menu | `VideoGrid.kt` (`menuFor` dialog) → `MainViewModel` action |
| Change the player controls | `PlayerActivity.kt` → `PlayerControlsOverlay` (phone + TV), `onKeyDown` (TV) |
| Change what happens when a video ends | `PlayerActivity.showEndCard` / `EndCardOverlay` |
| Change what the player shows before a video's first frame | `PlayerActivity.LoadingPoster` (phone + TV: the poster and title the launch handed over, read from the image cache only, until `onRenderedFirstFrame`); the browser's is `play()` in kid.html, the `<video>`'s `poster`, only one the page has already asked the hub for |
| Change the portrait player (what sits under the video) | `PlayerActivity.PortraitPlayerScaffold`; the slot's chrome is `PlayerControlsOverlay(compact = true)` |
| Change an icon, a chip or the channel art | An icon: `IconSet` in `:core` (name to path) -> `YosemiteIcons` in `ui/Icons.kt` on the app (it binds names and states no path of its own), `--yk-icon-NAME` in kid-tokens.css on the browser, drawn by kid.html's `icon(name)` and, for the drag handle, by the console's `button.handle`; a kid screen never names `Icons.Filled` (guard 101). A chip or the channel art: `ui/Components.kt` (`YosemiteChip`, `ChannelArt`, `NewPill`, `HeaderIconButton`); the "Channel · 3 days ago" line is `metaLine`/`relativeAge` in `:core` (`ui/VideoMeta.kt`), because the hub composes it for the browser too — emoji are content (avatars, cards), never chrome |
| Change a kid-facing colour or the type scale | `core/.../ui/DesignTokens.kt` — `KidHues` (the four signals), `KID_DARK` / `KID_LIGHT` (the two looks), `KidType` (the ladder). `Theme.kt` and `KidTokens.kt` only bind them to Compose, and `:hub:generateKidTokensCss` writes the same table out as `/kid-tokens.css` for the browser. Guard 48 fails if either face states a value of its own; `KidTokensParityTest` fails if the two derivations disagree. |
| Change a parent-facing colour | `core/.../ui/ParentTokens.kt` — `ParentPalette` (the settings design's table) and the console's two looks, `PARENT_DARK` (the app's own values) and `PARENT_LIGHT` (the console's alone: the app's Settings is dark by design). `Theme.kt` binds the palette (`AdminDarkColors`, `Settings*`, `WarningAmber*`, `Chip*`) and `:hub:generateParentTokensCss` writes the looks out as `/parent-tokens.css`. Guard 116 fails if either face states a value of its own |
| Change playback quality (Auto or a ceiling) | `NetworkQuality.kt` `QualityTargets` (`userMaxHeight`, `effectiveMaxHeight`), `Whitelist.qualityTv/qualityPhone`, the Playback settings page, `PlayerActivity.setQuality`; in a browser, `HubKidServer.dash` → `HubDash.mpd(ceiling = qualityPhone)`, a filter over the renditions `HubStream` already resolved |
| Change a sentence a parent reads on both faces (a pause state, a root row's line, the sync verdict, the rate or age words) | `SettingsLines` in `:core` (`SettingsLinesTest`). Both faces draw it from there: the phone directly, the console from `/api/state`'s `lines` and `words` (guard 99). A control's own label and sub stay in `SettingsSurface` |
| Change what the change feed says about a settings scalar, or add one to the `settings` unit | `SettingsScalars` in `:core`: one row per scalar (code, JSON key, noun, line), `ConfigMerge.SETTINGS_KEYS`, and the copy through in `ConfigStamp.stamped` (`SettingsScalarsTest` fails until the three agree). A pause writes its own line through `SettingsLines.pauseLogLine` |
| Change how many videos a grid shows before "Show more" | `Whitelist.pageSize` → `UiState.pageSize` → `VideoGrid(pageSize = …)` |
| Change the kid's sort/filter chips or their defaults | `orderChannels` / `filterVideos` in `:crawl` `ui/KidOrder.kt` (pure; favourites is a required argument, and the hub's home rail and Channels tab share `HubKidHome.ordered`), `KidPrefs` (per-kid persistence), `MainViewModel.setChannelSort` / `setHomeFilter` / `setChannelFilter`; chips in `HomeScreens.kt` (`ChannelSortChips`, `VideoFilterChips`) and `HomeShelves.kt` (`FeedControlRow`) |
| Add, reorder or restyle a home shelf | `core/.../ui/HomeSections.kt` (the id, the catalogue and its title in `homeShelfTitle` — one list, so a browser home gets the shelf too), then its branch in `HomeShelves.kt` `drawShelves`, its branch in `kid.html`, and its count in `HomeShelfCounts.kt` — guard 33 fails if you do only one, guard 47 if the model comes back into `:app`. A parent's arrangement is `Whitelist.homeRows` (one `HomeRow` per shelf per home, edited only through `HomeRows.withOrder`, guard 70), read by every face through `homeRowsFor`; the editors are `cardRows` in the console and the phone's Listing page Sizes are `homeMetrics`; the hero is `PinnedHeroCarousel` (phone) / `PinnedHeroRow` (TV) |
| Change what the pinned hero shows | Read: `Whitelist.pinsFor` → `MainViewModel.pinnedUrls` / `pinnedRow` → `resolvePins` in `:core` (fail-closed, generic over `PinnableSource` so the hub can call it, `core/src/test/HomeSectionsTest`). Write: `Pins.withRow` in `:core` — the only place a rank is minted, the cap applied or an invisible source refused (`PinsEditorTest`, guard 42) — reached from `SettingsPins.kt` on the phone and `cardPins()` in the hub's `index.html`, both declared as `listing-pins` in `SettingsSurface` |
| Change how a channel gets into the list, and who it is for | `SourceDoor` in `:core` (`withAdded`, the only append; `audience`, what the parent's answer becomes; `SourceDoorTest`) ← `rememberSourceAdder` in `SettingsChannels.kt` (every phone door: search, paste, Suggested, Discover with AI, Import; the chips are `AudienceChips`/`audienceTap` in `KidsSettings.kt`, the visit's last answer `ChannelListState.lastAudience`) and `HubWeb.addChannels` ← `POST /api/channels {add, kids}` from the console's paste card (guard 86). The list itself is a `LazyColumn` (`ChannelsSection`), its art from `SourceCache` and the name lookup `AdminScreen` already runs |
| Change what a parent-added home row draws | `HomeRows.rowSource` in `:core` (`HomeRowSourceTest`) — called by `MainViewModel.customRows` over the entries behind the kid's tiles and by `HubKidHome.customRowsJson` over the kid's catalogue (guard 70(d)); a row it cannot place is neither drawn nor fetched. On the way in `HomeRows.withOrder(…, sources)` refuses a row for a channel the kid cannot see, the stamper tombstones a channel row with its channel, and the editors offer only what the kid can see (`addableRows` in `SettingsHomeRows.kt`, `cardRows` with `rowOptions[].src`) |
| Change how a parent reorders pins or home rows | `ReorderableColumn` in `ui/Reorder.kt` on the phone (`dropIndex`, `moved`, `reorderMoves`, `ReorderTest`) and `dragHandle` in the hub's `index.html` (`dropIndexAt`, `movedTo`, `reorderMoves`), the same steps on both faces; a drag, the arrow keys, a tap's menu and the screen reader's actions all end in one `onMove`, one save. Guard 98 keeps the moves that need no drag |
| Change what blocking or allowing one video for some kids does | `VideoRulings` in `:core` (`VideoRulingsTest`) ← the review queue's `onAllow`/`onBlock` in `Settings.kt` (the long-press dialog opens on `VideoRulings.allowedKids`/`blockedKids`, its note is `rulingNote` in `SettingsAi.kt`) and `HubWeb.rule` ← `POST /api/rule` from the console's buttons and chips, which draw `allowFor`/`blockFor` from `/api/state` (`HubRuleTest`, guard 87). The conversion's words are `SettingsSurface.RULING_SPLIT_NOTE` |
| Change what a first run does, or what a new kid starts with | `FirstKid` in `:core` (`FirstKidTest`): `migrate` (a kid-less config holding rules, blocked times or a screening age becomes one kid called "Kid", once; anything else invents nobody), `adopt` (the first kid takes the house rules, the family keeps its pause), `newKid` (a later kid starts with the first kid's rules). Phone: `AdminScreen`'s `loadedConfig`, `FirstKidCard` on the Settings root and `KidsSection`'s add row in `KidsSettings.kt`, "Same rules as" on `KidPage`. Hub: `FirstKid.seated` in `HubWeb.applyPatch` when a patch names `profiles` (`HubWebTest`) |
| Change what a kid is allowed to see | `KidFilter` in `:crawl` — the parent's blocks (`Whitelist.blockedIdsFor`), the minimum length and `Screening.isVisible`, the one row rule every shelf, both player rows, search and the hub's `catalogueFor`/`mayPlay` run (`KidFilterTest`, guard 46); which channels is `visibleTo`, joined to tiles by `KidReach.tilesFor`. `Screening.isVisible` / `needsScreening` is the verdict half (`ScreeningVisibilityTest`); `:app`'s `Screener` owns only the mutable state, the batching and the retries |
| Change how the hub's catalogue is screened | `CatalogueQueue` in `:crawl` (what still waits for a verdict, through `KidFilter.awaits`, and the `/index-unscreened` wire), `HubCatalogue` (the leases, `answers` — the adoption `POST /verdicts` asks — and the console's count), `KidFilter.familyNotes` (one note per uploader, memoised by `HubPolicy.notes` for the browser's shelves too), `CatalogueSweep` (a parent's phone's turn: the opt-in, the gap, the call and the push, after the sweep's claim is released) and `HubCatalogueToggle` in `SettingsAi.kt`, `CatalogueWords` (every sentence the console card and the AI page say; guard 91) |
| Change what happens when a kid is deleted | `KidRefs` in `:core` `Whitelist.kt` (the rule: a list that loses its last kid becomes `PROFILE_NONE`, Reserved, never everyone) and `Whitelist.withKidRefsTo`; its two callers are `ConfigStamp.stamped` (every write, every face) and `ConfigMerge.scrubReferences` (every merge), held to one answer by `DeletedKidTest` and to the rule by guard 85. The phone's Reserved tab is `SourceFilter.Reserved` in `SettingsChannels.kt`, the chips' arithmetic `kidChipsOn`/`kidChipsToggle` in `KidsSettings.kt`; the console reads `state.reserved` from `HubWeb.state`; the words are `SettingsSurface.RESERVED_*` and `KID_REMOVAL_NOTE` |
| Change the You tab | `YouScreen.kt`, `MainViewModel.youShelves` / `openYou` |
| Change how a television page scrolls, or where the remote lands when it opens | `TvScroll.kt` (`TvShelfSnap`, `TvShelfUnit`, `TvSnapContainer`; `TvScrollTest`) and `TvOpeningFocus` in `FocusHighlight.kt`. The safe band is `TV_SAFE_H` / `TV_SAFE_V` in `FormFactor.kt` (guard 103) |
| Change the television's rail (a stop, its widths, the time card) | `TvNavRail.kt` (`RailStop`, `railStopFor`, the two widths — `TvNavRailTest` pins what still fits beside them), wired in `YosemiteScreen.kt` (`railShown`, the asymmetric gutter, the page's focus group). Guard 35 holds the focus-modifier order the collapse depends on |
| Change what "More like what you watch" suggests | `HomeState.suggestionsFor` / `titleKeywords` (pure — `SuggestionsTest` covers it), fed by `MainViewModel.suggestionsRow`, switched by `Whitelist.suggestSimilar`, which `MainViewModel.suggestionsRow`, `PlayerActivity.loadSimilar` and `HubKidHome.home` each read as an empty row when off |
| Change the profile hub or the look editor | `ProfileHub.kt`; the sync-back is `data/ProfileLooks.kt` + `GET /looks` + `MainViewModel.syncConfigState` (`mergeLooks`) + `MainActivity.onChangeLook` |
| Change what rows sit above a channel's grid | `PlaylistShelves.kt` (`playlistShelves`, `newForYouRow`, `playlistRow`), assembled in `YosemiteScreen` (`header`); the data is `MainViewModel.loadPlaylistShelves` / `loadPlaylistRow` |
| Let the parent pick a channel's playlists | `SettingsChannels.kt` (`PinnedPlaylistsDialog`, from the source's own page) → `WhitelistEntry.playlistIds` |
| Change what a channel page says about its hidden videos | `KidFilter.tally` / `KidFilter.forParent` in `:crawl` (`KidFilterTest`) count; `SettingsSurface.screeningLine` words. Phone: `sourceTally` in `SettingsChannels.kt`, the source page's Screening line. Console: `HubCatalogue.bySource` → `HubWeb.channelScreening` → `GET /api/channel-screening`, read by `screeningLineFor` in index.html (`HubChannelScreeningTest`) |
| Change when the phone shrinks to PiP, or what the window does | `PlayerActivity.pipEligible` / `enterPip` / `onPictureInPictureModeChanged`; what the window does at a video's end and which buttons it carries is `PlayerPip` in `PlayerGestures.kt` (`PlayerPipTest`), asked by `showEndCard` and `pipParams`; which screens end a live window is `YieldPip` in `Components.kt` → `PlayerActivity.finishLivePip` (guard 97) |
| Change which channels a child has, or how many the home says | `KidHome.standing` / `tally` in `:crawl` (`ChannelStandingTest`); the phone's `MainViewModel.standings` (→ `UiState.channels`, `channelTally`, `waitingIds`), the hub's `HubPolicy.catalogueFor` (`VisibleSource.standing`) and `HubKidHome.countJson` (`channelCount`). The words are `KidWords.channels` / `moreLoading` / `channelsLine`; the rail's end is `MoreLoadingChip` (HomeShelves.kt) and kid.html's `moreTile` |
| Change what the home shows before its first publish | `drawSkeleton` in `HomeShelves.kt`, walked from `UiState.homeSections` under the real header (`KidHome` while `loading`); `heroExpected` keeps the hero's place |
| Change what a ▶ on a channel plays (the pinned card's circle, a Channels row's button, the TV's OK on a pin, the browser's play disc) | `KidHome.newestToPlay` in `:crawl` (`NewestToPlayTest`), called by `MainViewModel.newestToPlayIn` (→ `UiState.pinnedNewest`, `channelPreviews`) and `HubKidHome.home` (`pinned[].play`). The card is `PinnedHeroCard` in `HomeShelves.kt`; the hold menu's "See all of …" row is `ChannelActionMenu(onOpen)` |
| Change a kid dialog (a hold menu, "Done with this one?") | `KidDialog` and `KidMenuRow` in `VideoGrid.kt`: the corner (`KidGeometry.DIALOG_RADIUS` on a phone, square on the TV), the poster, the primary row. The browser's hold sheet is `openHold` in kid.html, its corner `--yk-dialog-radius`. Guard 97 keeps every kid dialog a `KidDialog` |
| Add a screen-time rule | `Whitelist.Limits` + `ConfigJson` (de)serializers + `ScreenTime` (both faces decide there, guard 84) + settings section |
| Change what a resting page does (a break, bedtime, the day done, a pause) | `KidState` in `:core` (`of`, `say`, `icon`; `KidStateTest`), built by `SessionGuard.kidState` on a device and `HubKidHome.clockJson` on the hub (guard 96). The phone and TV draw `RestBanner` (Tiles.kt), sit video cards back through `cardDim` under `LocalResting` (provided in `YosemiteScreen`), hide the hero's and the channel row's ▶, and wake when it lifts (`MainViewModel.armRestWake`); the player's `BlockedCard` takes the state's icon. The browser reads `/kid/home`'s `block` (`say`, `icon`, `untilSeconds`): `rest()` in kid.html toggles `main.rest` and wakes the page |
| Change how time left is said, or which clock it names | `KidWords.timeLeft` in `:core` (the words, as `ClockWords`: figure, unit, clock, sentence, spoken) and `bindingRemaining` / `interpolateRemaining` in `ScreenTime.kt` (which rule binds, aged between reads). Drawn by `TimeChip` (Tiles.kt), the rail's `RailTimeCard`, the player's `DailyCountdownChip`, `pickerTimeLabel` and `KidNotices`; for the browser `HubKidHome.clockWordsJson` sends `pill` and `stop` and kid.html's `showTime` draws them. Guard 51(c) fails a kid face that spells time left itself |
| Change what a kid's minutes are measured against | `SessionGuard.spentTodayMs()` — the only place the own tally and the peers' figure are added, and guard 45 keeps it the only reader of `dailyWatchedMs` |
| Change how a day is decided anywhere a counter buckets by one | `FamilyDay` in `:core` (guard 43 makes it the only such place); the hub gets its zone from `Whitelist.homeZone` through `FamilyDay.zoneOrNull` and reads no calendar of its own (guard 27) |
| Carry watch minutes between devices | `UsageLedger` in `:core` (the join: grow-only cells, per-cell `max`, no clock), `WatchLedgerStore` on a device, `HubUsage` on the hub, `GET\|POST /usage` on both faces |
| Add a LAN route | a `LanServer.Route` entry and its arm in `LanServer.serve` (bound every read!) + `LanClient` + `docs/LAN-API.md` (guard 14 checks the row is there; guard 105 that nothing is answered outside the table, and LanRouteTest which routes are open) |
| Make a kid's saved list or watch history cross faces | `WatchStateWire` in `:crawl` (the payload's one spelling) -> `WatchSync` on a device and `HubWatchState` on the hub, both merging through `SavedListStore.merge` and `WatchStateWire.newer`. A television reaches its hub from `ConfigSync`'s sweep (`WatchSync.exchange`); a phone from `MainViewModel.syncWatchState`. Up next and recent searches stay with the face that made them (guard 102) |
| Add a route to the **hub** | `HubServer.start` + a `private fun <name>(ex)` beside the others + `docs/LAN-API.md`'s hub table (guard 30). If it is a route a device also answers, `authorised(ex)` first (guard 29) and take it off `DEVICE_ONLY` (guard 22). Answer through `respond()`; a route that writes its own headers must call `securityHeaders(ex)` itself, and guard 41 counts |
| Key something by a device, or read who a caller is | `PairingToken` names a screen (`PairingStore.deviceToken()`, `X-Device-Id`, `deviceProfiles`/`devicePaused`, `limitsFor`); `EnrolmentToken` is a hub credential (`X-Token` at the hub, `HubTokens.Device.token`); `HubSelfToken` names the hub in `masterDeviceToken` — all in `:core` `Identities.kt`. The hub reads each header once (`HubServer.enrolmentOf` / `announcedId`); `MasterElection.decide` and `MasterToken.heldBy` are the typed ways into the master slot (guard 88). On the wire, on disk and in `config.json` they are the plain strings they always were (`IdentityWireTest`) |
| Unmake a credential (unpair, disconnect, a device leaving a hub), or change what a refusal reads as | `LanClient.leave` (one word per kind of peer, dispatched on `isHub`; `LeaveAnswer` through `leaveAnswer`), `HubEnrolment.leave` (devices first, then this phone; `hub_leave_owed` in `PairingStore`, settled in `ConfigSync.sweep`, or by "Connect my TVs" through `hubAfterDebt` before it hands the device a hub), the hub's `unenrol` and `HubTokens.revokeSelf` (guard 90). A refusal is `LanClient.StatusAnswer.Refused` → `DeviceSync.Revoked` (`syncStateOf`, `revokedLine`); one sweep and one Diag line per episode is `LanClient.RefusalEpisodes`. The phone's words: `DisconnectHubDialog` and `hubLeaveText` ("everywhere" or "just this phone", "told 2 of 3"), `rejoinPrompt` and `HubEnrolment.rejoin` in `SettingsHub.kt`; `UnpairDialog` and `unpairStep` (a 409 keeps the device), `holdings`/`HoldingsCard` ("What this phone holds") and `askingCount` in `SettingsDevices.kt` (`DeviceFleetTest`, `HubLeaveTextTest`). The first-admin bootstrap is `LanServer.pairVerdict` (guard 89, `PairBootstrapTest`) |
| Add a route a **child's browser** calls | `HubKidServer.register` + a `private fun <name>(ex)` beside the others + a row in `docs/LAN-API.md`'s **kid** table + the path in guard 57(a)'s expected set. It lives under `/kid/`, must call `watching(ex)` and fail closed to the sign-in screen (guard 60), answer through `respond()` so it carries the security headers, and take the child from the credential — never from a query. It is registered from `HubKidServer` *only*: a kid path registered from `HubServer` is one that skipped the gate (guard 57) |
| Change how a child signs in to the kid app | `HubKidServer.claim` (the two doors: a parent's code, the kid's password), `GuessLock` in `:core` (the per-kid throttle, shared with the device picker), `KidPassword` in `:core` (the record both faces derive and verify), `Profile.webPassword` and its `kid.web` merge unit; the phone's row is in `KidPage.kt`, the console's card in `index.html` under `kid-web-password`, both declared in `SettingsSurface` |
| See what went wrong on a device, or make something new report | `Diag.w` / `Diag.e` in the app (guard 68 refuses a raw `Log.w`) and `report()` in `kid.html`; the ring drains in `ConfigSync.sweep` through `LanClient.report`; `HubReports` prints and keeps it, `/api/state` carries `reports`, the console's `reportsCard` draws it. `docker logs yosemite-kids-hub` has the same lines |
| Offer a search order, or change a chip's words | `SearchOrder` in `:crawl` (`ALL`, `label`, `order` - the phone's `SearchOrderChips` and the hub's `HubKidHome.search` both read it; the page draws `orders` from the reply). "Newest" needs `publishedAt`, which the index keeps since 1.9.0; anything ranked by views is deliberately not offered |
| A channel YouTube says is gone | `IndexCrawlRun.goneReason` decides (a `ContentNotAvailableException` in the cause chain), `ChannelIndex.markGone` remembers it with YouTube's words and `GONE_RETRY_MS` says when to try again; it shows on the console's Channels row and Search index card (`state.index.gone`) and in the phone's index list. `IndexCrawlRun` finds it while a source is crawled, `RefreshRun` once it is finished. A page that arrives clears it |
| How the hub keeps a finished channel's new uploads in the index | `RefreshRun` in `:crawl` (`REFRESH_MS`, `QUIET_MS`, `RETRY_MS`, `PER_RUN`, `due`, `absorb`, `nextAfter`), `IndexCrawler.refreshOnce`, `ChannelIndex.refreshDue` / `setRefreshDue` (`refresh.json`, hub bookkeeping like `probes.json`); run by `HubCrawl` after the index pass, out of the playlist pass's twelve. A page merges on top as `harvestPage1` does and leaves `complete` alone, except for a gap (a full page sharing nothing with the index), which sends the crawl back. `CrawlPacingTest` models the day and pins the numbers; guard 72 holds `HubCrawl` to running it |
| How often a device asks YouTube for a channel's page 1 | `WarmPace` in `:crawl` (`DELAY_MS`, `PER_RUN`, `FRESH_MS`, `PULL_FRESH_MS`, `pick`, `walk`; `CrawlPacingTest` pins the numbers, guard 72 holds the callers to them); `ContentWarm.run` (the worker) and `MainViewModel.warmPass` / `warmCaches` / `warmNew` (the home) are the walks; only `ContentWarm.run` and `warmCaches` take `ContentWarm.walking`, and both stamp a failed unit (`VideoCache.touch`) as they stamp a gone one. One write: `VideoCache.mergePage1`, which takes the fetched page and replaces the cache when it is the whole list (`UploadsPage.whole`, decided in `YouTubeRepository.wholeFirstPage`), and `saveBrowsed` for scrolled depth. Tiles paint from `source_cache` through `ContentWarm.tileFor`; only `needsTile` ones are resolved, each at most once per `FRESH_MS` (`tileTriedAt`) |
| Change how long the player keeps a resolved stream | `PlaybackCache` in `:crawl` (`TTL_MS`, `MAX_ENTRIES`), in front of `YouTubeRepository.resolvePlayback`; `HubStream` keeps its own cache for the browser and reads both numbers from `PlaybackCache` (guard 106). `PlaybackBreaker.MAX_CONSECUTIVE` is the other knob on that path |
| Change how config.json is read, written or merged on disk | `ConfigFile` in `:crawl`, on both faces (guard 108): `raw`, `commit` (the strip, damaged bytes kept, the atomic write, a hook the hub's ring hangs on), `merge` (the not-a-config rule, `changed` by `moved`) and `updatedAt`. What only one face does stays in its store: `ConfigStore` (last good copy, Keystore, restyle overlay), `HubStore` (parse cache, `configOk`, ring, the 503) |
| Change how often devices sync or the hub ticks | `SyncCadence` in `:core`: `BACKSTOP_MS` (both device workers, `HubCrawl.PERIOD_MS`, `HubMaster.TICK_MS`) and `IN_APP_MS` (`MainViewModel`'s sweep). Guard 106 holds every caller to it; the backstop is WorkManager's floor, so on a device only a longer period is possible |
| The recent-search chips, on any face | `RecentSearches` in `:core` is the rule; the phone's `SearchHistoryStore` and the hub's `HubKidSearches` hold the lists; the page's `renderSearchPage` draws the hub's and posts the × to `/kid/search` |
| A playlist in the browser, or the playlist crawl's pace | `PlaylistCrawlRun` (`PLAYLISTS_PER_SOURCE`, `FETCHES_PER_RUN`, `RELIST_MS`, `REFETCH_MS`, `MOVED_RELIST_MIN`, `relistDue`, `unchanged`), run by `HubCrawl` after each successful index run with what `RefreshRun` left of its twelve, the refresh's channels first while their info is warm; a listing keeps the page 1 it was taken against (`newest`, key `nw`) and each playlist when it was read (`fetchedAt`, key `f`); `ChannelIndex.loadPlaylists`/`savePlaylists`; `HubKidHome.playlists`/`playlist` answer `/kid/playlists` and `/kid/playlist` with the rows the kid may see; the page's `playlistCard`, `renderPlaylists`, `renderPlaylist`. The phone lists playlists live and is untouched |
| HD in a browser, or the most a browser is offered | `HubDash` (`MAX_HEIGHT`, `mpd`) writes the manifest from `YouTubeRepository.dashStreams`; `HubStream.dash` and `stream` hold and resolve the renditions; `HubKidServer.dash` serves it and `media` takes the rendition's `s=`; the page's `attachStream` plays it through dash.js (`/kid/dash.js`, vendored) and falls back to the muxed stream on any error. The gate is `HubPolicy.mayPlay` in both, per chunk |
| Record how the television draws a kid surface, or that it skips one | `KidSurface`: `tvWhy` for an adaptation (the rail, the remote, ten-foot tiles), `onTv = false` + `tvWhy` for a skip; guard 62(g) requires the reason and the gate prints the skips. The TV keeps its QR-only settings and its rail on purpose |
| Make a parent's setting reach every kid face | `SettingsSurface.honouredBy` on the control, required: `KID_FACES`, a `listOf` the `FACE_` constants, or `PARENT_ONLY` (the AI connection's three, which no child's screen reads; `SettingsSurfaceTest` pins them). A control the browser honours must be read on the hub's kid path - `HubKidHome`, `HubKidServer`, `HubPolicy`, `HubDash`, `HubWatchMeter` - directly, or through the shared rule `honouredVia` names (`ScreenTime.decide`, `KidFilter.of`, `KidPassword.verify`), called there as `Object.fn(` and declared in `:core`/`:crawl` (guard 69). A gap, and every parent-only control, says why in `honourWhy`, and the gate prints the browser's gaps with the first line of each reason. Page size is honoured by `HubKidHome.page`; the browser asks for the next page with `from=` and caps nothing itself (guard 61) |
| Bump the **hub's version** | `val hubVersion` in `hub/build.gradle.kts`, kept equal to the app's `versionName` by guard 39. It rides `GET /health`, `GET /status` and the admin page, and both faces compare it (`BuildSkew`): the phone's hub row and card turn amber when the hub is older than the phone, and the console warns when a newer device has called it, the state in which the hub's next save can drop a config key it does not model |
| Change what a stale hub warns | `BuildSkew` in `:core` (`BuildSkewTest`) is the rule and the sentence. Phone: `LanClient.fullStatus` folds `hubVersion` into `versionName`; `DeviceSync.Reachable.behind` (judged by name when this phone filed the peer as the hub), `DeviceFleet.hubBehind`, `hubBehindText` / `stillDiffersText` and `HubBehindBanner` in `SettingsDevices.kt`, the Version row in `SettingsHub.kt`. Console: every device sends `X-Device-Build` (`LanClient.raw`), `HubTokens.noteSeen` keeps it per enrolment, `HubWeb.behindJson` puts the newest one above the hub's own in `/api/state` as `hub.behind`, and `index.html` draws `#stalehub` (`stateBanners`). Neither face blocks a sync on it |
| Change what the hub's page shows | `HubWeb.state` (what `GET /api/state` carries) then `hub/src/main/resources/web/index.html` — one file, no build step, nothing fetched from a CDN, because a NAS may have no outbound access. Pages are the `ROUTES` map (guard 11); a control drawn from the manifest needs no markup at all |
| Change how the hub is signed in to | `HubPassword` (the KDF), `HubTokens.hasPassword`/`setPassword`/`verifyAdminSecret`, `HubSessions` (the escalating lockout), and the one `HubServer.adminGate()` every presentation of the secret goes through (guard 25) |
| Change a one-shot code (a device's enrolment code, a tablet's claim code) | `CodeBook` in the hub (the machine and the alphabet) plus the store's own constants in `HubTokens` or `HubBrowsers` (guards 57, 110) |
| Change a throttle | `RateWindow` in `:core` (attempts in time; escalation and per-caller keys are options), or `GuessLock` for wrong answers to a guessable secret (guard 109) |
| Change where the hub keeps the AI key | `HubSecrets` (`/data/secrets.json`) and the two functions that overlay it, `HubStore.forPeers`/`fingerprintWithKey`. It is deliberately *not* in the config document: `HubStore.commit` strips it on every write (through `ConfigFile.commit`, as a device's write does), which is what keeps it out of `versions/`, `/api/state` and a downloaded backup |
| Change what "Update now" does to a device, or says on the phone | `RemoteUpdate` in `data/Updater.kt` (the device's decision, over lambdas) + `POST /check-updates` + `LanClient.checkUpdates`; on the phone `DeviceFleet.updateNow` and `updateOutcomeText` in `SettingsDevices.kt` |
| Add a parent setting | See "Adding one setting" below — eight steps, and the build fails on any of them you skip |
| Change kid-facing wording | grep the string; every kid string is inline (no `strings.xml` yet) |
| Touch the extractor | `YouTubeRepository.kt`; bump `newpipeextractor` in `gradle/libs.versions.toml` |

## Adding one setting

Say it is a new family-wide toggle, "Ask before playing a long video".

1. `core/…/data/Whitelist.kt` — the property, defaulting to **today's
   behaviour**.
2. `core/…/data/ConfigJson.kt` — `toJson`/`fromJson`, **omitted at its
   default**; the fingerprint tail appended only when set.
3. `core/…/data/SettingsScalars.kt` — one row: its change-feed code
   (`settings.<name>`), its JSON key, the noun a diff calls it, and the line
   the feed writes; that row is the unit's comparison, its log line and its
   collision name. Then copy it through in `ConfigStamp.stamped` beside the
   others. A limits scalar goes in `sameRules` instead, and needs nothing in
   `SessionGuard`: the enforcer's mirror is the same limits object
   `ConfigJson` writes (guard 79).
4. `core/…/data/ConfigMerge.kt` — its JSON key into that unit's key list
   (`SETTINGS_KEYS` / `LIMITS_RULES_KEYS`; `SettingsScalarsTest` holds the
   first equal to the rows and fails until the stamper copies the value
   through), and a line in `describeLimits` for a limits scalar.
5. `core/…/data/SettingsSurface.kt` — one `SettingsControl` in the right
   group: `id`, `label`, `sub`, `kind`, `writes` (the Kotlin property path),
   `json` only when `ConfigJson` spells it differently, and `where = BOTH` —
   or `PHONE`/`HUB` **with a `why`**.
6. `app/…/ui/<the screen>.kt` — render it, taking its words from
   `ctl("<id>")`.
7. `hub/…/web/index.html` — **nothing at all.** A `TOGGLE`, `NUMBER`, `TEXT`,
   `TEXTAREA` or `CHIPS` control on a root or one-level path is drawn from the
   manifest by `renderControl`. Only a `CUSTOM` control needs a hand-written
   card, and then only a `data-control="<id>"` on it.
8. `core/src/test/…/ConfigStoreJsonTest.kt` — the four canonical tests:
   round-trips, omitted at default, keeps the pre-feature fingerprint, moves
   the fingerprint when set.

What fails if you do half of it:

- Skip **1–4** in the wrong order and the sync skill's existing failures bite:
  a field left out of `ConfigStamp` mints no stamp and is dropped by the first
  peer that merges.
- Skip **5** and guard 1 fails for a root field, or guard 26(a) for a
  `Limits`/`AiConfig` leaf — and `SettingsSurfaceTest` fails too, by
  reflection rather than by regex.
- Skip **6** and guard 26(c) fails. The reference is load-bearing, not
  ceremonial: the label lives in the manifest, so a screen that does not ask
  for the control has nothing to draw.
- Declare it `BOTH`, make it `CUSTOM`, skip **7**, and guard 26(b) fails.
- Declare it `PHONE` or `HUB` with a blank `why` and guard 26(d) fails.
- Skip **8** and the fingerprint moves for a family that never touched the
  setting, which those tests assert against.

## Threading rules (from CLAUDE.md, restated)

- Composable bodies and `LaunchedEffect` run on Main. Disk, prefs and JSON go
  through `withContext(Dispatchers.IO)`.
- `LanServer.handle` runs on a bounded worker pool; every read from the socket
  is capped.
- `PlayerActivity` hoists queue/countdown state out of composition so listen
  mode (screen off, no frames) keeps advancing.

## Config sync

Two parents used to lose each other's edits: a device receiving a push replaced
its whole config, so whoever pushed second discarded everything the other had
changed, silently and unattributably. The fix is a **sectioned merge**, peer to
peer, needing no server. `docs/archive/PLAN-sync.md` has the design;
`.claude/skills/yosemite-kids-sync` has the invariants to obey before touching any
of it.

The shape:

- **`ConfigStamp`** mints the bookkeeping when a config is saved — a per-unit
  edit stamp, a tombstone on removal, and a change-log line. A genuine
  three-way diff (`previous` on disk, `base` the editor opened with, `next` the
  form), because a co-parent's push can land while a parent has Settings open
  and that must not read as a deletion.
- **`ui/SettingsForm`** is the settings form's Compose-free half: the twenty
  fields as one value, `toConfig` (the rules-version bump; a removed kid's
  references are not resolved here but by `ConfigStamp.stamped`, through
  `Whitelist.withKidRefsTo` and `KidRefs`, guard 85), and `saveForm`, which
  every save on the screen runs. What comes
  back is the *stamped* document, and the screen's `adopt` takes it as both
  the baseline and the form's own state — a form that kept its own lists
  showed the stamper a carried unit as a deletion on the very next tap.
  Guard 15 keeps `baseline` assigned there and nowhere else.
- **`ConfigMerge`** merges two config *documents*, unit by unit, at the JSON
  level. Pure, and takes no clock — which is what makes idempotence and
  associativity structural rather than test artifacts.
- **`SyncMeta`** is the `sync` block inside `config.json`: `at`, `gone`,
  `floor`, and a capped `log`. Invisible to `ConfigStore.fingerprint`, and
  advertised separately as `syncHash` on `/status`.
- **`syncAction`** decides what the sweep does about one peer: nothing, merge,
  push whole, or leave it to the parent.
- **`SyncNotices`** records "your change lost" per phone, outside the config,
  never on a kid device.

| I want to… | Start in |
| --- | --- |
| Change how two configs are reconciled | `ConfigMerge.merge` (pure; `ConfigMergeTest` is the matrix) |
| Change what a save records | `ConfigStamp.stamped` (`ConfigStampTest`) |
| Change what the settings form saves, or what it does with the result | `ui/SettingsForm.kt` (`SettingsFormSaveTest`), then `adopt` in `AdminScreen` |
| Add a field that two parents could edit independently | The checklist in `.claude/skills/yosemite-kids-sync`, section 4 |
| Change what the sweep does about a peer | `data/SyncDecision.kt` (`SyncDecisionTest`) |
| Change what a parent is told after a collision | `data/SyncNotices.kt` and the banner at the top of `AdminScreen` |
| Change the activity feed | `ui/SyncActivityScreen.kt` (`ChangeFeedTest`) |
