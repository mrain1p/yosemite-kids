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

- **RSS podcasts as a content source** (upstream `0056f77`, v0.10.0, logged
  2026-10-25). Deferred, not declined. Upstream's podcasts sit outside screen
  time by design (no gate, no drain, no group cap, plays with the screen off),
  which is the one property this fork's §10.1 and §10.2 work exists to make
  impossible by accident. Before any port the owner decides: does listening
  count against the day, and which faces carry a feed (phone, television, hub
  console, browser). Then the shape is a `podcasts` array in the config with
  a `:core` model, a hub route so a browser can list episodes, and the
  fork's own grid and tiles — none of upstream's three screens survive the
  rewrite of `YosemiteScreen`, `Tiles`, `VideoGrid` and `HomeScreens`. The
  content-group fix `ebb020f` rides with the v0.9.0 groups port, not here.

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
66 keeps them there). Guards 1–55 got their cases in 10.16, and the
meta-check now demands one from every guard.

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
- ~~**Canary cases for guards 1–55**, in batches across rounds, so the
  meta-check can one day demand them.~~ Done in one round: §10.16.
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
  eleven atomic-write implementations in three variants ✅ (all on
  `AtomicWrite` since 10.8, guard 107);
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
browser's, one sitting per kid across all their browsers, in memory (it was
one per session until the Round B review: a child who knew their password
could sign in again out of a break). So a tablet now takes sittings and
breaks, honours "skip the next break" (once on the web) and a skipped
bedtime, and lets a grant waive every window for its minutes, from the tap
(`Grants.passUntil`, which skips a tap dated ahead of the hub's clock); a
window marked Allow listening blocks a browser outright, as it blocks a
television. A child reads one sentence on every face,
`KidWords.refusal(reason, windowLabel, reopensAt)`, with times in one
spelling (`KidWords.clock`; the hub reads 12 or 24 hours from
`Accept-Language`). `/kid/home` carries `windows`, `block` and `stop`, and
every beat `block` and `stop`; the page draws the banner and the blocked
times, pauses on `block` and warns once from `stop` (`KidSurface`
"time-block"). A device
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
browser's countdown stayed the day; naming the pill's clock was 10.6, which
did it on every face.
`SessionGuard` still has no JVM harness: guard 84 holds its shape and
`ScreenTimeTest` the sequences that needed an emulator. The console still
dates a grant by the parent's browser, so a parent in a zone other than
home's can grant a day no screen counts; the hub could date one by
`homeZone`.

### 10.3 Credentials get an unmaking half, and "revoked" gets a word — done except a phone's identity doubling as its TV credential

**Done** (0ad4e74..e0ae1fd; HOW-IT-WORKS §2.3 is the whole account). Every
credential has its unmaking half and a caller (guard 90). A device takes
itself off the hub with `POST /unenrol`, authenticated by the token it gives
up (`HubTokens.revokeSelf`; not `/leave`, because the JDK server matches
contexts by prefix and `/leave-hub` must stay a `DEVICE_ONLY` 404), and
`LanClient.leave` says the word each peer understands, answering a
`LeaveAnswer`. Disconnect asks "Stop using it everywhere" or "Just this
phone", tells each managed device first (a TV told `/leave-hub` unenrols
itself with its own token), owes the ones that were off (`hub_leave_owed`,
settled by the sweep) and says "told 2 of 3". An unpair answered `409 last
admin` keeps the TV and says the way out. A refusal is
`StatusAnswer.Refused` → `DeviceSync.Revoked`, with one /24 sweep and one
Diag line per episode; a revoked hub row, or a phone the hub filed as a kid's
device, rejoins in place; a device whose hub refused it says `hub: false`.
Pending requests show on the Devices header, the row and the root, and This
phone lists what it holds, in amber where it is a TV's only manager. The
first-admin bootstrap is `LanServer.pairVerdict`, pure and pinned (guard 89),
and the TV's ungated settings screen is a recorded decision (HOW-IT-WORKS
§2.1). The console approves nothing, lists codes read-only, shows each
enrolment's kind and an hourly last-seen, and says a pinned recovery token
rather than minting one that could never sign in. Diagnostics name the
payload, the device and the code (55a84a2; guard 82 fails a log literal with
a doubled space or a space against an argument's quote).

Deliberately left: co-parent phones stay on the hub until they disconnect,
because "everywhere" means this phone's devices and removing another parent
is the console's Remove, behind a session; an older hub (`/unenrol` 405,
`NO_ROUTE`) or television leaves a row behind, which the phone names and the
console shows going quiet (forward-only); a phone lost before a second was
approved still strands a sole-admin TV, warned of in amber, because a TV-side
"forget all phones" would hand the slot to whoever holds the remote; the
emulator run of "everywhere", because a hub plus enrolment is too heavy for
an unattended run (`HubIntegrationTest` leaves and rejoins against a real
hub, and every dialog sentence is a pure function with a test); an `:app`
test of the refusal Diag text, because `Diag`'s ring has no prefs under JVM
tests and lifting the text out would take it from guard 82's reach.

