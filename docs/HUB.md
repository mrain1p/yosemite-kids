# The hub

An always-on peer for the family config. It runs in Docker on anything that
stays powered — a NAS, a Pi on a 64-bit OS, a spare box — holds the same `config.json` the
phones and TVs hold, and merges with them over the existing LAN routes.

It is entirely optional, and it started as one thing: two parents staying in
step without both being home, an edit made on one phone reaching the other
without waiting for a television they both happen to walk past. It has since
become the other place a parent administers the family — a password-protected
page that edits nearly every setting the phone does, rules on the videos the AI
held back, gives bonus minutes, holds the AI key so a second parent never types
it, builds the search index, and keeps five snapshots you can roll back to. A
family that never runs one still loses nothing: every device works alone, and
nothing in the app requires a hub to be present.

**The TVs use it too, with one honest limit.** A television cannot join a hub
itself — its entire parent settings screen is a QR code, so there is nowhere
to type an address — so the phone introduces them: joining a hub also mints a
token for every TV that phone administers and hands it over. From then on the
TV reconciles with the hub directly, using the same code path a phone does.

The limit is **reachability, not convergence** — and the difference matters,
because the paragraph that used to sit here said a television only syncs while
a child is watching it, and that has been false for two rounds. A change made
on the hub reaches a TV three ways now: `POST /sync-now`, the nudge, the moment
the hub's copy moves (only to an address the hub has been told, which it learns
from the device's own calls — a television that has never called cannot be
nudged); `ConfigSyncWorker` on a fifteen-minute floor whether or not anyone has
opened the app; and the sweep in the app itself while it is open. In practice a
rule set on the NAS lands on an awake television in seconds, and is enforced
from that moment, and on a sleeping one within a quarter of an hour of it
waking.

What is still true: while the app is closed the device is not *reachable*.
`LanServer` is built by `MainActivity` and dies with the process, so the
parent's phone shows a sleeping TV as unreachable, "Play on TV" cannot wake it,
and a nudge sent to it lands nowhere — the worker is the floor underneath that.
Fixing it needs a foreground service, which is `docs/ROADMAP.md` §2A.

The hub enrols as an ordinary `PairedDevice` named `Yosemite Kids hub`, and
every sync path that already worked with a TV works with it unchanged — that
is still the design and `docs/archive/PLAN-hub.md` is why. What has changed since that
sentence read "nothing in the app's main source set knows the hub exists" is
that seven files now do: `HubEnrolment` joins one, `SettingsHub` is the screen
that does it, and `PairedDevice.isHub` decides four things a hub must be
treated differently for (no subnet sweep for a box with a fixed address, no
index pushed at a peer that answers 405, its own card rather than a device row,
and what `POST /leave-hub` removes). `isHub` and `secretless` were one flag
until 1.0.7 and are now two, because a hub that holds the API key is still a
hub — see `docs/FORK-NOTES.md`.

## Deploying

CI builds the image only once the gate has passed. When the **Build**
workflow (`.github/workflows/build.yml`: the guards and every test) succeeds
on a push to `main`, `.github/workflows/hub-image.yml` builds the commit it
tested, for `linux/amd64` and `linux/arm64`, and pushes it to GHCR as
`ghcr.io/mrain1p/yosemite-kids-hub:latest` and `:<commit>`. A push whose gate
failed publishes nothing. A push that changed nothing the image is built from
builds nothing either: the commit gets its tag on the image it already has, so
a hub that updates itself is not restarted for a README. The NAS pulls a
finished jar and never compiles anything. The compose file is pull-only.

`linux/arm64` is a Raspberry Pi 3, 4 or 5 on a 64-bit OS and the ARM NAS
models; a 32-bit Pi OS is not built for. The jar inside is the same bytes on
both.

**A fork** publishes under its own name, `ghcr.io/<owner, lowercased>/yosemite-kids-hub`.
The compose file reads the image from `YOSEMITE_KIDS_IMAGE` and falls back to
this repository's, so a fork puts one line in a `.env` beside it rather than
editing the file:

```
YOSEMITE_KIDS_IMAGE=ghcr.io/<owner>/yosemite-kids-hub:latest
```

**Rolling back** is the same line with one commit's tag, then
`docker compose up -d`; delete the line to return to `:latest`. Take the tag
from the list under the package on GitHub (your profile → **Packages** →
`yosemite-kids-hub`), not from `git log`: not every commit has one. The image
runs build one at a time, and GitHub keeps only one waiting behind the one
building, so when pushes land close together the one in the middle is
cancelled and its commit never gets a tag. A hub rolled back behind your
phones is a hub older than they are, and the warning under "Running it"
applies.

### One-time: make the package public

The repository is public, but a GHCR package keeps its own visibility, and
this one was first published while the repo was private. Until it is flipped,
an anonymous pull is refused (`denied` / `authentication required`). On
GitHub: your profile → **Packages** → `yosemite-kids-hub` → **Package
settings** → *Danger Zone* → **Change visibility** → Public. The image holds
only the open source above, no token and no family data, so there is nothing
to protect by keeping it private.

The alternative, if you would rather not: the NAS logs in once with a classic
personal access token carrying the single scope `read:packages`:

```
read -rs -p "Token: " T && echo "$T" | sudo docker login ghcr.io -u <username> --password-stdin; unset T
```

`read -rs` prompts without echoing, so the token reaches neither the shell
history nor the process list. Log in as the same user that runs compose:
Docker keeps credentials per user, and a login as yourself leaves `sudo docker
compose pull` with none.

### Running it

Either as a Container Manager project (DSM 7.2): **Project → Create**, paste
`hub/docker-compose.yml`, pick any folder for the project, **Build**, then
**Run**. Or from a shell, with the compose file wherever you keep it:

```
docker compose -f docker-compose.yml pull
docker compose -f docker-compose.yml up -d
```

Updating is the same two commands. The only path that matters is the volume
line: `/volume2/Docker/yosemite-kids/data:/data` holds everything the hub
keeps:

- `config.json` — the family's configuration;
- `devices.json` — every enrolment, the password record and the recovery
  token;
- `secrets.json` — the AI key;
- `usage.json` — the watch ledger (below);
- `screening.json` — the AI verdicts: every phone's, and the catalogue's that a
  parent's phone screened for the browser, up to 24,000;
- `browsers.json` — every browser claimed for the kid app;
- `kid-history.json`, `kid-searches.json` and `kid-lists/` — a browser
  child's progress, recent searches and saved lists. The lists (bar Up next)
  and the progress travel to every device paired with this hub over
  `/watchstate`, and **Download a backup** carries them and the searches;
  Up next stays here;
