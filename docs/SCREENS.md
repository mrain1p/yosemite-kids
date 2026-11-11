# Screen inventory

Every kid-facing screen, what state feeds it, where the code is, and how to
reach it on the emulator (`scripts/emu.ps1`; phone serial `emulator-5554`,
TV `emulator-5556` via `$env:YOSEMITE_KIDS_SERIAL`). Seed first: `seed` (three
channels, 15-minute session) or `seed --real` (the family's whitelist).

| Screen | `Screen` value | State it reads | Composable | Reach it |
| --- | --- | --- | --- | --- |
| Who's watching | (activity-level) | `family.profiles`, per-kid `remainingTodayMin` | `ProfilePicker.kt` `WhosWatchingScreen` | seed a config with 2+ profiles on a shared device |
| Home (phone) | `Home` | `homeSections`, `pinned`, `channels`, `keepWatching`, `suggested`, `feed`, `recentHistory`, `channelAvatars`, `remainingMs`, `blockReason`, `allHeld` | `HomeShelves.kt` `KidHome` → `PhoneHomeGrid` | `launch` |
| Home (TV) | `Home` | the same list — one home, both shapes | `HomeShelves.kt` `KidHome` → `TvHomeColumn` | TV AVD, `launch`; focus starts on the first tile of the topmost populated shelf (`firstFocusableShelf`) |
| Channels tab | `Channels` | `channels`, `newBadges`, `queued`, `watchLater`, `downloaded` | `HomeScreens.kt` `ChannelsScreen` | tap the Channels tab / "Show all" |
| Channel page | `ChannelVideos(source)` | `videos` (ordered by `channelLayout`), `channelWatched`, `watchedTileAt` (History tile first), `channelPlaylists` (the Playlists strip, always), `playlistShelves` (the first three playlists as rows, pinned first), `channelFilter` (sort chips under "All videos"), `held`, `loadingMore` | `YosemiteScreen.kt` → `VideoGrid` (+ `header` from `PlaylistShelves.kt`) | tap a channel chip; hold a poster for the menu; a playlist chip opens the playlist, Back returns (`goBack`); TV: Up from the grid reaches the Home / You chips |
| Channel history | `WatchedVideos(source)` | `channelWatched` | same grid | tap the History tile on a channel page |
| Global history | `History` | `videos` = `historyItems(...)` | same grid | You → History row → See all (TV: the History tile) |
| You | `You` | `youShelves` (Favorites / Watch later / Up next / History, always present; Downloads when any), `remainingMs` | `YouScreen.kt` | the You tab (phone, right-most) / the You chip or Explore tile (TV); a chip jumps to its row, "See all" unfolds the row into a grid in place |
| Favorites / Watch later / Up next / Downloads | `Watchlist` / `WatchLater` / `Queue` / `Downloads` | the saved-list stores | `VideoGrid`, `QueueList` | You tab rows → See all, or the chips above each grid |
| Profile hub / Change my look | (dialogs over any screen) | `activeProfile`; `ProfileLooks` on administered devices | `ProfileHub.kt` `ProfileHubDialog`, `LookDialog` | tap the avatar top-right (phone and TV); 🎨 on the You tab |
| Channels tab | `Channels` | `channels` in `channelSort` order | `HomeScreens.kt` `ChannelsScreen` + `ChannelSortChips` | Channels tab; the chips sort, Random re-mixes on each press |
| Surprise | `Surprise` | shuffled cache pool | `VideoGrid` | 🎲 chip in the channel row |
| Search | `Search` → `SearchResults(q)` | `recentSearches`, `searchScreening` | `SearchField`, `VideoGrid` | the search icon in any header (phone); the rail's Search stop (TV) — the field takes focus on arrival so the system keyboard, with the remote's mic, raises itself; per-term × forgets one recent search |
| Nav rail (TV) | any | `remainingMs` (the time card reads `TimeLeft.kt`), `channels` (no rail on a fresh install) | `TvNavRail.kt` `TvNavRail`, wired in `YosemiteScreen.kt` (`railShown`) | TV AVD, `launch`: starts expanded, collapses on the first key into content, LEFT from the content's left edge re-expands it; `dpad down` walks Home · Channels · You · Search |
| Player (phone, portrait) | (PlayerActivity) | intent extras, `SessionGuard`, `moreFromChannel` (= `channelCandidates()`, ordered by `KidHome.channelAfter`) | `PlayerActivity.kt` `PortraitPlayerScaffold` + `PlayerControlsOverlay(compact)` | tap any poster; `wait-stream`; tap the video for controls; the list below scrolls |
| Player (phone landscape / TV) | (PlayerActivity) | as above | `PlayerActivity.kt` `PlayerStage` + `PlayerControlsOverlay` | `rotate`, or ⛶ in the portrait slot; TV always |
| Mini-player (PiP, phone) | (PlayerActivity, `inPip`) | `pipEligible()` | the stage with every overlay hidden | `home` or `back` while a video plays, the ⤢ button, or a drag down the picture (`PlayerGestures.kt`; `adb shell input swipe X Y X Y+400 260`); `dumpsys activity activities` shows `mode=pinned` |
| Up next / end card | (PlayerActivity `EndCard`) | queue + `channelCandidates()` (`KidHome.channelAfter`); the seconds are `KidHome.UP_NEXT_SECONDS` and the words `KidWords`, which the browser's card reads too | `EndCardOverlay` | drag the scrubber to the end |
| Blocked / time-up | (PlayerActivity) | `SessionGuard.checkStart/tick` | `BlockedCard` | seed a 2-minute session and keep watching |
| Error | (PlayerActivity) | `errorState` | `ErrorCard` | pull the emulator's network |
| Parent settings | (SettingsFlow) | `ConfigStore` | `Settings*.kt` | gear → PIN 0000 on a fresh install (you set it) |

## Ordering rules in one place

| What | Rule | Setting |
| --- | --- | --- |
| Channel row / Channels tab | the kid's chip — most opened (`UsageStore.opens`), A–Z, shuffled per visit, or latest upload (`publishedAt`); the parent's order is the default | *Channel row order* + `KidPrefs` |
| Channel page | the kid's chip — New (upload order), Random (seeded), Popular (view count, never shown); the parent's layout is the default. The Playlists strip is always there. | *Channel page layout* + `KidPrefs` |
| Home feed | one from each channel in row order, then seconds… (`interleave`) | — |
| History | `lastWatchedAt` descending | — |
| Keep watching | `lastWatchedAt` descending, half-done only | — |
| Surprise | shuffled | — |
| Autoplay next | Up next's head first (the browser after any video; the phone and TV only in a lineup started from Up next); then the channel's own order after this one, wrapping, unwatched and unqueued (`KidHome.channelAfter`), never a parent's playlist — the one rule the phone's player and the hub's `/kid/list` ended share | *Autoplay the next video* |

## TV specifics

- Focus lives on tiles; the ring is `tvFocusHighlight`. Anything new that is
  tappable on the phone needs a focusable on TV or a key in `onKeyDown`.
- Rows scroll with `TvRowPivot`; grids use `dpadHeldScrollThrottle`.
- A page settles a whole shelf (rule, heading, row) at the lead line
  (`TvScroll.kt`), so the row above the focus is whole or gone.
- A page opened from content puts the remote on its first thing
  (`TvOpeningFocus`): a channel page on its first action card.
- Nothing a child reads or the remote lands on is drawn inside the safe
  band, `TV_SAFE_H` / `TV_SAFE_V` (guard 103).
- Titles and names end in an ellipsis and never scroll (`TileName`, guard 104).
- The player has no focusables at all — every key is handled in
  `PlayerActivity.onKeyDown` (two-button cards use a cursor).
- Drive it: `dpad right 3`, `dpad ok`, `hold-ok` for the menu, `dpad down`
  in the player for the track toolbar, `dpad back`.