**Round C review** (085de7e, 675b761). The hub-leave debt survives adding a
hub, and "Connect my TVs" tells an owed device to leave first and settles it
before handing it a hub (`HubEnrolment.hubAfterDebt`): adding any hub used to
wipe it, and a TV that was off when the family moved hubs kept the old one
and was skipped as already done. The sweep's id backfill ends a refusal
episode under the entry's new key. Guard 88(d) reads a bare `token`, and
guard 89's bash half fails as blind when its slice has no end, as the
PowerShell half did.

- **Typed identities.** **Done** (c42f052..0263a34): `PairingToken`,
  `EnrolmentToken` and `HubSelfToken` in `:core` `Identities.kt`, taken by
  type at `Whitelist.deviceProfiles`/`devicePaused`/`limitsFor`,
  `HubTokens.Device`/`noteSeen`, the hub's one read of each identity header
  (`HubServer.enrolmentOf`/`announcedId`), `HubWeb.assignDevice`/`pauseDevice`
  (`withoutMisfiled` is the only meeting of the two kinds, and it can only
  remove), `PairingStore.deviceToken()` and `MasterElection.decide`/
  `MasterToken.heldBy`. The same bytes on the wire: `toString` is the value,
  and `IdentityWireTest` pins the fingerprint, the JSON keys and the unit
  names as they were on the String-keyed tree. A malformed `X-Device-Id` is
  now no identity, so it cannot take the first-writer slot, and `/api/state`
  withholds `devicePaused`. Guard 88 keeps the seams typed. Deliberately left
  as `String`: `masterDeviceToken`, `PairedDevice.token` and
  `LanClient.DeviceStatus.deviceToken`, because each holds two kinds on the
  wire and typing a union as one kind would be a lie; the ledger's cell ids,
  because the hub writes `web:` cells beside device cells; and the TV's
  `approved`/`pending` maps, TV-local with no history of mix-ups. Also left:
  the hub does not tie a `/usage` writer to its enrolment's recorded
  `deviceId`, so an enrolled device can write cells under any well-formed id;
  requiring `announcedId == device.deviceId` is a follow-up.

**Still open:**

- **A phone's identity is also its television credential** (found while
  typing; sketch). The pairing token a phone sends to `/pair-request` is what
  it then presents as `X-Token` (`LanServer`:
  `!pairingStore.isApproved(reqToken)`), yet the same string is
  `config.master` on every TV and every hub enrolment, a `deviceProfiles` key
  when a phone is dedicated, a ledger cell id in the hub's `GET /usage`, and
  `X-Device-Id` to the hub. Any TV, enrolled device or backup therefore holds
  a credential for the TVs that approved that phone. Shape: the TV mints a
  per-phone credential at `/pair-request` and returns it with `approved`; a
  phone that receives one presents it, and an older phone keeps presenting
  its pairing token, which the TV keeps accepting for entries approved before
  the change (forward-only).

### 10.4 What one child sees has one owner

**Done** (6d4fd06..d204efd). Each decision about what one child sees now
has one owner in `:core` or `:crawl` that every face calls. `KidFilter` is
the one row rule (guard 46; 6d4fd06), and the one-predicate leaks went
with it: hearts, the browser's home rail and search, affinity, the offline
shelf and a channel's own playlist (9313d3f). `KidRefs` resolves a deleted
kid to Reserved, never everyone, in every stamped write and every merge
(guard 85; 74215a3). The stamper keeps a channel the editor left alone,
and its kid list when only the rest changed (647ebe5). `HomeRows.rowSource`
is the fail-closed join for a parent-added row (guard 70(d); 2baa0b3).
`SourceDoor` is the one door a channel comes in by, and it asks who the
channel is for first (guard 86; 91047e0). `honouredBy` is required on every
control, and the browser obeys "More like what you watch", the phone
quality ceiling and autoplay (4ff979f..a7db27b). `VideoRulings` decides a
ruling on one video on both faces, behind the phone's dialog (which now
opens on what is in force) and the hub's `POST /api/rule` (guard 87;
a3f204a). `FirstKid` decides a first run and a new kid's rules on both
faces (d204efd). A new install gets "Add your first kid" instead of an
invented "Kid", which is kept only for a kid-less config that holds
rules. The first kid takes the house rules, and a later kid starts with
the first kid's ("Same rules as", ticked), including a kid added from the
console. The Round B review closed four gaps in these: the stamper judges
"left alone" against the form before the deleted-kid scrub, so deleting a
kid no longer sends the form's stale kid list over a co-parent's narrower
one; the console's ruling chip sends the state it will show, not a flip;
the browser's autoplay never draws from a parent's playlist, as the
phone's does not; and a new kid takes no skipped window.

Deliberately left, each with its reason in the commit that left it:
- **The `src.kids|<id>` split.** An older merge drops a namespace it has
  no loop for, and a stale witness could revert a later restriction.
  Closing it needs a witness namespace and a `syncHash` exception. Kids,
  cards and rows keep the stale-copy shape the stamper fixed for channels.
- **A playlist row's channel is not recorded.** A new field is one an
  older peer drops, so the renderers decide it, and a device that has
  never opened that channel draws the row after its first visit.
