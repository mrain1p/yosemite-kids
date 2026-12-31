# Developing Yosemite Kids (this fork)

## Toolchain

- JDK 17 (Temurin works). `JAVA_HOME` must point at it.
- Android SDK: platform 34, build-tools 34.0.0, platform-tools, emulator.
  On this Windows machine it lives at `%LOCALAPPDATA%\Android\Sdk`, installed
  with the command-line tools only (no Android Studio needed):

  ```powershell
  sdkmanager "platforms;android-34" "build-tools;34.0.0" "platform-tools" "emulator" `
             "system-images;android-34;google_apis;x86_64"
  ```

- `local.properties` (git-ignored) points Gradle at it:

  ```
  sdk.dir=C:/Users/<you>/AppData/Local/Android/Sdk
  ```

- Release signing: the fork's own keystore lives **outside the repo** at
  `~/.pickwick/pickwick-fork-release.keystore` (alias `pickwickfork`; the
  password sits beside it in `pickwick-fork-release.keystore.password.txt`).
  `local.properties` (git-ignored) carries `YOSEMITE_KIDS_KEYSTORE`,
  `YOSEMITE_KIDS_KEYSTORE_PASSWORD`, `YOSEMITE_KIDS_KEY_ALIAS`, `YOSEMITE_KIDS_KEY_PASSWORD`.
  **Back both files up off this machine**: Android refuses to upgrade an app
  across a signature change, so losing the key means every family device must
  uninstall (wiping its curation) to take the next build. `assembleRelease`
  refuses to run without the key by design.

## Outbound connections (what the app talks to)

| Where | When | Controlled by |
| --- | --- | --- |
| YouTube (`youtube.com`, `googlevideo.com`; thumbnails from `ytimg.com`, and channel art from `ggpht.com` and `googleusercontent.com` — the same pictures on the kid's rail and on the parent's channel list, from URLs the tile cache already holds) | browsing and playback | the whitelist |
| SponsorBlock (`sponsor.ajay.app`) | while playing, hashed video-id prefix only | parent setting *Skip sponsors & intros* |
| The AI endpoint the parent configured | screening, if enabled | parent settings |
| `YOSEMITE_KIDS_UPDATE_URL` (`version.json`), and the APK it names when a parent installs | once per app process, for the update dot | build property — blank by default (no check); release builds of this fork set it to this repo's raw `version.json` (since 1.0.3) |
| `YOSEMITE_KIDS_DIRECTORY_URL` (upstream's community directory, read-only) | only when a parent opens *Suggested channels* | build property |
| `YOSEMITE_KIDS_SUGGEST_URL` (upstream's Cloudflare worker) | only when a parent presses *Submit list to directory* | build property |

Set the properties in `local.properties` or the environment before
`assembleRelease`. Release builds point the update URL at this repo's raw
`version.json`; a build with it blank never phones anywhere for updates. On the
LAN the app also calls the devices it is paired with, and a hub if one is
enrolled (`docs/LAN-API.md`). When a paired device has moved, the app sweeps
its own subnet for that device's identity, on a per-device backoff
(`LanClient.rediscover`).

## The check (run before every commit)

```powershell
.\scripts\check.ps1          # compile, unit tests, worker tests
.\scripts\check.ps1 -Quick   # compile only
```

or on a POSIX shell `scripts/check.sh`. It runs:

0. The source guards (`--guards` / `-Guards` runs only these; no SDK needed).
1. `gradlew assembleDebug` — the app compiles.
2. `gradlew :core:test` — the config model and merge, plain JVM.
3. `gradlew :crawl:test` — the network layer, index and crawler, plain JVM.
4. `gradlew :hub:test` — the container's store, routes, GUI, election, crawl.
5. `gradlew :app:testDebugUnitTest` minus the tests marked LIVE-YOUTUBE in their
   first lines (`ExtractorSmokeTest`, `SingleChannelProbeTest`,
   `HubAllowListLiveTest`: live YouTube; guard 77).
6. `node --test worker/test/*.test.mjs` — the Cloudflare Worker's pure helpers.

CI (`.github/workflows/build.yml`) runs the same on every PR.

## Seeing it run: the emulator loop

Sideloading onto a real TV for every change is slow. The emulator is the
day-to-day loop; the real device is for final checks (playback performance,
remote ergonomics).

```powershell
.\scripts\emu.ps1 boot        # start the AVD "pickwick_phone" (Pixel 6, API 34)
.\scripts\emu.ps1 install     # build debug + adb install -r
.\scripts\emu.ps1 seed        # push a sample config.json with a few channels
.\scripts\emu.ps1 launch      # start MainActivity
.\scripts\emu.ps1 shot home   # screenshot → build/shots/home.png
.\scripts\emu.ps1 tv          # boot the Android TV AVD instead (if created)
```

The emulator window is a normal window on the desktop: click, type, rotate.
Claude drives it the same way through `adb shell input` and reads screenshots.

Creating the AVDs once:

```powershell
avdmanager create avd -n pickwick_phone -k "system-images;android-34;google_apis;x86_64" -d pixel_6
sdkmanager "system-images;android-34;android-tv;x86_64"
avdmanager create avd -n pickwick_tv -k "system-images;android-34;android-tv;x86_64" -d tv_1080p
```

Hardware acceleration: `emulator -accel-check` must say WHPX (or HAXM/AEHD)
is usable. On Windows 11 Home enable *Windows Hypervisor Platform* under
"Turn Windows features on or off" if it isn't.

### Seeding a config without the settings UI

A debug build allows `run-as`, so a config can be dropped straight into the
app's files directory:

```powershell
adb shell run-as io.yosemitekids.app mkdir -p files
adb push scripts\seed-config.json /data/local/tmp/config.json
adb shell run-as io.yosemitekids.app cp /data/local/tmp/config.json files/config.json
adb shell am force-stop io.yosemitekids.app
```

`scripts/seed-config.json` is a small family: three channels (TED-Ed, SciShow Kids, Sesame Street), one
kid with a 15-minute session rule, so the time chip and end cards show up.

### Real devices over Wi-Fi

Wireless debugging (Developer options on the phone/TV) makes `adb install -r`
the whole deploy — no Downloader app, no APK copying. The TV shows up in
`adb devices -l` on its own once enabled; see CLAUDE.md for the quirks.

## The kid page in a browser

Two page-level defects shipped in a fortnight and nothing in the repo could
have caught either: a playlist strip whose one insert missed its anchor, and a
player that sat at 144p with a full buffer. Guard 61 lints that page and
`HubWebTest` tests the shape of what it sends; only a browser runs it.

```bash
./gradlew :hub:smokeHub -PsmokePort=18765 &     # a seeded hub, no network
cd scripts/smoke && npm install && npx playwright install chromium webkit
node smoke.mjs http://127.0.0.1:18765 ada00001 otter sam0000000a [--shots ../../build/shots]
```

`SmokeHub` (in `hub/src/test`) builds the same `HubServer` the image runs with
the election and the crawl left null - the two things `Main` wires that reach
YouTube - and seeds three children (two with a web password, so the picker has
two faces and the hint for whoever is not listed shows), one channel only Sam
may see, one channel pinned on Ada's home, and six more shared channels with
no art and no posters, so a tablet's feed has columns to fill and the Channels
tab shows its initials without a single extra image fetch. It also mints one
DEVICE enrolment the way `/enrol` does and writes its token to `device.token`
beside the data.

The walk runs at 390 x 844 and again at 1024 x 768. Each signs in with a
kid's password; checks that the home, channels, Surprise, a channel page, You
and search all draw, that the pinned card carries its play disc, and that the
page has the phone's shape (108 px faces, icons not emoji in the tabs, search
behind a header button, one feed card a row on a phone and three or more
columns on a tablet, an initial on a channel with no art, no broken poster, no
chip strip on You, the theme chips behind the kid's face); and then asks for
the video this child may not see: it must be refused `403` with a policy
reason, because a `502` would mean the gate let it through and the hub went
looking for a stream. Once, with the device token, it plays a television on
`/watchstate`: a posted heart must reach the You tab, a Watch later added in
the browser must be in what a device pulls, and a newer un-heart must win.
`--shots <dir>` writes each screen at each width. CI runs the same three
commands on every push.

Both walks run in Chromium, or in WebKit - the iPad's engine - with
`SMOKE_BROWSER=webkit` in the environment (`scripts/smoke/engine.mjs`); CI
does both. Restart `smokeHub` between kid walks: the walk leaves hearts and
Watch later behind, and a second one on the same hub fails in any engine.
WebKit here is Safari's layout, CSS and script, not iOS: the hold gesture on
glass, the home-screen install and the Back swipe still need a real iPad.

The parents' console has a walk of its own against the same hub:

```bash
node console.mjs http://127.0.0.1:18765 smoke-admin-token
```

It signs in at phone width (the hub's mark and address on the card, no list
beside the page), widens to 1280px (the list on the left, the page to its
right, the root an overview), sets Ada's pause until a grown-up turns it back
on, renames her and reloads — the line must survive, which is the 10.10 bug
of a whole-profiles patch lifting an open-ended pause, seen from outside —
drags the first home row's handle below the second, and draws the first-run
recovery token from canned replies to check Copy (on a secure origin, and
with the clipboard API taken away) and Download. It puts back everything it
changes, and leaves a shot of every page in `build/shots/d2-web-*.png`. CI
runs it after `smoke.mjs`.

## Icons, banner, store assets

The launcher icon is adaptive (`drawable/ic_launcher_foreground.xml` on
`@color/ic_launcher_background`). TV launchers use the separate 16:9
banner `drawable-*/tv_banner.png` (`android:banner` in the manifest) — a
square icon there is stretched into the row. Regenerate the banner and the
store assets (`docs/store/`: 512×512 icon, 1280×720 feature graphic) after a
logo or colour change:

```bash
java -Djava.awt.headless=true scripts/Banner.java app/src/main/res docs/store
```

## Where things are

`docs/ARCHITECTURE.md` is the map; `docs/LAN-API.md` is the phone↔device
protocol; `docs/FORK-NOTES.md` is what this fork changed and why, plus the
open backlog.

## Claude Code skills

`.claude/skills/` carries repeatable workflows: `yosemite-kids-map` (where to start reading, and what never to read whole),
`yosemite-kids-check` (build+test),
`yosemite-kids-emulator` (boot/install/drive/screenshot), `yosemite-kids-lan-api`
(protocol reference, safe probing), `yosemite-kids-release` (version bump, APK,
version.json). Invoke with `/yosemite-kids-check` etc.
