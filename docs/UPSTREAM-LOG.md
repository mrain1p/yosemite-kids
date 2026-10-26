 **skip** — Upstream site and setup docs for the above. The fork ships its own. |**skip** — Upstream release chore pointing their version.json at their own APK. The fork self-updates from its own manifest. |**port by hand, later** — v0.9.0 wholesale: 67 files, 17 of them fork-modified (PlayerActivity, MainViewModel, Settings, Pairing, ConfigStore, SessionGuard…). Two features inside it — network libraries and per-session content groups — and the fork has its own answer to neither. **Not a cherry-pick under any circumstances.** Triaged 2026-10-01 before the 1.14.0 release: extractor is v0.26.4 on both sides, so nothing here is holding playback, which is the only thing that would make it urgent. Read it feature by feature in a round of its own. |
## 2026-09-02 — upstream/main 30ef89f, 4 new commit(s)

Upstream version.json: `{ "versionCode": 29, "versionName": "0.8.0", "apkUrl": "https://github.com/itcon-pty-au/pickwick/releases/download/v0.8.0/pickwick.apk"}`

Upstream extractor: `newpipeextractor = "v0.26.4"
newpipeextractor = { group = "com.github.TeamNewPipe", name = "NewPipeExtractor", version.ref = "newpipeextractor" }`

| Commit | Subject | Files | Touches fork files | Action |
| --- | --- | --- | --- | --- |
| `fd5952e` | Send Anthropic's version header on every call, not just the retry | 2 | no | applied (cherry-pick -n, 2026-09-02) |
| `1ae4cf1` | Give each kid a page, and settings a hub to find it in | 10 | ⚠️ app/build.gradle.kts app/src/main/java/io/pickwick/app/data/ConfigStore.kt app/src/main/java/io/pickwick/app/data/Whitelist.kt app/src/main/java/io/pickwick/app/ui/MainViewModel.kt app/src/main/java/io/pickwick/app/ui/Settings.kt  | applied (cherry-pick, 2026-09-02): hub + kid page + autosave + per-kid pause + min video length; fork additions re-placed on the Playback page, short-video rule extended to the feed/channel row/history |
| `03981b9` | Point version.json at v0.8.0 | 1 | no | skip — upstream release chore; fork versionCode bumped to 30 to stay above 29 |
| `30ef89f` | Bring the docs up to what the app actually does | 4 | no | skip — upstream docs/site |

## 2026-09-03

No new upstream commits. `upstream/main` is still at `30ef89f`, which
`docs/.upstream-seen` already records, and every commit above has been
adopted, ported or consciously skipped.

Re-verified by hand rather than trusting the marker, because the round-5 port
was done by hand and a hand port is exactly where something gets missed:

- `fd5952e` (Anthropic version header) — present. `ANTHROPIC_VERSION` and all
  three call sites are in `AiScreener.kt`, and the `Log.w` that keeps the
  provider's whole reply is in `SettingsAi.kt`.
- `1ae4cf1` (kid page + settings hub) — present as `ui/KidPage.kt`, with the
  fork's own additions re-placed around it.
- `03981b9`, `30ef89f` — upstream release chore and upstream docs. Still skip.

Upstream extractor: `v0.26.4`, same as the fork. Upstream `version.json` is
`versionCode` 29; the fork is at 38, so self-update ordering is safe.

From this round on the check is also a **routine**, not just a skill:

- `scripts/upstream.ps1` / `.sh` unchanged — still the thing that does the work.
- The `pickwick-release` skill now opens with an upstream check as step 0, so
  no release can be cut without one.
- A weekly scheduled task (`pickwick-upstream-check`, Mondays) runs the script,
  triages anything new into this log, and reports whether an APK rebuild is
  warranted. It never pushes and never touches a device.

## Port cost of the sync work (2026-09-03)

The sectioned merge lands in files the fork has already rewritten —
`ConfigStore.kt`, `Pairing.kt`, `MainViewModel.kt`, `Settings.kt` — plus four
new ones (`ConfigMerge.kt`, `ConfigStamp.kt`, `SyncDecision.kt`,
`SyncNotices.kt`) that upstream has no counterpart for.

Consequence for future upstream tracking: any upstream commit touching
`ConfigStore.toJson`/`fromJson`/`fingerprint`, or `POST /config`, is now a
**port by hand**, never a cherry-pick. The parts most likely to collide are the
serializer's append-only-when-set discipline and the `/status` body.

Deliberately kept compatible so the port stays cheap: `fingerprint` is
untouched, the `sync` key is additive and ignorable, and `POST /config` still
answers 400 on an unreadable body. An upstream device and a fork device remain
interoperable in both directions, with the one documented gap that deletes do
not cross a legacy hop.

