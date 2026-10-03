# Yosemite Kids fork — what to do next

**This is the only forward-looking document.** `FORK-NOTES.md` is a changelog:
it records what happened. The `PLAN-*.md` files are finished history from single
rounds. When those disagree with this file, this file is wrong and should be
fixed — but check the code before believing any of them.

Last fully audited **2026-09-04** against commit `170b7e3` (0.12.3-fork), by
reading the code rather than the docs. That audit found 12 doc claims that were
simply untrue, including one that had been stale since the round that closed it.
The hub-parity round (1.0.7, 2026-09-06) closed §2G and every bullet of §3 and
re-checked what it touched; the rest is still on the 09-04 reading.

> **Verification status.** The audit's adversarial re-check pass was cut short by
> a rate limit, so most findings below are single-source. Of the ten claims that
> *were* re-checked, three were overturned. Treat effort estimates and "already
> done" verdicts as unconfirmed, and re-read the cited code before acting on one.

---

## 0. Before anything else: the work exists in one place

Not a feature. This is the only item here that is about losing everything.

- **The fork has a repository** — `github.com/mrain1p/yosemite-kids`, private,
  since 2026-09-04; `origin` points there and CI runs the guards, the tests and
  the hub image on every push. Before that, 58 fork commits lived only on this
  disk.
- **The release keystore is the sole trust anchor** and is still backed up
  nowhere but this disk (`~/.pickwick/pickwick-fork-release.keystore`, alias
  `pickwickfork`; `CLAUDE.md` now names the right file). Losing that key means
  **every installed family must uninstall**, which wipes their curation.

**Do:** back up the keystore and its password file off-machine — a password
manager attachment or an encrypted drive, never the repo.

---

## 1. The release chain

These are ordered because each depends on the one before it. Nothing here works
in isolation, which is why the pre-release checklist in `FORK-NOTES.md` reads as
four independent one-line edits and is not.

Done 2026-09-05, in this order: the repo went public; 1.0.3 was built with
`YOSEMITE_KIDS_UPDATE_URL` pointing at this repo's raw `version.json`;
`gh release create v1.0.3` published `yosemite-kids.apk` under the constant
asset name; `version.json` was written last, once the asset it names resolved.
From 1.0.3 on, "Check for updates" in the app delivers every later build, and
the upstream-tracking routine finally has a payoff: an adopted extractor bump
reaches every TV. `YOSEMITE_KIDS_DIRECTORY_URL` and `YOSEMITE_KIDS_SUGGEST_URL`
still point at upstream's community directory on purpose. Each release is
the release skill: bump both version numbers, gate, build, `gh release
create`, then `version.json`.

**One thing the checklist did not say:**
- **The package id changed with the name** (`io.yosemitekids.app`, versionCode
  reset to 1 in 1.0.0). To Android that is a different app: an upstream install
  keeps working beside it and nothing has to be uninstalled — but nothing
  migrates either. A family moving over takes a full backup in the old app,
  restores it in the new one, re-pairs the TVs (the pairing scheme is now
  `yosemitekids://`), then removes the old app so two LAN servers do not
  answer on the same TV.

**Since 2026-09-05 the fork runs on a real fleet** — a Samsung phone, a Google
TV Streamer and the hub on a Synology NAS — and the sync-convergence and
Settings findings in `FORK-NOTES.md` came from it. What is *still* unproven is
performance: the Chromecast cold-start table in `CLAUDE.md` is upstream's
measurement on upstream's hardware, inherited by the fork and never re-taken
here. Measure it on the Streamer before quoting it (`am start -S -W`, three
samples), and until then treat those numbers as inherited rather than observed.

---

## 2. Highest value for a family, ranked

~~**A. A device is not reachable while Yosemite Kids is closed.**~~ **Done in
1.10.0**: `LanService`, a foreground service the activity starts on a television
only, holds the process and rebuilds the server from `buildLanServer` if the
system restarts it; the wiring moved out of `MainActivity` into `LanServers.kt`.
**Untested on a real television** - that is §9F's evening, not an open design.

*To review when A is built: should the device hold the connection open instead?*
Rather than the hub nudging a device it may not be able to reach, the device
dials the hub and parks the connection (a long poll, or server-sent events),
and the hub answers on it the moment something changes. The device still
initiates, so the hub still holds no credential on it and guard 7 is untouched
— and it *fixes* the unreachable-device case rather than working around it,
which the nudge cannot: the nudge only finds a device whose address the hub
learned from an earlier authenticated call (`HubTokens.noteSeen`), and a
sleeping television has never called.

Weighed for the shared watch-time budget on 2026-09-06 and deliberately left
out of it. A device that is not playing spends no minutes; a device that is
playing is awake and already reporting; and the only moment a stale total does
any harm is session start, when the device fetches anyway. So a parked
connection earns its foreground service here, on reachability, or it does not
earn it at all. The decision when A is built is between the parked connection
and today's nudge plus the 15-minute floor — not both.

**B. Background content warm — done.** `ContentWarmWorker` refreshes the stalest
twelve channels every six hours on unmetered power, so a TV switched on after a
week is already current instead of showing last week's uploads until someone
leaves it sitting on Home. It deliberately does **not** screen: handing new
videos to the AI unattended spends a parent's API balance on a timer, and the
failure mode of a bug there is a bill. Background screening is the follow-on if
held videos on first open turn out to annoy.

**C. The API key can reach cloud backup — done.** Guard 9 covers both the
encrypted store and the unencrypted Keystore-failure fallback, enforces the
"keep the two files in lockstep" rule those XMLs ask for, and fails if
`SecretStore` is renamed out from under it. It had been stated three times in
prose and enforced nowhere — one plausible-looking line added by someone who
never read the comment would have sent a live credential with a balance to
Google's cloud backup.

**D. mDNS/NSD advertisement.** A new router or a DHCP reshuffle is the single most
likely way a working install breaks for a non-technical parent, and today's answer
is a subnet sweep that cannot see a /16 or an IPv6 segment. NSD on the device plus
a listener on the phone; the sweep stays as fallback. *Medium.*

**E. Kid → parent requests.** The only item that changes what a *kid* can do
rather than how reliably things happen — today a kid who wants a channel has to
physically find a parent. Needs a LAN route, a durable queue surviving both
devices sleeping, and a notification channel. *Large.*

**H. The crawl in the container — done** (2026-09-05, 1.0.5; design record
`docs/archive/PLAN-crawl.md`, changelog entry "The hub builds the search index" in
`FORK-NOTES.md`). Still owed from the plan's own list: the first full crawl
measured with `docker stats` on the NAS and the number written into
`HUB.md`, and a fleet-scale run of the handover (phone master → hub) watched
end to end; both need the rebuilt image running on the NAS.

**I. The Settings form re-stamps what it did not change — done** (see
`FORK-NOTES.md`, "The settings form adopts what it saved"). Every save now
goes through `saveForm` and the screen's `adopt`, which take the stamped
result into the form's own state as well as the baseline; guard 15 holds it
there and `SettingsFormSaveTest` drives the path three times on an unchanged
form. Still owed: a run through the emulator loop with two phones' worth of
edits under one open form, which this round could not do.

**J. One watch-time budget per child, across every device — the foundation
has landed; the switch has not.** Design record: `docs/archive/PLAN-hub-parity.md`.
Today a child with a television and a tablet still gets the daily budget on
each: the rules and the grants are per child already, and the running tally
(`dailyWatchedMs` in `SessionGuard`) is still per device. The owner asked for
a per-profile choice between per-device and shared.

**What is built.** The plan's ledger, taken as written: `UsageLedger` in
`:core` (grow-only cells keyed `(kid, day, device)`, joined by per-cell `max`,
no clock in the join — `trim` is separate and local), `FamilyDay` and its
forward-only rollover, `Whitelist.homeZone`, `GET|POST /usage` on both faces,
`WatchLedgerStore` on a device and `HubUsage` on the hub, and the one summand
in `SessionGuard.spentTodayMs()`. Guards 43, 44 and 45 hold the day to one
spelling, the ledger out of the config, and the tally to one reader; guard 27
now says what it enforces — the container's own calendar is still unreachable,
and a zone may only come from the family's config.

**What is left, and it is the whole user-facing half.** `Limits.budgetScope`,
the confirm-with-the-number dialog, the "where the number came from" copy on
every surface that shows a shared figure, the session-start fetch and the
per-minute report, and `FIRST_SHARED_BUDGET_VERSION_CODE` for a half-upgraded
fleet. Until `budgetScope` exists nothing writes the peers' mirror, so the
summand is arithmetically today's behaviour and no family's budget changes.

**The scope question below was NOT settled before building, and is worth
re-reading.** The owner's question was how YouTube manages this without any of
it, and the answer is that Google has one always-on server every device
authenticates to, so there is only ever one copy of the number and nothing to
merge. We have that too, when a hub exists — so the smaller feature would have
been: **a shared budget REQUIRES a hub**, the hub as the single copy, its day
settling the boundary, no merge arithmetic at all. The round that built the
foundation took the plan's hubless ledger instead. That is now sunk cost and
works with or without a hub, but the *policy* on top of it could still be
scoped either way, and "requires a hub" remains the cheaper answer for the
remaining work. *Small-to-medium, and smaller still if the hub is required.*

**K. Staying under YouTube's bot detection — review, and finish the
protections.** Raised 2026-09-06 while weighing a hub-served player for
Apple devices. The concern is real but it is not new, and it is not the
player: fetching video BYTES comes from Google's content servers, which are
not where bot detection lives. The exposure is *extraction* — the watch page
and player code — and the crawler already does far more of that than any
amount of watching would.

Already in place, and worth not rebuilding:
- `HubCrawl` backs off exponentially on consecutive failed runs, 15 min
  doubling to a 6 h cap, and one good run resets it.
- `HubCrawl.probeYouTube` runs before the hub will claim the index at all,
  so a hub that cannot reach YouTube never takes the job from a phone.
- The crawl is paced at `IndexCrawler.CRAWL_DELAY_MS` (4 s) per fetch
  attempt, in bounded batches of `IndexCrawlRun.PAGES_PER_RUN` (60), which
  averages about four requests a minute.
- Guard 7 confines the hub to YouTube's hosts, so nothing else on that box
  can widen the footprint by accident.
- `scripts/upstream.*` and the weekly scheduled check exist because the
  most common cause of "extraction stopped working" is an extractor that
  needs updating, NOT a ban — and the two look identical from here.

Not built, and what this item is for:
1. ~~**Cache resolved streams.**~~ **Done in 1.9.0** (`PlaybackCache` in `:crawl`,
   in front of `resolvePlayback`; §8C.3 has the shape).
2. ~~**The crawl stands aside while a child is watching.**~~ **Done in 1.10.0**
   on both boxes: the hub off `HubWatchMeter.anyoneWatching`, the phone off
   `NowPlaying`; the tick is skipped and said, never counted as a failure.
3. ~~**A switch to stop crawling**~~ **Done in 1.11.0**: Pause the crawl on the
   console's Devices page (`POST /api/crawl`, a file on the volume so it holds
   across restarts).
4. ~~**Say what to do when it fails.**~~ **Done in 1.11.0**: the index card on
   the console and the phone say, under a failed run, that it is usually the
   extractor needing an update, and what to do if the newest build still fails.
5. **Never route the hub through a VPN — written down 2026-09-08**, in
   `HUB.md` under "Never route the hub through a VPN". `gluetun` is on this
   NAS and putting the hub behind it is a two-line change that looks like a
   tidy-up, so the warning names it, says why a data-centre exit is treated
   worse than a residential one, and says to look there first when
   extraction breaks after a networking change. Nothing enforces it — the
   hub cannot see its own egress path — so it stays a rule for whoever edits
   the compose file.

Named honestly: none of this changes the structural bet. If Google closes
third-party extraction the app stops, and that was true the day this was
forked. These reduce the odds of provoking it and shorten the recovery, and
that is all they do. *Small, and mostly independent of each other.*

---

### 2K. Front-end revamp — what 1.1.0 left open

The kid-facing screens were rebuilt against a design handoff in 1.1.0 (one
home as a section list, the pinned hero, the TV rail with Search, the
restyled player, the live time number). Four things were deliberately left
for the next round rather than rushed:

- ~~**`TvTopChips` still draws beside the rail.**~~ **Deleted in 1.11.0**, the
  rail having run a season on the family's television as the only menu.
- **Every TV dp is provisional.** Derived as design-units × 0.75 through
  `tvUnits`, never measured. Read `adb shell wm size` and `wm density` off
  the real Chromecast (and once with the display-size setting stepped) and
  either confirm the factor or fix it in one place.
- ~~**Pins have a container but no editor**~~ — **done.** The editor ships on
  both faces: `PinnedHeroEditor` on the phone's "How videos are listed" page
  and `cardPins()` on the hub's, declared once as `listing-pins` in
  `SettingsSurface`. Every add, move and remove on either face goes through
  `Pins.withRow`, which mints the ranks, holds the row to `Pins.MAX` and drops
  anything the kid cannot see; guard 42 keeps it the only place that does.
  **The release condition still stands:** an older build drops `home` on the
  round trip, so a household is only safe to pin on once every device *and*
  the hub image are on ≥1.1.0.
