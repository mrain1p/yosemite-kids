---
name: yosemite-kids-map
description: Where to start reading in the Yosemite Kids repo for a given kind of change, and how to read it cheaply. Use at the start of any task before opening large files, when asked "where does X live", or when a change touches more than one of the three faces (phone, TV, browser).
---

# Reading the repo without reading all of it

The repo is ~83k lines, and five files carry a third of it. Open a file
only after this page has said which one, and open a slice, not the whole.

## The three faces, four modules

| Module | What | Rule |
| --- | --- | --- |
| `:core` | The config model, the merge, the manifests, the design tokens. No Android, no disk, no clock. | Anything two faces both draw or both decide goes here first. |
| `:crawl` | Network, the YouTube extractor, the search index, the visibility predicate. Plain JVM. | One crawler, one "may this child see this". |
| `:app` | The Android app: phone and TV are one APK, `FormFactor` decides. | TV keeps its QR-only settings and its left rail. Kid-facing things adapt, they do not fork. |
| `:hub` | The Docker container: config store, routes, the parent console and the kid page. | A parent's console and a child's page: never let one reach the other's credential. |

## Start here, by kind of change

| Change | Open first | Then |
| --- | --- | --- |
| A parent setting | `core/.../data/SettingsSurface.kt` (the manifest: id, label, kind, which face) | `app/.../ui/Settings*.kt` for the phone form, `hub/.../HubWeb.kt` + `index.html` for the console |
| A kid-facing screen or shelf | `core/.../ui/KidSurface.kt` for the declaration, `core/.../ui/HomeSections.kt` for the home rows | `app/.../ui/HomeShelves.kt` (Android) and `hub/.../HubKidHome.kt` + `kid.html` (browser) |
| A colour, size or word a child sees | `core/.../ui/DesignTokens.kt`, `KidWords.kt` | Never a literal in `:app` or `kid.html` (guards 36, 48, 61, 63) |
| An icon | `core/.../ui/IconSet.kt` (name → path; every icon the app draws) | `YosemiteIcons` in `app/.../ui/Icons.kt` binds it by name; `kid-tokens.css` carries it as `--yk-icon-NAME`, drawn by kid.html's `icon(name)`. A kid screen never names `Icons.Filled`, and kid.html draws no emoji as chrome (guard 101) |
| What a refusal does to the page (resting, its icon, when it lifts) | `core/.../ui/KidState.kt` | `SessionGuard.kidState` (device), `HubKidHome.clockJson` (hub); `RestBanner`/`cardDim` in Tiles.kt, `rest()` in kid.html. Guard 96 |
| A config field | `.claude/skills/yosemite-kids-sync` §4, then `core/.../data/Whitelist.kt`, `ConfigJson.kt`, `ConfigStamp.kt`, `ConfigMerge.kt` | The four canonical tests in `core/src/test` |
| A LAN or hub route | `docs/LAN-API.md` (the contract) | `app/.../data/LanServer.kt` (`LanServer.Route` and `serve`), `hub/.../HubServer.kt`; guards 14, 22, 29, 30, 41, 105 |
| A route the kid's browser calls | `docs/LAN-API.md` "The kid's routes" | `hub/.../HubKidServer.kt` registers it, `HubKidHome.kt` answers it; every one calls `watching(ex)`. Guards 57 (the route list), 59 (the cookie), 60 (fails closed), 61 (the page draws, it does not decide) |
| The crawl | `docs/ARCHITECTURE.md` "Where to change what" | `crawl/.../IndexCrawlRun.kt` (a channel's videos, gone-handling, backoff), `PlaylistCrawlRun.kt` (its playlists), `hub/.../HubCrawl.kt` (the loop, the pause file, standing aside while a child watches). Guard 72 holds the pace |
| A playlist | `crawl/.../PlaylistCrawlRun.kt` + `ChannelIndex.savePlaylists` | `hub/.../HubKidHome.kt` `playlistsFor`, the `/kid/playlists` and `/kid/playlist` routes, `app/.../ui/PlaylistShelves.kt` |
| A saved list, or a heart | `crawl/.../SavedListStore.kt` (FAVORITES, WATCH_LATER, CHANNELS) | `hub/.../HubSavedLists.kt` is the hub's copy, `POST /kid/list` the route, `WatchSync` what carries it between devices, and the hub trades it too (`HubWatchState` at `/watchstate`). The payload is `crawl/.../WatchStateWire.kt`, its one spelling (guard 102). No new merge: it rides the one that exists |
| HD, or the browser's player | `hub/.../HubDash.kt` writes the manifest | `HubStream.dash`/`stream` resolve it, `/kid/dash` serves it, `kid.html` `attachStream` plays it through vendored dash.js and falls back to `/kid/media` |
| A timer both faces share (the sync backstop, the in-app sweep) | `core/.../data/SyncCadence.kt` | Fifteen minutes is WorkManager's floor and the hub keeps step with it; read the constant, never restate it (guard 106). A stream's lifetime is `PlaybackCache.TTL_MS`, which `HubStream` reads |
| A one-shot code (enrolment, a tablet's claim) | `hub/.../CodeBook.kt` | Mint, sweep, cap, redeem once, a try burned on every live code; the alphabet lives here (guard 57). The store says only the payload key, length, lifetime and cap (guard 110) |
| A throttle (attempts in time) | `core/.../data/RateWindow.kt` | Every door counts attempts with it: `/enrol`, `/kid/claim`, posters per browser, the admin sign-in (escalating), and a device's `/pair-request` and `/sync-now` (per caller). Wrong answers to a guessable secret are `GuessLock`'s, the other shape (guard 109) |
| A store that writes a file | `crawl/.../AtomicWrite.kt` (`writeAtomically`, or `moveOver` for a file already written whole) | The one way a document a store reads back is written whole (guard 107; thumbnails, subtitles and the update APK stream to their own names and are outside it): a torn file read as an empty family or an empty channel is how the damage arrives, never as an error. A store whose reader turns damage into emptiness passes `keepUnreadable` (devices.json, browsers.json) |
| Anything that reads, writes or merges `config.json` | `crawl/.../ConfigFile.kt`, under `ConfigStore` (device) and `HubStore` (hub) | One core for both faces (guard 108): the strip, damaged bytes kept, the atomic write, the not-a-config rule and `moved`. Read the sync skill first |
| Screen time | `docs/ARCHITECTURE.md` "Screen time in one table" | `core/.../data/ScreenTime.kt` (the one engine, guard 84), then its two state holders: `app/.../data/SessionGuard.kt` (a device) and `hub/.../HubPolicy.kt` + `HubWatchMeter.kt` (a browser); `core/.../data/UsageLedger.kt` for the shared minutes |
| The player | `app/.../ui/PlayerActivity.kt` (4,285 lines: grep for the function, read that) | `hub/.../HubStream.kt` + the player half of `kid.html` for the browser |
| A guard | `docs/GUARDS.md` (the index: number, rule, files it reads) | `scripts/check.sh` at `# <n>.` for the paragraph; mirror it in `check.ps1`; a case in `scripts/guard-canary.sh` |
| A flow across faces (pairing, a credential, sync, enforcement, the crawl, the image) | `docs/HOW-IT-WORKS.md` — the section for that flow, not the file | The files it names; `docs/LAN-API.md` for the routes |
| Docs | `docs/ROADMAP.md` is the only forward-looking doc; `docs/ARCHITECTURE.md` the map of where; `docs/HOW-IT-WORKS.md` the map of how; `docs/archive/` is finished history and is never updated | |

## Reading cheaply

- The five largest files are `PlayerActivity.kt`, `index.html`, `Settings.kt`, `MainViewModel.kt` and `SettingsDevices.kt`. Grep for the symbol first and read the enclosing function with an offset and limit; do not read any of them end to end for one question.
- `index.html` is 91% inline script and `kid.html` two thirds. Grep for the `data-control`, the route string or the function name.
- `docs/ARCHITECTURE.md` has a "Where to change what" table near the end. Read that section, not the file.
- `docs/FORK-NOTES.md` is a 114 KB changelog. Grep it for a version or a word; never read it whole.
- `docs/GUARDS.md` answers "which guard will this trip" before the gate does.

## Before claiming anything works

`scripts/check.ps1 -Guards` runs the source guards in under a minute on
Windows (`check.sh --guards` is five minutes there, seconds on Linux/CI).
The full gate is `scripts/check.ps1`. Anything a child sees is verified on
the emulator (`yosemite-kids-emulator`) or on a real device before it is done.