`Pairing.kt` itself no longer exists: ROADMAP 10.8 split it, byte for byte,
into `PairedDevice.kt`, `PairingStore.kt`, `PairingWindow.kt`, `LanServer.kt`,
`LanClient.kt`, `SweepBackoff.kt` and `DeviceKind.kt`. `scripts/upstream.sh`
keeps the retired path in its list of fork files, so an upstream commit that
touches `Pairing.kt` is still flagged, and it is a port by hand into whichever
of the seven holds the code it changes, never a cherry-pick (which would bring
the whole file back beside them).

## 2026-09-14 — upstream/main 9cee4fd, 5 new commit(s)

Upstream version.json: `{ "versionCode": 30, "versionName": "0.8.1", "apkUrl": "https://github.com/itcon-pty-au/pickwick/releases/download/v0.8.1/pickwick.apk"}`

Upstream extractor: `newpipeextractor = "v0.26.4"
newpipeextractor = { group = "com.github.TeamNewPipe", name = "NewPipeExtractor", version.ref = "newpipeextractor" }`

| Commit | Subject | Files | Touches fork files | Action |
| --- | --- | --- | --- | --- |
| `e0ffd7a` | Let repeated grants stack the bedtime pass | 2 | ⚠️ app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt  | ported by hand (a6aeea0, 2026-09-14) — same bug here; `extendPass` in the companion plus `WindowPassTest` |
| `4e0d328` | Let a parent take bonus minutes back, and show today's bar on the kid page | 10 | ⚠️ app/src/main/java/io/yosemitekids/app/data/KidNotices.kt app/src/main/java/io/yosemitekids/app/data/Pairing.kt app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt app/src/main/java/io/yosemitekids/app/data/Stats.kt app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt app/src/main/java/io/yosemitekids/app/ui/SettingsScreenTime.kt app/src/main/java/io/yosemitekids/app/ui/StatsScreen.kt app/src/main/java/io/yosemitekids/app/ui/Theme.kt  | deferred, shape written down (ROADMAP §8E) — the `GET /stats?profile=` half is already in the fork; the take-back half does not port, see below |
| `ef1d8fc` | Say when today's numbers can't be fetched instead of showing nothing | 1 | ⚠️ app/src/main/java/io/yosemitekids/app/ui/SettingsScreenTime.kt  | deferred with `4e0d328` — it is the empty state of that commit's bar, and the fork has no bar to say it about |
| `69f59d6` | Release v0.8.1 with parent control over incomplete screening | 11 | ⚠️ app/build.gradle.kts app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt app/src/main/java/io/yosemitekids/app/data/DeepCheck.kt app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt app/src/main/java/io/yosemitekids/app/ui/Settings.kt app/src/main/java/io/yosemitekids/app/ui/SettingsAi.kt app/src/test/java/io/yosemitekids/app/DeepCheckTest.kt docs/SETUP.md  | ported by hand (6aae46e, 2026-09-14) — the feature, not the release chore; three fork-shaped differences recorded in FORK-NOTES |
| `9cee4fd` | Point in-app updates at v0.8.1 | 1 | ⚠️ version.json  | skip — upstream release chore; the fork's `version.json` points at its own releases and its versionCode is far above 30 |

**The extractor is not the reason to hurry this round:** upstream is on
`v0.26.4` and so is the fork. Nothing here is a playback fix.