- `versions/` — the five-slot rollback ring;
- `search-index/` — the search index, with `playlists/` inside it, and
  `refresh.json`, when the crawl next asks for each finished channel's newest
  page;
- `crawl-paused` — present only while a parent has paused the crawl;
- `config.json.unreadable` — present only after a restore, or a device's
  push, wrote over a `config.json` that would not parse: its bytes, which
  nothing serves;
- `devices.json.unreadable`, `browsers.json.unreadable` — present only after
  the hub had to write over a copy of that file it could not parse (a hand
  edit with a typo, say): the bytes it replaced, which nothing reads.

Keep it, and every enrolled device and the whole configuration survive a move
between projects; lose it, and `config.json` refills from the first device
that syncs, but every device has to enrol again, the password is gone, and a
browser child's history, searches and lists come back only from a backup file
(or, bar the searches, from a device that trades `/watchstate`)
(`docs/HOW-IT-WORKS.md` §10).

`usage.json` is the family's watch ledger — how many minutes each child has
spent, per day, per device. It is deliberately **not** part of `config.json`:
a counter is not a parent's decision, and one living in the synced document
would put every pair of devices through a full merge and re-push once a minute
while anyone was watching, and push the family's change history out of a
thirty-line log in half an hour. Losing it costs nothing but today's shared
total, which the devices re-report as they play. Nothing in the container reads
it to *stop* anybody watching; the hub stores and serves the number, and the
device with the child in front of it decides.

`pull` is quiet about whether it actually moved you, so check afterwards:

```
curl http://<nas>:8765/health
{"ok":true,"version":"1.16.0","configOk":true}
```

`configOk: false` means `config.json` is there and will not parse; every save
is refused until it is fixed (a restore still works — see "When the hub cannot
read its own settings" below).

The same number is on the console's **This hub** card, and both faces act on
it. On the phone, the hub's row on Devices & sync and its card show the
version, amber with *older than this phone* when the hub is behind the phone
looking at it, and a banner over the device list says what that costs. On the
console, a banner names the device and both versions when a phone or a TV
newer than the hub has called it.

Why it matters: the hub never decides the configuration, but it does rewrite
the document — on every save on its page, on a restore, when the AI key is
set, and every six hours on its own while it builds the search index — and it
writes only the fields its build knows. So a hub older than a phone that has
written a newer setting can drop that setting, and the next sync can carry the
loss to every device. New fields are held back a release so that one release
behind is usually survivable, but nothing enforces that; update the hub when
either face says it is behind. Pushing from the phone is not the risk — a push
is merged as JSON and drops nothing the hub holds — so the phone keeps syncing
with an older hub and only warns.

Before the first run as a project, remove the container the old compose
folder started, or the new one fails on the name and the port:

```
docker rm -f yosemite-kids-hub
```

The data on the volume is untouched by that.

### Building on the NAS instead

The fallback when GHCR is unreachable, or for hacking on the hub from the box
itself. The NAS has no `git`; fetch a release's source from GitHub and unpack
it beside `data/`:

```
cd /volume2/Docker/yosemite-kids
curl -L -o src.tar.gz https://github.com/mrain1p/yosemite-kids/archive/refs/tags/v<the version you want>.tar.gz
tar -xzf src.tar.gz --strip-components=1 && rm src.tar.gz
sudo docker build -f hub/Dockerfile -t ghcr.io/mrain1p/yosemite-kids-hub:latest .
docker compose -f hub/docker-compose.yml up -d
```

On an ARM box (a Pi), build with BuildKit — `sudo DOCKER_BUILDKIT=1 docker build …`
— so the jar is compiled natively there. Docker's classic builder (DSM's
default before Docker 23) does not say which platform it is building on, and
the Dockerfile then builds the jar as amd64: right for every x86 NAS, wrong on
ARM.

`sudo` on the build is not optional here. The repo-root `.dockerignore`
allow-lists what the Dockerfile copies (guard 13 keeps it so), but DSM's older
builder still stats every top-level entry while scanning the context, and
`data/` belongs to the container's uid, so the scan stops at
`can't stat '.../data'` for an ordinary user. This document used to claim the
ignore file made `sudo` unnecessary; it does not, on this NAS.

**The first build takes 10 to 20 minutes and prints almost nothing.** Gradle
downloads its own distribution and then the Kotlin compiler, quietly. It is
not stuck; `docker stats` will show it burning CPU. Every build after that is
cached and takes seconds.

Then, either way:

```
docker logs yosemite-kids-hub --tail 20
```

A healthy start looks like this:

```
Data volume /data is writable as uid 10001.
Yosemite Kids hub listening on 8765, data in /data
Devices enrolled: 0
Admin token: <24 hex characters>
No password set yet. Open this hub in a browser and set one — the token above is what claims it.
Nothing enrolled yet. On a phone, add this hub under App, hub & backup.
```

Once a password is set the fourth line becomes `Admin token: not shown, because
a password is set.` — see "The password" below.

Confirm it from another machine on the LAN:

```
curl http://<host>:8765/health          -> {"ok":true,"version":"…","configOk":true}
curl -i http://<host>:8765/status       -> 401, which is correct
```

Besides the pages and their static files, three routes answer a caller
holding nothing at all: `/health` (up, version, whether the config parses),
`/setup` (exactly one key — whether a password has been set) and `/kid/kids`
(the children who have a kid-app password, by name and face; see
`docs/LAN-API.md`). `/enrol` mints a code and grants nothing; `/login`,
`/password`, `/recovery` and `/kid/claim` take a credential in the body and
give nothing without it. A 401 from `/status` is the proof that the LAN cannot
read a family's configuration without a token.

## The password

**First run.** Open `http://<host>:8765/` in a browser on the same network. The
page offers to claim the hub: paste the admin token from the container log
(`docker logs yosemite-kids-hub`), choose a password, and it signs you in. It
then shows a **recovery token, once**, behind an "I have saved it somewhere
safe" box — save it where you keep passwords, not on the hub. Nothing can show
it again. **Copy** puts it on the clipboard where the browser allows that,
which is only on a secure origin (`https://`, or `localhost`); over plain
`http://<host>:8765` it selects the token and says to press Ctrl+C (Cmd+C on a
Mac), and either way it says which happened. **Download a copy** saves
`yosemite-kids-hub-recovery-<host>-<date>.txt`, made by the page itself, with
the hub's address and the date in it: it is a file on that computer, so move
it to where you keep passwords and delete the download. The sign-in card, this
one and the claim card all show the hub's mark and the address you reached it
at, which is the hub's name: with two hubs, or an old bookmark, check it before
typing a password.