- ~~**The home ROW ORDER editor is not started.**~~ **Done 2026-09-14**, the
  way the 09-07 note said it had to be: a whole config-field cycle first
  (`Whitelist.homeRows`, one `HomeRow` per shelf per home, the `home.row`
  unit, absent-safe, omitted-at-default, the fingerprint tail, the canonical
  tests in `HomeRowsConfigTest`, its loop in `ConfigMerge.merge`), read by
  every face through `homeRowsFor`, edited only through
  `HomeRows.withOrder` (guard 70), with the console's editor (`cardRows`) and
  the phone's Listing page on top. "Reset to default" stores no rows at all.
- ~~**The hero uses the channel avatar as artwork**, upscaled.~~ **Done in
  1.11.0**: `Source.bannerUrl` from the channel's own banner, drawn by the
  phone's hero and, through the index (`SourceState.bannerUrl`), the browser's.

Also out of scope by decision: the kid-to-parent request flow (§2E), the
"simple mode" density, and the per-device watch budget (§2J) — which the
always-visible time pill now makes more noticeable, not less.

### 2L. From the first real week on 1.1.0 — reported by the family, 2026-09-07

The owner ran 1.1.0 on their own phone with their daughter. Everything below
came out of that, in their words where the wording matters. **The first two
are regressions from the revamp and outrank the rest.**

**Regressions — fix first.**

- **Changing the sort on a channel page throws the view back to the top.**
  Scroll down, tap New / Random / Popular, and the list jumps to the header.
  The sort applies to the list below it; the scroll position should not move.
- **"When looking at a station it looks like something is missing."** Not yet
  reproduced, but narrowed to two candidates by reading `YosemiteScreen.kt`'s
  channel-page block. Both rails are conditional and both fail silently:
  New-for-you draws only `if (fresh.size >= 3)`, where `fresh` counts videos
  with no watch progress, and the Playlists rail draws only
  `if (s.channelPlaylists.isNotEmpty())` — which is also false for the first
  moments after opening a channel, because playlists are fetched after the
  page paints. So a channel with two unwatched videos, or one whose playlists
  have not landed yet, legitimately renders as block-then-Videos and looks
  half-built. The reported screenshot is consistent with being scrolled past
  the block rather than the block being absent.
  Decide whether an empty rail should collapse (today) or show the dashed
  instruction tile the design specifies for empty rails — the latter is
  probably right, because a rail that is *sometimes* there reads as breakage.
  Reproduce on a real phone before changing anything.

**Discovery — the biggest complaint, and the deepest.**

- ~~**A newly added channel takes minutes to appear**~~ — **mostly done.** The
  diagnosis in this entry was right and the fix was not the shelf. A new entry
  is *appended* to the whitelist, so it was resolved last by the refresh's
  slow pass and warmed last by `warmCaches`, behind every channel the family
  already had, one at a time in the background lane — which is the several
  minutes. Now: `MainViewModel.warmNew` fetches a newcomer's page one in the
  **interactive** lane the moment it is seen (`SourceFirstSeen.sync` reports
  it), saves it to the video cache, screens it and harvests it into the search
  index; and `warmCaches` walks `WarmPace.pick` order rather than list
  order, so even the fallback path takes the newcomer first. A "Just added"
  chip on the Channels page orders by when this device first saw the source.
  **What is still slow:** the *back catalogue*. Search finds the newcomer's
  newest page in seconds; older uploads appear as `IndexCrawlWorker` reaches
  them, which is still master-only and still minutes-to-hours. That is §2B and
  is unchanged.
- **Search is static and unranked** — **done, with one gap.** "My daughter
  loves Mario videos but every time I search it just starts with the same
  static list and I have to scroll down past 70 to find the ones she likes."
  Relevance shipped in 1.2.0 (`SearchRank` in `:crawl`) and is the default;
  the chips shipped with `SearchOrder`: best match, shortest, mix it up.
  ~~**The gap, and why:** "most recent" and anything popularity-shaped are *not*
  offered, because `ChannelIndex.IndexedVideo` stores neither an upload date
  nor a view count.~~ **Closed in 1.9.0** (§2M): the index keeps both, "Newest"
  is a chip (`SearchOrder.RECENT`, undated rows last), and the one order still
  not offered is a search ranked by views — deliberately, not for lack of data.

**Channels and the channel page.**

- ~~**Sort the Channels page A–Z and reverse.**~~ Done: `CHANNEL_ORDER_ALPHA_DESC`,
  one more value in the existing vocabulary rather than a direction toggle
  beside it, so the parent's default and the hub's manifest get it for free.
- ~~**Show the channel's description**~~ Done. The extractor does return one
  (`ChannelInfo.getDescription`, and `PlaylistInfo.getDescription().content`).
  It is stripped at the boundary by `SafeText.forKids` in `:core` — links,
  bare domains, @handles, e-mail addresses — and lands in `Source.about`
  already safe, so no screen can render the raw text by accident; guard 52
  holds that. Drawn collapsed to three lines under the channel's name with a
  More/Less toggle. Not built: a parent switch for it, because a switch whose
  "off" position lets links through is not a switch a family should have.
- ~~**Favourite (subscribe to) a *channel*, not just a video.**~~ **Done in
  1.11.0**: the hold menu on a channel tile on every face, one row, and the
  hearts float to the front of every channel order (`orderChannels`). Was: possibly a
  parent-set thing rather than a kid-set one. New per-kid state either way, so
  it rides the sectioned merge like pins do.

**Chrome.**

- ~~**The chip row clips its last item.**~~ Done, and confirmed by reading both:
  the You strip and the search order chips are `FlowRow`s that wrap, with the
  reason written beside the You one — a fixed, small set of the kid's own
  shelves must not hide its last member off an edge with nothing to say it is
  there. The blocked-window pills still scroll, deliberately: that row can grow
  without bound and wrapping it would push the page down.
- **Swipe the now-playing video down into the floating player**, the way
  YouTube does. PiP already exists and the button is on the overlay; this is
  the gesture, not the feature.

### ~~2M. The index's upload dates, 2N. The web player~~ — done

Both shipped (1.9.0 and 1.4.0) and moved to
[`docs/archive/ROADMAP-done.md`](archive/ROADMAP-done.md) with their reasoning.

### 2N. The web player — all four steps landed, 1.4.0

A child can open a browser on the LAN, type a code a parent minted, and watch.
`GET /media` proxies a video's bytes (step 1); the kid had an **origin of its
own** on a second port and a claim code traded for the cookie that gets in
(steps 2–3) — both retired in the one-origin round of 2026-09-14: the kid app
is `/kid` on the one port, the wall is built from credentials, and a child
gets in by a parent's QR or their own password; and the page itself is a home screen with the television's
shelves, a channel page, search, and a player that resumes, counts minutes and
says why when it will not play (step 4). See `docs/LAN-API.md` "The kid's
routes" for the wire and the argument, and `docs/HUB.md` "Letting a browser
watch" for what a parent does.

**The anti-drift shape, because it is the part that has to survive.** Nothing
about what a child sees is decided in the browser or in the hub. The shelf
catalogue and order are `homeSections()` in `:core`; their contents are
`KidHome` in `:crawl`, which `MainViewModel` now calls too, so the phone and
the browser run one implementation and `SuggestionsTest` /
`HistoryAndLayoutTest` still prove it is the phone's; the hero is
`resolvePins()`; search order is `SearchRank`; what may be seen at all is
`HubPolicy.catalogueFor`, which walks the same predicates `mayPlay` does — and
`HubKidHomeTest.the browse filter is the play filter` asserts that equivalence
video by video. The colours are `kidTinted()` in `:core`, which `Theme.kt` now
calls as well, held to Compose byte for byte by `KidTokensParityTest`. Guard 61
fails if the page grows a filter, a sort, a cap or a colour of its own.

**Verified in a real browser, not only in tests**: the claim screen, the home
with its shelves, a channel, search, and a video that played, resumed at the
position the hub remembered, and credited a minute to the ledger — in all three
looks (My colour, Dark, Light) at tablet and phone widths.

**What step 4 changed elsewhere.** `HubWatchMeter.beat()` finally has a route:
`POST /progress`, every 20 s while a video plays, which is *the* mechanism by
which a browser's minutes reach a budget. `HubKidHistory` is new — the
browser's device store, since a browser has no other place to remember where it
got to, and every other face keeps its own watch history locally.

**Still to do here, small and stated rather than left to be discovered.**

- ~~**The hub indexes videos, not channel avatars**~~ **Done in 1.11.0**:
  `ChannelIndex.setArt` keeps the avatar and banner from the first page of a
  crawl (`SourceState.avatarUrl`/`bannerUrl`, on the wire too), and the
  browser's channel cards and hero wear them.
- ~~**No favourites in the browser.**~~ **Done in 1.11.0**: the hub passes the
  kid's hearted videos to `SearchRank.Signals`. Was: it takes them and the
  page sends an empty set, so a hearted video does not yet rank higher there.
  It waits on the same store the app-side favourite/subscribe work needs
  (§2L).
- **No "new since you looked" badge.** That is a per-device fact and this
  device has no memory of previous visits yet; `pinMeta` therefore says "12
  videos" rather than "3 new".

**What step 1 measured**, kept because it is the reason to build the rest:
9–11.6 MB/s (73–93 Mbit/s) through the proxy on a development machine, against
the 0.06–0.125 MB/s a 360p stream needs, with the control plane answering in
under 3 ms with three streams in flight.

**Two things it found, both now dealt with.**

1. **The allow-list had to grow by one host.** NewPipe's player request goes to
   `youtubei.googleapis.com`, which was not one of `Http.HUB_HOSTS`, so
   `GET /media` answered `502 {"error":"resolve-failed"}`. It is now named in
   full — not `googleapis.com`, which would admit every Google API there is —
   in `Http.HUB_HOSTS` and in guard 7's list in both gate scripts.
2. **Muxed URLs often carry no `clen`.** Measured against a real itag-18 URL:
   `ratebypass` and `dur` were there, `clen` was not. `HubStream` therefore
   falls back to a `HEAD`, which answered `Content-Length` and
   `Accept-Ranges: bytes`. Worth knowing on the app side too — the
   television's `ChunkedStreamDataSource` gives up and reads progressively in
   exactly this case, and nobody has measured what that costs.

~~**The ceiling is about 360p** and will stay there until someone builds MSE or
HLS.~~ Done in 1.11.0: `HubDash` writes a DASH manifest by hand from the
renditions' byte ranges, `GET /kid/dash` serves it behind the same gate, and
the kid page plays it through vendored dash.js with every segment fetched
through `/kid/media?s=<itag>` — the proxy and its per-chunk gate, never a
redirect. mp4 up to 1080p; the muxed stream is the fallback on any error.

**Known gaps, stated rather than left to be discovered.**

- A browser that stops beating stops being credited, which is the right
  direction — the meter counts time this hub has *seen* pass, and
  `HubWatchMeter.MAX_GAP_MS` bounds what a closed lid can cost. It is still not
  an enforcer: what stops a child mid-video is `/media` re-asking `HubPolicy`
  on the next chunk, exactly as before.
- The kid origin is plain HTTP on the LAN, like everything else here. A cookie
  that lives six months is worth more than a session one, and the day this box
  faces anything but a home network that is the first thing to change.

## 3, 7. ~~Known-wrong docs; web/app parity~~ — done

Cleared 2026-09-06 and 1.7.0 respectively; both moved to
[`docs/archive/ROADMAP-done.md`](archive/ROADMAP-done.md).

## 4. Stats on the hub — decided (push), not scheduled

The last `Where.BOTH` group not on the hub. **The decision is made: devices
push a digest on their existing sync.** Recorded here so it is not re-argued.

The reasoning that used to sit in `SettingsSurface` — that the hub never
initiates — stopped being true when it started crawling and nudging. What
replaced it is sharper and is why the poll is not an option: **guard 7 holds
the hub to exactly two outbound destinations**, YouTube through `:crawl`'s
shared client with its host allow-list armed, and the devices' `/sync-now`
through `HubNudge.kt` (four negative-tested clauses). Polling `GET /stats`
would need the hub to hold a credential on each device — the exact shape that
guard exists to refuse, on the box most likely to face the internet one day.
So: the hub announces; it does not command.

What is missing is only the work. The round that would have carried it was the
shared budget (§J), which the owner tabled, so nobody owns the push today. The
`why` text in the manifest now says that rather than blaming the old reason.

---

## 5. Long tail

`FORK-NOTES.md` holds the full backlog. Notable corrections from the audit:

- **Multi-admin conflicts** are no longer newest-wins wholesale — the sectioned
  merge closed it. The backlog entry is stale.