- **A kid added after a split ruling is not blocked.** The format cannot
  say "everyone but", and both faces say so. The ruling keys stay
  patchable for a cached console shell.
- **The rest:**
  - The cast handler stays blocks-only.
  - Surprise stays a per-face mix.
  - The last "Who is this for?" answer is not written to disk.
  - An admin phone older than 74215a3 still widens a reserved channel.
  - The console still lets a parent untick the last kid.
  - The browser's Up next plays after any video.
  - Skip sponsors waits on guard 7.

**Found doing it, not done.** `DeepCheck.notesByChannelName`,
`openChannelByName` and `castTo`'s rate join by tile name, which a label
renames, so a labelled channel's note never reaches the phone's screener.
Fixing that re-mints verdicts: AI cost, no YouTube cost. A playlist opened
from a channel's all-playlists page gets no parent (`openPlaylist` reads
only `Screen.ChannelVideos`), so it drains at the default rate and Back
goes home.

### 10.5 Every face stays fresh, and the app gets quieter at YouTube

**Why.** With screening on, the browser shows an indexed video only once a
verdict clears it, and verdicts are minted only on devices. The phone's half
of keeping every face fresh (an unpaced foreground warm that cut each
channel's cache back to page 1), the hub's (an index that froze at the
crawl's high-water mark) and screening the hub's catalogue from a parent's
phone are done (below), and so is an allow-list that checks every redirect
hop. What is left is the household with no Android phone, whose catalogue
nothing screens, and that waits for the owner's decision (below).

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
- **The hub keeps its own index current, inside the budget it already spent.**
  **Done** (efc1dc5, 55d914a, a57ef32, 3e7d197): `RefreshRun` in `:crawl` asks
  for page 1 of up to four finished sources a tick, 4 s apart through
  `WarmPace.walk`: a channel daily, one whose listing holds no playlist every
  other day, a playlist source weekly, a failure after 6 h. A page merges on
  top as `harvestPage1` merges and `complete` clears only for a gap (a full
  page sharing nothing with the index); a finished channel YouTube deletes is
  now marked gone, and a refresh that meets a wall backs the hub off. The
  playlist pass pays: the four come out of its twelve, the refresh's channels
  go first while their info is warm, a listing is re-taken at a weekly floor
  or on a page-1 move the refresh just saw when it holds three or more
  playlists, and a playlist is re-read only when its count moved or after a
  month. `CrawlPacingTest` models one finished channel's day and holds that
  none costs more than before, with none to twenty playlists, uploading never,
  three days in ten or daily; with every channel finished and three in ten
  uploading, 20 channels of ten playlists go from ~240 requests a day to ~64,
  50 from ~600 to ~161, and with three playlists ~100 to ~60 and ~250 to ~149.
  The residual: a playlist a parent added directly costs one request a week
  where nothing asked about it before. Guard 72 holds `HubCrawl` to running
  the refresh and the production hub to wiring it (two canary cases).
  `ChannelIndex.loadSource` keeps each parse on (mtime, length) on the hub
  (`IndexReadCacheTest`); `HubKidHome` joins playlists over one row map per
  request; `/kid/home` carries `beatMs` and the page times its beat with it
  (guard 61(d)); the crawl's stand-aside for a watching child is counted on
  the console's Search index card and bounded (eight ticks, then one 12-page
  index-only turn). Deliberately left: a channel with one or two playlists
  sees a playlist's new video at the weekly floor, not the next day, because a
  re-take on every move costs more than the daily re-read it replaced; a
  channel with no playlists gains its uploads every other day, for the same
  reason; a gap re-walks that channel's back catalogue inside the index pass's
  budget, and the hole's videos land after the old rows; and the figures are a
  model (one playlist moved per upload, counts known), to be checked against a
  day of the hub's `refresh:` and `playlists:` log lines.
- **Screening the hub's catalogue.** **Done for a parent's phone** (b3edb51,
  2a848b2, 6f7f263): `GET /index-unscreened?limit=0..30` hands a PARENT
  enrolment the index rows no current verdict covers (`CatalogueQueue`, on
  `KidFilter.awaits`), each leased ten minutes, a row unanswered three times
  in a day set aside for a day. A phone whose parent turned on "Also screen
  the hub's catalogue" (a pref on that phone, never config) takes one batch of
  30 a quarter hour at most, after the sweep releases its claim, judges it
  through its `Screener` and posts it back through `/verdicts` marked `cq`,
  keeping only the held and blocked. The hub adopts an answer to its own lease
  over a verdict a note edit made stale (`HubCatalogue.answers`), so a note
  edit re-screens once; notes are one per uploader on both faces
  (`KidFilter.familyNotes`); the hub keeps 24,000 verdicts, stops offering at
  20,000 and hands devices none of the catalogue's. The console's card and the
  AI page say how many wait, which phone screens and what it cost, in one set
  of words (`CatalogueWords`). Guard 91, two canary cases. **Open, and the
  owner's decision:** the hub screening its own catalogue, for a household
  with no parent Android phone (C4c.2, designed and not built). The design:
  one host named by whoever runs the container, `YOSEMITE_KIDS_AI_HOST`, read
  once in `Main` and never a field of the synced document, so a phone or the
  console that edits `ai.baseUrl` cannot send the key elsewhere; the
  allow-list admits that host only for requests `AiScreener` tags, and
  `HubScreen` calls it only while the family's AI connection points at
  exactly that host; one batch of 30 a quarter hour on its own scheduler, a
  pause on the console, the spend shown, and phones standing aside while it
  screens; guard 7 gains clauses (e) and (f) holding the hub to that one read
  and that one host. It is the one change that widens the hub's outbound
  boundary, and it helps only a household whose televisions arm the hub with
  no Android phone to screen, so it waits for an explicit yes; the anchor
  below marks it. Also left: with nobody screening, a channel-note edit still
  darkens that channel on the browser until the next rules bump; a phone's
  whole-store verdict push passes the 1 MB request cap at about 3,500 entries
  and is refused silently (its own unit); leases are in memory, so a restart
  costs at most one duplicate call.
- **Every hop on the allow-list.** **Done** (2b02320): `HostAllowList` is a
  network interceptor as well as the first application one, so a redirect to
  a bare address is refused before any byte of its request, and
  `ResilientDns` refuses a name off the list before the lookup. A refusal
  (`Http.Refused`) is never retried, and one met under the extractor reads as
  a bot wall, so YouTube's captcha redirect costs no more requests than when
  it was followed to a 429. Guard 7(g), canary 7b in both gates;
  `HttpHostAllowListTest` on a loopback server; `HubAllowListLiveTest`
  (LIVE-YOUTUBE) arms `HUB_HOSTS` as `Main` does and takes a channel's
  uploads, its playlists, a playlist page and one poster through
  `/kid/thumb`, in the extractor canary, so a redirect off the list shows
  there rather than as hub crawl failures. Deliberately left: a redirect to
  an address still opens a connection (and an https handshake) before it is
  refused, because nothing precedes the connection for an address; a refused
  poster is `/kid/thumb`'s generic 500, with the reason in the hub's log.

**Proof.** The phone's batch round trip is done
(`HubIntegrationTest.aParentsPhoneClearsTheCatalogueRowsItScreened`,
`CatalogueSweepTest`, `HubCatalogueTest`, canary 91); the every-hop list by
canary 7b and `HttpHostAllowListTest`, and against real YouTube by
`HubAllowListLiveTest`; guard 7's canary against the env read comes with the
hub's own screener.

**Cost.** The phone's half was about 2,400 lines of Kotlin, a thousand of
them tests, and asks YouTube for nothing; the every-hop allow-list was about
400, most of them tests, and asks YouTube for nothing outside the canary; the
hub's own screener would be about 720 more.

**Round C review** (771a6ee, 59168fa, 675b761). A bot wall the refresh meets
after a page arrived backs the hub off and skips the playlist pass
(`RefreshRun.Outcome.wall`), where only a wall on the first source did. A
phone answers a leased row it already holds a current verdict for from its
own store (`CatalogueQueue.heldAnswer`), so a title-only ALLOW never lands
over its own pre-play BLOCK, and drops any catalogue verdict it pulls
(`importJson(dropCatalogue)`), so a hub rolled back behind catalogue
screening cannot trim its feed verdicts away. The phone keys channel notes
by `KidFilter.familyNotes` over its own rows instead of a tile's label.
Guard 72 wants the extractor itself in `HubCrawl.real()`.

### 10.6 The child's clock and state, legible on every face — done

**Done** (53f46c1..8193d9b; HOW-IT-WORKS §6c, §7, §8). *One clock
vocabulary*: `KidWords.timeLeft` names its clock ("15 min this sitting",
"20 min till bedtime"), minutes never hours, `bindingRemaining` in `:core`
picks the clock on every face, and the browser draws the hub's `pill` as the
phone's chip (guard 51(c)). *A resting page*: `KidState.of` on the device and
the hub (guard 96), a neutral banner with the state's icon from the new
`IconSet` (lock, break, moon, star, play; the browser's `--yk-icon-*`
masks), videos dimmed and every ▶ hidden, the page waking when the rule
lifts; the You card is the schedule, "Videos off". The stop is that neutral
card, not amber as the design had it, because amber is an approach the child
can still act inside and a refusal is over. *The corner window* asks
`PlayerPip` at a video's end, carries pause and close, and ends as settings,
the picker or the profile hub opens (guard 97); every kid dialog is a
`KidDialog`, rounded on a phone, square on the TV, the poster above the title
and Favorites first. *▶ plays*: `KidHome.newestToPlay` on every face. *One
count, settled*: `KidHome.standing`/`tally`, "N more loading…" until it
settles, and the home's own skeleton as its first frame. *Words that know the
face*: `KidWords.pinPrompt`, the direction pad's five keys alike, the moon
labelled "Last one". *The player's first second*: the video's poster under
the spinner until its first frame (`LoadingPoster` on the phone and the TV,
for each video of a lineup too; the `<video>`'s poster in the browser).

Deliberately left: a hold menu does not end the corner window, so a child
keeps watching small while choosing; a playlist in the corner stops at each
video like channel autoplay, since only the child's own Up next steps on;
the skeleton keeps a hero's place only once the config says a pin exists.
The loading poster is only one a face already holds (the image cache, the
posters the page asked for), so a pinned card's play circle, whose card
showed the channel's banner, can open on the plain stage rather than send
anything to YouTube's image host. The parent keypad's "▲▼ choose a row" on
a phone moved to 10.10, whose rewrite of that pad owns it: the pad is never
drawn on a television, so keeping its hint and cursor for the television
alone would have removed them everywhere.

### 10.7 A stale hub is visible, and its image is gated — done

**Done** (ce3da64..e507b6c; HOW-IT-WORKS §11). Both faces judge the hub's
build by name through `BuildSkew` in `:core`: the phone's hub row and card
say *older than this phone*, with a banner and Push naming the cause, and the
console warns when a newer device has called (`X-Device-Build`,
`hub.behind`). `hub-image.yml` waits for a green Build on a push to main,
builds the tested commit once for amd64 and arm64, skips unchanged inputs and
moves `:latest` only to a green tip (guards 92, 93); the compose image is
`YOSEMITE_KIDS_IMAGE`, and `mem_limit` is labelled an estimate. A5 had
already fixed `HUB.md`'s volume list and `/health` sample and the gradle
header.

Deliberately left: no refusal to push to an older hub. The drop is
`HubStore.edit`'s, a push is merged as JSON and drops nothing, and the
"`rulesVersion` gate" does not exist, so refusing would only stall every
device that sweeps the hub; the cure is §10.18. The workflow's first run is
the push that lands it, and `mem_limit` waits for a measured crawl.

**Round C review** (1921f28). HOW-IT-WORKS §5's trigger table still said the
image builds on any push under a path filter and publishes ungated; it now
says what the workflow does.

### 10.8 Second copies are the maintainability bill — done except the playlist caps per face

Every finding of this kind has the same shape — a correct edit to one copy
produces a wrong system — and the fixes are mechanical: a `SyncCadence`
object in `:core` for the four spellings of fifteen minutes (and the two
20-minute URL TTLs) — **done** (e7a1590:
`SyncCadence.BACKSTOP_MS` and `IN_APP_MS`, read by both device workers, the
hub's crawl and master tick and the in-app sweep; `HubStream` reads
`PlaybackCache`'s lifetime and cap, and a pull's window is the extractor
memo's own constant, a third pair the map had missed; guard 106;
deliberately left, `HubCrawl.PERIOD_MS` and `HubMaster.TICK_MS` stay as
named aliases of it, because the hub's backoff starts from one and its
tests read it); `AtomicWrite` for the eleven hand-rolled temp-and-rename
writes, including both `config.json` copies and `devices.json` — **done**
(34eb4ba and the commit carrying this note: twelve, not eleven, and a finished download
and the index's quarantine, all through `writeAtomically` or `moveOver`; then
the thirteen plain `writeText` writers, so nothing but the hub's write probe
writes a document whole any other way (thumbnails, subtitles and the update
APK stream to their own names, and a torn one is a broken picture, never an
empty document);
`devices.json` and `browsers.json` keep bytes they cannot parse as
`<name>.unreadable`, so a hand edit with a stray comma is no longer
overwritten by the boot's admin token; guard 107; deliberately left, the
ledgers, the screening cache, the kid's history and searches and the key
file do not keep damaged bytes yet, which is one argument each); one
`DocumentStore` core under `ConfigStore` and `HubStore` (lock, strip-on-commit,
degraded read, fingerprint before/after) — **done** (871ce1c, and the
commit carrying this note for one meaning of "changed": a device now calls
a merge news by the hub's rule, so a re-push that moves only `updatedAt`
is written and redraws nothing; named `ConfigFile`, in `:crawl` because
it touches the disk; it holds the store's lock, one raw read in which a blank file is absent, the
one strip-and-write, which now keeps damaged bytes as
`config.json.unreadable` on both faces, the merge's one not-a-config rule
and `moved`, and `updatedAt`; the hub's ring and cache clearing hang on the
write's hook; guard 108 replaced the unnumbered writer count, whose
PowerShell half matched nothing; deliberately left, the degraded read stays
each face's own, because a TV playing on its last good copy and a console
refusing a save with a 503 is the design, not drift); one `RateWindow` for the four
throttles still hand-rolled on the hub (`GuessLock` in `:core` already serves
the per-kid door on both faces and the parent PIN, 10.14) — **done** (the
commit carrying this note: six, not four — `HubRate` (deleted) at `/enrol`,
the kid's claim and posters per browser, `HubSessions`' escalating copy, and
the device's two per-address maps for `/pair-request` and `/sync-now`, which
had no test and now have `LanThrottleTest`; `RateWindow` in `:core`, no
clock, escalation and per-caller keys as options, and the poster table no
longer clears itself from inside `computeIfAbsent`; guard 109; deliberately
left, a flood of more than 256 invented LAN addresses still resets every
caller's gap, as the maps did, because per-address counting on a LAN is a
courtesy and the origin check is the defence); one two-phase code
machine for `HubTokens` and `HubBrowsers` — **done** (the commit carrying
this note: `CodeBook` in the hub mints, sweeps, caps and redeems once over
the store's own document, burning a try on every live code on a miss, and
owns the alphabet guard 57 pins; each store keeps its pending row shape, its
constants and its refusal words, and a claim still stores the device and app
words beside the browser row; guard 110; deliberately left,
`HubTokens.Refusal.EXPIRED` is still never produced and still declared,
because the enum name is wire vocabulary). The first half of this item —
`SyncCadence`, `AtomicWrite`, `ConfigFile`, `RateWindow`, `CodeBook`, guards
106-110 — is done, and so is the second half, guards 111 and 112, which
landed beside it and was merged in the commit carrying this sentence:
`KidCap` read by `:app` instead of three private constants (and `SAVED_MAX`
either applied or deleted); `KidSurface.emptyText` read by `:app`;
`KidSurface.forTv()` wired into what builds the rail — **done** (93275ed and
the commit carrying this note: `:app` reads `ROW_PREVIEW`, `HISTORY_MAX` and
`YOU_PAGE_MAX`; `SAVED_MAX` is applied, as the `SavedListStore.MAX_ROWS` it
always was, and a new `QUEUE_MAX` is `QueueStore.MAX_ITEMS`; every phone and
TV empty screen says `emptyLineFor(screen)` over an exhaustive `surfaceOf`,
and the browser's search note reads `empty{headline,hint}`; the rail draws
`tvRailStops()`, the tabs and top-bar titles read surface titles; the
uncalled `SettingsSurface.controlsFor` is gone; guard 111 fails a cap kept
twice or unread, a retyped empty sentence, an uncalled manifest helper and an
unknown surface id; deliberately left, the playlist caps differ per face —
the phone's channel-page rows carry 60 (`PLAYLIST_ROW_VIDEOS`) and its strip
30, the hub's rows 12, and the latest-upload `take(10)` is typed in place —
because choosing one length changes the phone's channel page and its row
counts, a product call; and typed surface titles remain in `ChannelShelves`,
`HomeScreens`, `HomeShelves`, `PlaylistShelves` and the browser's tab labels,
which other units are rewriting); `Pairing.kt` split
along its seams with `LanServer.handle` as a route table — **done** (4f800a6
and the commit carrying this note: seven files, moved byte for byte;
`LanServer.Route` lists every route and whether it answers before the token,
LanRouteTest pins the three open ones and guard 105 the shape; deliberately
left, the arms stay one exhaustive `when` in `serve()` rather than a function
per route, which would re-indent every body and change nothing about the
gate);
`CHANNEL_LAYOUT_PLAYLISTS` retired; a guard for a KDoc detached from its
declaration — **done** (db8a7e7, ff7eb02 and the commit carrying this note:
`CHANNEL_LAYOUTS` is newest and popular, so an old "playlists" config reads
as newest through the fallback `fromJson` already had, and the format is
unchanged; the 29 detached KDocs were merged, moved onto what they describe,
deleted where it had gone, or written as `/* */` headers, and guard 112
fails one stacked on another, before a closing brace, or at the end of a
file; the browser's finished card says WATCHED beside its channel line as
the app's does, guard 63(e) holds every stylesheet role to being drawn or
named in `APP_ONLY_ROLES` with its reason, and 63(f) to one finished dim;
deliberately left, a config still holding "playlists" fingerprints as
`;CL:playlists` on an older build and as no layout on this one, which in a
mixed fleet costs one LAN fetch and a no-op merge per sweep until any
settings edit rewrites it, and no YouTube request).

### 10.9 Every silent state gets a sentence — done

**Done** (e2f2402..c86cfd6 and the commit carrying this note). *Revoked*:
10.3's row on the phone's Devices page; on the console, one Device-log line per refusal
episode, drained from the phone's sweep. *Hub behind*: 10.7. *Crawl stood aside*: the
console's Search index card, and now the phone's hub row through `/status`
`crawlWaits`. *Waiting versus held versus blocked*: each channel page on both
faces (`KidFilter.tally`, `GET /api/channel-screening`). *Needs a home zone*:
a banner on every console page and on the kid's day bar, naming the kids,
and the zone is a control on both faces (guard 94). *A nudge mid-sweep*: no
longer dropped, so nothing to say; it is owed one config-only pass
(`SweepGate`, guard 95).

Deliberately left: no Diag.wOnce, since the sweep already writes one line
per refusal episode. No hub log line for a play refused for want of a zone,
which would print once per press while the console now says it
continuously. The settings blob stays one stamp unit, so a phone form
holding a stale zone still writes it back with an unrelated toggle; a
per-scalar stamper is sync-core work and would reverse
`ConfigStampTest.anUntouchedSettingsToggleKeepsWhatDiskHolds`. A westward
zone change holds a device's day once, because `FamilyDay.rollover` only
moves forward.

**Round C review** (f09b006, 4084a45, 675b761). The stood-aside sentence is
one, in `:crawl` (`CrawlWords`), rendered by HubWeb and called by the phone;
a phone set by UTC offset names no zone unasked (`FamilyDay.isPlace`, the
picker's rule too); guard 94 matches HubWeb's quoted wire keys. Left: the
hub's patch check and the console's zone list still take any zone the box
can read, because a parent picks those; only the unasked fill is ruled.

### 10.10 The parent's faces — done

**Done** (f1ec833, 1832c22, 3073aad, a9c425f, 8c973c7, fdf7d6a, fc96611,
cb4fc5b, 926be75, 443b558). The parent's sentences are built once, in
`SettingsLines` in `:core`: the pause states and dialog, the root rows'
lines, the sync verdict, the rate, age and grant words. The phone draws them
and the console draws them from `/api/state`'s `lines` and `words` (guard 99).
Each loose settings scalar has its own change-log line and code
(`SettingsScalars`), so one switch cannot swallow another. On the phone:
"Turn off watching" asks how long; the kid card opens the kid's page; the
screening tile says On or Off; the Devices footer says "Same on every device"
or names who differs; the PIN pad has a delete key, a d-pad cursor only after a
d-pad key, and "Forgot the PIN?"; the page is "Home screen & lists". Rows
move by a drag handle on both faces, with Move to top / up / down behind a
tap on it (guard 98), and Hide is a switch. On the console: kid pickers
from the phone's sets, core's rates only, browsers named by their screen,
an open-ended pause sent by name through `/api/pause` (guard 100), and the
fix for a console edit lifting a phone's open-ended pause. From 1000 px the
console is two panes, the list beside the page and the root an Overview; the
signed-out cards show the mark and the address; the recovery token has Copy,
with a select-and-say fallback on plain HTTP, and Download.
`scripts/smoke/console.mjs` walks this in CI.

Decided along the way: the displayed fingerprint is the keyless one every
face can show; the address is the hub's name, because the hub has no name
of its own and the address is what a parent can check; Blocked videos lives
on Content screening, as on the phone; there is one rate list. Deliberately
left: no PIN reset, since wiping the PIN would mean wiping what it guards
("Forgot" offers the screen lock). The phone card's per-device minutes
against the console's all-screens figure belongs to 10.6. A "name this phone"
prompt, and the empty Add-from-YouTube page, are follow-ups no walk has
asked for yet.

### 10.11 The browser face, brought level

**Done** (7c661a8, bd3a4aa, 5109cda, 3dbf9bd). The browser draws what the
phone and the television draw, from the same manifests. One `IconSet` in
`:core` serves every face, the browser's as `--yk-icon-*` masks, and no emoji
is chrome (guard 101). `KidWash` gives the page the phone's light at the
phone's strength, which was both the band and the 1024 px blob; `KidGeometry`
holds the picker, header, pill, channel art and the feed's breakpoint, which
the generator writes (guard 63(d)), so a phone gets one card a row and a
tablet columns. The picker draws 108 px faces under `KidWords`' title. Search
is a header button that opens its page, the You chip strip is gone, a channel
is square art wearing `channelInitial` when the crawl has none, the Channels
tab leads with Surprise, and the theme sits behind the kid's face. A child's
Favorites, Watch later and hearted channels travel: `/watchstate` left
`DEVICE_ONLY`, the hub answers it through `HubWatchState` on the devices' one
wire (`WatchStateWire`, guard 102), and a television trades with its hub on
its own sweep, standing aside while the open phone trades and quiet against a
hub too old to answer. `smoke.mjs` walks both widths and plays a television's
heart into the browser and back.

Four premises were wrong. The icon set was not in `KidSurface`, whose icons
were emoji; the phone's were `YosemiteIcons` plus borrowed Material glyphs,
now one table. `KidSurface` did not record the phone dropping the You chips (a
`YouScreen` comment did; "you" says why now). The phone drew no initial on an
artless channel, only a grey block, so both faces gained one from one
function. And the half-empty tablet was partly the seed's single channel; the
real defects were a 700 px literal block and a two-up phone feed.

Decided and left: recent searches and Up next stay with the face that made
them (eight unstamped strings have no merge that keeps a child's x real; Up
next is "tonight, on this screen"), recorded in `KidSurface`. A kid with no
web password stays off `/kid/kids`, the LAN privacy rule, and the page says
"Not here? Ask a grown-up to let you in." rather than nothing. A browser
heart nudges no device; a television picks it up on its next sweep. The
page's card draws no channel face beside its title yet, being one button
that plays; `APP_ONLY_ROLES` records `avatar-size` until that is decided.

### 10.12 The television

**Done** (6c75c5f, 3546ed3, d37a549, 8b5b405). A page opened from content puts
the remote on its first thing (`TvOpeningFocus`): a channel page on its first
action card, so OK on arrival plays the newest video. Every TV page settles a
whole shelf at the lead line (`TvScroll.kt`), so the row above the focus is
whole or gone. Titles end in an ellipsis and never scroll (`TileName`, guard
104), and tile labels sit inside the focus ring. The safe band is 48 dp across
and 27 dp down (`TV_SAFE_H` / `TV_SAFE_V`, guard 103), not 33: the header and
"See all" already cleared it, and the real offenders were the rail's contents
at 10.5 dp and the player's chrome. The picker's door is a corner gear on both
faces that needs a held OK on the TV, whose settings screen has no PIN. A
missing action card leaves no hole. Left on purpose: pinned channels stay
listed twice (the Pinned row is a shortcut, not a cut of the list); the stage
poster is §10.6's; the TV profile hub's "Parent settings" row still opens on a
press, a candidate for the same hold; the browser's channel page has no action
cards yet (10.11).

### 10.13 Backup that covers what it says — done except the pairing decision

**Done** (17003c8, 8130ac3, ee1039a, 358035d). `DeviceStores.kt` is the
registry and the only door to a store, and the backup rules are written
from its rows: prefs ride whole
(`path="."`, the one rule that reaches a sibling's `_<id>` file) with an
exclude for each per-device prefs file that stays, the AI key's two among
them; every kid's saved lists live in `files/lists/`, moved in from the root
on a store's first read, merged through `SavedListStore.merge` when both
copies exist, and the root `watchlist.tsv` pair stays in the rules so an
older backup still restores. So every kid's limits, history, tile opens,
chips, searches and lists ride, with `profile_ns`. Guard 9 holds all three
rule blocks to the rows, a per-kid prefs row to riding and a per-kid root
file to staying, and the manifest to the two files with no backup agent;
the emulator's LocalTransport round trip proved the shape. A hub that
cannot read its `config.json` hands out the newest readable version marked
`versionAt`, or a 503 with a reason. The hub's file now carries every kid's
lists and history on the devices' own wire (`watchState`, which
`/api/restore` merges through `HubWatchState.merge`, so a phone's file
restores there too) and the browser's searches, filled only where the hub
has none; the console drops a phone file's `verdicts` before posting.

Deliberately left: Up next (tonight, on this screen), the hub's enrolments,
`browsers.json` and verdicts stay out of every backup, each for the reason
`HUB.md` gives. **Still the owner's to decide:** `pairing.xml` keeps riding
backup and transfer, so a restored phone keeps its TVs and hub, and two live
phones restored from one backup share one identity (two masters, one set of
device rules and pause, peers' bearer tokens in a Google backup). The trade
is written on the `DeviceStores.PAIRING` row, the PairingStore KDoc and
HOW-IT-WORKS §2.3; turning it off is one row and the rules follow (guard 9).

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
10.13's ground (closed there since, 17003c8: it hands out the newest readable
version); the picker and PIN-gate wiring has no JVM test, since `:app`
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

**Done** (8cb8c65 and the commit carrying this note). Every numbered guard has
a case in `scripts/guard-canary.sh`, and guard 65's floor is 1, so an old
guard losing its only case fails the gate as a new one without a case always
did. The 44 guards below 56 that had none got one each, breaking text the
guard itself pins or appending one line; 14, 25, 26, 27 and 49 got a second
for a second clause. Guard 18 is each gate parsing the other's script, so
each half is judged by the one gate that can fire it (`canary()`'s sixth
argument), and the bash half is skipped out loud where there is no
PowerShell. The PowerShell guard 26 reads the manifest case-sensitively, as
bash does, because `honourWhy` read as a `why` there. Every case was
watched firing in both gates, in a detached worktree.

Deliberately left: the unnumbered top-of-file checks (the clockless files,
`:core`/`:crawl` imports, CRLF, the doc-path promise, the secretless and
`isHub` rules) have no number, so guard 65 cannot demand a case for them;
and `check.ps1` cannot yet run under `pwsh` on Linux, so CI proves only the
bash half of each case and the PowerShell half is proved by hand at release.
The two declaration holes the map found are closed (4ff979f): `honouredBy`
is required, and guard 62(b)/(d) read only code.

### 10.17 Apple

**Decided** (the commit carrying this note): no native app. The decision,
its reasons and what a native client would cost if it is ever revisited are
written in `OPEN-QUESTIONS.md` §3; `HOW-IT-WORKS.md` §9 points at it from the
Apple rows. 10.11 is the Apple strategy, and what is left is 10.11's.

### 10.18 Every face keeps what it does not model

`HubStore.edit`, `ConfigStore.save` and `ConfigStore.update` write the
document back through `ConfigJson.toJson`, so any peer older than the newest
field in use drops it on its next local write: the hub on a console save, a
restore, a key change or its six-hourly index heartbeat; a phone or a TV on
any save. §10.7 made the hub's case visible on both faces; this is the cure.
Apply a local edit to the stored JSON — the delta between `toJson(previous)`
and `toJson(stamped)`, id-aware inside arrays — so a field this build has no
name for survives every write that did not touch it. It changes the one write
path on every face, so it wants property tests over documents carrying
unknown fields at every depth (the shape of `MergeConvergenceTest`), and it
only protects from the release that ships it onward.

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
| §10.3 a phone's identity is its TV credential | `!pairingStore.isApproved(reqToken)` | code |
| §10.5 the hub screens its own catalogue | `Nothing in :hub calls it` | code |
| §10.18 every face keeps what it does not model | `commit(ConfigJson.toJson(stamped.config)` | code |
| §10.8 playlist caps per face | `private const val PLAYLIST_ROW_VIDEOS` | code |
