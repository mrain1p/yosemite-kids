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

## 2026-12-23 — upstream/main c88389d, 87 new commit(s)

Upstream version.json: `{ "versionCode": 45, "versionName": "0.14.4", "apkUrl": "https://github.com/itcon-pty-au/pickwick/releases/download/v0.14.4/pickwick.apk"}`

Upstream extractor: `newpipeextractor = "v0.26.4"
newpipeextractor = { group = "com.github.TeamNewPipe", name = "NewPipeExtractor", version.ref = "newpipeextractor" }`

| Commit | Subject | Files | Touches fork files | Action |
| --- | --- | --- | --- | --- |
| `3a7cbd4` | Directory suggestion: Plaza Sésamo | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `b115525` | Directory suggestion: Peppa Pig Español Latino - Canal Oficial | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `55639a7` | Directory suggestion: Pocoyo – Español Latino (Canal Oficial) | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `2ab2bbd` | Directory suggestion: El Payaso Plim Plim | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `96ca3f9` | Fill blanks and widen ages from AI screening | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `e6aa85b` | Fill blanks and widen ages from AI screening | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `312d355` | Fill blanks and widen ages from AI screening | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `06d9441` | Fill blanks and widen ages from AI screening | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `977ecaf` | Merge pull request #17 from itcon-pty-au/submission/el-payaso-plim-plim-chnzay | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `cf8245a` | Merge main into submission/plaza-s-samo-8ohkuh | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `15525cb` | Merge pull request #14 from itcon-pty-au/submission/plaza-s-samo-8ohkuh | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `80fbf8b` | Merge main into submission/peppa-pig-espa-ol-latino-canal-oficial-1b8jgcs | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `2df0ff3` | Merge pull request #15 from itcon-pty-au/submission/peppa-pig-espa-ol-latino-canal-oficial-1b8jgcs | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `a0afd64` | Merge main into submission/pocoyo-espa-ol-latino-canal-oficial-ei7cqs | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `42da3fd` | Merge pull request #16 from itcon-pty-au/submission/pocoyo-espa-ol-latino-canal-oficial-ei7cqs | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `2b3d47f` | Fix search relevance, AI temperature 400s, and index sync to kid devices | 9 | ⚠️ app/src/main/java/io/yosemitekids/app/data/IndexCrawlWorker.kt app/src/main/java/io/yosemitekids/app/data/Pairing.kt app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt  | **ported by hand, 1.17.0** — `SearchMatcher` in `:crawl`, so phone, television and browser share it; the temperature retry; `@handle` and `user/x` ids on `/index`, on the hub too (`IndexSourceParam`). Its push-on-open index sync is **skipped**: here a device pulls from the hub. |
| `3618882` | Support API 25 (Fire OS 6) and fix playback below API 33 | 6 | ⚠️ app/build.gradle.kts  | **skip** — already covered: the fork's `desugar_jdk_libs_nio` rewrites the `URLDecoder` call that crashed below API 33 (checked in the 1.16.0 dex). API 25 is not taken; the fork stays at 26. |
| `7e07776` | video-saver: queue, panel and packaging updates | 15 | no | **skip** — a desktop browser tool the fork does not carry. |
| `e693b4b` | Add AGENTS.md | 1 | no | **skip** — the fork's brief is `CLAUDE.md`. |
| `34ecf90` | Fix Cube out-of-memory crash, add player quality picker, SponsorBlock settings | 21 | ⚠️ app/src/main/AndroidManifest.xml app/src/main/java/io/yosemitekids/app/YosemiteKidsApp.kt app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt app/src/main/java/io/yosemitekids/app/data/NetworkQuality.kt app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt app/src/main/java/io/yosemitekids/app/data/SponsorBlock.kt app/src/main/java/io/yosemitekids/app/ui/LanService.kt app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt app/src/main/java/io/yosemitekids/app/ui/Settings.kt app/src/main/java/io/yosemitekids/app/ui/SettingsScreenTime.kt app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt  | **ported in part, 1.17.0** — the bounded info caches and detached tab handles; answering the phone again after a restart or an update (`LanStartReceiver`). **Owner's decision:** the in-player quality list and choosing which SponsorBlock categories to skip. |
| `a12a1bd` | Quality picker: compact list, drop the "only option" wording | 1 | ⚠️ app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt  | **with `34ecf90`'s quality list** — owner's decision. |
| `2001d19` | Release 0.11.0 | 2 | ⚠️ README.md app/build.gradle.kts  | **skip** — upstream release chore. |
| `3da181f` | Fire TV launcher art: raster banner and icon mipmaps | 12 | ⚠️ app/src/main/AndroidManifest.xml  | **skip** — the fork ships its own banner and icons. |
| `3b8958e` | Docs and site: Fire TV, quality picker, SponsorBlock choices, 0.11.0 notes | 4 | ⚠️ README.md docs/SETUP.md site/index.html  | **skip** — upstream site and docs. |
| `813f8ce` | Merge pull request #21: Release 0.11.0 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `1991c2d` | Point version.json at v0.11.0 | 1 | ⚠️ version.json  | **skip** — upstream release chore. |
| `4001e1a` | Release 0.12.0: custom playlists, kid reports, AI check switch, Fire pairing fix | 21 | ⚠️ app/build.gradle.kts app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt app/src/main/java/io/yosemitekids/app/data/DeepCheck.kt app/src/main/java/io/yosemitekids/app/data/DownloadChecker.kt app/src/main/java/io/yosemitekids/app/data/Pairing.kt app/src/main/java/io/yosemitekids/app/data/Screening.kt app/src/main/java/io/yosemitekids/app/data/Stats.kt app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt app/src/main/java/io/yosemitekids/app/ui/Settings.kt app/src/main/java/io/yosemitekids/app/ui/SettingsAi.kt app/src/main/java/io/yosemitekids/app/ui/SettingsChannels.kt app/src/main/java/io/yosemitekids/app/ui/SettingsDiscovery.kt app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt  | **ported in part, 1.17.0** — the pairing QR's choice of address (`pickLanIp`). **Owner's decision:** custom playlists, a child's report of a video, and a per-channel AI switch. |
| `0d3b11c` | Merge pull request #22 from itcon-pty-au/release-0.12.0 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `c4d6ee1` | Point version.json at v0.12.0 | 1 | ⚠️ version.json  | **skip** — upstream release chore. |
| `f9b4a7d` | Release 0.12.1: YouTube icon in review queue, slimmer TV controls bar | 3 | ⚠️ app/build.gradle.kts app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt app/src/main/java/io/yosemitekids/app/ui/SettingsAi.kt  | **skip** — the fork's review queue already links to YouTube, and its television controls are its own. |
| `f6943c4` | Point version.json at v0.12.1 | 1 | ⚠️ version.json  | **skip** — upstream release chore. |
| `6d8fc21` | Merge pull request #23 from itcon-pty-au/release-0.12.1 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `e24d54c` | Docs and site: kid reports, 0.12.1 notes | 4 | ⚠️ README.md docs/SETUP.md site/index.html  | **skip** — upstream site and docs. |
| `ed358ce` | Merge pull request #24 from itcon-pty-au/docs-0.12.1 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `71f9ccc` | Release 0.12.2: one-step search shows matching channels and podcasts | 5 | ⚠️ app/build.gradle.kts app/src/main/java/io/yosemitekids/app/ui/SearchField.kt app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt version.json  | **owner's decision** — one search box for a parent adding channels, playlists and videos. |
| `a1668ee` | Merge pull request #25 from itcon-pty-au/release-0.12.2 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `efd1328` | Release 0.13.0: live streams | 16 | ⚠️ app/build.gradle.kts app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt app/src/main/java/io/yosemitekids/app/ui/HomeScreens.kt app/src/main/java/io/yosemitekids/app/ui/HomeState.kt app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt app/src/main/java/io/yosemitekids/app/ui/SettingsChannels.kt app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt gradle/libs.versions.toml  | **owner's decision** — live streams. New for every face, and it needs an answer on how a stream with no end spends screen time. |
| `8b45aeb` | Merge pull request #26 from itcon-pty-au/release-0.13.0 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `73485d3` | Point version.json at v0.13.0 | 1 | ⚠️ version.json  | **skip** — upstream release chore. |
| `695d918` | Screening: no per-run or daily cap for the maintainer's own PRs | 1 | ⚠️ .github/workflows/screen-submission.yml  | **skip** — upstream's own directory screening workflow. |
| `ca62033` | Directory: add 25 channels from the r/AustralianTeachers list | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `c678d80` | Merge pull request #27 from itcon-pty-au/screening-maintainer-exempt | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `2693326` | Fill blanks and widen ages from AI screening | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `94cb192` | Directory: drop the five channels the pre-screen rated caution | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `8d5c84c` | Directory: The B1M and SmarterEveryDay are 11+ only | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `4f14eb3` | Merge pull request #28 from itcon-pty-au/catalog/reddit-picks | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `47ee0ee` | Docs and site: custom playlists, live streams, AI switch, search chips | 2 | ⚠️ README.md site/index.html  | **skip** — upstream site and docs. |
| `4f86607` | Merge pull request #29 from itcon-pty-au/docs-0.13.0 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `dc4de33` | Release 0.13.1: search videos and playlists, with paging | 5 | ⚠️ README.md app/build.gradle.kts app/src/main/java/io/yosemitekids/app/ui/SettingsChannels.kt  | **with `71f9ccc`**. |
| `f4bf950` | Merge pull request #30 from itcon-pty-au/release-0.13.1 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `d35634b` | Point version.json at v0.13.1 | 1 | ⚠️ version.json  | **skip** — upstream release chore. |
| `b4616af` | Release 0.13.2: videos added to a custom playlist are AI-checked by default | 5 | ⚠️ README.md app/build.gradle.kts app/src/main/java/io/yosemitekids/app/ui/SettingsChannels.kt site/index.html  | **with `4001e1a`'s custom playlists**. |
| `5034fab` | Merge pull request #31 from itcon-pty-au/release-0.13.2 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `ce505a1` | Point version.json at v0.13.2 | 1 | ⚠️ version.json  | **skip** — upstream release chore. |
| `67e9bbc` | Show a faint 'Skipped ahead' hint in the top-right after a sponsor skip | 1 | ⚠️ app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt  | **ported by hand, 1.17.0** — `SkippedHint` in `PlayerActivity`. |
| `e37ca07` | Add a Blocked & reported settings page with undo for parent blocks | 8 | ⚠️ README.md app/src/main/java/io/yosemitekids/app/data/Stats.kt app/src/main/java/io/yosemitekids/app/ui/Settings.kt app/src/main/java/io/yosemitekids/app/ui/SettingsAi.kt app/src/main/java/io/yosemitekids/app/ui/StatsScreen.kt docs/SETUP.md  | **owner's decision** — the hub console lists blocked videos with Unblock; the phone has no such page. |
| `e133805` | Rebuild the TV player controls and replace the focus ring | 32 | ⚠️ CLAUDE.md README.md app/src/main/java/io/yosemitekids/app/ui/DigestScreen.kt app/src/main/java/io/yosemitekids/app/ui/FocusHighlight.kt app/src/main/java/io/yosemitekids/app/ui/HomeScreens.kt app/src/main/java/io/yosemitekids/app/ui/KidPage.kt app/src/main/java/io/yosemitekids/app/ui/KidsSettings.kt app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt app/src/main/java/io/yosemitekids/app/ui/ProfilePicker.kt app/src/main/java/io/yosemitekids/app/ui/Settings.kt app/src/main/java/io/yosemitekids/app/ui/SettingsAi.kt app/src/main/java/io/yosemitekids/app/ui/SettingsChannels.kt app/src/main/java/io/yosemitekids/app/ui/SettingsDevices.kt app/src/main/java/io/yosemitekids/app/ui/SettingsDiscovery.kt app/src/main/java/io/yosemitekids/app/ui/SettingsDownloads.kt app/src/main/java/io/yosemitekids/app/ui/SettingsScreenTime.kt app/src/main/java/io/yosemitekids/app/ui/StatsScreen.kt app/src/main/java/io/yosemitekids/app/ui/Theme.kt app/src/main/java/io/yosemitekids/app/ui/Tiles.kt app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt  | **ported in part, 1.17.0** — "(auto)" on automatic subtitle tracks. The rest is **skipped**: the fork has its own television player and focus ring. |
| `6062967` | Release 0.14.0: a new TV player | 2 | ⚠️ app/build.gradle.kts  | **skip** — upstream release chore. |
| `0a77d98` | Merge pull request #33 from itcon-pty-au/release-0.14.0 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `506b700` | Point version.json at v0.14.0 | 1 | ⚠️ version.json  | **skip** — upstream release chore. |
| `d61291a` | Make the Up next buttons reachable with the D-pad | 1 | ⚠️ app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt  | **ported by hand, 1.17.0** — the fork's Up next row had the same fault. Guard 114 holds it. |
| `e759e5a` | Release 0.14.1: Up next works from the remote | 2 | ⚠️ app/build.gradle.kts  | **skip** — upstream release chore. |
| `26c8b59` | Merge pull request #34 from itcon-pty-au/release-0.14.1 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `ff9b0cf` | Point version.json at v0.14.1 | 1 | ⚠️ version.json  | **skip** — upstream release chore. |
| `57b6095` | Docs and site: the new TV player and Blocked & reported | 2 | ⚠️ README.md site/index.html  | **skip** — upstream site and docs. |
| `2550bea` | Merge pull request #35 from itcon-pty-au/docs-0.14 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `2877792` | Stop showing live streams twice on the TV | 6 | ⚠️ README.md app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt site/index.html  | **with `efd1328`**. |
| `6601084` | Release 0.14.2: live streams in one place | 2 | ⚠️ app/build.gradle.kts  | **skip** — upstream release chore. |
| `aaba03d` | Merge pull request #36 from itcon-pty-au/release-0.14.2 | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `fc1333d` | Point version.json at v0.14.2 | 1 | ⚠️ version.json  | **skip** — upstream release chore. |
| `c89188a` | Show search's channel matches as large logo cards | 3 | ⚠️ app/src/main/java/io/yosemitekids/app/ui/HomeScreens.kt app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt  | **with `71f9ccc`**. |
| `d37077f` | Release 0.14.3: bigger channel cards in search | 2 | ⚠️ app/build.gradle.kts  | **skip** — upstream release chore. |
| `21158fd` | Merge pull request #37 from itcon-pty-au/search-channel-cards | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `ad32c75` | Point version.json at v0.14.3 | 1 | ⚠️ version.json  | **skip** — upstream release chore. |
| `e4d83e4` | Add branch cleanup to the release steps | 1 | ⚠️ CLAUDE.md  | **skip** — upstream's release steps. |
| `5911ec1` | Hold podcast covers in home state and warm their art | 9 | ⚠️ app/src/main/java/io/yosemitekids/app/ui/HomeScreens.kt app/src/main/java/io/yosemitekids/app/ui/HomeState.kt app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt  | **deferred with `0056f77`** — podcasts. |
| `7fd3ab9` | Release 0.14.4: podcast artwork ready up front | 2 | ⚠️ app/build.gradle.kts  | **skip** — upstream release chore. |
| `38cc0de` | Merge pull request #38 from itcon-pty-au/podcast-cover-cache | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `12f48e8` | Point version.json at v0.14.4 | 1 | ⚠️ version.json  | **skip** — upstream release chore. |
| `d35aa91` | Add post-video quizzes with bonus screen time | 16 | ⚠️ app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt app/src/main/java/io/yosemitekids/app/data/DeepCheck.kt app/src/main/java/io/yosemitekids/app/data/Profiles.kt app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt app/src/main/java/io/yosemitekids/app/ui/KidPage.kt app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt app/src/main/java/io/yosemitekids/app/ui/Settings.kt app/src/main/java/io/yosemitekids/app/ui/SettingsChannels.kt app/src/main/java/io/yosemitekids/app/ui/Theme.kt  | **owner's decision** — quizzes that earn minutes change what a day's limit means. |
| `e0498e7` | Add parent-made rows to the TV home | 10 | ⚠️ app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt app/src/main/java/io/yosemitekids/app/ui/HomeScreens.kt app/src/main/java/io/yosemitekids/app/ui/HomeState.kt app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt app/src/main/java/io/yosemitekids/app/ui/Settings.kt app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt  | **skip** — the fork's parent-arranged home rows already cover it, on every face. |
| `e2efe3f` | Merge branch 'quiz' | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `953d74c` | Merge branch 'home-rows' | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `5425f6c` | Let parents pick the phone home layout, show Live everywhere | 12 | ⚠️ README.md app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt app/src/main/java/io/yosemitekids/app/ui/HomeScreens.kt app/src/main/java/io/yosemitekids/app/ui/HomeState.kt app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt app/src/main/java/io/yosemitekids/app/ui/Settings.kt app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt  | **with `efd1328`** for Live; the phone home layout is **skipped**, the fork's rows are already the parent's to arrange. |
| `baf6464` | Merge branch 'phone-home-layout' | 0 | no | **skip** — a merge; its commits are judged above and below. |
| `b425346` | Directory suggestion: Peek's Adventures | 1 | no | **nothing to do** — the app reads this list from upstream (`DIRECTORY_URL`), so it is already live. |
| `c88389d` | Merge pull request #43 from itcon-pty-au/submission/peek-s-adventures-mhi0cy | 0 | no | **skip** — a merge; its commits are judged above and below. |

**No extractor change** (`v0.26.4` on both), so nothing here was urgent. What
1.17.0 took is every fix that applied; what is marked the owner's decision is a
feature, each of which touches more than one face or a screen-time rule.