- **Skeleton tiles, sleep timer, kid-scale search** were each marked "not done"
  and are partly built; a verifier overturned all three, so re-read before
  trusting either verdict.
- **`PLAN-hub.md` has live commitments nobody tracks** — the crawl in the
  container shipped (§2H); three items in `OPEN-QUESTIONS.md` still are.
- **`PLAN-round3/4/5.md` are finished history** and can be archived.

---

## 6. The gate

- **CI runs `bash scripts/check.sh --guards`** as its first step, before the
  toolchain, since 2026-09-04 (`35df387`). Seventy-odd guards (`docs/GUARDS.md`
is the index, generated), on every push and
  every PR. That entry read "CI runs neither script" until 1.0.7, which is the
  same failure it describes: the audit found the gap, the next round closed it,
  and nobody came back for the sentence. `check.sh` was additionally dead from
  line 78 onward until the same date — a `grep` with no match ending the script
  under `pipefail`, silently, from inside a guard that had *passed*. Guard on
  guard: the pipefail trap is itself checked now.
- **`check.ps1` is still run only by hand**, and it is the half the author of
  this project actually types. Guard 10 compares the two scripts' numbered
  headings and guard 18 makes each syntax-check the other, so a guard added to
  one and not the other fails — but a guard that is present in both and *wrong*
  in the PowerShell one would be found by nobody until someone ran it.
- **The upstream "touches fork files" flag went blind to 8 files** when `:core`
  was extracted — it still runs and still prints, covering less than it says. The
  weekly scheduled agent is told "no overlap means cherry-pick", and
  `Whitelist.kt` is among the files it can no longer see.
- **The extractor watch mirrors upstream's pin only.** Extraction breaks because
  YouTube changes and the fix ships from **TeamNewPipe** — watching upstream makes
  the fork's playback freshness depend on a middleman, which is the one dependency
  the fork exists to escape. Both are pinned at v0.26.4 today; nothing outstanding.

---
## 8. Everything else — the 2026-09-09 survey, revised 2026-09-14

116 agents read the roadmap and the docs against the actual code, and every
candidate was then handed to a skeptic who tried to prove it was already done.
**109 items stood; 4 were struck as finished.**

**Revised after 1.7.0 shipped.** Items this document described as pending and
which have since landed are struck below rather than left standing — a roadmap
entry outliving its work is the failure that made this survey necessary, and it
would be a poor joke to let the survey's own output rot the same way.

### 8A. The biggest risk, and it is not code

**The release keystore still exists on exactly one disk.**
`~/.pickwick/pickwick-fork-release.keystore` (2708 bytes) and its
`.password.txt` (24 bytes), both dated 2026-09-02. That key is the sole trust
anchor for self-update and there is deliberately no debug fallback. If the disk
dies, every installed family must uninstall to take another build, and
uninstalling wipes their curation — channels, kids, rules, history, resume
points. No recovery, no re-signing, no remote fix.

**1.7.0 raised the stakes rather than lowering them.** It is the first build
since 1.3.0 that devices are actually offered, so the fleet is now upgrading
in place against that signature. Every family that takes it is one more
household that must wipe and start again if the key is lost. It remains the
cheapest fix on this whole list: copy two small files somewhere else, password
stored apart from the keystore, never in the repo and never in the
OneDrive-synced tree.

~~The runner-up: publishing `version.json` before the GitHub release exists.~~
**Survived contact.** 1.7.0 was cut release-first, with
`releases/latest/download/yosemite-kids.apk` checked to resolve before
`version.json` moved. The trap is real and the order is now proven; it belongs
in the release skill, not on a risk list.

### 8B. Owner-only, not code

| Do | Why |
| --- | --- |
| **Copy the keystore and its password off this machine** | §8A. The one item here that cannot be undone. |
| Decide about "Submit list to directory" | That row posts the family's whole channel list to **upstream's** worker and opens a public PR on `itcon-pty-au/pickwick`, while the consent copy calls it "the shared Yosemite Kids directory". |
| `gh repo set-default mrain1p/yosemite-kids` | Removes a trap the release skill documents in prose. Then note that upstream queries need an explicit `-R`. |
| When the Streamer is to hand: `wm size`, `wm density`, three `am start -S -W` | The ×0.75 `tvUnits` factor and CLAUDE.md's cold-start table are inherited numbers nobody has taken on this hardware. |
| **Ten minutes with the iPad** | The browser work is verified on desktop Chrome at a phone viewport. The layout, claim, lists, sorts and hand-off are proven; the hold gesture, the install and the Back swipe are iOS behaviours reasoned about rather than watched. |

~~Publish the GitHub release~~ — done at 1.7.0, and `version.json` with it.
~~Add the 8766 mapping on the NAS~~ — done; the kid origin is on **8767**,
because `curatorr-analyzer` holds 8766 (`0.0.0.0:8766->8765`). Both sides of
that mapping are 8767 deliberately: the console prints the port the process
binds *inside* the container, so an asymmetric publish would tell a parent the
wrong number. **Retired 2026-09-14:** the kid app is `/kid` on 8765 now; the 8767
mapping and its environment line come out of the NAS compose file.

### 8C. Ship next

1. ~~The channel page still jumps.~~ **Done in 1.7.0**, both paths, with guard
   64 — the sort-chip half was already fixed, and the second half was the
   playlist rows arriving after the paint. Gated on `DragInteraction.Start`,
   which is the only signal separating the child scrolling from the app
   scrolling.
2. ~~**"Something is missing" on a channel page.**~~ **Done in 1.9.0**: the
   New-for-you slot is always drawn (a short row, a line saying there is
   nothing new, or a skeleton while loading) and the playlist strip has a
   skeleton in its own keys until the listing answers; guard 71 holds both.
   Was: the other half of the same week-one report and still open. `YosemiteScreen.kt:900` draws New-for-you
   only `if (fresh.size >= 3)` and `:906` draws Playlists only when non-empty,
   so a channel with two unwatched videos renders as block-then-Videos and
   looks half-built. A rail that is sometimes there reads as breakage. Any
   placeholder must occupy the slot and keys the real row will take, or it
   changes item count mid-scroll — the same failure class guard 64 just fixed.
3. ~~**Cache resolved streams on the app/TV path.**~~ **Done in 1.9.0**, exactly
   this shape: `PlaybackCache` in `:crawl` (20 minutes, 64 entries, keyed on
   page URL and ceiling, forgotten whole on a playback failure, bypassed by
   downloads; `PlaybackCacheTest`). As written: every play, replay and
   quality change paid a full `StreamInfo` extraction — the request bot
   detection watches, and a multi-second wait in front of a child. `HubStream`
   solved it for the browser in 1.4.0 (20-minute TTL, 64 entries) and the app
   never got it. Key on `(videoPageUrl, maxHeight)`, not the id alone, or the
   quality picker silently becomes a no-op. Evict on playback failure, or a
   stale URL becomes a video that cannot play and `onPlaybackFailed` walks it
   through the queue. Downloads must bypass it.
4. ~~**The kid surfaces the gate still names.**~~ All three reached the
   browser in 1.9.0; the gate names none now.
   - ~~`watched-videos`~~ — done: `/channel?watched=1`, the hub's finished rows
     in the phone's `orderByWatched`, and a "Watched · N" link on the page.
   - ~~`search-page`~~ — done: recents per kid on the hub (`HubKidSearches`,
     rules in `RecentSearches` in `:core`), remembered only on Enter or a
     chip, and the order chips through `SearchOrder` with one set of words.
   - ~~`playlists`~~ — done, crawler work first as written: `PlaylistCrawlRun`
     indexes a channel's playlists (twenty, first page each, daily) and
     `/kid/playlists` + `/kid/playlist` draw the strip, See all and a
     playlist page from the index.

### 8D. Then

- ~~**A circuit breaker on extraction refusals.**~~ **Done in 1.9.0**:
  `PlaybackBreaker` — one failure is the video's and is skipped as before; the
  second in a row stops the walk and the card says "YouTube isn't answering
  right now" until a finger presses Try again. Was: `PlayerActivity` skipped to
  the next video when a resolve failed — which resolved again — so the moment
  YouTube started refusing, the player sprinted through the whole queue.