You can also sign in with the token and set the password later, from **App, hub
& backup**. Until one is set the page carries a banner saying so, because the
token is printed on every restart and anyone who can read the log can
administer the hub.

**What changes once a password exists:**

- The token stops approving devices. It still signs in, still changes the
  password, still mints a new recovery token — so a leaked log line can no
  longer quietly add a device to your family, only take the hub over visibly,
  by changing the password you meet at your next sign-in.
- It stops being printed. The boot line becomes `Admin token: not shown,
  because a password is set.` To see it for one boot, set
  `YOSEMITE_KIDS_PRINT_ADMIN_TOKEN=1` in the compose file and restart.
- The phone's field renames itself. It asks the hub (`GET /setup`) and says
  "Hub password" instead of "Admin token" — one field either way, because the
  hub decides what matched.

**Changing it.** App, hub & backup → Hub password. The current password (or
your recovery token) is required even though you are already signed in: that
session may be a browser on a kitchen counter. Changing it signs out every
other browser and leaves every enrolled device alone — devices hold their own
enrolment tokens and never see this one.

**Four ways back in, if the password is forgotten.** In the order to try them:

1. The **recovery token** you saved. It is exempt from the lockout below, and
   it both signs in and changes the password.
2. `YOSEMITE_KIDS_ADMIN_TOKEN` in `docker-compose.yml`, if you pinned one. It
   always works and overrides the stored token. With it pinned, the first
   password and "Mint a new recovery token" mint nothing, because a minted
   token could never sign in past the pinned one, and the console says so. If
   you later remove it, mint a new recovery token from the console.
3. Set `YOSEMITE_KIDS_PRINT_ADMIN_TOKEN=1` and restart, if no password had been
   set when the current token was minted — a first set rotates it, so the value
   in an old log is dead.
4. Stop the container and delete the `"password"` object from `/data/devices.json`
   by hand. The hub is then unclaimed again and the page offers to claim it.
   Leave the rest of that file alone: it holds every device's enrolment. If
   the edit leaves the file unreadable (a stray comma), the hub keeps your
   edited copy as `devices.json.unreadable` and starts with a fresh recovery
   token and no enrolments; stop the container, fix that copy, move it back
   over `devices.json` and start again.

There is deliberately **no reset route**. A `/forgot` endpoint on a box whose
stated future is facing the internet is a second front door, and guard 25 fails
the build if one appears.

**The lockout.** Ten wrong secrets and every sign-in is refused — the right one
included — for fifteen minutes, then thirty, then an hour, doubling to six. Any
success clears it. It is counted globally rather than per address, because on a
LAN an attacker picks their own source address. `/approve` shares that counter,
so a phone's "Connect my TVs" with a wrong password stops at the first refusal
rather than spending an attempt per television.

**How it is stored.** PBKDF2-HMAC-SHA256, 210 000 iterations, a 16-byte salt,
under `password` in `devices.json`. The plaintext is never written. That is not
because the file is a secure place — anyone who can read it already holds every
device token and the recovery token beside it, and the hub is over — but
because families reuse a password, and this volume gets backed up to cloud
drives. Measure the first verify on your own NAS: on a low-power box a sign-in
should still be well under a second.

## The admin GUI

Open `http://<host>:8765/` in a browser on the same network and sign in with
your hub password — or, before you have set one, the admin token from the log.
From there you can manage channels and blocked videos, rule on the videos the
AI is holding back, see and remove devices (each with its kind and when it last
called, to the hour), give a kid bonus minutes, turn a kid's or everyone's
watching off until midnight or until you turn it back on, see which screens
are signed in to watch (named by kind, "Ada's iPad"), set or change the
password, and see what the hub holds.

It opens on a home page rather than a row of tabs: the kids at the top with
what each one's rules currently say, two status tiles, then the settings
grouped, each row's second line stating what that page says right now. A kid
and a device are each a page of their own — `#/kids/<id>`, `#/devices/<ref>` —
and the browser's Back button is what comes out of them, because when this is
installed on a phone Back is the only navigation there is.

On a screen 1000 px wide or more (a laptop, or a tablet held sideways) it is
two panes instead: the kids and the two groups of settings rows stay on the
left, with the open page's row marked, and the page sits to their right,
pairing its cards. The home becomes an **Overview** (the two tiles, Everyone at
once and the last ten changes), and the hub's mark in the header goes back to
it. A kid's page puts who they are, their password and their blocked times in
one column and tonight and the rules in the other; Channels puts the paste box
beside the list it adds to. Narrower than that nothing moves: it is the
phone's single column, in the phone's order.

The sentences on those rows, the pause lines and the hints are the phone's
own: the hub builds them from `SettingsLines` in :core and the page only
draws them, so the two faces cannot word one state two ways. A kid's page
picks the kid's picture and colour from the phone's set and an age from the
range the AI screener judges against; a channel's rate offers the phone's
rates and no others. Blocked videos are listed on **Content screening**,
beside the review queue, as they are on the phone.

The **change feed** at the bottom of the home page is the same feed the phone
shows under Recent changes, in the same sentences. Nothing on the hub computes
it: every stamped edit and every merge writes a line, the lines ride inside the
config, and the last thirty arrive here with the next sync. A setting says what
it became ("turned autoplay off", "set TV picture quality to 720p"), one line
each, and a pause says whose and until when. So "why did the TV
change?" is answerable on the box in the cupboard as well as on a phone that
happens to be in the house.

Bonus minutes and the pause are worth one sentence about *when* they land,
because the hub is not a phone. A phone calls each device it can see, so a
television that is awake stops or gains time as the parent's thumb comes off
the button. The hub calls nothing: it holds no credential on any device by
design, so it writes the change into the family config and tells the devices
their copy has moved. Everything awake with the app open takes it in seconds;
everything else takes it the next time it opens. The card on the page says
this too, in those words — a parent standing in the doorway should not have to
come here to find out whether the television has heard yet.

The status page names every setting that exists on the phone and is not here
yet, so "can I do this on the NAS?" is answerable without guessing. That list
comes from `SettingsSurface` in `:core`, which is the same list the build
checks — a page cannot exist without an entry, and an entry cannot claim to be
built without a page.

Most of what you see is drawn from that manifest rather than written out here.
`SettingsSurface` declares each control once — its words, how it is drawn, its
range, and the config key it writes — `GET /api/state` ships the ones this face
is expected to have, and `renderControl` in `index.html` builds them. So a new
switch on the phone appears on the hub from one declaration, and the two faces
cannot call the same rule by two different names. A handful of controls are too
particular for that (the channel list, the device rows, the blocked-times
editor); those are hand-written and marked `data-control="<id>"`, which is how
guard 26 tells a control that was built from one that was only claimed.