**Why `4e0d328` is deferred rather than ported.** Upstream's take-back
subtracts minutes over a new `POST /takeback`, which reaches only the devices
that are awake. The fork moved grants into the config in 1.0.x precisely
because a television asleep at the tap must still find the minutes when it
wakes — so a LAN-only undo would be a hole in the one property the fork
rebuilt that path to have. The fork's undo is the removal of a `grant|<id>`
unit, which the merge already understands; what it needs first is four
decisions (which grant a "take back 15" removes, whether partial take-backs
exist, what the hub console offers, and the kid's notice), and those are the
owner's, not a scheduled task's. Written down in ROADMAP §8E with the shape.

The `GET /stats?profile=` half of that commit is already in the fork:
`LanServer` has taken a `profileId` on `/stats` and passed it to
`statsProvider` since the profiles work, so a shared TV showing a sibling
already answers for the kid asked about.

## 2026-10-01 — upstream/main faf863c, 3 new commit(s)

Upstream version.json: `{ "versionCode": 31, "versionName": "0.9.0", "apkUrl": "https://github.com/itcon-pty-au/pickwick/releases/download/v0.9.0/pickwick.apk"}`

Upstream extractor: `newpipeextractor = "v0.26.4"
newpipeextractor = { group = "com.github.TeamNewPipe", name = "NewPipeExtractor", version.ref = "newpipeextractor" }`

| Commit | Subject | Files | Touches fork files | Action |
| --- | --- | --- | --- | --- |
| `231f55a` | Release v0.9.0: network libraries and per-session content groups | 67 | ⚠️ README.md app/build.gradle.kts app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt app/src/main/java/io/yosemitekids/app/data/Pairing.kt app/src/main/java/io/yosemitekids/app/data/SecretStore.kt app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt app/src/main/java/io/yosemitekids/app/data/VideoCache.kt app/src/main/java/io/yosemitekids/app/ui/HomeScreens.kt app/src/main/java/io/yosemitekids/app/ui/HomeState.kt app/src/main/java/io/yosemitekids/app/ui/KidsSettings.kt app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt app/src/main/java/io/yosemitekids/app/ui/Settings.kt app/src/main/java/io/yosemitekids/app/ui/SettingsChannels.kt app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt  | |
| `4ef4616` | Enable self-update to v0.9.0 | 1 | ⚠️ version.json  || **skip** - upstream release chore pointing their version.json at their own APK. The fork self-updates from its own manifest. |
| `faf863c` | Document network libraries and content groups on site and setup guides | 5 | ⚠️ README.md docs/SETUP.md site/index.html  || **skip** - upstream site and setup docs for v0.9.0. The fork ships its own. |

## 2026-10-25 — upstream/main cb0a25b, 7 new commit(s)

Upstream version.json: `{ "versionCode": 33, "versionName": "0.10.0", "apkUrl": "https://github.com/itcon-pty-au/pickwick/releases/download/v0.10.0/pickwick.apk"}`

Upstream extractor: `newpipeextractor = "v0.26.4"
newpipeextractor = { group = "com.github.TeamNewPipe", name = "NewPipeExtractor", version.ref = "newpipeextractor" }`

| Commit | Subject | Files | Touches fork files | Action |
| --- | --- | --- | --- | --- |
| `ebb020f` | Keep content-group caps in force when a parent grants time | 1 | ⚠️ app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt  |**deferred with `231f55a`** — the fork has no content groups (nothing in `app/` knows the term), so there is no cap for a grant to wipe. When v0.9.0's groups are ported, carry this fix inside them: it is the first thing to check in that port, not a cherry-pick now. |
| `3fe65a7` | Release v0.9.1: grants no longer reset content-group allowances | 1 | ⚠️ app/build.gradle.kts  |**skip** — upstream release chore (`versionCode`/`versionName` bump). The fork numbers its own releases (1.15.0). |
| `c9a44a4` | Enable self-update to v0.9.1 | 1 | ⚠️ version.json  |**skip** — upstream `version.json`; the fork self-updates from its own manifest. |
| `0056f77` | Add RSS podcasts as a content source | 29 | ⚠️ app/src/main/AndroidManifest.xml app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt app/src/main/java/io/yosemitekids/app/ui/HomeScreens.kt app/src/main/java/io/yosemitekids/app/ui/HomeState.kt app/src/main/java/io/yosemitekids/app/ui/ListenService.kt app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt app/src/main/java/io/yosemitekids/app/ui/Settings.kt app/src/main/java/io/yosemitekids/app/ui/Tiles.kt app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt  |**port by hand, later** — a feature round of its own: 29 files, 12 fork-modified, three new screens and a second player activity. Written down in ROADMAP §8E with the question it raises. **Not a cherry-pick under any circumstances.** |
| `c80c84d` | Release v0.10.0: RSS podcasts | 1 | ⚠️ app/build.gradle.kts  |**skip** — upstream release chore. |
| `39c3b95` | Enable self-update to v0.10.0 | 1 | ⚠️ version.json  |**skip** — upstream `version.json`; the fork self-updates from its own manifest. |
| `cb0a25b` | Document podcasts on site and setup guides | 6 | ⚠️ README.md docs/SETUP.md site/index.html  |**skip** — upstream site and setup docs for podcasts. The fork ships its own. |

**The extractor is not the reason to hurry this round:** upstream is still on
`v0.26.4` and so is the fork. Nothing here is a playback or security fix, so
no APK rebuild is warranted on upstream's account.

**Why `0056f77` is deferred rather than ported.** Upstream's podcasts are a
new kind of source that sits outside screen time by design: no start gate,
no budget drain, no group cap, and audio keeps playing with the screen off.
The fork has spent 1.0.x through 1.15.0 making every rule reach the enforcer
on every path and every face show the same clock (ROADMAP §10.1, §10.2), so
a source that opts out of the gate is first a decision for the owner
(does audio count, and on which faces does it appear: the hub console, the
browser face, the television), and only then a port. The mechanics would not
cherry-pick anyway: upstream's `PodcastPlayerActivity` and `PodcastScreen`
lean on `PickwickScreen`, `Tiles`, `VideoGrid`, `HomeScreens` and
`MainViewModel`, all of which the fork rewrote, and the config array would
need a `:core` model and a hub route before a browser or a second device
could see a feed.

Catch-up note: this check was skipped by the scheduler from 2026-09-21 to
2026-10-19 because the project folder was renamed; the seven commits above are
everything upstream shipped since the 2026-10-01 check.