- ~~**Guard the crawl pacing constants.**~~ **Done in 1.10.0**: `CrawlPacingTest`
  pins the values (four seconds, sixty pages, the playlist pass's twelve) and
  guard 72 refuses any production caller that passes a pace of its own -
  `HubCrawl.real()` and the worker take the defaults, and only the loops in
  `:crawl` and `HubCrawl` (forwarding its constructor value) may name them.
- ~~**The crawl stands aside while a child is watching**~~ **Done in 1.10.0**:
  `HubWatchMeter.anyoneWatching` (a beat inside the gap) makes `HubCrawl`
  skip its tick with "a child is watching" and no backoff; the phone's
  `IndexCrawlWorker` does the same off `NowPlaying`.
- ~~**The browser player's three honesty bugs.**~~ Two done in 1.6.0: Back now
  means back (the page pushes one history entry per navigation *into*
  something, and comes out of it), and `KidWords` in `:core` gives a child
  their own sentence where `HubPolicy.Decision.detail` — written for a parent's
  log — was being shown to them verbatim. **Still open:** a failed `/home`
  shows the claim screen to a child who is already claimed, which reads as
  being logged out rather than as the hub being briefly unreachable.
- **The three R6 player pieces deliberately not built, and why.**
  - *The custom scrubber and the double-tap seek.* These are pure feel, and
    getting them right needs a real finger on a real iPad. Building them from a
    desktop browser would be guessing at the one part of the player that cannot
    be reasoned about.
  - ~~*The second-precision countdown.*~~ **Done.** It was deferred because
    `UsageLedger` counts whole minutes, so seconds in the page would have been
    invented precision — a child told "1 minute left" watched it say so for
    sixty seconds and then stopped mid-sentence. The sub-minute time was in
    `HubWatchMeter` all along: it accrues in milliseconds and credits only
    whole minutes, so up to 59 seconds are known and unwritten at any instant.
    `unsettledMs` exposes that remainder, read-only, and `/kid/home`'s `time`
    block carries `leftSeconds` beside the minutes. `KidWords.timeLeft` could
    already count seconds under the last minute; it simply had nothing to
    count with.
- ~~**Keep the LAN server alive while the app is closed**~~ **Done in 1.10.0,
  untested on the television**: `LanService`, a foreground service the activity
  starts on a TV only, holds the process (and the server in it) and rebuilds
  the server from `buildLanServer` if the system restarts it. The wiring moved
  out of `MainActivity` into `LanServers.kt` for that. Wants a real evening on
  the Chromecast before anyone calls it finished.
- **`FORK-NOTES.md` is a release behind**, and three §2L bullets describe work
  that has shipped.

### 8E. Deliberately deferred, with the reason

- **The shared-budget chain.** Carried, stamped, merged and enforced end to end;
  only the control is missing, and no family has asked.
- ~~**Favourite / subscribe to a channel.**~~ **Done in 1.11.0** through the
  saved-list store the hearts on videos already converge through
  (`SavedListStore.CHANNELS`), so no new merge. Was: real value, but it is new per-kid
  cross-device state and therefore a full sectioned-merge cycle through the most
  convergence-sensitive code in the repo.
- ~~**Home shelf order as a config field, and the parent's shelf editor.**~~
  **Done 2026-09-14** (§2K). The fleet condition was met the way the pinned
  hero met it: an empty list writes nothing and hashes as nothing, and every
  device in the house is past 1.1.0. A device older than this build drops a
  saved arrangement on its own round trip; update every device before
  arranging a home.
- **~~Delete `TvTopChips`~~; measure the real Chromecast.** The chips are
  gone (1.11.0). The measurement still needs a remote in front of the real
  television, and fails silently from an emulator.
- ~~**MSE/HLS above 360p.**~~ Done in 1.11.0 (`HubDash`, `/kid/dash`, dash.js in
  `kid.html`). What is left is measuring it on the family's iPad: `video.videoHeight`
  above 360 on a 1080p upload, and what a block mid-segment looks like there.
- **Kid → parent requests.** Worth building; a new cross-device store and a new
  kid-writable LAN route.
- **Take back a grant** (upstream 4e0d328, 2026-09-14 sync). A tap too many on
  Grant still has no undo, and upstream's shape does not port: it subtracts
  minutes over `POST /takeback`, which by construction misses the television
  that was asleep when the parent tapped — the exact failure config-carried
  grants exist to prevent. The fork's undo is *removing the grant unit*:
  tombstone `grant|<id>` (the merge already deletes those — `ConfigStamp`
  tombstones expired ones on every save), fast-path the awake devices, and give
  `SessionGuard` the reverse of `applyGrants` — drop the id from its prefs copy
  and shrink `windowPassUntil` by the same minutes, never below now.

  **Three of the four decisions are made** (2026-09-21), and writing the fork's
  own shape down is what made them stop being questions:

  1. *Which grant "take back 15" removes when the day holds a 5 and a 15.*
     Neither — a parent does not take back **minutes**, they take back **a
     grant**. The undo is removing the grant unit, and every grant already
     carries an id the merge tombstones. So the control is a list of today's
     grants, each with its minutes and the time it was given, each with an
     undo. The question only arises if the control is a number field, and a
     number field is upstream's shape: the one that cannot reach a sleeping
     television.
  2. *Whether a partial take-back exists at all.* No. It would be a grant of
     negative minutes, and the merge has no unit for one — two devices would
     each apply it, or neither would, depending which saw it first, which is
     the arithmetic config-carried grants exist to avoid. It also makes the
     change feed unreadable, because "gave 15" and "took back 5" do not sum to
     anything a parent can see. A parent who wants ten of fifteen back undoes
     the fifteen and grants five: two taps, two entries, both true.
  3. *What the hub's console offers beside its own grant editor.* The same
     list and nothing else. A grant made from the kitchen has to be undoable
     from wherever the parent is standing, and the id goes out in a patch that
     removes the unit — something `/api/config` can already express.

  4. *The kid's notice.* **The owner's call, 2026-10-01: no notice.** The
     countdown simply shrinks; there is no `KidNotices.takeBack`, and nothing
     on a child's screen attributes the change to a grown-up the way a pause
     is attributed.

     Written down because the trade is real and a future session will
     otherwise re-open it: the quiet version costs a child a little trust in
     the number on their screen, which is the thing every other decision in
     this product spends effort protecting. It was weighed and chosen anyway,
     and the place to revisit it is a room, not a diff. Build the take-back
     without a notice; do not add one on your own initiative.
- ~~**Today's screen time as one bar**~~ (upstream 4e0d328, same sync).
  **Done 2026-09-21**, and in the order §8E asked for: `Budget.today` in
  `:core` first (base, bonus, spent, left and the fractions, so no face
  divides), then the `KidGeometry` numbers and the `KidSurface` row
  (`time-today`, the manifest's first `CHROME` entry and its first
  `KidFace.WEB` one), then the drawing.

  Asking where those numbers already lived is what made the item worth doing:
  the arithmetic had escaped twice. `dayMs` fuses base and bonus and every
  caller threw the split away, so the hub could not report a bonus at all —
  and the parent console had grown a **JavaScript** copy of `Budget.bonusMs`
  keyed off the browser's clock rather than `homeZone`. Guard 78 holds both
  pages now.

  Drawn on the kid's page and on the parent console, from one set of lengths:
  the console links the generated token sheet for `KidGeometry`'s numbers and
  keeps its own palette, which is the split `Theme.kt` has owned since it was
  written — a parent is reading a report, a child is reading their own
  afternoon. The console's legend says "across every screen", because
  `timeFor` with no viewer counts every device and a child's own tablet shows
  a smaller number under the default per-device budget.

### 8F. A house style, and who checks the checkers

Two threads the owner opened on 2026-09-09 and asked to come back to.

**The house style is the real gap.** `CLAUDE.md` covers how to *work*; nothing
covers what the product *is*. The palette, the type scale and now the geometry
are shared and enforced, and `KidSurface` owns the words of a shelf — but the
**voice** is unwritten and lives only in whoever last touched a composable: what
a refusal sounds like to a five-year-old versus in a parent's log, when the
amber warning colour is allowed and when it is not, what an empty state must
always do (say the gesture that fills it), how long a sentence a child reads may
be. Every one of those is a judgement rather than a value, so by this project's
own ordering it belongs in a **skill**, not a guard. Write it once the parity
rounds settle and there is a full product to describe.

**`scripts/guard-canary.sh` is the answer to "who checks the checkers".**
Sixty-odd guards, and until it existed nothing had ever verified that any of
them could still fail — each was negative-tested once, by hand, by its author,
and then never again. Three had since gone blind. The canary breaks the tree
on purpose, one mutation at a time, and asserts the gate notices.

**Wired in on 2026-09-14 (the housekeeping round).** Guard 65 is the
meta-check: every guard from 56 upward must have a case, so a new guard
cannot land without one. CI runs the canary after the guards on every push —
on Linux, where the bash gate takes seconds; on a Windows bash it is five
minutes a run, which is why the canary never had a clean full run by hand.
The same round generated `docs/GUARDS.md` from the headings (guard 67 keeps it
current) and moved the finished `PLAN-*.md` records to `docs/archive/` (guard
66 keeps them there). **Still open:** cases for guards 1–55, which the
meta-check deliberately does not demand yet.

Two harness bugs are fixed already and are worth not re-learning:

- **It must assert its own MUTATION landed.** A pattern that silently matched
  nothing — a CRLF working tree defeating a `\n` in a slurped regex — reads
  exactly like a blind guard, which is the one conclusion this script exists to
  draw correctly. A canary that cannot tell a blind guard from a missed edit
  will one day retire a working guard.
- **It takes a lock.** Two instances mutate and restore the same files, so one
  instance's gate run sees a tree the other just cleaned and reports a working
  guard as dead. That happened to guards 56 and 57, and it is the worst failure
  this script can have: "your guard does not work" is the sentence nobody
  double-checks.

---


## 9. The measure-and-harden round — planned 2026-09-17, after 1.11.0

Three releases in a fortnight added playlists, HD in a browser, rows a parent
composes, favourites and a TV service — and almost none of it has been touched
on the family's own devices. Every "verified" this month was a desktop browser
against a throwaway hub, or the emulator. Two page-level defects slipped past
every guard and route test in that time (the strip that never drew in 1.9.0;
dash.js sitting at 144p with a full buffer). So the next round measures and
hardens before it adds. The owner asked for all of it, in this order, with the
on-device phase last because it needs an evening and a remote; the phases are
carried out with full autonomy, the NAS and an emulator both available.

### 9A. Phase 0 — a comprehensive review, no code changes

One session of reading, fanned out by module and by dimension, every finding
verified against the code before it is written down, and the console page in
scope as well as the kid's. What it asks:

- **Structure.** Where the module boundaries (`:core`, `:crawl`, `:hub`,
  `:app`) still let two faces decide the same thing separately; the files that
  have grown past what one person can hold (`kid.html` and `index.html` are
  single files; `HubKidServer.kt` and `MainViewModel.kt` are each well past a
  thousand lines); dead code and duplicated helpers.
- **Tests.** What each module covers against what the gate and CI run. Holes
  already on record: `LanServer.handle` has no unit tests; `ConfigStore.fromJson`
  is all-or-nothing; `LanService` has never run on a television; both web pages
  are exercised only by hand.
- **Guards and the canary.** Overlaps between the seventy-odd guards; which of
  1–55 could go blind unnoticed (no canary case); the five-minutes-a-case cost
  on a Windows bash.
- **Diagnosability.** What a parent sees when each face fails; what each of hub,
  phone and TV logs and where it goes; whether every refusal and error carries a
  stable reason code (`HubPolicy.Decision`, `KidWords`, `HubStream.Unplayable`);
  whether the twice-daily extractor canary (`extractor-smoke.yml`) reaches the
  owner when it fires.
- **Robustness.** Error handling on the hot paths — the media pump, the crawl,
  the sync merge and its two-TV race (`FORK-NOTES` next-up item 3) — bounded
  reads on every LAN-facing edge, the hub's pools and every TTL.
- **Skills and docs.** Whether the seven skills and `ARCHITECTURE.md`'s
  "where to change what" table still describe the code after three releases;
  where the docs sprawl.

**Output:** a findings table under §9G — severity, evidence, the fix, its
size — and the phases below reordered where a finding demands it.

### 9B. Phase 2 — the safety net and the hardening

(Phase 1, the devices, is last; see §9F.)

- **A browser smoke test in CI.** A headless browser against the hub jar with a
  seeded index, in `build.yml` where Node already is: sign in with the kid's
  password, the home draws its rails, a channel page shows its strip, the You
  tab, a search, and a play request that reaches the gate. Guard 61 lints the
  page; nothing runs it. This is the check that would have caught both
  page-level defects above, and the project's own rule — a mistake made twice
  is the signal to build a check — names it.
- **A Content-Security-Policy on the kid origin** (`securityHeaders(ex)` in
  `HubKidServer`), now that the page loads a script: same origin only, `blob:`
  for the media source, nothing else. With a guard 60-style count so a reply
  cannot ship without it.
- **Home-load failure honesty.** `loadHome()` in `kid.html` sends a signed-in
  child to the sign-in screen when the hub does not answer; only a 401 should.
  The page should say the hub did not answer and try again.
- ~~**The chip row clips its last item** on You and Search (§2L).~~ Already done:
  both are wrapping `FlowRow`s. The roadmap had not caught up.
- **Upstream sync first**, per the house rule; the last was 2026-09-14.
- A release when this lands, because the fixes are kid-visible.

### 9C. Phase 3 — consistency and hygiene

Added by the round itself, found while clearing the review's list:

- **A kid removed from the family keeps their searches.** `HubKidSearches`
  has a `forgetKid` written for exactly this and nothing calls it, so the
  recent-search chips of a child who is gone sit on the volume until somebody
  edits the file. Small, and the sort of thing a parent would assume already
  happened.

- **The house-style skill** (§8F): the product's voice and its rules of drawing,
  written once now that there is a full product to describe.
- **Docs compaction.** The changelog's sections before 1.8.0 move to
  `docs/archive/`; the roadmap's struck items move to a done appendix so the
  live half reads as a plan again.
- **Canary cases for guards 1–55**, in batches across rounds, so the
  meta-check can one day demand them.
- **Ops, the owner's:** the release keystore and its password file backed up
  off-machine; a nightly copy of the hub's data volume on the NAS through DSM's
  task scheduler (one manual copy from 2026-09-14 exists).

### 9D. Phase 4 — features, in this order

1. Honest seconds on the countdown (§8D): `Remaining[{ms, kind}]` from the
   hub's clock on `/home.time` and `/progress`, interpolated from
   `HubWatchMeter`'s accrual, never invented in the page.
2. ~~Skeleton tiles instead of one spinner while home and a channel load.~~
   Done: `SkeletonHome` draws the home's own shape (a hero, then two rails)
   rather than a grid of cards, and the grid skeleton the phone already had
   now serves the television too. The spinner is gone from both faces — it
   said "something is happening somewhere", where a skeleton says what is
   coming and where, so nothing moves under a finger when it lands.
3. ~~Today's screen time as one bar (§8E), with its `KidSurface` row and its
   numbers in `KidGeometry` first.~~ Done: `Budget.today` in `:core`, the
   `day-bar-*` tokens, the `time-today` surface row, and the bar on the kid
   page and the parent console.
4. A kid-scale search page on the phone, to match what the browser has.
5. The swipe-down-into-the-floating-player gesture.
6. Kid → parent requests, and take back a grant — after the four decisions
   §8E lists are made, and written there first.

### 9E. Sequencing

Phase 0 first, because it can reorder everything after it. Then 2, 3, 4, each
ending with the full gate, and a release only when something kid-visible
shipped. The device phase closes the round.

### 9F. Phase 1 — the real devices, last

Needs the owner, the iPad, the Chromecast and a remote; an emulator stands in
for none of it.

- **iPad.** Whether HD reaches 1080p on the family's Wi‑Fi
  (`video.videoHeight`); what a block mid-video looks like there; the scrubber
  and the double-tap seek, which are feel and cannot be judged from a desk.
- **Chromecast.** Whether the television stays reachable overnight with
  `LanService`; `wm size` and `wm density` off the real set to settle the
  provisional factor in `tvUnits`; the D-pad through the end, error and blocked
  cards.
- **Phone.** The clipped chip row, before and after §9B's fix.

Output is a fix list, which becomes the next round.

### 9G. Findings of the review

Seven readers, one per dimension, 2026-09-17: structure and duplication, tests,
the guards and the canary, diagnosability, robustness and concurrency, the docs
and skills, and the parent console. Every finding below was verified against
the code before it was written down, and where a document and the code
disagreed the code was taken as right. About 190 findings in all; what follows
is every **high** one, the **medium** ones in a line each, and a count of the
rest. ✅ marks what this round has already closed.

**The shape of it.** Nothing is structurally wrong. The hard sharing — the play
gate, the home assembly, the orders, the token tables — is done and done well,
and the hub is the best-tested module in the repo. What the review found is a
pattern rather than a scatter: **a discipline applied on one side of a pair and
not the other.** The hub reads `KidSurface`; the phone hard-codes the same
shelves. The hub renders refusals through `KidWords`; the phone writes its own
sentences. Eleven stores write atomically; the index does not. The kid page
reports its own errors; the console reports nothing. Guard 57 learned that a
route regex must allow digits; guards 14, 22, 29 and 30 did not. Almost every
row below is one half of something already right.

#### The eleven that can lose or hide a family's data

1. ✅ **The index had no lock and no atomic write** — and so could lose a
   channel's back catalogue permanently. Every mutator did `states = states +
   …` then wrote its whole in-memory view, while the crawl worker holds one
   instance for the length of a run and `POST /index` builds a fresh one per
   request: the later write erased the other's source. A torn source file then
   read as an empty channel, `addVideos` wrote the new page back *as* the whole
   source, and the cursor still pointed past the pages that were gone. Fixed:
   one process-wide lock, `writeAtomically` in `:crawl` (temp file, `fsync`,
   `ATOMIC_MOVE`), disk-truth read-modify-write, and a torn file quarantined as
   `.corrupt` with its cursor dropped so the crawl rebuilds. `IndexDurabilityTest`.
2. ✅ **`PlaybackBreaker` could never trip for the failure it exists for.** The
   counter reset when a resolve *succeeded*, before anything played, so a run of
   decode failures — an expired link, a throttled one, YouTube's bot wall — walked
   the whole queue at full speed extracting as it went. It now resets on frames.
3. ✅ **The home timezone was a dead end nobody could leave.** The hub fails
   closed for any kid with a bedtime or a budget while `homeZone` is null, and
   **nothing in the product ever wrote the field**: no editor on any face, no
   default. The first parent to set either rule would have turned the browser
   into "Something is not set up. Ask a grown-up," with no switch anywhere to
   fix it, and no log line naming it. The phone now stamps its own zone the
   moment a rule needs one (`Budget.dayMatters`, `HomeZoneTest`).
4. ✅ **Every console save could fail in silence.** `button()` swallowed every
   rejection (~25 actions), sixteen save paths dropped the promise entirely, and
   a toggle that failed left the control disabled and flipped to the value that
   was *not* written. The console also registered no `window.onerror` and no
   `unhandledrejection` — unlike the kid page — so none of it reached a log
   either. Fixed: one `saving()` wrapper that restores the control and names the
   reason, a banner every failure reaches, and both global handlers.
5. ✅ **"Download a backup" could never work.** The one `/api` call that
   bypassed the fetch wrapper sent no session header, so the hub answered 401
   and the handler signed the parent out — every time they pressed it.
6. ✅ **An unreachable hub told a parent their hub was unclaimed**, inviting
   them to set a second password on a hub that already had one; and it told a
   signed-in child they were signed out, which reads as being thrown out of
   their own app and which a child cannot fix. Both now distinguish a transport
   failure from a refusal, and the kid page offers Try again.
7. ✅ **A refusal reached no log and no parent.** `Decision.detail` says in its
   own KDoc that it is written for a parent's log; it was placed in the 403 body,
   the page read only the child's half, and nobody could answer "why will this
   video not play on the tablet". Now recorded in the report ring, one line per
   kid and reason per ten minutes.
8. ✅ **A corrupt `config.json` shows the console an empty family.** `HubStore.load`
   correctly refuses to serve emptiness and rethrows — and five callers swallow
   it into plausible-but-wrong answers: zero kids, "idle: no config yet", a
   fingerprint of `""` published on `/status` so peers sync against a hub that
   cannot read its own document, an election on an empty config, and kid routes
   that drop every parent setting. The phone already has the right shape
   (`ConfigStore.degraded`); the hub needs it, plus a red banner.
9. ✅ **`ConfigJson.fromJson` is all-or-nothing per entry.** One malformed source
   or profile throws and the whole document falls back to last-good or empty.
   The same file already drops a bad *pin* or *grant* alone; sources and profiles
   should too. No test anywhere covers a valid-JSON, bad-element config.
10. ✅ **The extractor canary can close its own breakage issue after testing
    nothing.** A run whose tests all skip on a bot wall *succeeds*, and the
    `if: success()` step then comments "Canary is green again". It also tests a
    path the hub does not use: it asserts muxed **or** adaptive streams while
    `HubStream.resolve` requires muxed, so YouTube dropping itag 18 leaves the
    canary green while every browser video 502s. And it notifies nobody by name.
11. ✅ **`LanClient` discards every push and pull failure.** Seven methods are
    `runCatching { … }.getOrDefault(false)`, so a 403 (approval dropped, and
    re-pairing the only fix) is indistinguishable from a sleeping TV, and
    nothing reaches `Diag` — which is itself never read on a device, because
    `Diag.entries()` has no caller and the ring drains only to a hub.

#### The gate's own blind spots

12. ✅ **`check.ps1` has never been negative-tested.** Every canary case shells out
    to the bash gate, and guard 65 reads bash's headings — so the only gate that
    runs on Windows, and the one the author runs before committing, is the half
    with no canary.
13. ✅ **Guards 14, 22, 29 and 30 cannot see a route with a digit or a dot.** This
    is the exact regex class that made guard 57 fail open once; the lesson was
    applied to 57 alone. Guard 30 additionally misses every asset route,
    including the stylesheet another guard requires.
14. **Guard 60's handler list has drifted** — two routes that answer with the
    family's catalogue are unchecked — and its query-parameter clause is
    mistyped identically in both scripts, so it caught `&kid=` and missed
    `?kid=`, which is how a first parameter is written — ✅ fixed; a shared typo
    is invisible to the mirror check and to the canary, which is the reason the
    handler list should be derived from guard 57's rather than hand-kept.
15. **Guard 62(d) enforces nothing**: twenty-four recursive greps whose result is
    discarded, reading in the file as a clause.
16. **~18 checks carry no number**, so they are in no index, exempt from the
    mirror check and exempt from the canary — several of them the security
    family (the clockless merge rule, the Android-in-`:core` ban, the secretless
    export, the atomic-write count).
17. **Forty-five guards have no canary case** (7, 9, 21, 29, 41, 50, 51 and 53 now have one): most of the
    security surface, the whole settings-parity family, the entire sync merge.
    The review names the ten worth doing first and the one-line mutation each.
18. **Step 0's cost is fork overhead, not greps**: two per-file loops spawn ~150
    processes; one full-tree grep is 0.63 s. That is the five minutes.
19. **Under WSL the bash gate fails open on eight guards**, because the awk
    terminators assume LF and the working tree is CRLF.

#### The rules each face decides for itself

20. ✅ **`:app` never reads `KidSurface`** — zero references — so the phone's You
    tab hard-codes the ids, titles, emoji and order the hub takes from the
    manifest, and adds a fifth shelf the manifest does not know.
21. ✅ **Every kid-facing refusal sentence exists twice**, as literals in
    `SessionGuard` and as `KidWords.refusal`, and they say different things
    about the same rule. Only the hub calls `KidWords`.
22. ✅ **Two PBKDF2 costs.** The parent PIN carries its own at 120,000 iterations
    in its own record format, beside `:core`'s shared one at 210,000 that the hub
    and the kid password use — three lines below a KDoc asserting there is one.
23. ✅ **The browser's duration clock is wrong over an hour**: a re-implementation
    in JavaScript drops the seconds, so 1:05:30 reads 1:05 beside a phone
    showing it correctly.
24. ✅ **`SessionGuard` re-implements `Budget`'s three functions**, and two comments
    cite a guard number that does not exist to claim it does not.
25. ✅ **Both hub listeners kept byte-identical copies of the security-header
    writer**, three lines below a KDoc saying a security check must not be
    copied. Now one `HubHttp`, with each server keeping its one-line call so the
    gate's per-file counts still read what they read.

#### Everything else, by theme

- **Medium, structure (16):** five files past what one person holds
  (`PlayerActivity` 4285, `index.html` 3235, `Settings` 3058, `MainViewModel`
  2445, `Pairing` 1888), each with its seams named; `HubStream` keeps a second
  copy of `PlaybackCache`; the `/status` contract authored twice; the console
  re-derives `homeSections` in JavaScript; the hold menu typed twice in
  different orders; the kid's look decided twice with different defaults;
  eleven atomic-write implementations in three variants ✅ (one now shared);
  the phone's ledger file and the hub's written twice; two spellings of "time
  left"; two constants re-typed from `KidCap`; two different megabytes; 17 dead
  declarations ✅ (thirteen deleted; two kept, with reasons).
- **Medium, tests (11):** `-Quick` does not compile unit tests; the `:app` test
  list is a non-recursive glob in three places, so a test in a subpackage is
  never run and nothing says so; the live-YouTube exclusion list is duplicated
  in three files and already wrong; one test runs nowhere at all; four tests
  turn on wall-clock sleeps or mtime granularity; the fixture that seeds a hub
  asserts nothing and runs on every gate.
- **Medium, robustness (12, eleven closed):** ✅ the per-chunk gate no longer
  re-parses the family document before every 2 MB — HubStore keeps the last parse
  against the file's own (mtime, length); ✅ single-flight on stream resolution (a
  monitor per video id, so an expired URL mid-video is one extraction rather than
  eight); ✅ `/kid/thumb` narrowed to the poster hosts and metered per browser;
  ✅ the device's HTTP server has an overall request deadline, so a caller
  dribbling a byte every nine seconds can no longer hold a worker thread for ever;
  ✅ `LanClient` and `HubEnrolment` read a peer's reply through `peekBody` with
  the server's own caps, and guard 75 names the nine internet clients that still
  do not; ✅ the kid gate resolves a cookie and records the sighting in one read of
  browsers.json rather than two; ✅ the playlist pass parks a deleted playlist until
  the daily refresh instead of asking for it every fifteen minutes for ever.
  **What is left:** the two-TV `peerBehind` race, which is the one row here whose
  finding was never written down in enough detail to act on — re-derive it before
  changing anything, because both merges are idempotent and converge on paper.
- **Medium, console (14, twelve closed):** ✅ removing a channel now confirms like
  every other destructive action does; ✅ the two messages that were written onto
  nodes the re-render threw away now survive it; ✅ the per-kid rulings toggle, and
  turning one on clears the other, because `isBlockedFor` beats `allowedFor`;
  ✅ the page polls every twenty seconds — only in front, never over a focused
  field, never while a write is out; ✅ `/api/state` hands the browser no
  credential at all (the kid PIN, the password record, the master's pairing token
  and a map keyed by device token all went out on every poll, and the page read
  one bit of it); ✅ the manifest's declared ranges are clamped on the box, for
  the family and for every kid; ✅ no `Content-Security-Policy` and ✅ no
  `no-store` on `/api`; ✅ a 44px tap floor, held by guard 74 on both pages.
  **What is left:** `index.html` is one 3,400-line file, and the page still
  decides two or three things the hub should decide.
- **Medium, docs (18):** `budgetScope` is documented as unbuilt in four places
  and shipped eight releases ago; §2A describes work that shipped in 1.10.0 and
  its anchor can never fire; `CLAUDE.md`'s release steps omit the two that broke
  1.2.0; the architecture tree is missing nine hub files, eleven others, and puts
  two stores in the wrong module; a session with only `CLAUDE.md` and the map
  skill can find the entry point for almost nothing added in 1.9.0–1.11.0.
- **Low, all dimensions (about 40):** listed in the per-dimension notes; none
  changes what a family sees.

#### What this changed in the plan

The safety net in §9B stands, and four things moved ahead of it (done: the
index, the breaker, the timezone, the console's silence). Two new items joined
§9C: the gate's blind spots (12–19) and the one-sided disciplines (20–24).
Nothing found argued for a change of direction.

**As of 1.12.0 and the round after it**, everything in the first two groups is
closed, along with the one-sided disciplines and the dead code. What remains,
in rough order of what it costs:

- **The gate's own reach** (15, 16, 18, 19). ✅ 12 is closed: the Windows gate
  is negative-tested now — `GATE=ps1` and `GATE=both` run the cases against it,
  and all 33 fire there as well as in bash, so the mirror is behaving for every
  case that exists. What is left: ~18 checks carry no number and so are invisible
  to every meta-guard, guard 62(d) still asserts nothing, step 0 still pays ~150
  process spawns in two per-file loops, and the bash gate still fails open on
  eight guards under a CRLF checkout. Forty-four guards still have no canary
  case, though the nine that protect the most now do.
- ✅ **The hub's degraded read** (8) and **the per-entry config parse** (9): both
  are "a damaged document reads as an empty family", which the phone already
  solves and the hub does not.
- ✅ **The extractor canary's honesty** (10): a run that tested nothing can close
  its own breakage issue, and it tests a path the hub does not use.
- ✅ **`LanClient`'s silence** (11) and **the unread `Diag` ring**: a device
  cannot say why a push failed, and nothing on a device ever shows what it
  recorded.
- **The console's medium list** (14 rows), of which the rule-deciding and the
  split into files are the two with any size to them.
- **The robustness list** (12 rows): the per-chunk gate re-parsing the whole
  config, no single-flight on stream resolution, `/kid/thumb` unmetered, the
  device server's missing request deadline, the playlist pass with no
  gone-handling.
- **The test list** (11 rows), led by `LanServer.handle` having no test at all.

## 10. After the end-to-end map — what to improve, ranked (2026-10-02, after 1.15.0)

`docs/HOW-IT-WORKS.md` is the map this round produced: eleven subsystem
digests with file-and-line evidence, a completeness pass over them, and a
walk of every face with a seeded family (42 phone shots, 7 television, 12
browser; `build/shots/`). This section is what the map says to change, in
order. The constraints every item was written under: no accounts, no cloud,
the house works on its LAN with no internet, the hub stays optional, the
config format moves forward only, and **nothing raises the YouTube footprint
or looks like a scraper** — several items lower it. On the faces: intuitive,
not minimal; nothing here strips a feature.

The first six carry a full design; the rest are sketches with the evidence
and the shape of the fix. Each full design says why, what, what proves it,
and what it costs.

### 10.1 A rule reaches the enforcer on every path it can arrive by

**Done** (2bfcf58). `SessionGuard`'s rules mirror has one writer,
`mirrorEveryKid`: it reads `config.json` fresh under one lock, writes every
kid, and never writes from a config that did not parse.
`ConfigSync.applyArrived` calls it on all three arrival paths (a phone's push,
the hub's nudge, the worker), screen or none, before the kid's pill;
`MainViewModel.refresh` calls it for a save made on the device; `saveLimits`
is private. The mirror is one key, `l_json`, holding the wire's own limits
object (`ConfigJson.limitsMirror` / `limitsFromMirror`); an older build's
`l_*` keys are read until the first write, and a mirror that does not parse
is rebuilt from the file. Guard 79 now proves four per-field places plus the
mirror's structure, 49(b) is retired, and guard 81 holds the writer and its
two callers. `KidNotices` announces a pause in `SessionGuard.pausedMessage`'s
words, so an open-ended pause no longer says "for today". The gap was
narrower and wider than this item said: with `MainActivity` up, the nudge and
the worker did reach the mirror through `ConfigEvents`; with no activity
alive, all three paths missed it, the direct push included.

Deliberately left: the emulator-with-hub proof, because there is no
Robolectric and a hub plus enrolment is too heavy for an unattended run
(guard 81 holds the wiring, pure tests hold the logic); and
`KidWords.pausedOpen`, because the sentence and the branch already each live
in one place (`KidWords`, `pausedMessage`), so a third name would be a second
spelling. The writer replaces the design's per-arrival
`saveLimits(rulesFor(after, …))` on purpose: a document handed in can be
older than the file by the time it is written.

### 10.2 One screen-time engine, both faces

**Done** (4c9b40a..3de9d13). `ScreenTime` in `:core` is the one engine,
clock-injected, over a `SittingState` the caller holds: the pause, the
no-calendar gate, blocked windows with their skips and Allow listening, the
sitting and its break with the one-time skip, and the day. `SessionGuard` is
a device's state holder over prefs; `HubPolicy` and `HubWatchMeter` are a
browser's, one sitting per browser, in memory. So a tablet now takes
sittings and breaks, honours "skip the next break" (once per browser) and a
skipped bedtime, and lets a grant waive every window for its minutes, from
the tap (`Grants.passUntil`); a window marked Allow listening blocks a
browser outright, as it blocks a television. A child reads one sentence on
every face, `KidWords.refusal(reason, windowLabel, reopensAt)`, with times in
one spelling (`KidWords.clock`; the hub reads 12 or 24 hours from
`Accept-Language`). `/kid/home` and the beat carry `windows`, `block` and
`stop`, and the page draws the banner and the blocked times, pauses on
`block` and warns once from `stop` (`KidSurface` "time-block"). A device
reads its day, its grants, its windows and its weekend in `homeZone`
(`l_zone`, written beside the rules mirror), a phone dates a grant by that
day, and the stamper expires grants by it. Guard 84 holds the engine and its
two callers; guard 51 sees `else "` and `) "` and reads `ScreenTime` too.

Deliberately left: the device's `windowPassUntil` key, because a grant's
pass runs from when that screen heard it and an older phone's id-less grant
never reaches the config, so the config alone cannot rebuild it. Making
`honouredBy` required moved to 10.4 and landed there (4ff979f): the
screen-time controls are declared via `ScreenTime.decide`, and "skip the next
break" and the blocked windows carry the two reasons this note decided. The
browser's countdown stays the day; naming the pill's clock is 10.6.
`SessionGuard` still has no JVM harness: guard 84 holds its shape and
`ScreenTimeTest` the sequences that needed an emulator. The console still
dates a grant by the parent's browser, so a parent in a zone other than
home's can grant a day no screen counts; the hub could date one by
`homeZone`.

### 10.3 Credentials get an unmaking half, and "revoked" gets a word

**Why.** `HOW-IT-WORKS.md` §2.3: "Disconnect the hub" POSTs `/admin-leave`,
a `DEVICE_ONLY` route, so the hub answers 404 and the PARENT enrolment —
still served the API key — lives forever; `LanClient.clearHub` wraps
`/leave-hub` and has no caller, so removing a hub leaves every TV pointed at
it; a sole admin unpairing a TV gets `409 last admin`, forgets the TV anyway,
and a reinstalled phone then lands in *pending* with nobody to approve it; a
revoked phone reads "Offline — open Yosemite Kids on it" because `fullStatus`
collapses the 403 to null; pending pairing requests are visible only inside
one device's page although `DeviceFleet.refreshOne` already holds them for
every device; and a pairing token, an enrolment token and the hub's self
token are all `String`, which is how "this device is for Emma" was filed
under a key nothing read for a season.

**Design.**

- **Self-revoke on the hub.** `POST /leave` as a device route, authenticated
  by the very token it revokes, JSON-only and `Origin`-free like `/sync-now`;
  `HubTokens.revokeSelf(token)`. `LanClient.leave` sends `/leave` to a hub
  and `/admin-leave` to a device. "Disconnect the hub" first `clearHub`s
  every paired TV (best effort, reported as "told 2 of 3 TVs"), then revokes
  its own enrolment.
- **The sole-admin trap.** When `/admin-leave` answers 409 the phone keeps the
  device and says why: "This phone is the only one that manages the TV.
  Approve another phone first, or reinstall on the TV to start over."
- **A fourth device state.** `DeviceSync.Revoked(code)`: `fullStatus`
  returns a typed refusal for 401/403 instead of null; the row reads "This
  device no longer trusts this phone — scan its QR again" (a hub: "Rejoin it
  under App, hub & backup"); `rediscover` stops scanning for a revoked
  device. The same state feeds the hub's report ring, so the console's
  Devices page says it too.
- **Diagnostics that name things.** **Done** (55a84a2): `LanClient.attempt`'s
  refusal and unreachable lines name the payload, the device and the HTTP
  code, and a 401/403 adds "it no longer trusts this phone"; `ChannelIndex`'s
  quarantine names the channel and the kept copy's path, `PlaylistCrawlRun`'s
  parked playlist the playlist and its channel, and two `:crawl` tests read
  those values back. Guard 82 fails any log-call literal with two spaces in a
  row or a space against an argument's quote, continuation lines included;
  its canary strips a value from a single-line call and from a continuation
  line, and fires in both gates. The lines were born blank, not broken later
  (a shell string emptied the template on the way in; rename.js was not the
  cause), so nothing was restored from history. Deliberately left: an `:app`
  test of the refusal text, because `Diag`'s ring has no prefs under JVM tests
  and lifting the text into a testable function would take it out of the
  guard's reach; and messages built in a variable before they are logged,
  which a line-based guard cannot follow and none of which is blank today.
- **Pending requests where the parent is.** A count on the Devices header
  and an "asks to manage this" chip on the device row, from the
  `pendingByDevice` the section already fills.
- **Typed identities.** `@JvmInline value class PairingToken`,
  `EnrolmentToken`, `HubSelfToken` in `:core`; `deviceProfiles` and
  `devicePaused` keyed by `PairingToken`; `HubTokens.noteSeen` takes
  `EnrolmentToken` and `PairingToken` by type. Still 32 hex on the wire; the
  next `deviceProfiles` mix-up is a compile error.
- **Two honest removals.** The console's "Approve" button mints a token no
  device ever collects — remove it and keep the pending list read-only. With
  `YOSEMITE_KIDS_ADMIN_TOKEN` pinned, `POST /recovery` and the first password
  set answer `{pinned: true}` and the page says so, instead of handing a
  parent a recovery token that can never sign in.
- **An inventory.** The Devices page gets "What this phone holds": the hub
  enrolment, each TV and the co-parents on it; `/api/state` already lists
  enrolments and browsers — the console shows kind and last seen beside each.

**Proof.** `HubServerTest`: `/leave` revokes exactly the caller and a replay
is 401. `SettingsDevices` state tests for `Revoked`.

**Cost.** ~500 lines across `:app` and `:hub`; the value classes touch many
signatures but no behaviour. Forward-only: an old build never sees `/leave`.

### 10.4 What one child sees has one owner

**Why.** The first Settings open invents a kid named "Kid" and moves the
family's rules onto it; a second kid starts with `Limits()` — "No limits set".

**Design.**

- **Done: one filter** (6d4fd06). `KidFilter` in `:crawl` — the parent's
  blocks (`Whitelist.blockedIdsFor`), the minimum length and
  `Screening.isVisible` — is the one row rule: every phone and TV shelf,
  both player rows, the parent's home rows, search, and the hub's
  `catalogueFor`/`mayPlay`, which keep their three reason codes. The
  player's rows stopped failing open (a title-blocked or unscreened video is
  no longer queued) and stopped reaching a sibling's channels
  (`KidReach.tilesFor`). Guard 46(b)–(e), two canaries. The hub now reads
  blocks, overrides, screening and the minimum length only through
  `KidFilter.of`, so the `honouredBy` declarations below name that. Left on
  purpose: the cast handler stays blocks-only (a parent's send lifts
  screening, and the deep check still runs at the press).
- **Done: the one-predicate leaks** (9313d3f). Hearts float on the phone
  (`orderChannels`' favourites is required); the browser's home rail is
  `orderChannels` through the Channels tab's own helper
  (`HubKidHome.ordered`, a per-kid seed under Random) and says `fav`; the
  hub's search is `ChannelIndex.search` over the kid's rows; search affinity
  is `KidHome.channelAffinity` over watch history on both faces, and
  suggestions weigh by it too; the offline shelf masks a sibling's downloads
  by video id, not channel name (`KidReach.siblingsOnly`); a channel's own
  playlist shows only what the kid can reach (`KidReach.keeps`), measured
  before the cut so no page is fetched that was not fetched before. Left on
  purpose: a playlist the parent added is shown whole (it is one of the
  kid's sources); a download no source holds stays (the parent approved it
  for the device); Surprise stays a per-face mix — the faces share the rule,
  and the docs now say so instead of promising one mix.
- **Found doing it, not done.** `DeepCheck.notesByChannelName`,
  `openChannelByName` and `castTo`'s rate join by tile name, which a label
  renames: a labelled channel's note never reaches the phone's screener
  while the hub requires it. Fixing it re-mints verdicts (AI cost, no
  YouTube cost), so it is its own change. And a playlist opened from a
  channel's all-playlists page gets no parent (`openPlaylist` reads only
  `Screen.ChannelVideos`), so it drains at the default rate and Back goes
  home.
- **Done: one scrub** (74215a3). A deleted kid was resolved three ways and
  the fail-open one won: the merge wrote `PROFILE_NONE`, the console kept
  the stale id, and the phone's autosave intersected the list to empty —
  everyone — 1.5 s after any later edit. `KidRefs` in `:core` is the one
  rule (a list that loses its last kid becomes the sentinel, never
  everyone), and its two callers are `ConfigStamp.stamped`, through
  `Whitelist.withKidRefsTo`, on every write on every face, and
  `ConfigMerge.scrubReferences` after every merge (`DeletedKidTest`, guard
  85). The phone's Reserved tab is stable and offered only while it holds
  something; a one-kid family gets chips for a reserved channel; the chips
  count only kids who exist; the console marks reserved rows from
  `/api/state`; both removal confirmations say what happens to the
  channels, in `SettingsSurface`'s words. Left on purpose: no
  `Whitelist.withoutKid(id)`, because neither face removes a kid by id (both
  replace the kid list), so the owner is the stamper every write already
  passes through. An admin phone older than this build still widens a
  reserved channel on its next save, and nothing newer can tell that from a
  deliberate "everyone": the fix holds once every admin phone has updated,
  which the release notes owe the family. The console still lets a parent
  untick the last kid (everyone) where the phone refuses.
- **Done, in part: one stamp per decision** (647ebe5). `src|<id>` is one
  stamp for a channel's restriction *and* its multiplier, note, label and
  playlists. The stamper now keeps the disk's copy of a channel the editor
  left alone, and the disk's kid list when the editor changed only the rest
  (`section3`'s rule one level down), so a co-parent's restriction that
  lands under an open form survives an unrelated tap instead of being
  written back over under their own stamp and settled by string order
  (`ConfigStampTest`, `SettingsFormSaveTest`). Left on purpose: the
  `src.kids|<id>` split. Two devices that edit one channel before they sync
  still resolve the whole channel by its stamp, so one edit loses. The split
  is not one more namespace an older peer carries — an older merge drops
  every `at` stamp in a namespace it has no loop for — and an older peer
  that adopts or restores a newer document carries a stale `src.kids` stamp
  that would let a newer, earlier restriction revert its later one (fail
  open). Closing that needs a second witness namespace and the first
  `syncHash` exception: too much risk in the merge for a rare two-device
  race this change already narrows. A family report of a lost restriction
  would justify revisiting it with the witness design. Kids, pinned cards
  and home rows keep the stale-copy shape this fixed for channels: a
  co-parent's bedtime change can be written back over by an unrelated edit
  on another phone whose form held the kid.
- **Done: rows fail closed everywhere** (2baa0b3). `HomeRows.rowSource` in
  `:core` is the one join for what a parent-added row draws, called by
  `MainViewModel.customRows` and `HubKidHome.customRowsJson` (guard 70(d)):
  a row it cannot place is neither drawn nor fetched, and the hub no longer
  names it to the browser. The phone stopped fetching a playlist row for any
  kid and matches a channel row by URL, so an @handle row draws.
  `HomeRows.withOrder(…, sources)` refuses what the document can prove (a
  channel row, or a playlist-source row, the kid cannot see); the stamper
  tombstones a channel row with its channel; both editors offer only what
  the kid can see and say why of a row that will not draw. Left on purpose:
  a playlist row's channel is not recorded (a new field is one an older
  peer drops), so `withOrder` passes a channel's playlist and the renderers
  decide it, and a device that has never opened that channel draws the row
  after its first visit there, or at once if the parent pinned the playlist.
- **Done: one door, and the question first** (91047e0). Four of the five
  add paths asked nobody and landed a channel on every kid. `SourceDoor` in
  `:core` is now the door — `withAdded` the only append, `audience` what
  "Who is this for?" becomes (every kid is everyone, a gone kid dropped, an
  answer naming only gone kids refused, never widened) — and its two
  callers are `rememberSourceAdder` (search, paste, Suggested, Discover with
  AI, Import) and `HubWeb.addChannels` (`POST /api/channels {add, kids}`),
  guard 86. With two or more kids the add sheet asks first, the search and
  Suggested pages show the same chips, and Discover and Import ask in a
  dialog, all starting from the visit's last answer; the console's paste
  card has the chips too. The list is lazy with no cap, shows channel art
  from the tile cache and the lookup that already ran, and has a labelled
  Add. Left on purpose: the last answer is not written to disk (a
  convenience is not worth a store and a backup-rules decision); a console
  shell cached before this posts no `kids`, which is everyone, as it always
  was; the console spells the chip taps in its own script while the hub
  decides what the answer becomes.
- **Done: rulings that show what is in force.** The phone's per-kid
  dialog opened with every kid ticked and wrote `allowedFor + (id to
  kids)`, so an allow for one kid sat dead behind a family block and a
  second ruling replaced the first; the console's chips had the same dead
  allow and were drawn from the raw maps. `VideoRulings` in `:core` is the
  one rule (exact sets, a kid never both, a family Allow lifts every
  block, a family block split per kid when only some are allowed), called
  by the review queue and by `HubWeb.rule` behind `POST /api/rule`, guard
  87. The dialog opens on what is in force and says the ticks replace it;
  the console's chips draw `allowFor`/`blockFor` from `/api/state`. Left on
  purpose: a kid added after a split is not blocked (the format cannot say
  "everyone but"; both faces say so, `SettingsSurface.RULING_SPLIT_NOTE`);
  the three keys stay patchable for a cached console shell.
- **A first run that says what it does.** The invented "Kid" becomes an
  explicit "Add your first kid" card (name, age, colour) on the Settings
  root; a second kid starts with "Same rules as Emma" pre-ticked. The
  migration of a kid-less config stays for the fleet that already has one.
- **Done: every control says who obeys it, and the browser's two switches**
  (4ff979f..a7db27b). `honouredBy` is required on all 39 controls -
  `KID_FACES`, a `listOf` the faces, or `PARENT_ONLY` for the AI connection's
  three, which `SettingsSurfaceTest` pins - and `honouredVia` names the
  shared rule the browser obeys through (`ScreenTime.decide`, `KidFilter.of`,
  `KidPassword.verify`). Guard 69 reads every control over the whole kid
  path (the two routes, `HubPolicy`, `HubDash`, `HubWatchMeter`), holds an
  object's rule to a qualified `Object.fn(` call, and prints the five gaps
  left with their reasons: a device's dedication and its pause, Skip
  sponsors, the television's ceiling, the listening rate. "More like what
  you watch" off is an empty row in `HubKidHome.home`; `qualityPhone` caps
  `HubDash.mpd`; a finished video asks `/kid/list` with `ended`, and
  `HubKidHome.nextAfter` answers - the clock first, then Up next's head or,
  with autoplay on, the channel's next unwatched video by
  `KidHome.channelAfter`, the phone player's rule moved to `:crawl` - behind
  the shared six-second card in `KidWords`' words. Guard 62(b)/(d) read
  code, not comments. Left on purpose: the browser's Up next still plays
  after whatever video ends (its own reading of a lineup, not the phone's);
  Skip sponsors waits on a decision to widen guard 7, not on a switch; and
  `autoplayNext` defaults to on, so a family using the browser will see it
  continue through a channel as its televisions do - the release notes owe
  them that sentence.

**Proof.** The done halves name theirs. What remains — a first run — is
proved where it lands, on both faces.

**Cost.** What remains is UI and stamper work with no format change. A
`src.kids` split, if a report ever asks for it, costs a witness namespace,
a `syncHash` exception and a mixed-fleet convergence suite, not one line in
`safeState`.

### 10.5 Every face stays fresh, and the app gets quieter at YouTube

**Why.** The page-1 harvest that keeps the search index current
(`IndexCrawler.harvestPage1`, `harvestHistory`) runs only in `:app`, on a
feed refresh and as a kid scrolls. The hub never calls it, `IndexCrawlRun`
skips `complete` sources, and only an append-harvest clears `complete` — so
on a hub-mastered family (the common one: a hub preempts a phone) the
browser's home, search and Surprise freeze at the crawl's high-water mark
while the phone's page-1 cache stays fresh. Verdicts are minted only on
devices, over what a device cached, so with screening on the browser shows
only what some phone already screened, and the gap grows with the index.
The phone's half — an unpaced foreground warm that cut each channel's cache
back to page 1 — is done (below). The hub re-parses the whole
index per request and per 2 MB chunk (`ChannelIndex.loadSource` has no memo;
`HubStoreCacheTest` already records why the config got one).

**Design** — the footprint goes down, not up:

- **Pace the warm; the warm never truncates.** **Done** (89dd1a6): `WarmPace`
  in `:crawl` (4 s between channels, 12 a walk, nothing under 2 h old, 10
  minutes on a pull, a stop at a bot wall or two failures in a row) is the one
  loop the worker's `ContentWarm.run` and the home's `warmPass` / `warmCaches`
  / `warmNew` walk, one walk per device at a time (`ContentWarm.walking`). A
  refresh paints from `source_cache` through `ContentWarm.tileFor` (the
  entry's label and drain rate on the cached tile), resolves only tiles with
  no name or picture, and screens each channel's newest 30 cached rows; a
  walked tile is refreshed for free. `VideoCache.mergePage1` is the only way
  page 1 is written, so the new count survives a warm (`newSinceSeen`).
  `CrawlPacingTest`, `WarmPaceTest` and guard 72 hold it, and the guard's two
  new canary cases fire in both gates. For 50 channels: a cold launch 100
  back-to-back fetches → 24; a launch inside the window → 0; parked on Home
  ~500/h → ~50/h. Deliberately left: a `MainViewModel` test, because there is
  no Robolectric (the guard holds the routing, pure tests the pieces);
  `warmNew` outside the walk lock, so a child's newcomer never waits; and
  per-refresh freshness, which is now bounded instead (up to 2 h plus 5
  minutes per 12 channels while Home is up, for a channel that answers; a
  channel a kid opens is always fetched live). Review fixes (4ce17ed,
  a294c37): a failed unit is stamped like a gone one, so two channels that
  always fail no longer stop every walk; a bare tile is tried at most once per
  `FRESH_MS`; `mergePage1` takes the page and replaces the cache when it is
  the whole list (`UploadsPage.whole`), so a playlist's removals reach the
  device; guard 72 checks `ContentWarm.run` and `warmCaches` each for `pick`
  and `walk`. Left: a pace passed to `pick` or `walk` positionally, which
  guard 72 cannot tell from an ordinary argument without a parser.
  **Follow-up:** build the Videos tab straight from the UC id
  and skip `channelInfo`, which would halve every walk's fetches; it touches
  extractor-sensitive code (Topic channels, non-UC ids, upstream bumps), so it
  belongs in a change of its own.
- **The hub keeps its own index current, inside the budget it already
  spends.** `HubCrawl` runs a `RefreshRun` after the index pass: one
  `uploadsPage` per channel per 24 h, 4 s apart, and a new video clears
  `complete` exactly as `harvestPage1` does. It is paid for by the playlist
  pass, which today re-fetches every playlist of every channel daily (1 + N
  fetches per channel); re-list a channel's playlists only when its page 1
  changed, and re-fetch a playlist only when its `videoCount` moved (the
  listing already carries it). Net: roughly one fetch per channel per day
  from the hub instead of one plus its playlists.
- **Screening the hub's catalogue without the hub calling anyone.** The hub
  exposes `GET /index-unscreened?kid=…&limit=…` to PARENT enrolments: ids in
  the index with no current verdict. The phone's sweep screens one batch (30)
  per sweep through the existing `Screener` and pushes verdicts back through
  `/verdicts` as it already does. Opt-in — "Also screen the hub's catalogue"
  on the AI page — because it spends the parent's API balance. For the
  console-only household (an iPhone parent), where no phone exists to screen:
  `YOSEMITE_KIDS_AI_HOST=<host>` widens guard 7's allow-list by exactly that
  one host at runtime and lets `HubCrawl` run the same batch after a crawl.
  Off by default; guard 7 holds the list to `HUB_HOSTS` plus that single
  environment read.
- **Memoise the index read.** `ChannelIndex.loadSource` cached on
  `(mtime, length)` with the four properties `HubStoreCacheTest` pins;
  `HubKidHome.playlistsFor` builds `rowsById` once per request.
- **The dead cadence constant.** `/kid/home` carries `beatMs`; the page reads
  it; `HubKidServer.BEAT_SECONDS` becomes the live value.

**Proof.** `RefreshRunTest` (a new upload un-completes a source; an unchanged
page costs one fetch; a changed `videoCount` is the only thing that refetches
a playlist); an index-cache test modelled on `HubStoreCacheTest`; guard 7's
canary against the env read.

**Cost.** ~300 lines for what is left; the hub's daily total at YouTube drops
as well.

### 10.6 The child's clock and state, legible on every face

**Why** (the walk, `build/shots/ux-*.png`): the player pill counts the
*sitting* ("15m") and the picker counts the *day* ("45 min left today") with
no unit word, and the browser says "30 minutes left" — three formats, two
clocks, one child; the You tab's schedule card is headed "VIDEOS ARE OFF"
while a video plays in the corner; the one-minute warning is amber and the
break that follows is teal, the app's "go" colour; a page in a break stays
fully lit, ▶ and all; the lock and the alarm are emoji glyphs where every
other icon is from the set; the pinned hero's big orange ▶ opens a *list*;
the channel count reads 48, 46 or 44 depending on whether the pins have
resolved; the Android PiP window autoplays through a channel with no
controls while nobody watches, spends the day's budget invisibly (15 → 1 min
in one walk), and drifts over dialogs; the direction-PIN screen says "Press
the secret buttons on the remote" on a phone, and the parent keypad shows
"▲▼ choose a row".

**Design.**

- **One clock vocabulary.** `KidWords.timeLeft` on every face
  (`remainingShort`/`remainingLabel` in `Theme.kt` go; guard 51 extends to
  `Theme.kt`). The pill names its clock: "15 min this sitting" while a
  sitting runs, "45 min today" otherwise; the picker says "45 min today"; the
  browser says the same words. The browser already knows which clock ends
  first (`stop` on `/kid/home` and every beat, from 10.2) and warns from it;
  naming the pill's clock is this item.
- **A resting page.** `KidState` (Watching / Break until / Out of time /
  Window(label, until) / Paused / Paused open-ended) computed once from
  `blockReason` and drawn by the whole home: cards dim to `--yk-watched-dim`,
  every ▶ is hidden, the banner carries the clock, and warning-to-stop uses
  one colour scale (amber warning → amber stop, never teal). The schedule
  card becomes the schedule: "Videos off 7:30pm–7am", never a present-tense
  claim.
- **Icons from the set.** `KidSurface` icon names gain `lock` and `break`;
  emoji appear only inside `KidWords` sentences.
- **PiP that cannot spend a budget unseen.** At a video's end in
  picture-in-picture the player finishes instead of advancing (autoplay only
  while full-screen); the PiP window carries `RemoteAction`s for pause and
  close; opening Settings, the picker or any dialog finishes a live PiP
  (`PlayerActivity.live`).
- **▶ plays.** The hero's play circle plays the channel's newest video
  (`actions.onPlayNewest`); the art and name open the channel; on TV, OK
  plays and a long OK opens.
- **One count, settled.** "N channels" is the tiles this child can see,
  pinned ones included, computed in one place and shown only once resolution
  has settled; while channels are still resolving the rail shows "N more
  loading…"; the skeleton takes the final shape (rail then feed) and the
  header draws before content lands, so a tap during load cannot hit the
  wrong thing.
- **Words that know the face.** `KidWords.pinPrompt(face)` — "Tap the secret
  arrows" on touch, "Press the secret buttons on the remote" on a TV; the
  parent keypad drops the d-pad hints on a phone; the on-screen OK is not
  drawn as primary when the code submits without it.
- **Dialogs that belong.** The hold menus and "Done with this one?" use the
  app's 12–16 dp radius (the `RectangleShape` was a TV-focus choice; keep it
  on the TV, record the reason in `KidSurface`), show the video's thumbnail,
  and give the common verb primary weight.

**Proof.** Emulator shots against the same seed, side by side with
`ux-07`, `ux-15`, `ux-18`, `ux-25`, `ux-26`, `ux-30`, `ux-31`; `KidWordsTest`
for the sitting/day sentences; the TV walk for first focus.

**Cost.** UI-only, ~500 lines; nothing on the wire.

### 10.7 A stale hub is visible, and its image is gated

The hub is the one peer whose staleness destroys data (`HubStore.edit`
re-serialises and drops unknown fields) and the one whose version nothing
reads. The phone's sweep already receives `/status.hubVersion`: show it on
the hub card with the same "older build than this phone" treatment devices
get, and have the phone refuse to *push* a document whose `rulesVersion`
gate the hub cannot hold. `hub-image.yml` runs on `workflow_run` of
`build.yml` succeeding, so `:latest` cannot publish from a failed gate;
`:<sha>` stays the rollback. The compose file's image name is computed from
the repo owner or documented as the one thing a fork edits; `HUB.md`'s
volume list gains the seven files it is missing and its `/health` sample is
current; `linux/arm64` is added or the "a Pi" sentence goes. Also
`hub/build.gradle.kts`'s header, which still says the hub does not feed the
TVs.

### 10.8 Second copies are the maintainability bill

Every finding of this kind has the same shape — a correct edit to one copy
produces a wrong system — and the fixes are mechanical: a `SyncCadence`
object in `:core` for the four spellings of fifteen minutes (and the two
20-minute URL TTLs); `AtomicWrite` for the eleven hand-rolled temp-and-rename
writes, including both `config.json` copies and `devices.json`; one
`DocumentStore` core under `ConfigStore` and `HubStore` (lock, strip-on-commit,
degraded read, fingerprint before/after); one `RateWindow` for the four
throttles still hand-rolled on the hub (`GuessLock` in `:core` already serves
the per-kid door on both faces and the parent PIN, 10.14); one two-phase code
machine for `HubTokens` and `HubBrowsers`;
`KidCap` read by `:app` instead of three private constants (and `SAVED_MAX`
either applied or deleted); `KidSurface.emptyText` read by `:app`;
`KidSurface.forTv()` wired into what builds the rail; `Pairing.kt` split
along its five responsibilities with `LanServer.handle` as a route table;
`CHANNEL_LAYOUT_PLAYLISTS` retired; a guard for a KDoc detached from its
declaration (10.15 moved the displaced ones; the fifteen comment-on-KDoc
pairs left are file-level notes or same-declaration splits, and the guard
would have to allow them). Guard 62(b)/(d) match non-comment text only.

### 10.9 Every silent state gets a sentence

The diagnostics drain exists (`Diag` ring → `POST /report` → the hub's
Devices page and the phone's "What went wrong" card); what is missing is six
states that today have no words anywhere: *this peer revoked us* (10.3);
*the hub is behind* (10.7); *the crawl has stood aside N ticks for a
watching child*; *hidden: no verdict yet* versus *blocked*, on the parent's
channel page; *needs a home zone*, on the console (today `todayJson` skips
the kid and shows no bar); *a nudge was dropped mid-sweep*. One report line
each, one row each on both Devices pages.

### 10.10 The parent's faces

From the walk: "Pause today" promises less than the control does — "Turn
off watching"; "AI screening · Off" tile and "Content screening · Off" row
are one fact twice; the sync fingerprint is shown as a bare hash — say
"same on every device" when it is and name the odd one out when it is not;
"changed app settings" in Recent changes names nothing — one line per
scalar; rows reorder by chevron pairs — drag handles; "Hide" text links where
a switch would show state; the page titled "How videos are listed" opens on
pins and rows. Console: a desktop layout (list and detail) instead of a
790 px column on a 1280 px canvas; a hub name and mark on the sign-in and
first-run pages; copy and download for the recovery token; the Devices
page's "point it at the QR below" after the control that creates it; two
"Ada's browser" rows named by first seen; "Counts as 1x" says what it counts;
the console can set an open-ended pause for a kid and for everyone as the
phone can.

### 10.11 The browser face, brought level

The one face Apple devices get, and the weakest in the walk: emoji tab
glyphs where phone and TV use the icon set (ship the same icon names as SVG
sprites from `KidSurface.icon`); a saturated full-strength colour band where
the TV tints gently (use `kidTinted`'s blend); a 96 px picker tile; a tablet
grid that leaves two thirds of the width empty; the You-tab chip strip the
phone removed as noise; search as a full-width field on the home where the
phone has a page; a channel tile with no art drawn as an empty rectangle; a
radial gradient that renders as a dark blob at 1024 px. Plus the favourites
that never travel (move `/watchstate` off `DEVICE_ONLY`, as `KidSurface`
already prescribes).

### 10.12 The television

First focus lands on the rail's Home, not the page's Newest — a child who
presses OK on arrival leaves the page; rows scroll so the row above is cut
through its art (snap); focused titles marquee (fade instead — a child cannot
pause a marquee); the focused Surprise tile clips its label; "See all" ends
inside the 5 % overscan band (the 33 dp rule is written and unhonoured); a
black stage with a spinner for twelve seconds (draw the poster and title
under it, on the phone too).

### 10.13 Backup that covers what it says

`backup_rules.xml` includes ten paths and claims to cover "the precious,
hand-curated state"; it misses every sibling's suffixed stores and the
watch-later and channels lists for everyone. A `DeviceStores` registry in
`:app` naming every prefs file and path with its three decisions (backed up?
suffixed? travels?) gives guard 9 something to check completeness against;
the `<device-transfer>` block joins the comparison. Decide `pairing.xml`
(convenience versus two phones on one identity) and write the decision where
the AI key's is written three times. On the hub, either `GET /api/backup`
grows `kid-lists`, `kid-history.json` and `kid-searches.json`, or `HUB.md`
says plainly that a browser's state has no backup.

### 10.14 Small, sharp, profile and hub

**Done** (907961d). `ProfileNamespace` never raced: its lock has been per
class since before 1.1, so that claim was stale and nothing changed. The rest
was real. `GuessLock` in `:core` is now the one lock every guessable
credential counts with: the hub's `/kid/claim` per kid, in memory
(`HubKidLock` is gone); the device picker per kid, the direction PIN and the
typed password counted together and kept in `guess_lock` prefs across a
restart; and the parent PIN on its own instance, capped at five minutes and
cleared by a biometric unlock. The picker's PBKDF2 runs off the main thread,
the PIN compares through `directionPinMatches`, and both faces tell a child
the wait in `KidWords.tooManyTries`. Guard 83 holds every verify inside an
`attempt` and the picker off `==`. A restore over an unreadable `config.json`
answers 200: it is stamped against the newest readable version in the ring
(up to one burst of edits older than what the hub last held) or, with none,
against itself so nothing is minted; it keeps the bytes as
`config.json.unreadable` and says `repaired`, and the console explains what
that cannot roll back. The test that seemed to cover it now restores a real
backup. `HubStore.merge` and `commit` take the caller's clock, with a
coalesce test, and `/health` and `/api/state` read a stamp-keyed `configOk`
without the store lock.

Review fixes (98f2c33, 4bfe304, a294c37, 85bc9d9). The hub keys `GuessLock`
only by a kid with a password and puts every other name under one shared
key: keyed by whatever name arrived, sixty-four invented names made `trim`
evict a real kid's first miss in the call that recorded it, so that door
never closed. `attempt` counts a try before it checks it, so tries arriving
together share the five, and the miss that closes a door answers the hub's
429, as the picker does on the same miss. A device's push over an
unreadable `config.json` keeps the bytes as `config.json.unreadable` too;
the banner and the docs say a restore there can let a raised limit or a
lifted block come back, and that with no readable version it is written as
the backup itself. Guard 83 has a floor: each door's call must still be
found, so a rename cannot take one out of its sight.

Deliberately left: `GET /api/backup` on a degraded hub still answers 500,
because it parses the damaged bytes, and what a backup should carry is
10.13's ground; the picker and PIN-gate wiring has no JVM test, since `:app`
has no Robolectric (`GuessLockTest` holds the arithmetic, guard 83 the
wiring); an escalation is forgotten only on a right answer, never by
time, as the hub's always was; and a restore over an unreadable file still
mints only where the backup differs from the stand-in, because minting the
rest would claim to come after edits this hub never saw (the console says
what that lets come back).

### 10.15 Text that now says the wrong thing

**Done** (96ada27). Every text this item named now matches the code, and the
list was short. `ARCHITECTURE.md`'s data-on-disk table is the device's whole
inventory (`usage{sfx}` apart from `channel_usage{sfx}`, `guess_lock`, the
one-key `l_json` mirror) with the backup set under it. `HUB.md` has the
thirteen volume entries, `configOk` on `/health`, the routes that really are
open, and the crawl's fixed delay. `LAN-API.md` has three open device routes,
the real `/status` and `POST /config` shapes, `/login` and `/logout` on
`X-Session`, four security headers, and no second listener. `DEV.md`'s
outbound table and `SETUP.md`'s walkthrough (no Save button) are current.
The pre-daily-cap budget formula and the pre-single-port wording were in
more KDocs than the two named, and every displaced KDoc the stacked-KDoc
scan found sits on its own declaration now, or is gone with the call it
described. Guard 62's clauses are lettered (e) to (g) in file order. Two
code edits change no behaviour: a dead import, and Theme.kt's unreachable
light arm.

Deliberately left: a guard for a KDoc stacked on another comment, because
the fifteen pairs left are legitimate file-level notes and same-declaration
splits that would need rewriting first, which is 10.16's gate work; `Updater`'s `last_check_at`
write that nothing reads, which is code rather than text; and the accurate
split KDocs in `ConfigJson` and `ConfigMerge`, left alone because moving
them is churn in sync-skill files.

### 10.16 The gate's reach

Forty-seven guards have no canary case: raise guard 65's floor from 56 to 1
over a few sessions (five minutes a case on Windows, seconds on CI).
The two declaration holes the map found are closed (4ff979f): `honouredBy`
is required, and guard 62(b)/(d) read only code.

### 10.17 Apple

No native app. An iPad child uses the kid page as a PWA with Guided Access;
the television is AirPlay; an Apple parent uses the console. 10.11 is the
Apple strategy. A native client would be a thin shell over the kid routes and
`/kid/media`, TestFlight-only (App Review would not pass a YouTube
front-end), a Mac and a yearly account to keep it alive — not worth it while
the PWA can be made good.

## Anchors

Each row names code an item above depends on. **`scripts/check.*` fails if one
stops resolving** — because that is the signal an item was quietly finished, which
is exactly how this document went stale twice before it existed. When a guard
fires: confirm the work is done, then delete the item and its row.

| Item | Anchor | Kind |
| --- | --- | --- |
| §2C key in backup | `app/src/main/res/xml/backup_rules.xml` | path |
| §3 hub pages not derived | `HubPage("kids"` | code |
| §4 stats on hub | `outstandingOnHub` | code |
| §4 guard 7 | `hub/src/main/kotlin/io/yosemitekids/hub/HubNudge.kt` | path |
| §2K provisional TV dp | `fun tvUnits(` | code |
| §9B CSP on the kid origin | `securityHeaders(ex)` | code |
| §9B home-load honesty | `function loadHome()` | code |
| §9A extractor canary reaches the owner | `.github/workflows/extractor-smoke.yml` | path |
| §9F TV service on a real TV | `class LanService` | code |
| §10.3 the unmaking half | `suspend fun clearHub(` | code |
| §10.5 the hub keeps its index fresh | `suspend fun harvestPage1(` | code |
| §10.6 one clock vocabulary | `fun remainingShort(` | code |