The **Add channels** card asks who the channels are for before you paste,
once the family has two or more kids: Everyone, or the kids you tap.
Everyone includes kids you add later. It is the same question the phone's
add sheet asks, answered by the same rule on the hub, so a paste of fifty
channels for one child lands for that child and no one else. A kid you
picked who has been removed in the meantime is dropped from the answer. If
every kid you picked has been removed, nothing is added and the card asks
you to choose again — it never quietly widens the list to everyone.

### Waiting for your OK

*Content screening* carries the same review queue the phone has: the videos the
AI held back, the ones it blocked, and Allow or Block for the family or for one
child at a time. A ruling made here is an ordinary config edit — it reaches
every device on its next sync, the same way a channel or a bedtime does.
The videos you blocked yourself are listed there too, under *Blocked videos*,
beside the queue as on the phone (they used to sit at the foot of *Channels &
playlists*), each with Unblock.

The per-child chips show what is in force, so a video the whole family has
blocked shows every child under *Block for*. Pressing a pressed chip takes
that child back off. The hub works out what your press means by the rule
the phone uses, so the two never disagree. Allowing one child a video the
family blocked keeps it blocked for each of the others by name. A child you
add later is not on that list, so for them it is up to screening, and the
card says so.

The hub can show this because it holds verdicts now. Every phone pushes what it
has screened to every peer it is paired with on every sweep, the hub included,
and a verdict entry carries the video's title, its channel, a thumbnail and the
AI's own sentence about why it stopped it. That is the whole card, so the hub
needs no copy of the family's feed to draw one. It is also why the queue is
empty on a hub nobody has synced with yet, and why it fills up on its own once
a phone has.

The "still being screened" count is the one each face measures against what
it holds. The phone's is its cached feed. The hub's is its own catalogue, on
the card *The hub's catalogue* below the queue: how many indexed videos the
browser cannot show yet because no verdict covers them, which phone is
screening them and when it last asked, or that nobody is. With screening on,
the browser shows a video only once a verdict clears it, and this box mints
none: a parent's phone asks the hub for the unscreened videos, screens them
with its own key and sends the verdicts back (`GET /index-unscreened` in
`docs/LAN-API.md`). It does that only where a parent turned it on, on that
phone: *Content screening* → *Also screen the hub's catalogue*. Before you
turn it on, the switch says how many videos wait and roughly how many calls
that is; after, what the last week cost, in calls, videos and tokens. It is
at most thirty videos every fifteen minutes, about 96 calls a day, until
every video has a verdict, and changing your rules starts it again. A video
handed out three times in a day with no answer waits a day before it is
offered again, and the hub stops offering any once it holds 20,000 verdicts.
The card and the phone say the same sentences, written once for both.

A household with no Android phone has nothing to screen the catalogue with
yet: the hub screening it with a host its operator names is designed
(`docs/ROADMAP.md` §10.5) and not built.

**This page makes third-party requests, and it is the only page here that
does.** The thumbnails are loaded by *your browser*, directly from YouTube's
image CDN, using URLs a device recorded with the verdict. The hub is not in
that fetch — it asks YouTube for nothing on this path, and the container's own
outbound allow-list is unchanged. The requests carry no referrer and no cookie
this page sets, so YouTube learns that some browser asked for some thumbnails
and nothing about your family. If the NAS has no outbound access, or you would
rather your browser did not talk to YouTube at all, the page still works — the
thumbnails simply do not appear, and every ruling is still a title, a channel
and a reason.

### The AI key

The key for the AI that screens videos can live on this box. Set it on
*Content screening*, and every parent's phone that joins this hub is given it
on its next sync — which is the point: screening works for the whole household
without each parent finding the key and typing it again.

**It is stored in plain text**, in `/data/secrets.json`, and there is no honest
way around that. A phone keeps its copy in a Keystore-backed store that the
hardware itself unlocks; a NAS has no such thing, and this container has no
secret of its own to derive one from — a key encrypted with something sitting
on the same volume protects against nothing. So the file is owner-only where
the filesystem allows it (a Synology bind mount often does not, see
*Permissions* below) and that is the whole of it. Anything running as root on
the NAS can read it, so can anything else sharing the bind mount, and so can
whoever holds a backup of that folder.

What follows from that, practically:

- **Use a separate key for this, with a spending cap.** Providers let you mint
  more than one. A key that can only ever spend a few pounds a month is a very
  different thing to lose than the one your other projects use.
- **"Someone got into the NAS" means "rotate the key".** Not "check whether
  they found it" — assume they did, mint a new one, and paste it into
  *Replace the key*. That is one action and it is over.
- **The page never shows it back.** Once set, all it will tell you is the last
  four characters, which is enough to answer "is this the one I pasted?" and
  nothing else. There is no way to read the key out of the GUI, and that is
  deliberate: a field that rendered it would put the value into a browser, its
  autofill, and every screenshot of the page.

Two things it is **not**. It is not in `config.json`, so it is not in the five
snapshots under `versions/`, not in `GET /api/state`, and not in the backup you
download — `HubStoreTest` asserts each of those at every depth. And it is not
given to kid devices: `GET /config` puts it back only for an enrolment the
approver recorded as a parent's phone. A television gets its key from a
parent's phone, as it always has.

Holding the key does not let the hub *call* the AI, and nothing here changed
that. The screener runs on the devices; the hub still reaches exactly two
things — YouTube through `:crawl`'s allow-listed client, and the devices'
`/sync-now` — and guard 7 is untouched by this feature. Whether the hub should
ever screen is a separate decision with its own record.

Rotating is also the one place the merge could have quietly beaten you. The key
is resolved between peers by the `ai` unit's stamp, so setting one here moves
that stamp deliberately: without it, a rotation typed on the NAS and the old
key still held by a television that slept through it would be a tie, broken by
string order, and about half of all rotations would lose to the key they
replaced. Screening would keep working the whole time and the bill would be the
only symptom.

### Backups

*App, hub & backup* has two different things with similar names, and the
difference matters on the day you need one.

**Version history** is the hub's own five-slot ring, kept automatically each
time the settings change. It is for undoing something you just did.

**Download a backup** is one file you keep somewhere that is not this NAS. It
is the same envelope the phone's own export writes, so the file opens on a
phone — which on the day the NAS is gone is the only thing left to open it
with. It carries no API key: the hub strips secrets on every write, so what is
served is what is on disk, and a test asserts that at every depth of the file.
It carries the settings and what each kid's browser holds: favorites, watch
later, hearted channels and history, in the same form the devices trade them
over `/watchstate`, and the recent searches. Restoring it merges the lists
and history with what is here, the way a sync does, so a video a child
removed since the backup stays removed; a kid's searches are filled in only
where this hub has none, because they carry no dates to merge by. A phone's
file restores here the same way, its kids' lists and history included.

Not in it, each for a reason: the password and the devices that joined (a
credential stays on the box it was set on; each device joins again), the
browsers claimed for the kid app (each is claimed again), AI verdicts (up
to 24,000 of them; the catalogue is screened again at the usual pace),
the search index (rebuilt by the
crawl) and Up next (tonight, on this screen).

Restoring either one is a **deliberate edit, never a file copy**, and the
distinction is not cosmetic. A restored document carries the stamps it had when
it was taken, so writing those bytes would hand every peer that has edited
since a newer stamp than yours: the restore would quietly undo itself on the
next sync, and the tombstones this hub had learned would go with it — meaning
every channel anyone had removed would come back. So a restore is applied as a
fresh change on top of what is here now. It outranks every device, its
deletions propagate, and a co-parent's bookkeeping survives it.

**When the hub cannot read its own settings** (the console's red "cannot read
its settings" banner, `configOk: false` on `/health`), every save on the
console is refused, but a restore still works — it is the way out. There is no
"what is here now" to apply it on top of, so it is applied on top of the newest
version in the history that still reads. That version can be up to one burst of
edits older than what the hub last held, and anything changed after it is
something the hub has no record of: unless the backup you restored changes it
too, it comes back when your devices next sync. That is more than the channels
and kids a phone added — a raised time limit, a video that was unblocked, a PIN
that was removed come back the same way. If no version in the history reads (a
new hub, or a volume moved without `versions/`), the restore is written as the
backup itself, with the stamps it was taken with: the hub rejoins the family as
that old copy, and anything your devices changed after the backup was taken
wins on their next sync. The console says so after the restore; check the
channels, the kids, the rules and the blocked videos, and set again anything
you did not want.

**Download a backup** still works on that day, which is when you most want a
file. The hub cannot hand out what it cannot read, so it hands out the newest
version in the history that still reads (the same one a restore is applied on
top of), and the card says when that version is from. If no version reads
either, it says there is nothing to download and points you at restoring a
phone's file.

A device's push is the other way out, and it is not refused: a phone that saves
while the hub cannot read its file sends its whole document, and the hub takes
it. Either way the file that would not parse is kept beside the new one as
`config.json.unreadable` — often it is one typo from readable, and nothing
serves it or copies it anywhere.

Notes on the session:

- It lives in memory. Restarting the hub signs everyone out. That is
  deliberate: a bearer credential never lands on the volume.
- Sign-in is throttled, and the lockout escalates. See "The password" above.
- The API key **is** editable here now, and what that costs is written out
  under "The AI key" below. Read it before you paste one in.

### Installing it on a phone

The admin GUI is a progressive web app: a manifest, an icon and a service
worker that caches the page shell — and only the shell. Nothing under
`/api` is ever cached, because a browser's cache outlives the session and
the sign-out, and everything there is the family's configuration.

**On iPhone or iPad**, over plain `http://<nas>:8765`, Safari's *Share →
Add to Home Screen* already gives an icon that opens in its own window with
no address bar.

**On Android**, Chrome offers to install an app only from a secure origin.
Over plain http you get an ordinary bookmark, and the service worker does not
register at all. To get the real thing, front the hub with the reverse proxy
already on this NAS: a host such as `kids.<your domain>` with a certificate,
forwarding to `192.168.1.245:8765`. The GUI's same-origin check compares the
`Origin` header's host with `Host`, both of which the proxy passes through,
so nothing in the hub needs to change. Then open that address and use
*Install app*.

Either way the page behaves identically; installing buys the home-screen
icon, the app window, and a shell that still loads and says "can't reach the
hub" when the container is down instead of a browser error page.

The icons are generated, not drawn: `node scripts/make-hub-icons.js
hub/src/main/resources/web` rewrites them, deterministically, so re-running
it without an edit produces no diff.

## The port — one, and where everything is on it

The hub publishes **8765**, and everything is on it: the parents' console at
`/`, every device's sync, and the kid app at **`/kid`**. Both sides of the
`ports:` line in `docker-compose.yml` read the same variable
(`YOSEMITE_KIDS_PORT`), so the pair cannot drift — publishing one port while
the process listens on another gives a container that is running, healthy and
unreachable, and the health check does not catch it because it runs inside
the container.

To move it, put `YOSEMITE_KIDS_PORT=9000` in a `.env` beside the compose
file. Then use that port when connecting a phone, because the app assumes
8765. **If your compose file still publishes a second port** (older versions
had the kid app on a port of its own), delete that line: nothing listens there any more.

**What keeps a child's page away from the console, now that they share an
address.** Not the port — the credentials. The parents' session is a header
the console's own script attaches to each call, never a cookie, so nothing a
browser does on its own carries it: a page a child opened cannot spend it
against `/api/config`, because the browser has nothing to attach. The kid's
cookie is scoped to `/kid/`, so the browser never presents it on the console's
side, and the console never reads it. The build fails if either half slips
(guards 57 and 59), and `HubKidBoundaryTest` asks the hub over sockets that a
kid cookie is nothing on an admin route and a session is nothing on a kid
route. A reverse proxy in front of this hub can therefore serve it under one
hostname, paths and all.

It no longer uses host networking. The hub is a plain server that devices dial
by IP; it never broadcasts or discovers, so host mode bought nothing and cost
the isolation.

## Never route the hub through a VPN

Written down rather than left to instinct, because `gluetun` is already on
this NAS and putting a container behind it is a two-line change that looks
like a tidy-up.

The hub talks to YouTube to build the search index, and — once a browser can
watch — to resolve a stream. A residential address is treated leniently for
that. A commercial VPN's exit is a data-centre address, and data-centre
addresses are treated far worse: challenges, captchas, and extraction that
simply stops working. It is the single easiest way to turn the bot-detection
risk in `ROADMAP.md` §K from a thing to be careful about into a thing that
has happened.

Nothing enforces this — the hub cannot see its own egress path — so it is a
rule for whoever edits the compose file. If extraction breaks shortly after a
networking change, look here first, and remember that a ban and an extractor
that needs updating look identical from inside the container (`scripts/upstream.*`
exists for exactly that reason).

## Connecting a phone

On the phone: Settings, then Devices, then the hub section. Enter the address
(`192.168.1.245:8765`) and the hub's secret — the field says which one it wants,
because the phone asks the hub (`GET /setup`) as soon as the address is typed:
"Hub password" once one is set, "Admin token" until then. It is one field
either way; the hub checks the password and the recovery token against the same
header and decides which matched. The phone keeps neither — what it stores is
the per-device enrolment token the hub hands back.

The phone will not connect if the hub is refusing sign-ins: it reports the wait
rather than the address being wrong, and it stops at the first refused secret
instead of spending an attempt per television.

To pin the token instead of reading it from the log each time, set
`YOSEMITE_KIDS_ADMIN_TOKEN` in `docker-compose.yml`. That value always works,
password or no password, which makes it the way back in if the password is
forgotten. It is then the recovery token: setting the first password shows no
new one, and the console offers none to mint, because the pinned value
overrides anything the hub could store. If you later remove it, mint a new
recovery token from the console; the password keeps working throughout.

**Removing a hub, or a phone from it.** On the phone, the hub's card →
Remove (or the hub's page → Disconnect). With televisions paired it asks
**Stop using it everywhere** or **Just this phone**. "Everywhere" tells each
television this phone manages to leave the hub first, and each one takes
itself off with the token the hub gave it; one that is switched off is told
the next time it answers. "Just this phone" is for a co-parent's own phone and
leaves the televisions on the hub. Either way the phone then takes itself off
(`POST /unenrol`), the hub's Devices page loses it and names it in the Device
log, and the phone says what happened ("Told 2 of 3 devices…"). Other parents'
phones stay until they disconnect too. A hub older than the phone does not
have that route and keeps the phone listed (the phone says so), and a
television older than the phone leaves its row behind; remove either on the
Devices page, where each shows when it last called. Removing a device there is
the other way round: the phone then reads "No longer knows this phone" for the
hub and rejoins in place from the hub card with the password, and a television
the console removed is introduced again by "Connect my TVs". A phone the hub
lists as a kid's device (one enrolled before kinds existed) is offered the
same Rejoin, as a parent, so the hub starts handing it the AI key.

## The search index

Since 1.0.5 the hub builds the search index — every channel's full list of
videos, so search on a TV answers without asking YouTube — instead of the
parent's phone. It lives under `/data/search-index` beside `config.json`, so
the volume you already back up carries it.

How it takes the job over, and gives it back:

- A device that pulls the index from the hub sends `X-Index-Pull: 1` on
  `GET /index-status`; the hub remembers that per device for a day
  (`HubTokens.armed`). Devices from 1.0.5 pull on every sync.
- Every 15 minutes the hub runs the election (`HubMaster`, rules in `:core`
  `MasterElection`). While armed, it claims the slot — from nobody, or from a
  phone — after a probe proves YouTube answers from the NAS. The phone's
  worker sees the token is not its own and stops crawling.
- The holder re-touches the master stamp every 6 hours. A stamp older than a
  day means the slot is vacant, so a hub that is off for a day hands the job
  back to the first parent phone that syncs; when the hub returns and a device
  pulls again, it takes it back.
- A hub nobody has pulled from for a day stops heartbeating on purpose, so a
  fleet that reverted to older builds gets its phone back as builder.

The crawl (`HubCrawl`) is the same 60-page, 4-seconds-apart batch the phone
ran, on one thread: a minute after the container starts, then fifteen minutes
after each run ends — a fixed delay, so a long run never overlaps the next.
Consecutive failed runs back off,
doubling from 15 minutes to 6 hours, so a NAS address YouTube has walled is
not hammered. A channel YouTube itself refuses — deleted, terminated, a playlist
that no longer exists — is **not** a failed run: the crawl marks it gone, leaves
it alone for a day, logs one line, and the Channels page says so beside the
row (*Not on YouTube*) in YouTube's own words. The videos already listed stay
until you remove it. (Before 1.9.0 one dead channel failed every run and
backed the whole crawl off for hours.) The **Search index** card, on the
console's *App, hub & backup* page, shows who builds the index, how far it
is, the last crawl, any channel that is gone, and whether any device is
pulling. After a run that did not fail, the same thread asks for **page 1 of
every finished channel** (`RefreshRun`), so a channel the crawl finished
keeps gaining its new uploads in the browser: at most four a run, each once
a day (every other day for a channel with no playlists, weekly for a
playlist you added yourself), merged on top. Then it indexes **playlists**
for the browser (`PlaylistCrawlRun`): each channel's first twenty, the first
page of each, with what is left of twelve fetches a run once the refresh has
had its four, at the same four-second pacing. A listing is taken again
weekly, or when the refresh has just seen the channel upload and it holds
three or more playlists, and a playlist is read again only when its count
moved or after a month. That is what pays for the refresh: a tick asks
YouTube for no more than before, and a day for less. Their lines are
appended to the crawl's in the log, and a refresh that meets a bot wall
backs the hub off like a failed crawl.
While a child is watching in a browser (a beat inside the last two minutes)
the whole pass skips its tick and says so — a video that stalls is worse
than an index finished a quarter of an hour later. The card counts the turns
skipped, and after eight in a row (about two hours) the crawl takes one small
turn anyway, twelve index pages with no refresh and no playlists, so a
channel added during an evening of watching still fills in. The card has a
**Pause the crawl** switch (a file on the volume, so it holds across
restarts) and, when the last run failed, says what to do about it: usually
the extractor needs an update, so pull a newer image; if the newest image
still fails on every run, pause for a day.

The container reaches exactly two things on the network: YouTube, through a
client whose host allow-list is armed at startup, and the devices' `/sync-now`.
Guard 7 in `scripts/check.*` fails the build on anything else.

`mem_limit` in the compose file is 384m, and **it is an estimate, not a
measurement.** It was raised from 256m when the crawl moved here, because a
batch holds NewPipe's parsed pages and one source's whole video list, and the
JVM takes half the limit as heap (`-XX:MaxRAMPercentage=50`); the hub also
keeps each channel's parsed index file until the file changes (up to 100,000
rows, about 50 MB, least recently read out first) instead of parsing the whole
catalogue on every request and every 2 MB chunk a browser plays. Nobody has
yet recorded a real family's first full crawl. To measure it on your box,
during the first full crawl (the **Search index** card above says how far it
has got):

```
docker stats --no-stream yosemite-kids-hub
docker exec yosemite-kids-hub cat /sys/fs/cgroup/memory.peak
docker exec yosemite-kids-hub cat /sys/fs/cgroup/memory/memory.max_usage_in_bytes
```

The first is now; the others are the peak since the container started, in
bytes, and only one of them answers: `memory.peak` on cgroup v2 with a recent
kernel, `memory.max_usage_in_bytes` on cgroup v1, which is what DSM 7 runs. If
a crawl ever restarts the container, `docker inspect -f '{{.State.OOMKilled}}'
yosemite-kids-hub` says `true`: raise `mem_limit`. When someone has measured
it, the number belongs here with the date, the number of channels and the
image version, and the compose comment loses the word "estimate".

## Letting a browser watch

An iPad, a laptop, an old Android tablet — anything with a browser and no app
— can watch, at the hub's kid address: **`http://<nas>:8765/kid`**. Nothing
is installed and no account exists. There are two ways in, and neither is a
code to type.

**By QR.** On the console: **Devices → Watch in a browser**. Tap a child's
name and the hub mints a one-shot code, good for ten minutes and for one
browser, and shows it as a QR. Point the tablet's camera at it: the URL it
holds opens the kid page already signed in as that child. (A device with no
camera opens the link the card prints under the QR, which is the same URL.)

**By password.** On the child's page — on the phone under *Kids*, or on the
console — set them a **password for the kid app**: at least four characters,
theirs rather than yours, and it opens nothing but their own shelves. From
then on the kid page's **"Who's watching?"** screen shows their avatar; they
tap it and type their password. The password is one field of the family
config, so setting it on the phone reaches the hub and setting it on the hub
reaches the phone, and what is stored anywhere is the derived record, never
the password. Five wrong answers close that child's door for a minute,
doubling to fifteen, and touch nobody else.

Either way, that browser now carries a cookie for six months and plays as
**that child**, under that child's blocks, bedtime and daily budget. It
cannot become another child: the credential carries the profile, and there is
no parameter on any request that names one.

A bedtime or a daily budget needs the family's **home time zone**, because
this container's clock is not the household's: until one is named the hub
refuses that child's plays rather than guess. The console says so on every
page, names the children it affects, and offers this browser's own zone in one
click; the Kids page has the same control, with a list of every zone.

**What that browser can and cannot do.** It can see that child's home screen,
search it, and play from it. It cannot reach the console, the family's
configuration, the backup, the AI key, or any device route: the parents'
session is a header the console attaches and never a cookie, so the kid page
has nothing to present there, and the kid's own cookie is scoped to `/kid/`
and never arrives anywhere else. It also cannot lock you out: a child
mistyping a password all afternoon does nothing at all to your sign-in, which
is a separate counter on purpose.

**Losing a tablet.** Devices → Watch in a browser → Remove, beside that
browser. It stops on that browser's next request. Deleting the child's profile
is not the same thing and does not do it for you.

## When something goes wrong on a device

The hub is the one thing in the house that keeps a log, so the devices tell
it. Every warning and error the app logs — a channel that would not warm, a
sync merge it could not read, a video that would not play, a crash — goes
into a small ring on that device (`Diag`, sixty entries, its own file, never
the config), and the next time the device's sweep reaches the hub it drains
the ring into `POST /report`. There is no timer and nothing is sent that is
not a failure: no minutes, no titles, nothing about what was watched. A television
that could not reach the hub all afternoon says so the moment it can.

The kid page does the same for itself: a script error, an unhandled promise,
or a video the hub answered with a 5xx goes to `POST /kid/report`, a handful
per page load and then it stops.

Each entry lands in two places at once:

- **The container log.** One line per entry, beside the hub's own:
  `report device Living room TV (tv 1.8.0) [warn] warm UCabc failed — SocketTimeout`.
  `docker logs yosemite-kids-hub` (or Container Manager's log tab) is the
  half that survives a restart.
- **The console.** Devices → **Device log**: the same lines, newest first,
  three hundred at most, in memory. A restart clears this card and keeps the
  log — the right way round for a trail whose unit is "this afternoon".

Levels are `warn`, `error`, `crash` (the app died; the line names the
exception and the first frame in the app) and, from a browser, whatever the
page said. A device that has never contacted a hub keeps its ring and nobody
reads it; a family with no hub loses nothing they had.

**What the page looks like.** The same home screen the television and the
phone draw: the pinned hero a parent chose, the channel rail, Keep watching,
More like what you watch (while its switch is on), the video feed and Watched
lately — in that order, because the order comes from the same shared list all
three faces read. Tapping a channel opens its page; the search box searches
only what that child may see, ranked the way the app ranks it. When a video
ends, the next in the child's Up next — or, with the parent's autoplay on, the
channel's next unwatched video — counts down on a six-second card with Play
now and Not now, as on the television; at a bedtime or a break the card is the
hub's sentence instead. A video resumes where they left it, the
minutes left today sit in the corner and turn amber under five, and a refusal
says which refusal it is — bedtime, out of time, a parent blocked this — in the
hub's own words rather than as a video that silently will not start.

The colours are the child's: whichever of Dark, Light and their own colour the
palette button in the corner is set to, computed by the same code that themes
the Android app. That choice lives in that browser, like the same switch on a
phone lives on the phone.

## Video in a browser — and the quality ceiling

`GET /kid/media?v=<id>` serves a video's bytes to a browser. Whose
rules apply comes from the browser's claim cookie, never from the URL — a
child who could name the kid could name their older sibling and watch on their
bedtime and their budget.

**The hub carries the bytes; it does not redirect.** That is the expensive
choice and it is deliberate, for two separate reasons:

- googlevideo throttles a plain progressive GET — and an RFC-7233 `Range:`
  header on an un-parameterised URL — to roughly playback speed. The form
  served at link speed is a `range=<start>-<end>` **query** parameter with
  `rn=` numbering. A browser's `<video>` can only emit the header, so a
  browser sent straight to Google gets the slow path and stalls. The hub reads
  the header and asks upstream in the query form (`StreamChunker` in `:crawl`,
  the same code the television's player uses — guard 56 keeps it one copy).
- A redirect cannot be taken back. Once a child's browser holds a googlevideo
  URL, Google serves it for hours and a parent blocking the video mid-play is
  talking to nobody. Because the hub is in the path, `HubPolicy.mayPlay` is
  asked again **on every 2 MB chunk**, so a block, a pause or a budget hitting
  zero stops a video that is already running.

**One host had to be added for this to work at all.** NewPipe's player request
— the call that turns a video id into a stream URL — goes to
`youtubei.googleapis.com`, which was not on this container's outbound
allow-list, so `GET /media` answered `502 {"error":"resolve-failed"}` naming
the refused host. Everything else the hub does reaches
`www.youtube.com/youtubei/v1/`, which is why the crawl always worked and this
did not. It is now one entry in `Http.HUB_HOSTS` and in guard 7's list in both
gate scripts — named in full rather than as `googleapis.com`, which would have
admitted every Google API there is. That list is still the whole statement of
what this box on your network may dial, and widening it stays a decision
somebody makes on purpose.

**HD in a browser, since 1.11.0; 360p as the floor.** HD on YouTube means
separate video-only and audio-only tracks merged at playback. ExoPlayer does
that in the app; a plain `<video>` cannot, and Media Source Extensions can
given a manifest, so the hub writes one (`HubDash`, `GET /kid/dash`) and the
kid page plays it through dash.js, served from the hub's own origin. Every
URL inside that manifest is `/kid/media?v=…&s=<itag>` — the same proxy, the
same per-chunk gate, so a block still lands mid-video at 1080p. mp4 renditions
only (Safari plays no WebM), up to 1080p (`HubDash.MAX_HEIGHT`): on a tablet
held close 1080p is plenty and above it the bytes double for nothing. A
browser without media sources, a video with no mp4 pair
(`502 no-dash-streams`), or any error at all falls back to the muxed
progressive stream, which YouTube caps around 360p — the same video,
smaller, never nothing. A video with no muxed stream either is refused with a
named reason (`no-muxed-stream`, `no-stream-length`, `age-restricted`,
`resolve-failed`) rather than served as something that will not decode.

**Three streams at once**, on threads of their own. A proxied stream holds its
thread for as long as the browser reads, so on the small pool the rest of a
listener answers on, two children watching would starve everything else it
does. `/media` therefore has its own executor and a hard cap
(`HubKidServer.MAX_CONCURRENT_STREAMS`); a fourth stream gets `503` with
`Retry-After`, never a queue.
A rendition request on the HD path (`s=`) is not a stream: it holds a thread
for a moment, so it runs on a wider pool and slots of its own
(`HubKidServer.MAX_CONCURRENT_SEGMENTS`) and never counts against the three.

**One reply carries 2 MB.** Not a throttle — a browser simply asks for the next
span, which is how every segmented server works. It is there because
`com.sun.net.httpserver` **does not close a fixed-length response that was
under-written**: declare `Content-Length: 1000`, write 100 bytes, close the
exchange, and the socket stays open until the client's own read timeout. On
this route that would be exactly what a child sees when a parent blocks a video
mid-play — a stopped video looking like a frozen one. Capping every reply means
a reply is always finished, and the rules are re-asked between them.

**What it costs this box.** Every byte a child watches crosses the NAS twice —
in from Google, out to the tablet — so the uplink and the container's CPU are
now in the playback path in a way they never were for a television. Measure
before assuming: with the hub running,

```
curl -s -o /dev/null -w '%{speed_download} B/s  %{http_code}\n' \
  -H 'Cookie: yk_kid=<from a claimed browser>' -H 'Range: bytes=0-2097151' \
  http://<nas>:8765/kid/media?v=<video id>
```

A 360p stream needs roughly 0.5–1 Mbit/s (60–125 kB/s) sustained; 720p about 2.5 Mbit/s and 1080p about 4–6, and dash.js drops a step when the link cannot keep up.

Measured on a development machine (not the NAS) against a 28.5 MB muxed
stream, 2026-09-08: **10.1–11.3 MB/s per 2 MB span** and 10.2 MB/s for the
whole file in one reply — 80 to 90 Mbit/s, roughly a hundred times what
playback needs. With three streams in flight, `GET /health` still answered in
under 3 ms and the admin page's `/api/state` in 26 ms. Repeat this on the NAS
before trusting it there: that box has a slower processor and shares its uplink
with everything else it does.

## Permissions — read this if the container restarts in a loop

**Symptom.** `docker ps` shows `Restarting`, and the log repeats a
`FileNotFoundException` on `/data/devices.json.tmp` (or `config.json.tmp`)
every few seconds, with no admin token anywhere in it.

**Cause.** `/data` is a bind mount. The image creates and chowns that folder at
build time, and the mount lands on top of all of it — so the folder's real
ownership and mode are the host's.

On a Synology shared folder this bites in a way that looks impossible. The
folder shows as:

```
d---------+ 2 10001 10001 4096 /volume2/Docker/yosemite-kids/data
```

Mode `000`, with a `+` marking an ACL. The owner is correct and the owner is
still denied, because the POSIX bits grant nothing to anyone; root writes only
because root bypasses the check. A `chown` therefore changes nothing at all,
which is what makes the failure so confusing — the ownership already looks
right.

**Fix.** The container repairs this itself now: `hub/docker-entrypoint.sh`
starts as root, tries each candidate identity by actually writing a file, and
only hands over to the JVM once one of them worked. If you are on an older
image, do it by hand:

```
sudo chmod 770 /volume2/Docker/yosemite-kids/data
sudo docker restart yosemite-kids-hub
```

If the mode reverts to `d---------+`, the share's ACL is re-imposing it. Then
either drop the ACL on that folder with `/usr/syno/bin/synoacltool -del`, or
pin `user: "<your uid>:<your gid>"` in `docker-compose.yml` so the container
runs as an account the ACL already permits — `id -u` gives you the number.
Note that pinning a uid the ACL does not name will not help; running as the
folder's owner is not enough when the mode is 000.

As a last resort, `YOSEMITE_KIDS_ALLOW_ROOT=1` runs the hub as root. It works
everywhere. It is not the fix, and the container says so in the log.

## Why the container starts as root

It drops to uid 10001 with `setpriv` before the JVM is exec'd, so nothing the
hub itself does runs privileged. The brief root phase exists only to repair
the volume, which is exactly the thing an unprivileged process cannot do.

`setpriv` rather than `su` or `gosu`: it execs in place, so the JVM stays PID 1
and receives `docker stop`'s SIGTERM directly. A forking `su` would leave the
hub with no signal handling and a ten-second kill on every restart — and a
write in flight then means a truncated `config.json`, which is the file every
device would sync *from*.

A `USER` instruction in the Dockerfile would start the container unprivileged
and make the repair impossible. `scripts/check.ps1` and `scripts/check.sh`
fail the build if one appears.

## Line endings

Every shell script here must have LF endings. A CRLF script has a shebang
ending in a carriage return, which the kernel cannot resolve, and the error is
`not found` for a file that is plainly present. This cost half an hour on
`gradlew` during the first container build. `.gitattributes` pins it, the
Dockerfile strips CR defensively, and the check scripts fail on any tracked
`.sh` that acquires them.
