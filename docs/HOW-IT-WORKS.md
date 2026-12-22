# How Yosemite Kids works, end to end

The other documents each own one slice: `ARCHITECTURE.md` says which file,
`LAN-API.md` says which route, `HUB.md` says how the container is deployed,
`SETUP.md` says what a parent presses. This one follows the *things* across
every box in the house — a parent's tap, a child's play press, a minute of
watching, a credential, a Docker image — and names the mechanism that carries
each one and the file that owns it. It repeats as little as it can; where a
section says "see X", X is the truth and this page is the connective tissue.

Read this before changing anything that touches two faces, any clock, any
credential, or anything a child is shown. The last section lists the seams
this map found; the designs for closing them are `ROADMAP.md` §10.

Depth, by topic: the merge rules are `.claude/skills/yosemite-kids-sync` (read
it before touching config code); the wire is `LAN-API.md`; the deployment is
`HUB.md`; which guard holds which rule is `GUARDS.md`.

---

## 1. The shape

Three faces, four modules, two enforcers, three sync planes, one document.

- **Faces.** The phone (a parent's admin surface *and* a kid player), the
  television (kid only; its whole settings screen is a pairing QR), and the
  browser the hub serves — a kid page at `/kid` and a parent console at `/`.
  Phone and TV are one APK; `FormFactor` decides.
- **Modules.** `:core` holds the model, the merge, the stamper, the manifests
  (`KidSurface`, `SettingsSurface`) and the design tokens — no Android, no
  disk, no clock. `:crawl` holds the extractor, the search index, the fetch
  pacing and the one visibility predicate. `:app` is the Android app. `:hub`
  is the container. Anything two faces both draw or both decide lives in
  `:core` or `:crawl` first.
- **Enforcers.** On a device `SessionGuard` stops a child; in a browser
  `HubPolicy` decides and `HubStream.pump` stops. They are not peers, but
  both decide the clock through one engine, `ScreenTime` (§7).
- **Document.** `config.json`, one per peer, identical shape everywhere,
  merged per unit. Nothing is authoritative; convergence is the merge (§3).

Who initiates toward whom — the arrows are the trust model:

```
   parent phone ───── push on save · pull · grant · sweep every 5/15 min ─────▶ TV / kid tablet
      │   ▲                                                                        │
      │   │ nudge: POST /sync-now {}  (no data, no credential, "come and look")    │ sweep: /status,
 enrol│   │                                                                        │ GET|POST /config,
  +   ▼   │                                                                        ▼ /usage, /index
    hub on the NAS ◀──────────── the TV sweeps the hub too, once the phone introduced it
      │
      ├── /kid   the child's page   (claim cookie, Path=/kid/)
      └── /      the parent console (X-Session header, never a cookie)
```

Four rules follow from the arrows, and every reasoning error about the system
comes from forgetting one of them:

1. **A parent's phone initiates everything toward a kid device.** The phone
   holds the TV in `paired`; the TV holds only the phone's token in
   `approved`. A TV never pushes to a phone, so a compromised TV cannot drive
   the fleet — and a TV with no hub does nothing on its own timer until a
   phone sweeps it.
2. **A device that has joined a hub initiates toward it.** The hub is "a peer
   that never sleeps", enrolled as an ordinary `PairedDevice(isHub = true)`,
   so every sync path that worked with a TV works with it unchanged.
3. **The hub initiates nothing but a content-free nudge.** It holds no
   credential on any device and must never acquire one — it is the box that
   will face the internet one day. Guard 7 holds its outbound traffic to
   YouTube's hosts plus `POST /sync-now`.
4. **The hub is powerless as a peer and absolute as a face.** It cannot push
   or command a device; for a child in a browser it *is* the device, the
   player, the enforcer and the store. "The hub can't command anything" and
   "a browser child is governed entirely by hub-local code" are both true, and
   applying one where the other holds is how the browser once enforced a
   strict subset of the rules without anyone noticing; it now runs the
   device's engine (§7).

Phones never pair with each other. Two parents' edits meet on a kid device
that is switched on, or on the hub — which is why tombstones are permanent and
why a family without a hub converges only while a television is awake.

---

## 2. Who trusts whom — the credential map

Three 32-character tokens name things, and each is its own type in `:core`
(`Identities.kt`), so handing one where another is expected does not compile;
on the wire, on disk and in `config.json` they are the same plain strings they
always were. A device's **pairing token** (`PairingToken`;
`PairingStore.deviceToken()`, 32 hex, minted once per install) names a screen:
`deviceProfiles` and `devicePaused` are keyed by it, `limitsFor` takes it,
`X-Device-Id` carries it (strictly: the hub reads anything but 32 lowercase hex
as no identity), and ledger cells and change-log lines are written under its
string. The hub's **self token** (`HubSelfToken`, `.hub` + 28 hex) names the hub
in `masterDeviceToken`, which holds one or the other; no route accepts it. A
**hub enrolment token** (`EnrolmentToken`, below) is a credential and names
nothing in the config; the one place it meets a pairing-token map is
`withoutMisfiled`, which can only delete what a hub before 1.0.7 filed under
it. One thing the types cannot fix: a phone's pairing token is also its
`X-Token` at every television that approved it (the first row below), so there
an identity is a credential — which is why `/api/state` withholds `master`,
`deviceProfiles` and `devicePaused` (ROADMAP §10.3).

Everything else is a credential, and each is minted by the side granting access:

| Credential | Minted where | Presented as | Stored | Lifetime, and how it is unmade |
| --- | --- | --- | --- | --- |
| A TV's **approved phone** | the TV, at `/pair-request` (first-admin bootstrap) or `/pair-approve` (an existing admin). It is the phone's own pairing token written into the TV's `approved` map | `X-Token` on every call to that TV | `pairing.xml` on the TV | never expires. `/admin-revoke` by another admin; `/admin-leave` by the phone itself (the phone's Unpair), refused with 409 while it is the only admin, and the phone then keeps the TV and says how to hand it to a second phone. A managed TV never becomes claimable again — see §2.3 |
| **Hub enrolment token** | the hub, at `POST /approve` (an 8-char code + the admin secret). The *approver* records `kind` = PARENT or DEVICE; unknown reads as DEVICE | `X-Token`, with `X-Device-Id`, `X-Device-Port` and `X-Device-Build` as claims | `devices.json` on the hub; the device's `paired` entry | never expires. The console's Devices → Remove, or the device itself with `POST /unenrol` and the token it revokes (`HubTokens.revokeSelf`): the phone's Disconnect, and a TV told `/leave-hub`. The console shows each one's kind and when it was last heard from, to the hour — see §2.3 |
| **Hub admin password** | the parent, first run of the console. PBKDF2-HMAC-SHA256, 210 000 iterations | `POST /login` body | `devices.json` `password` record | changed with the current one; 10 wrong guesses lock the password path 15 min, doubling to 6 h |
| **Hub recovery token** | the hub (24 hex) at first password set or `POST /recovery`; or pinned by `YOSEMITE_KIDS_ADMIN_TOKEN`, and then neither the first password nor `/recovery` mints one (`pinned`), because the pinned value overrides any stored token. The console shows a minted one once, with Copy and a Download the page writes itself from what is on screen, since the hub keeps nothing it could serve again | `/login`; `X-Admin-Token` on `/approve` only while no password exists | `devices.json` `admin`; printed to the container log until a password exists | signs in and changes the password; cannot enrol a device once a password exists, so a leaked log line can take the hub over visibly but not quietly add a device |
| **Console session** | the hub at `/login` (48 hex) | `X-Session` header — never a cookie (guard 59) | memory only | 12 h; a container restart signs everyone out |
| **Enrolment code** | the hub at `POST /enrol` (8 chars, one no-look-alike alphabet) | `/approve` body, sent only by the joining phone where the admin secret is typed; the console lists outstanding codes by name, read-only, and approves nothing | `devices.json` pending | 10 min; a wrong guess burns a try on *every* live code (5 total); 20 pending, refused at the cap rather than evicting |
| **Browser claim code** | the console, `POST /api/browsers {claim}` (6 chars) → QR for `/kid?c=…` | `POST /kid/claim` | `browsers.json` pending | 10 min, 5 tries across all, 5 pending |
| **Browser claim cookie** | the hub's `admit()` (32 hex) | `yk_kid` cookie, `HttpOnly`, `Path=/kid/` | `browsers.json` (with a coarse device and browser name from `HubBrowsers.hintFrom`, never the User-Agent, so the console can tell two of a kid's screens apart); the browser | 180 days sliding from last use (it was from the claim for one release, and cut off a daily tablet mid-afternoon); console Revoke; deleting the kid revokes every browser claimed for them |
| **Kid web password** | the parent, on the kid's page (phone or console), min 4, same KDF record | `/kid/claim {kid, password}`; *also* the on-device picker's "Use the password instead" | `Profile.webPassword` in `config.json` — it travels | per-kid escalating lock (`GuessLock`: five wrong, then a minute, doubling to fifteen) on every door that takes it — the hub's in memory and keyed only by kids with a password (every other name shares one door, so names invented off the wire cannot crowd a kid's count out), the device picker's in `guess_lock` prefs, counted together with the direction PIN; both faces tell the child the wait in `KidWords.tooManyTries`, from the miss that closes the door |
| **Kid direction PIN** | the parent, kid's page | the picker's four arrows | `Profile.pin`, plaintext in `config.json` on purpose | counted with the password in the picker's per-kid lock, kept across a restart; compared in constant time (`directionPinMatches`, never `==` — guard 83) |
| **Parent PIN** | the parent, first Settings open; biometrics first where available | the settings gate on a phone or tablet. **A TV has no gate**, on purpose; see §2.1 | `settings.xml`, PBKDF2 | no reset path: "Forgot the PIN?" under the pad offers the phone's own screen lock instead (the same prompt the gate opens first), or, on a phone with none, says to set one. Five wrong close the PIN path for a minute, doubling to five (its own `GuessLock` in `guess_lock` prefs, so a child's guessing at a sibling's code never touches it); a biometric unlock clears it, and biometrics are never counted |
| **AI API key** | the parent, phone or console | overlaid onto `GET /config` for a PARENT enrolment; onto a phone's push to its own TVs | `SecretStore` (Keystore) on a phone; `secrets.json` (chmod 600) on the hub; stripped from every stored `config.json` by one commit path per face | rotate anywhere. The `ai` unit's stamp must move — the hub does `edit(refresh = setOf(AI))` because the value is outside the document |

Two short codes bridge the humans and the tokens; both are single-use, ten
minutes, and spend a try on every outstanding code when guessed wrong. They
are one machine, `CodeBook` (guard 110): it mints from the one alphabet,
sweeps the expired, refuses at the cap and redeems once, and each store says
only what its codes are for (the payload, the length, the cap) and keeps its
own refusal words.

### 2.1 Four enrolment paths, one idea

The thing joining can never say what it is; approval is always a second act by
something that already holds a credential. Each path implements that separately.

1. **Phone ↔ TV.** The TV's settings screen shows `yosemitekids://pair?name&host&port`
   — no secret — and pumps `PairingWindow` while it is on screen (lapses 15 s
   after). The phone's camera opens the deep link; the parent taps Pair;
   `POST /pair-request {token, name}`. The TV answers one of four ways under a
   lock: already approved; *pending* (an admin exists — approve from the TV's
   device page on the admin's phone); *approved* (nobody approved yet **and**
   the window is open: the first well-formed requester becomes admin and the
   TV sets its own role to KID); or *closed*. That decision is
   `LanServer.pairVerdict`, pure and pinned by `PairBootstrapTest`, because it
   is the one grant in the product made to a caller holding nothing; the
   route only carries it out, and guard 89 holds it there (one reader of the
   window, two callers of `approvePhone`). The phone polls `/pair-status`
   for five minutes; on approval it adopts the TV's config if its own is blank.

   **A TV's settings screen has no gate, on purpose.** It holds no credential
   and nothing to edit: the QR (where to *ask*, no secret), the fingerprint,
   the build, and Update, which only raises the system installer for this
   project's signed release, and the person at the TV still confirms it. Its
   one exposure is the first-admin window, and only on a TV no phone manages
   yet: once a phone is approved a request lands in *pending*, and a sole
   admin cannot take itself off (`/admin-leave` answers 409), so a managed TV
   never re-arms the window. A PIN pad driven by a remote would guard nothing
   further and cost every parent at the TV; a "forget all phones" button was
   rejected because it would hand the admin slot to whoever holds the remote.
2. **Phone ↔ hub.** `GET /health` then `/setup` decide whether the field says
   "Hub password" or "Admin token". `POST /enrol {name}` mints a code;
   the phone immediately `POST /approve {code, kind: "parent"}` with the
   secret in `X-Admin-Token`. Stored as `PairedDevice(isHub = true,
   secretless = …)`; role PARENT. From here the ordinary sweep treats the hub
   as a peer — no hub-specific sync code anywhere.
3. **TV ↔ hub, brokered by the phone.** A TV has nowhere to type an address.
   For each TV whose `/status` does not already say `hub: true`, the phone
   runs enrol + approve with `kind = "device"` (`HubEnrolment.tokenFor`) and
   `POST /join-hub {host, port, token}` to the TV, which stores the hub as a
   peer. A DEVICE-kind enrolment is never served the API key.
4. **Browser ↔ hub.** A parent mints a code on the console; the QR's URL is
   built from the parent's own `Host` header because the box does not
   reliably know its own address. `POST /kid/claim {code}` — or `{kid,
   password}` — trades it for the cookie. The child a cookie plays as is bound
   at mint time and is never a request parameter (guard 60).

### 2.2 What the hub may never do

`POST /sync-now` on a device is unauthenticated on purpose. The nudge carries
no data and grants nothing: the device runs the reconcile it would have run on
its own timer, authenticating as it always does. The shape, not secrecy, is
the defence — `nudgeVerdict` refuses anything carrying an `Origin` header or a
non-JSON content type (a browser cannot send JSON cross-site without a
preflight) and rate-limits one per caller per 10 s. The same JSON-and-no-Origin
check is the whole drive-by defence on `/pair-request` and on the hub's
`/enrol`, `/approve`, `/login`, `/password` and `/recovery`.

Which of a device's routes answer a caller holding no token is one value, not
a position in a file: the `open` entries of `LanServer.Route`, which are this
nudge and the pairing door's two halves, `POST /pair-request` and
`GET /pair-status`. `LanServer.handle` serves those, then applies the one
token check, then serves the rest (guard 105; `LanRouteTest` pins the three).

### 2.3 Unmaking

Minting is exercised every time anyone develops; unmaking is what a family
needs when a phone is lost or a child grows out of a device. Every call that
unmakes something runs phone to device or device to hub, each with the
caller's own credential, so the hub still initiates nothing but the nudge
(guard 7).

1. **Disconnect from the hub** (the hub card's Remove, or the hub page's
   Disconnect; `DisconnectHubDialog`). With kid devices paired it asks "Stop
   using it everywhere" or "Just this phone"; with none it is one Disconnect.
   "Just this phone" is a co-parent's own phone, and leaves the household's
   televisions on the hub. "Everywhere" (`HubEnrolment.leave`) first asks each
   device this phone manages, sends `/leave-hub` (`LanClient.clearHub`) to
   those still on the hub, and each of them drops it and then, after
   answering, sends that hub `POST /unenrol` with the token the hub gave it,
   so its row does not sit on the console for ever. A device that was off is
   owed it (`hub_leave_owed` in `pairing` prefs, settled when the sweep next
   reaches it). Adding a hub, the same one or a new one, leaves the debt
   alone: "Connect my TVs" tells an owed device to leave first and settles it
   before handing it the hub (`HubEnrolment.hubAfterDebt`), because the old
   hub it still points at answers `hub: true` and would read as already done,
   and the sweep reads the debt per device so it never strips the hub just
   handed over. Then this phone sends
   `POST /unenrol`, authenticated by the very token it revokes
   (`HubTokens.revokeSelf` removes the caller's own enrolment and nobody
   else's; a replay is a 401), and the hub names it in its Device log. The
   outcome is a sentence under the Devices header (`hubLeaveText`): "Told 2 of
   3 devices to stop using it too; Kitchen TV was off and will be told the
   next time it answers", a device that no longer trusts this phone named as
   not told, and a hub that still lists this phone said so.
2. **Unpair a television** (`UnpairDialog`): `/admin-leave` first, and the
   TV is forgotten here only once it has let go (`unpairStep`). A `409 last
   admin` keeps the device and says the way out: approve a second phone on
   it, then unpair, or reinstall on the TV. Forgetting it anyway was the trap —
   the TV's `approved` map stays non-empty, so the bootstrap never fires
   again and a reinstalled phone lands in *pending* with nobody to approve
   it. No answer, or a build too old for the route, offers "Forget it anyway"
   or "Keep it", since the TV still lists this phone.
3. **Revoked has a word.** `LanClient.leave` and every status read return
   typed answers (`LeaveAnswer`; `StatusAnswer.Refused` for a 401 or 403), and
   the fleet holds a refusal as `DeviceSync.Revoked`: the row reads "No longer
   trusts this phone" ("No longer knows this phone" for a hub), and "Connect
   my TVs" counts a refusing device apart from a switched-off one. A refusal
   earns one /24 sweep per episode (`LanClient.RefusalEpisodes`) — a TV that
   moved can leave a sibling answering 403 at its old address — and one Diag
   line (`config sync: <device> answered HTTP 403: it no longer trusts this
   phone`), which drains to a hub's Device log; then no more sweeps until it
   answers. A hub row rejoins in place from the hub card (`rejoinPrompt`,
   `HubEnrolment.rejoin`: join as a parent, give up the old enrolment with its
   own token, re-point the entry keeping its name and identity, then connect
   the TVs with the same secret). The same Rejoin upgrades a phone the hub
   filed as a kid's device (`enrolledAs` on `/status`), which is never handed
   the AI key. A device whose hub refuses its token reports `hub: false` on
   `/status`, so Connect my TVs introduces it again after a console Remove.
4. **What this phone holds**, on This phone (`holdings`, `HoldingsCard`):
   the hub enrolment and its kind, each TV and who else manages it, and an
   amber line when this phone is a TV's only manager — the early warning for
   the 409 — which the TV's own Parents card repeats. Pending pairing
   requests show where the parent looks: a count on the Devices header, an
   ASKS TO MANAGE chip on the device row, and on the settings root
   (`askingCount`, once per phone, from devices answering now). All of it is
   read from the last sweep and adds no LAN call. The console's half: each
   enrolment shows its kind and when it last called, to the hour.
5. **The console administers, it does not mint.** No Approve: a code is
   approved by the joining phone where the secret is typed, and the pending
   list is read-only, by name. A pinned `YOSEMITE_KIDS_ADMIN_TOKEN` is said,
   not replaced by a recovery token that could never sign in. Console Remove
   for a device or a browser; `/admin-revoke` between admins; deleting a kid
   revokes their browsers.

What still does not unmake:

- **Co-parent phones stay enrolled** on the hub until they disconnect
  themselves, or the console removes them; "everywhere" means the devices
  this phone manages, not the other parents' phones.
- **Older builds on the other end.** A hub older than this build answers
  `/unenrol` with 405 from its page (`LeaveAnswer.NO_ROUTE`) and keeps the
  phone enrolled; the Disconnect says to remove it on the hub's Devices page.
  A television older than this build drops its hub entry on `/leave-hub` but
  leaves its row on the hub, which the console shows going quiet.
- **A phone lost before a second one was approved** still leaves a sole-admin
  TV needing a reinstall. The amber line is the warning; nothing on the TV
  can hand the slot on, by design (§2.1).

Also worth knowing: what Google cloud backup and a device-to-device transfer
carry is decided store by store in `DeviceStores.kt`, and guard 9 holds
`backup_rules.xml` and both blocks of `data_extraction_rules.xml` to the rows.
The curation, the AI verdicts, the parent PIN and every kid's stores ride: each
kid's limits mirror, history, tile opens, chips and searches (the prefs domain
rides whole, the one rule that reaches a sibling's file, with an exclude for
each per-device file that stays), each kid's Favorites, Watch later and
hearted channels (`files/lists/`, one folder one rule carries), and
`profile_ns`, so each kid's stores are still theirs after a restore. Up next
stays on the screen it was made for. The AI key is excluded by name and never
rides (guard 9); the pairing tokens do: `pairing.xml` rides, and a restored
phone keeps its device
token and every peer's bearer token, so it keeps its TVs and its hub without
pairing again; a transfer to a new phone produces two
phones with one identity, which the hub shows as `idConflict` and a hubless
family never sees. That trade, and what it costs (both phones claim the master
slot and share one set of device rules and pause), is written on the
`DeviceStores.PAIRING` row, beside the AI key's rows that never ride, and it
is the owner's open decision (ROADMAP 10.13).

---

## 3. One document, three sync planes

"Many push and pulls" is three disciplines, and only one of them has a design.

| Plane | What travels | Discipline | Carried by | Designed? |
| --- | --- | --- | --- | --- |
| **1. Curation** — `config.json` | channels, kids, rules, blocks and allows, pins, home rows, grants, device assignment and pause, AI settings, the loose scalars | sectioned merge per *unit*: `sync.at` stamps, `sync.gone` tombstones, namespace floors, a 30-line change log; two fingerprints (`fingerprint` over content, `syncHash` over bookkeeping) that must both match; polarity per namespace (§8) | push on save; `GET|POST /config`; the hub's nudge; the 15-minute worker | yes — the sync skill, `ConfigMergeTest`, `MergeConvergenceTest`, a dozen guards |
| **2. Kid state** — progress, Favorites, Watch later, hearted channels | per kid, keyed by profile id (`profilesState`), legacy top-level keys still carrying the first kid; each kid's newest 300 history rows | symmetric last-write-wins per video (`WatchStateWire.newer`); a saved list is events with tombstone files, latest event wins (`SavedListStore.merge`); no document stamps; the browser's copies on the hub (`kid-lists/`, `kid-history.json`) meet the devices' through `/watchstate`, the hub a peer on the same wire (`HubWatchState`). Not on it: Up next (tonight, on this screen) and recent searches (no stamps to merge on; device-local, and the browser's `kid-searches.json` on the hub) | `WatchSync` over `/watchstate`: a phone with every peer while it is open (`MainViewModel.syncWatchState`), a television with its hub on its own sweep (`ConfigSync` → `WatchSync.exchange`, quiet against a hub too old to answer) | yes — `WatchStateWire` is the payload's one spelling, `SavedListConvergenceTest`, guard 102 |
| **3. Counters** — the watch ledger, verdicts, the search index | `(kid, day, device) → minutes`; per-video verdicts by rules version; per-source index files | ledger: grow-only cells joined by `max`, 7-day trim, own day only (guard 44); verdicts: traded by rules version, deep over shallow one way, and on the hub an answer to a row it leased over a stale held verdict (`HubCatalogue.answers`); the catalogue's verdicts (`cq`) are never handed to a device by the hub; index: a master's push *replaces*, a pull *unions* | `GET|POST /usage`, `/verdicts`, `GET /index` + `/index-status` | yes for the ledger; by convention for the rest |

Why a counter is not in the document: a counter has no *winner*, it has a
*join*. Two devices that each played twenty minutes did not disagree, and
last-writer-wins would throw twenty minutes away. And a stamp that moved once a
minute would put every pair of peers into a merge once a minute and wipe the
family's 30-line change history in half an hour (skill §2.12). The document is
for what a parent *decides*; the ledger is for what a device *observes*.

The clock to distrust: `toJson` stamps `updatedAt` at serialization, so on the
wire it is the moment of handover, never the moment of an edit. The edit clock
is `sync.at[unit]`, minted once per save by `ConfigStamp`, the only thing in
the plane allowed to read a clock. `ConfigMerge.merge` takes no clock and the
check scripts fail the build if it names one.

---

## 4. A change travels

### 4a. A parent edits on the phone

There is no Save button. A change in the form → 1.5 s debounce →
`SettingsForm.saveForm` → `ConfigStore.save(current, base = baseline)`:

1. Under `FILE_LOCK`, re-read the document as it is *now* (`previous`) — a
   co-parent's `POST /config` can have landed under the open form.
2. `ConfigStamp.stamped(previous, base, next, now, today, who, by)`: a
   three-way diff. Touch what this parent changed, re-add what they added
   (never clearing a tombstone), remove what they removed (polarity rule,
   §8), carry what arrived underneath untouched — including a co-parent's
   edit to a channel this parent did not touch, and the disk's kid list for
   a channel where this parent changed only the rest, both judged against
   the form as the parent left it, so deleting a kid is not an edit of every
   channel that named them — resolve every reference to a kid the result no
   longer lists (`KidRefs`: a channel only they could see becomes Reserved,
   a co-parent's narrower list carried from disk included), tombstone
   grants whose day has passed and cards/rows whose kid or source went,
   append change-log lines, each coalesced per device and code over five
   minutes: one per loose settings scalar under its own code
   (`SettingsScalars`: "turned autoplay off", `settings.autoplay`; a save
   that moves more than three, a restore, is one line naming the count), a
   kid's or the family's pause as its own line under its unit's code
   ("turned off Leo's watching until a grown-up turns it back on",
   `SettingsLines.pauseLogLine`), and one line per other kind of edit. A
   settings collision's banner names the settings that were replaced, from
   the same table.
   Kids, pinned cards and home rows
   do not yet get the per-channel half: the form's copy of a kid this parent
   did not touch is still written over a co-parent's edit to them, under
   the co-parent's stamp (`ROADMAP.md` §10.4).
3. `commit()` stashes a carried key in the Keystore and hands the bytes to
   `ConfigFile.commit`, the hub's write too (guard 108): it strips
   `ai.apiKey`, keeps bytes on disk that would not parse as
   `config.json.unreadable`, and writes through `AtomicWrite` (a synced temp
   file moved over the document). The returned bytes are the wire copy and
   carry the key; the disk copy never does.
4. The screen adopts the **stamped** document as both its state and its
   baseline, in one snapshot (guard 15). Adopting only one half is what once
   tombstoned a co-parent's channel on the very next tap.
5. `pushAll` POSTs those exact bytes to every paired device, retrying misses
   twice at 20 s. Each device **merges, never replaces** (`POST /config` →
   `ConfigStore.mergeIncoming` from the raw bytes, through `ConfigFile.merge`,
   the hub's merge too) and answers `{changed, peerBehind, hash, syncHash}`.
6. On a device whose rules or stamps moved (`ConfigFile.moved`, the hub's
   rule; a push that moved only `updatedAt` is written but is not news, so a
   re-push of the same rules redraws nothing): `ConfigSync.applyArrived` →
   `SessionGuard.mirrorEveryKid` rewrites every kid's enforcer mirror from
   the file as it now stands (§7), screen or no screen, before the kid's pill
   is posted; `ConfigEvents.onConfigChanged` → `MainViewModel.refresh()`
   redraws, if a screen is up. A sleeping device gets it from the sweep later.

### 4b. A parent edits in the hub console

`POST /api/*` → `mutate` refuses outright while the stored document is
unreadable (503 `config-unreadable`; a save over an unparseable file is what
every device would merge next — the two restores are let through, §8) →
`HubStore.edit` under the hub's one lock, stamping with `previous == base`
(the hub holds no form open across a push) → `commit` hands the document to
`ConfigFile.commit`, the device's write too, which strips the key and, on
the hub's hook, rotates the displaced copy into `versions/` when the
*fingerprint* moved (ten-minute coalesce on the edit's own clock, five
slots; bytes always differ) → `outcome` compares fingerprint and syncHash
(`ConfigFile.moved`) → on a real change
`HubNudge.changed()` coalesces a burst into one round and POSTs `{}` to
`/sync-now` on every enrolled device whose `host:port` it learned from that
device's own authenticated calls → each device runs its ordinary reconcile and
pulls.

Most console edits are patches of the document (`POST /api/config`), but a
value a browser cannot carry, or an array a patch would replace whole, has a
route of its own that edits one field: a grant, a ruling, a device's pause,
and a kid's or the family's pause (`POST /api/pause`). The open-ended pause
is `Long.MAX_VALUE`, which JavaScript cannot hold, so the view hands it to
the page as `pausedOpen: true`, the patch path turns that name back into
the sentinel, and the pause routes take it as `open: true` (guard 100).

**Every path lands the rule the same way.** The nudged reconcile merges under
the lock and runs `ConfigSync.applyArrived`, which rewrites every kid's
enforcer mirror from the file (§7) whether or not anything is on screen; so
does the worker's, and so does a phone's direct push. A daily cap set in the
console is enforced on an awake TV in seconds. Until `ROADMAP.md` §10.1 only
`MainViewModel.refresh()` wrote the mirror, reached through `ConfigEvents`
only while `MainActivity` was composed: with the activity up the nudge and the
worker did reach it, and with none alive all three paths missed it, the
direct push included (guard 81).

### 4c. The sweep — `ConfigSync.reconcile`

Returns at once if nothing is paired (a TV with no hub sweeps nobody) or a
sweep is already in flight. A nudge (`POST /sync-now`) that finds one in
flight is not dropped: it leaves word in `SweepGate`, and the owner goes round
the peers once more before it lets go, config only (no election, no index
pull, no ledger trade), however many nudges arrived meanwhile (guard 95). The
hub nudges every device after any change, the device whose own push caused it
included, so before this the nudge for a console edit landed mid-sweep every
time and waited for the worker's next tick. Then, for a parent, adopt any
kid's pending restyle from each peer *first*, so the hash compared next
already carries it. Per peer:

- `GET /status`. On silence, `rediscover` scans the local /24 for a device
  answering with the stored identity — never for a hub, whose address a human
  typed — on a doubling backoff from five minutes.
- Compute **inside the loop** (the second TV must be judged against the hash
  the first one moved): `fingerprint(load(), includeSecrets = !secretless)`
  and `syncHash()`.
- `SyncDecision.syncAction`: both hashes match → nothing. Any difference
  between two sectioned peers → `GET /config`, merge under the lock, commit,
  `applyArrived` (every kid's enforcer mirror, rewritten from the file first;
  config-carried grants applied idempotently by id; the peer usage mirror;
  the kid's "your rules moved" pill), then push back when
  `changed || peerBehind`, or when the peer served another key or none and is
  judged on the full form (`keyBehind && !secretless`): the key is stripped
  before the merge compares, so neither flag sees a TV missing only the key,
  or tied with this phone on the `ai` stamp and holding the other one. A peer
  with no `syncV` (legacy) → push whole if its
  `updatedAt` is older, else leave it for the parent.

After the loop: the master election against the peers that *answered this
sweep* (a stamp is minted on the holder's clock and aged on the reader's, so a
hub a day out would otherwise be claimed every quarter hour); the index pull
from any hub (`X-Index-Pull: 1` is what arms the hub); the watch-ledger trade,
last, because it must never delay the config.

What a parent reads is not what the sweep compares. Every face *displays*
the keyless fingerprint (the phone's Devices footer, a TV's ⚙ screen, the
hub, which never holds the key in its file), so an in-step phone holding the
AI key and the hub show one number; the phone and the TV used to display the
keyed one, which differed from an in-step hub exactly when screening was on.
The phone's footer leads with the answer rather than the number:
`SettingsLines.syncVerdict` over what the last sweep left in `DeviceFleet`
("Same on every device", "Different on Lounge TV — it catches up…", or the
devices that did not answer, named), judged by the rule the root's tile
counts with.

### 4d. Push is delivery; every timer is a backstop — except where it isn't

The `ConfigSync` and `UsageSync` KDocs state the discipline in those words, and
it holds for the document. Two places where the backstop *is* the delivery
path, and is incomplete there:

- grant expiry — only a phone's `ConfigStore.save` passes a non-null `today`
  to the stamper; the hub passes none on purpose (a container's UTC day would
  take a kid's minutes away at teatime), so a hub-mastered family never
  tombstones a lapsed grant;
- restyle adoption — parents only, on a phone.

---

## 5. What is automatic — every trigger, and what it refreshes

| Trigger | Where | When | Refreshes |
| --- | --- | --- | --- |
| `ConfigSyncWorker` | every device | 15 min (`SyncCadence.BACKSTOP_MS`) — WorkManager's floor, not a chosen number; Doze stretches it | config reconcile, and on a merge every kid's enforcer mirror (`applyArrived`); master election (parents, never while degraded); index pull from a hub; ledger trade |
| in-app sweep | any device with the UI up — not role-gated | 5 min (`SyncCadence.IN_APP_MS`) while `uiActive`, on any screen; held while nothing of ours shows and nothing is being listened to (`AppVisibility.awaitForeground`), then owed at once on the way back in | the same reconcile with `onChanged = refresh()`, a redraw (the merge has already rewritten the mirror); on Home, a refresh as well; re-anchors the time pill |
| launch / return to Home | device | `refreshIfIdle` (Home only), first composition | config reload → every kid's mirror; foreground warm; screening kick; one update check per process |
| `POST /sync-now` | a device, nudged by the hub | after any console edit that moved the fingerprint; 10 s per caller | reconcile with no `onChanged`; a merge still rewrites every kid's mirror (`applyArrived`), and redraws through `ConfigEvents` if a screen is up |
| `POST /config` | a device, pushed by a phone | on a phone's save, +2 retries at 20 s | merge → `applyArrived` → every kid's mirror; `onConfigChanged` → refresh, if a screen is up |
| `POST /grant` | a device, from a phone | the tap | immediate lift; the config copy arrives later and dedups by id (guard 21) |
| `IndexCrawlWorker` | device, master only | 15 min (`SyncCadence.BACKSTOP_MS`); stands aside while something plays | 60 pages, 4 s apart (`CrawlPacingTest`, guard 72) |
| `HubCrawl` | hub, master only | 60 s after boot, then 15 min (`PERIOD_MS`, which is `SyncCadence.BACKSTOP_MS`) after each run **ends**; stands aside while any browser beat is under 2 min old, counted on the console's Search index card and on the phone's hub row (`/status` `crawlWaits`) in one sentence (`CrawlWords`), and after 8 ticks in a row takes one 12-page index-only turn anyway; pause file; backoff to 6 h, also when the refresh meets a wall | index pages (60); then page 1 of up to 4 finished sources whose refresh is due (`RefreshRun`: a channel daily, every other day while its listing holds no playlist, a playlist source weekly); then the playlist pass with what is left of 12, the refresh's channels first; 4 s between every fetch and between passes (`CrawlPacingTest`, guard 72) |
| `HubMaster` | hub | 15 min (`TICK_MS`, which is `SyncCadence.BACKSTOP_MS`) | claim or heartbeat the master slot — only while *armed* (a device pulled within 24 h) and after `youtube.com/robots.txt` answers from the box |
| `ContentWarmWorker` | device | 6 h, unmetered, battery not low | page 1 of up to 12 channels whose cached page is at least 2 h old, stalest first, 4 s apart (`WarmPace`); a channel that fails is stamped like one that answered, so it waits out the window instead of leading every walk; merged into the cache, never truncating it, unless page 1 is the source's whole list (`UploadsPage.whole`), when it replaces it; no screening, no harvest |
| foreground warm | device | after every refresh; the page-1 walk is one per device at a time (`ContentWarm.walking`, shared with the worker); bare-tile resolution and a newcomer's `warmNew` run outside that lock, alongside each other and the walk, each 4 s apart | tiles with no name or picture resolved 4 s apart, each tried at most once per 2 h; then page 1 of up to 12 channels at least 2 h old (10 min on a pull), never-fetched first, 4 s apart, each walked tile refreshed for free, a failure stamped as the worker stamps one; merged (`VideoCache.mergePage1`, replacing on a whole list); screening; page-1 harvest into the index. A refresh with every page inside the window and no tile due a retry asks YouTube nothing (`CrawlPacingTest`, guard 72). A channel a parent just added is fetched at once, alongside the tile pass, in the interactive lane, up to 12 a refresh |
| player tick | device | 5 s while playing | progress; `NowPlaying`; `SessionGuard.tick` at the channel's drain rate; countdown; 5/1-minute warnings |
| browser beat | hub | every `beatMs` while playing — `/kid/home` sends `HubKidServer.BEAT_SECONDS` × 1000 (20 s) and the page times its beat with it (guard 61(d)) | ledger credit for the gap the hub observed (≤ 2 min); the countdown. The *stop* comes from the next 2 MB chunk's gate, not the beat |
| console poll | browser | 20 s while visible and nothing is being typed | `/api/state` |
| midnight | device | on the next read | today's counters roll over in the **device's** zone; the ledger files under `homeZone` |
| title screening | device | every refresh (each visible channel's newest 30 cached rows, at no cost to YouTube), warm, channel open, search window; 30 per batch, 2 in flight | verdicts for every kid in one call. **The hub never calls the provider** (guard 7): a parent's phone screens its catalogue for it (next row) |
| catalogue screening | a parent's phone that turned on "Also screen the hub's catalogue" (a pref on that phone, never config) | after `ConfigSync.reconcile` releases its claim, on any of its callers; at most one batch of 30 per 15 min (`CatalogueSweep.before`, guard 91) | `GET /index-unscreened` leases the rows no current verdict covers (`CatalogueQueue.waiting`, `HubCatalogue`) → the phone's `Screener` judges them under each row's note, answering from its own store any it already holds a current verdict for (`CatalogueQueue.heldAnswer`) → every verdict back through `POST /verdicts` (`cq`), the held and blocked kept on the phone. No YouTube request |
| deep check | device | first play press per video per rules version | transcript verdict; fail-open unless `reviewIncompleteChecks` |
| update check | device | once per process, plus the button | `version.json` |
| extractor canary | CI | 05:17 and 17:17 UTC | opens or closes the breakage issue; also takes a channel's pages and a poster through the hub's armed allow-list, so a YouTube redirect off it is seen here first |
| hub image | CI | when Build succeeds on a push to `main` from this repo (`workflow_run`), or by hand (`workflow_dispatch`) | builds the tested commit (`workflow_run.head_sha`) for amd64+arm64 unless an image of the same inputs (`:in-<hash>`) is already on GHCR, in which case it only re-tags; always tags `:<sha>`; moves `:latest` only to a commit that is still main's tip and whose gate passed (guards 92, 93; §11) |

The enforcer mirror has one writer, `SessionGuard.mirrorEveryKid` (guard 81),
and two kinds of caller: every merge that changes this device's document —
whichever of the rows above brought it — and every refresh (launch, a return
to Home, the five-minute loop while Home is up, a kid picked, settings
closed on a change). Each call rewrites every kid's mirror from the file as
it stands.

A refresh paints nothing until the kid's config is read (a local file): the
cached tiles are every family channel, a sibling's restricted ones
included, so painting them first showed those for a moment and made the
home compose in stages; until the read lands the home draws its own
sections as a skeleton under its real header (`drawSkeleton`). Then it
paints the kid's tiles from `source_cache` (each tile wearing its entry's
label and drain rate, `ContentWarm.tileFor`) and asks YouTube only for what
it lacks.
For a 50-channel family, a cold launch is 24 extractor fetches (12 channels
4 s apart, an info and a Videos tab each) where it was 100 back to back; a
launch with every page under 2 h old is 0 where it was 100; a TV parked on
Home is about 50 an hour where it was 400–600. The price is bounded
staleness: while Home is up, the cached page 1 of a channel that answers can
be up to 2 h plus 5 minutes per 12 channels old (about 2 h 25 min for 50). A
fetch that fails is stamped as if it had answered, so a channel that keeps
failing waits out the window instead of leading every walk into the
two-failure stop — which, unstamped, left every other channel unwarmed for
good. The cost is that an outage pushes each channel it reached (two a walk)
one window further back. With the app closed it is the worker's, which stamps
the same way. A channel a kid opens is always fetched live.

---

## 6. What a child sees

### 6a. The configured half — how a channel gets in, and who gets it

Five doors into the whitelist: paste or search on the phone; Suggested
channels (the community directory); Discover with AI; Import from a file or
link; and the console's one-URL-per-line textarea. All of them go through one
door, `SourceDoor` in `:core`: its `withAdded` is the only append (an entry
already listed keeps its label, place and audience) and its `audience` the
only rule for what a parent's answer becomes — every kid is everyone, a kid
deleted since is dropped, and an answer naming only gone kids is refused,
never widened (guard 86). On the phone every door is `rememberSourceAdder`;
with two or more kids the add sheet's first block is "Who is this for?"
(Everyone, or chosen kids, starting from the visit's last answer), and the
search and Suggested pages show the same chips; Discover and Import, reached
from other pages, ask in a dialog, once per import. The console's paste card
asks with the same chips and posts the answer to `/api/channels`, where
`HubWeb.addChannels` runs the same door; a page cached before the question
sends none, which is everyone. An empty set still means **everyone,
including kids added later** — but now it is an answer the parent was
offered, not a default nobody chose.

Per kid, a parent holds: `WhitelistEntry.profileIds`; per-video blocks and
allows, family-wide or per kid (`for|`, `afor|` units; a block fails PRESENT);
`Limits.minVideoMinutes`; AI verdicts (per kid inside one entry); the pinned
hero (`home.pin|kid|source`) and home rows (`home.row`). Family-wide only:
`channelOrder`, `channelLayout`, `pageSize`, `showVideoAge`, `suggestSimilar`.

**A ruling on one video is decided in one place.** `VideoRulings` in `:core`
turns an answer into the four sets (`blocked`, `aiAllowed`, `blockedFor`,
`allowedFor`), and both faces call it (guard 87): the phone's review queue
and blocked pile, and the hub's `POST /api/rule`, which the console's
buttons and chips post to and which decides under the store lock rather
than taking a page's copy of the maps back whole. An answer is the exact
set for that kind of ruling, so it replaces what was in force and one kid's
ruling can be taken back; a kid is never both blocked and allowed for one
video; a family Allow lifts every block on it, per kid ones included; a
family Block keeps the per-kid blocks. Allowing some kids a video the
family blocked turns the block into one per kid left out — the format
cannot say "everyone but Leo" — so a kid added later is not blocked and
screening judges it for them; both faces say so in `SettingsSurface`'s
words. The phone's long-press dialog opens on what is in force and says
that the ticks replace it; the console's chips are drawn from `allowFor` /
`blockFor` on each review item, worked out through a family block, and
each press sends the state the chip will show (`on`) rather than a flip,
so a page twenty seconds behind cannot lift a block a co-parent made for
the same kid, and a double tap is harmless. The three keys stay in
`HubWeb.PATCHABLE` only for a console shell cached before the route, and
a chip from such a shell, which sends no `on`, still flips.

**The filters are one function; the corpus is a parameter.** Which sources:
`visibleTo(kid)`, joined to tiles by URL (`KidReach.tilesFor`). Which rows:
`KidFilter` in `:crawl` — the parent's blocks (family-wide and the kid's own,
`Whitelist.blockedIdsFor`), the minimum length, and `Screening.isVisible`
(fail-closed: no verdict means hidden). Every phone and TV shelf, both player
rows (autoplay / "More from", and Similar), the parent's home rows, search,
and the hub's `HubPolicy.catalogueFor` and `mayPlay` call it, and guard 46
fails a row rule spelled anywhere else. Which channels a child has is one
rule on both faces, `KidHome.standing` in `:crawl`: a channel with a row
this kid may see (or fetched and empty) is shown, one never fetched or
crawled is still on its way, one whose rows all wait on screening is
settling, and one whose every row is ruled out leaves the list — on the
phone (`MainViewModel.standings`) and in the browser
(`HubPolicy.catalogueFor`'s `standing`) alike. Phone and TV apply them to
`VideoCache` — each channel's newest page merged over what was browsed, up
to 500 rows (`VideoCache.mergePage1`; nothing writes a page 1 any other way). The browser
applies the same filter to `ChannelIndex` through `HubPolicy.catalogueFor`
— the whole crawled back catalogue, each file parsed once per change on the
hub (`ChannelIndex.loadSource`'s memo). Same rules, different data, different
shelves; `KidSurface` records the honest differences and the gate prints them.
Each channel's page says which of three things hides a video, on both faces:
waiting for a verdict, held back by the AI, or blocked by a parent
(`KidFilter.tally` over `KidFilter.forParent`, the family's own rulings and the
strictest kid's verdict; worded by `SettingsSurface.screeningLine`). The phone's
source page counts its own rows; the console's channel list asks
`GET /api/channel-screening` at most once a minute, counted by
`HubCatalogue.bySource` beside the catalogue card's count.

**A deleted kid is resolved one way.** `KidRefs.scrub` in `:core` is the
rule: an empty list stays everyone, a list keeps the kids who are left, and a
list that loses its last kid becomes the `PROFILE_NONE` sentinel — Reserved,
hidden from every kid until a parent picks, never widened to everyone. Two
traversals call it: `ConfigStamp.stamped`, through `Whitelist.withKidRefsTo`,
so every write on every face (the phone's autosave, a console patch that
drops a kid, `editChannel` with a stale id, a restore) resolves the kid in
the write that removed them, as a stamped edit; and `ConfigMerge.scrubReferences`,
its JSON twin after every merge. `DeletedKidTest` holds them to one answer,
guard 85 to the rule. Both faces mark a reserved channel in the same words
(`SettingsSurface`; the console gets the ids and the words in `/api/state`):
the phone has a Reserved tab while one exists, and a one-kid family gets
chips to hand it back. The chips count only kids who exist, so picking one
of two kids for a reserved channel is that kid, not everyone.

### 6b. The automatic half — what reaches a child without a parent choosing it

Nothing here asks YouTube for anything the whitelist does not name. There is
no search API, no related-videos call, no recommendation feed anywhere on a
child's path; one extractor, one shared client, one desktop user agent,
`en-US`/`US` on all three boxes.

Two fetch machines, easy to confuse:

- **The search index** (`ChannelIndex`) is built by exactly one box — the
  elected master — walking every source's back catalogue one page at a time,
  4 s apart, 60 pages per 15-minute run, until the source is `complete`.
  Playlists are indexed on the hub only (`PlaylistCrawlRun`), twenty per
  channel; a listing is re-taken at a weekly floor, or when the hub's refresh
  has just seen the channel's page 1 move and the listing holds three or more
  playlists, and a playlist is re-read only when its count moved or after a
  month. Other boxes receive the index over the LAN: a
  master phone pushes to older builds; every device pulls from a hub.
  YouTube's rate limit is paid once.
- **The video caches** (`VideoCache`, one TSV per source) are per device by
  design: every device keeps its own, refreshing a channel's page 1 at most
  every two hours, twelve channels a walk, 4 s apart (`WarmPace`). The phone
  and TV draw every kid-facing shelf from these.

Master election: `sync.at["master"]` doubles as liveness (6-hour heartbeat,
24-hour vacancy). A phone takes only a vacant slot; a hub takes a vacant slot
*or a phone's*, because it is always on — but only while armed and after
probing YouTube. A single-device family never elects at all (the election
lives inside the sweep that returns early with nothing paired), so its deep
crawl never runs and search covers only browsed depth.

What keeps the index current depends on the box. **On a device it is
browsing**: `harvestPage1` prepends what a feed refresh fetched and
`harvestHistory` appends what a kid scrolled. An append that meets an unknown
video is proof the backward crawl stopped early and clears `complete`; a
prepend never does, because a new upload says nothing about the back
catalogue. **On the hub it is `RefreshRun`**, which `HubCrawl` runs after the
index pass: page 1 of up to four finished sources a tick, 4 s apart through
`WarmPace.walk` (a channel daily, every other day while its listing holds no
playlist, a playlist source weekly, a failure after 6 h, a gone channel after
a day), merged on top as `harvestPage1` merges and leaving `complete` alone.
The one exception is a gap: a full page that shares nothing with the index
sends the crawl back to fill the hole. A finished channel YouTube deletes is
marked gone here, which nothing did before, and a refresh that meets a wall
fails the tick and backs the hub off.

It is paid for by the playlist pass, which re-took every listing and re-read
every playlist daily: the refresh's four come out of its twelve, so a tick's
ceiling is unchanged, and the floors above cut its day. `CrawlPacingTest`
models one finished channel's day and holds the rule that none costs more
than it did, with none to twenty playlists, uploading never, three days in
ten, or daily. For a family whose channels are all finished, three in ten
uploading on a given day: twenty channels with ten playlists each go from
about 240 requests a day to about 64, fifty from about 600 to about 161; with
three playlists each, about 100 to 60 and 250 to 149. The one source that
costs more is a playlist a parent added directly: one request a week, where
nothing asked about it before.

Verdicts are minted only on devices. With screening on, the browser shows an
indexed video only once a verdict clears it, so the hub's catalogue is
screened for it: a parent's phone that turned on "Also screen the hub's
catalogue" asks the hub for 30 rows no current verdict covers at most every
quarter hour (`GET /index-unscreened`, each row leased to it for ten minutes,
so two co-parents never pay for one video), judges them with its own key and
posts every verdict back, answering a row it already holds a current verdict
for from its own store rather than asking again (`CatalogueQueue.heldAnswer`),
so a title-only ALLOW never reaches the hub over its own pre-play BLOCK; the hub takes the answer to its own question over a
verdict a note edit made stale (`HubCatalogue.answers`), so a note edit is
re-screened once, not every quarter hour. Channel notes are one per uploader
on both faces, by one rule (`KidFilter.familyNotes`, which the phone's
`DeepCheck.notesByChannelName` calls): a channel's note covers the uploader
names on the rows the face holds for it, its uploads on a parent's playlist
too, the first noted channel in the parent's order wins a shared name, and a
playlist's note covers nothing. Never a tile's label, which is what the phone
used to key by, so a channel renamed on YouTube after it was added had its
note cover none of its videos there. A verdict minted on either face is
current or stale on both, as far as the rows they hold agree. The console's Content
screening page says how many indexed videos are still hidden and which phone
last asked, in the words the phone's AI page uses (`CatalogueWords`). A
household with no Android phone still has nothing to screen with: the hub's
own screener is designed, not built. → `ROADMAP.md` §10.5.

Shelves, shared from `:core`/`:crawl` and fed differently per face:
`KidHome` (Keep watching, suggestions by title-keyword overlap with history —
no model, no network, 12 rows), `KidOrder` (channel order; hearted channels
float first on every face, because favourites is a required argument),
`SearchRank`/`SearchOrder` (the hit rule is `ChannelIndex.search` on both
faces, and channel affinity is `KidHome.channelAffinity` over the kid's watch
history on both faces; suggestions weigh by the same function),
`HomeSections` (the pinned hero joins against the already-filtered list and
fails closed; the row list reconciles against this build's shelves). "New"
has four meanings — the NEW badge (first cached url vs last seen) and the
count (the last-seen video's position in the cache, or its upload date when
the channel pulled it, or no number at all: `newSinceSeen`), the New chip (a date sort on mixed lists, arrival order on one channel),
"Just added" (when this device first saw the channel), the Newest search chip
(undated rows last) — and none of them is the hub's, which has no per-device
memory. Surprise is a seeded shuffle that holds still for a sitting. It
agrees with no other face, and cannot: each device draws from its own cached
pages, the browser from the whole index, and every sitting mints its own seed.
The shared part is the rule, `surpriseMix`. Both faces reach it from the card that leads the Channels
tab.

A channel's own playlist shows only what the kid can already reach — videos
by one of their channels, or already on one of their sources (`KidReach.keeps`,
on the playlist's page, the channel page's playlist rows and a home row made
of one); the browser can only draw a playlist's indexed rows from the kid's
catalogue, which is the same rule. A playlist the parent added as a source is
shown whole. The cut comes after the grid is measured, so a page asks YouTube
for exactly what it asked before.

A row a parent adds to a home fails closed on every face. `HomeRows.rowSource`
in `:core` decides what a `channel:` or `playlist:` row draws: the phone asks
it over the entries behind this kid's tiles (`MainViewModel.customRows`), the
hub over the kid's catalogue (`HubKidHome.customRowsJson`), and a row it
cannot place is not drawn — on the phone not fetched either, and the hub
leaves its id out of the sections it sends, so a kid's browser is never told
a sibling's channel. A channel row is its entry, joined to the tile by URL. A
playlist row is a playlist source the kid can see, or a playlist one of their
channels owns: pinned on it by the parent (`playlistIds`), or in that
channel's playlist listing as the device holds it. The document does not
record a playlist row's channel, so a device that has never opened that
channel draws the row only after its first visit there, or at once if the
parent pinned the playlist; before, the phone fetched it blind for any kid.
On the way in `HomeRows.withOrder` takes the family's sources and refuses
what the document can prove — a channel row, or a playlist-source row, this
kid cannot see — and the stamper tombstones a channel row whose channel left
the list, as it does a pinned card. Both editors offer only rows the chosen
kid can see, by name, and say why of a saved row that will not draw.

A fourth content class: downloads and sideloaded files (`LocalLibrary`,
`yosemitekids://local/<id>`) reach one device only, by design, and never the
browser — a cached video keeps playing after a block. Downloads are
device-wide; a sibling's stays off this kid's shelf by video id — hidden when
only a source this kid may not see holds it (`KidReach.siblingsOnly`). A
download no source holds stays, as a sideloaded file does.

### 6c. The faces, side by side

| | Phone / TV | Browser (hub) |
| --- | --- | --- |
| Corpus | `VideoCache`, newest page merged over browsed depth (≤ 500 a channel) | `ChannelIndex`, the crawled catalogue |
| Home channel rail | parent's `channelOrder` or the kid's chip, hearts first | the family's `channelOrder` through the same `orderChannels` (A to Z where this box cannot produce it), hearts first; the kid's chip lives on the Channels tab |
| Favourites float to the front | yes (`orderChannels`, a required argument) | yes |
| NEW badge, new count | yes | no, and says why |
| Playlists | listed live per visit, 24 h cache | from the hub's playlist pass (a listing re-taken weekly, or when page 1 moves on a channel with three or more); empty with no hub |
| "More like what you watch" switch | honoured: off is an empty row | honoured: off is an empty `suggested` row (`HubKidHome.home`) |
| Quality ceiling | `qualityTv` / `qualityPhone` over the connection's pick (`QualityTargets`) | `qualityPhone` caps the HD manifest (`HubDash.mpd`), under dash.js's own pick; `qualityTv` is a television's alone |
| "Autoplay the next video" switch | after the lineup, the channel's next unwatched video behind the six-second card; never into a parent's playlist, which holds anyone's videos and is not "More from" | the same rule (`KidHome.channelAfter`) over the first of the kid's channel sources that holds the video, never a playlist source, answered by the hub when a video ends (`HubKidHome.nextAfter`), behind the same card in `KidWords`' words; the clock is asked first, so a bedtime is its sentence, not a countdown |
| Up next | a list a lineup is played from | plays after whatever video ends, then drains — the browser's own reading, kept |
| Skip sponsors | yes | no, and declared: SponsorBlock is a host neither the hub nor the page may reach (guard 7) |
| Suggestions pool | the video caches | whole index (the only place a back catalogue is reachable) |
| History cap | 60 on the tab, 120 on See all | 60 unfolded in place |
| Empty-state sentences | `KidSurface.emptyText` through `emptyLineFor(screen)` (guard 111), on the phone and the TV alike | `KidSurface.emptyText` through `/kid/you` and `/kid/search` (`empty{headline,hint}`) |
| A finished card | dimmed by `cardDim` (`KidGeometry.WATCHED_DIM_PERCENT`) unless focused; its length stays on the poster, the red bar goes, and WATCHED in the watched colour sits beside the channel line (`CardMetaRow`) | the same: `--yk-watched-dim` unless hovered, the duration kept, no bar, WATCHED in `--yk-watched` beside the channel line, `TAG_GAP` from it. Guard 63(e) holds every stylesheet role to being drawn here or named in `APP_ONLY_ROLES` with its reason, 63(f) the dim to one number |
| Countdown words | `KidWords.timeLeft` over the rule that binds (`bindingRemaining`): the pill and the expanded rail card stack "15 min" over "this sitting", the collapsed rail "15" over "min", the player's card says "2 min this sitting"; minutes, never hours, seconds in the last minute | the same words from the hub's `pill` (the stop's `ClockWords`, whole), drawn as the phone's two-line chip from the same `KidGeometry` numbers; hidden while a rule refuses, as on the phone |
| A resting page (a break, bedtime, the day done, a pause) | `KidState` from `SessionGuard.kidState` (`KidState.of` over the refusal code): `RestBanner`, a neutral card with the state's icon from `IconSet`; video cards dimmed to `WATCHED_DIM_PERCENT` (`cardDim`); the hero's and the channel row's ▶ hidden; channel tiles and the hero lit; the view model wakes the page when it lifts | the same state from the hub (`KidState.of` in `HubKidHome.clockJson`) as `block` with `icon` and `untilSeconds`: the same card from the same `KidGeometry` numbers, the icon as a `--yk-icon-*` mask, `main.rest` dimming the videos, a timer that wakes the page when it lifts |
| A pinned card's ▶ | the circle plays the channel's newest video this kid has not finished, else its newest (`KidHome.newestToPlay`, `UiState.pinnedNewest`), and the art opens the channel; holding it opens the channel's hold menu led by "See all of …". On the TV, OK on the card plays and holding OK opens that menu. Hidden while resting | the play disc plays the hub's `pin.play`, the same rule's answer; the card opens the channel; no hold (a pin's heart is on its channel tile). Hidden while resting |
| Hold menus | `KidDialog`: rounded at `KidGeometry.DIALOG_RADIUS` on a phone, square on the TV (its focus ring is a hard rectangle); the poster above the title; Favorites, Watch later, Up next in `YOU_SHELVES` order, Favorites the filled primary row | the hold sheet, its top corners `--yk-dialog-radius`, the poster above the title, the same order, Favorites filled |
| Icons (tabs, header, hold menus, hearts, shelves) | `YosemiteIcons`, every vector built by name from `IconSet` in `:core`; no kid screen names `Icons.Filled` | the same `IconSet` paths as `--yk-icon-NAME` masks in kid-tokens.css, drawn by `icon(name)` and tinted with the text colour; no emoji or arrow as chrome (guard 101) |
| The header and the picker | `PhoneTopBar` and `ProfilePicker` from `KidGeometry`'s `MARK_*`, `HEADER_*` and `PICKER_*` | the same numbers as `--yk-*`: the mark, the name, the pill, the circles and the kid's face on their colour; the picker's faces at `PICKER_FACE` on each kid's `tint`, its title and hint from `KidWords` via `/kid/kids` (the hint names no machine and says nothing about who is missing) |
| Search's door | a circle in the header opens the search page (`KidSurface` "search-page") | the same circle; the box shows only on the search page and its results, focused inside the tap so iOS raises the keyboard |
| A channel's tile | square art: `ChannelChip` in the home rail (`CHANNEL_ART` in a `CHANNEL_COLUMN`), `ChannelTile`, the channels list; with no picture yet, its letter on the square (`channelInitial` in `:core`) | the same square from the same `--yk-channel-*` numbers, a grid at every width on the Channels tab (the television's shape), the hub's `initial` under the picture; a poster that fails removes itself (`posterImg`) instead of drawing a broken image |
| Surprise | the card that leads the Channels tab (`SurpriseCard`, `KidGeometry.SURPRISE_*`, `KidWords.SURPRISE_LINE`); the first cell of the television's grid | the same card from the same numbers and words (`/kid/channels`' `surprise`); before 10.11 a browser had no way to reach Surprise |
| The kid's corner | the face opens `ProfileHubSheet` (`ProfileHubDialog` on the television): the theme chips, Switch who's watching, Change my look, the locked Parent settings | the face opens a sheet with the theme chips alone (`/kid/home`'s `looks`, `KidWords.THEMES`), because a browser is let in for one child and parent settings are the console (`KidSurface` "kid-corner"); the look stays in the browser, as `KidPrefs` keeps it on a device |
| The You tab | the shelves in `YOU_SHELVES` order under the blocked-times card, See all in each shelf's header, no chip strip | the same; the browser's strip of shelf chips went in 10.11 |
| The home feed | one card a row below `KidGeometry.FEED_ONE_UP_BELOW`, `FEED_MIN_WIDTH` tiles above (`PhoneHomeGrid`) | the same rule, generated into kid-tokens.css as `--yk-feed-columns`; the page states no breakpoint (guard 63(d)) |
| The "My colour" wash | `Theme.kidBackdrop` at `KidWash`'s alphas and reach | the same `KidWash` colours in the kid's `theme` and its reach in kid-tokens.css (it was the raw colour at full strength: a band on a phone, a dark arch at 1024px) |
| How many channels | `KidHome.tally` over `KidHome.standing` (`UiState.channelTally`): "Channels 48" on the home and "48 channels" on the Channels tab, every channel this kid can see, pinned ones included, said only once nothing is still settling; until then no number, and the rail and the list end with "N more loading…" (`MoreLoadingChip`). The first frame is the home's own skeleton under its real header, never a sibling's tiles | the same tally from the hub (`channelCount`: `shown`, `waiting`, `count`, `more`, `line`), the home shelf's count and the Channels page's line; the same "N more loading…" tile at the end |
| Before a video's first frame | the video's poster under a wash, the spinner, its title (on the full stage; the portrait slot has it on the page beneath) and "Getting it ready…" (`LoadingPoster`), for the first video and for each one after it in a lineup, until `onRenderedFirstFrame`; the poster from the image cache only, where the card or row the child pressed left it | the `<video>`'s `poster`, above the title the page draws, only for a poster the page has already asked the hub for (`askedPosters`): neither face sends a request to YouTube's image host for the wait |
| Favorites / Watch later | synced between devices (`WatchSync`) | the same lists, traded with devices at `/watchstate` (`HubWatchState`), so a heart on a tablet reaches the television and back; before 10.11 they were hub-local |
| Long titles and names | two lines in a fixed box, ending in an ellipsis (`TileName`); the television's marquee is gone (guard 104) | the same: an ellipsis |
| The door to a parent from Who's watching? | a corner gear with a lock badge and "Parents" (`ParentDoor`): on the phone a tap, then the parent PIN; on the television a held OK, because its settings screen has no PIN, and the hint "Hold OK for parent settings" while the remote is on it | none: the console is another origin (guard 58) |
| Downloads, PiP, listen-only windows | yes | no, by design |
| Search | on submit | as you type |
| Hearts, channel hold menu, Surprise, home rows, pins, page size, show-age | yes | yes |

The television adapts the same pages under three rules of its own. Nothing a
child reads or the remote lands on is drawn inside the safe band, five per
cent of the panel each way (`TV_SAFE_H` / `TV_SAFE_V` in `FormFactor.kt`,
guard 103): a surface such as the rail may run to the edge, its mark and stops
may not. A page settles a whole shelf - rule, heading and row - at the lead
line on every vertical step (`TvShelfSnap` in `TvScroll.kt`), so the row above
the focus is whole or gone; a row settles its focused tile a whole number of
tiles in from its lead (`TvWholeTileRow` / `TvRowSnap`), so its left edge
never shows a sliver of a card. A page opened from content puts the remote on
its first thing once (`TvOpeningFocus`): the home's first tile, Surprise me on
the Channels grid, a channel page's first action card. Left from a page into
the rail lands on the lit stop, not the one level with the focus, and the
Search field lets the remote out (Up and Down always, Left from the start of
the text).

Which kid faces obey each parent control is declared on the control
(`SettingsSurface.honouredBy`, required), and the gate prints what the browser
does not honour, each with its reason (guard 69): today that is a device's
dedication and its pause, Skip sponsors, the television's quality ceiling and
the listening rate.

---

## 7. Screen time — from a rule to a stopped video

**Config.json is not what stops a child on a device.** `SessionGuard` rebuilds
`Limits` from a per-kid SharedPreferences mirror (`limits{sfx}`: one key,
`l_json`, holding the wire's own limits object through
`ConfigJson.limitsMirror`), so a rule on the TV's disk is enforced once the
mirror has it. The mirror has one writer, `SessionGuard.mirrorEveryKid`
(guard 81). `ConfigSync.applyArrived` calls it on every arrival path, and
`MainViewModel.refresh()` calls it for a save made on the device; it reads
`config.json` fresh under one lock, writes every kid, and never writes from a
config that did not parse. Guard 79 holds every `Limits` scalar to the four
places in the document it must reach, and the mirror to being that
document's own object — because the daily cap once shipped with the document
side perfect and a hand-copied mirror still allowing sittings × length. A
mirror an older build wrote (the `l_*` keys, one per field) is read until the
first write removes it; one that does not parse is rebuilt from `config.json`
where it is read (§8).

One engine, two state holders: `ScreenTime` in `:core` decides the pause,
the windows, the sitting and its break, and the day for both faces
(`decide`, `afterTick`, `remaining`; guard 84), and each face only holds the
state it decides over.

- **Device: `SessionGuard`.** `checkStart` is a play *attempt* that keeps
  the state `ScreenTime.decide` hands back (spends a break pass, lifts a
  lapsed lock, starts a fresh sitting) and logs; `tick` re-checks
  every 5 s at the channel's drain rate; `blockReason` is the read-only twin a
  banner is drawn from, and `kidState` the whole page's state it is the
  sentence of (`KidState.of` over the same code the hub's verdict carries,
  guard 96), which rests the home — the banner with its icon, the videos
  dimmed, every ▶ hidden — and says when it lifts, so the page wakes itself
  then. A screen that only looks must call `blockReason` or `kidState` —
  drawing a home screen with `checkStart` would spend the parent's break pass.
- **Browser: `HubPolicy.mayPlay`** returns a verdict and nothing else, over
  a sitting `HubWatchMeter` keeps in memory for each kid across every
  browser they are signed in on, moved on every beat from any of them by
  the wall clock (a restart is a fresh sitting; signing in again is not,
  so a new session meets the break and the spent pass another one left —
  a child who knows their password can mint one at will); the stopping is
  `HubStream.pump`'s per-chunk gate, which re-asks before every 2 MB. The
  beat reply carries the refusal as `block`, the next stop as `stop` and the
  header's pill as `pill` (the stop's words, whole, by the tie-break every
  face uses, `bindingRemaining`): the page pauses on `block` and shows its
  sentence, warns once from `stop`, redraws the pill — so a sitting that began
  since the last beat renames the clock — and draws `/kid/home`'s `block` as
  a banner over the shelves and its `windows` on the You tab (`KidSurface`
  "time-block"), deciding none of it. The `block` is the page's `KidState`,
  built on the hub by the constructor the device calls: its `icon` sits
  beside the sentence, the page rests while it is set, and `untilSeconds`
  wakes the page when a break or a window lifts. A page
  cached from before that ignores `block` plays what is buffered until the
  next chunk is refused.
- **A phone's corner window: `PlayerPip`.** A picture-in-picture window
  spends a sitting like any player, so it may not spend it unseen: at a
  video's end it asks `PlayerPip.atVideoEnd` before anything is lined up —
  only the child's own Up next steps on, the channel's autoplay waits for
  full screen (`mayAutoplay`), and otherwise the window closes and the shelf
  is what's left. The window carries pause and close. Settings, the
  who's-watching picker and the profile hub end a live window as they open
  (`YieldPip` → `PlayerActivity.finishLivePip`); a hold menu does not, so a
  child keeps watching small while choosing, and the home does not re-ask
  who's watching under a floating video (`PlayerActivity.isFloating`). The
  home's time pill counts the floating video down with it
  (`PlayerActivity.floatingPlayback` into `rememberTimeLeft`) and re-reads
  the moment it stops. Guard 97.

Shared arithmetic lives in `:core`: `Budget.dayMs` = min(sittings × length,
daily cap) + bonus (guard 50); `Whitelist.limitsFor(kid, device)` resolves the
family, kid and per-device pauses to the latest (on `:app` always through
`limitsHere`, guard 80); `ScreenTime`, the engine over `TimeWindows` and
`Budget` (guard 84); `Grants`; `FamilyDay`; `KidWords`, the one vocabulary
(guard 51).

A parent's pause has two lengths: until midnight, or until a grown-up turns
it back on (`PAUSE_UNTIL_RESUMED`). On the phone every control that sets one
asks which, in one dialog and one set of words (`PauseChoiceDialog` over
`SettingsLines`): the family switch under *Everyone at once*, a kid's card on
the root and their page, and a device's page. The kid card used to pause
straight to midnight, and then said "Paused until midnight" even for a pause
with no end. The console draws the phone's pause lines, built on the hub by
`SettingsLines` with the hub's clock (`/api/state`'s `lines.pause`, guard
99), and is handed the open-ended pause by name (`pausedOpen`), because the
sentinel as a number does not survive a browser: every console edit that
copied a kid's limits once sent it back wrapped negative and lifted the
pause. It offers the same two lengths and Resume, for everyone on the home
page and for a kid on theirs, through `POST /api/pause` with the open-ended
one sent as `open: true` (`HubWeb.pauseKid`, guard 100), the shape a
device's pause already took.

**Rules live on a kid once one exists.** `limitsFor` reads a kid's own
limits as soon as the profile resolves, so the family block is dead then
except for its pause. `FirstKid` in `:core` is what both faces do when a kid
is added: the first kid takes whatever rules the house still holds (the
family keeps only "pause everyone"), and a later kid starts with the first
kid's rules, never their pause, break pass or a skipped window ("skip
tonight's bedtime" is tonight's, not a rule) — the phone through its form
(and a "Same rules as Emma" box, ticked while they match), the hub through
`FirstKid.seated` on any patch that adds a kid, since the console sends a
new kid with no limits. A new install has no kid until a parent adds one
("Add your first kid" on the phone's Settings root, or the console's Kids
page); nothing invents one. Only a kid-less config that already holds a
rule, a blocked time or a screening age is turned into one kid called
"Kid", once, on the admin phone (`FirstKid.migrate`, its id derived from
the config so two phones mint the same kid).

| Rule | Phone / TV | Browser |
| --- | --- | --- |
| Daily budget (cap, or sittings × length) | yes | yes, as one day total |
| Sitting cap → forced break; break between sittings; "skip the next break" | yes | yes, one sitting per kid across all their browsers, kept in memory by `HubWatchMeter`: signing in again carries it on, a restart is a fresh sitting and a skipped-break pass usable once more |
| Blocked windows | yes; honours `passUntilMillis` ("skip tonight's bedtime") and `allowListening` (sound-only) | yes; the skip honoured, and an `allowListening` window blocks outright — a browser has no sound-only mode, the television's rule |
| A grant waives a window | yes (`windowPassUntil`), from when the device hears it | yes, from the tap (`Grants.passUntil`); a tap the hub's clock has not reached yet (a fast phone clock) waives nothing until it does, then at most its minutes |
| Pause: everyone / this kid / this device | yes / yes / yes | yes / yes / not applicable — a browser has no pairing token (declared, with reason) |
| Minimum video length | a listing filter only; a saved list, queue or download can still play a short one | a **play refusal** — the browser is stricter here |
| Which day it is | `homeZone` when a parent has named one, else the device's own zone — its day, its grants, its windows and its weekend (`SessionGuard.zone`, from `l_zone` beside the mirror), so a device away from home keeps the home clock | `homeZone`, required for any window or budget (`Whitelist.needsHomeZoneFor`, the one predicate). Named on either parent face, the home-zone control: a phone fills in its own the first time a save finds a rule that needs one (`ConfigStore.save`, under the lock, and never clears one a form did not know), but only a place that follows summer time, never a fixed offset such as `Etc/GMT+5` or `UTC` from a phone set by UTC offset (`FamilyDay.isPlace`, the rule its picker offers from too; otherwise the Kids row asks a parent to pick), and shows and changes it on its Kids page; the console proposes the browser's own zone with a banner on every page and draws "needs a home zone" on the kid's day bar, and the hub refuses a name it cannot read (`UNKNOWN_ZONE`). Guard 94 |
| Stop latency | 5 s | the next beat (20 s), or the next 2 MB chunk for a page that ignores `block` |
| Sentences | `KidWords`, the bedtime one through `KidWords.refusal(reason, windowLabel, reopensAt)` and its times through `KidWords.clock`, and `KidNotices` — whose pause notices are `KidWords`' own, through `SessionGuard.pausedMessage` | `KidWords.refusal` with the same three arguments, its times spelled by the browser's `Accept-Language` — on a refused play (`/kid/media`'s `say`) and in `block`, which the page draws as the home's banner and under a paused video |

The minute of watching has four homes: `limits{sfx}.dailyWatchedMs`
(milliseconds, the live figure), this device's own cell in `files/usage.json`
(whole minutes), the hub's cell for that device in `/data/usage.json`, and
`limits{sfx}.peerMs` (the sum of everyone else's cells). Beside them a 60-day
per-day history string, the 7-day ledger and a 14-day digest. A device out of
touch counts only its own minutes and gives the child *more* time, never less
— the chosen direction of error throughout, because a wrongly taken minute is
the failure a parent cannot debug.

Grants travel two ways on purpose: `POST /grant` to whatever is awake (fast)
and as a `Grant` with an id inside the merged config (durable, for the TV that
was asleep); `Grants.unseen` dedups by id. A phone dates a grant by the
family's day (`UsageSync.today`), every device keeps only that day's, and
expiry is a phone's next save tombstoning past days by that same day; the hub
never does.

---

## 8. The safety spine — which way each mechanism fails

Decided per mechanism by different authors, each argued well in its own file;
this is the table nobody had.

| Mechanism | Fails | Why | Where |
| --- | --- | --- | --- |
| A removed channel, kid, card, row, grant or device assignment | **absent** | asserting presence against a tombstone needs proof | `ConfigMerge.safeState` |
| A lifted block (family or per kid) | **present** | lifting needs proof of having *seen* the block; a re-block from a phone that never saw the lift is honoured | `ConfigMerge.safeState`, `decide` |
| A video the family blocked, allowed for some kids | **closed** for every kid who exists and was left out (the block becomes one per kid); **screened**, not blocked, for a kid added later or a device that resolves to no kid | the format cannot name "everyone but these"; the alternative was an allow that never took effect. Both faces say so before the answer | `VideoRulings.allow`, `SettingsSurface.RULING_SPLIT_NOTE` |
| A verdict missing on a shelf | **closed** (hidden) | not yet proven safe | `Screening.isVisible` |
| An index row with no verdict, in the browser | **closed** (hidden), and counted on the console | not yet proven safe; the count is what tells a parent nobody is screening | `Screening.isVisible`, `HubCatalogue.summary` |
| A phone screening the hub's catalogue | **off** unless a parent turned it on, on that phone; at most one call a quarter hour | it spends the parent's API balance | `CatalogueSweep.before` (guard 91) |
| A deep check that cannot finish at play time | **open** (plays once, caches nothing) unless `reviewIncompleteChecks` | the child is not punished for an outage | `DeepCheck` |
| A phone's picture-in-picture window at a video's end | **closed**: the window closes, unless the child's own Up next holds the next video; the channel never appends in the corner | nobody may be watching a corner, and the sitting it spends is the child's | `PlayerPip.atVideoEnd` / `mayAutoplay` in `PlayerActivity.showEndCard` (guard 97) |
| Autoplay, "More from" and Similar in the player | **closed**, as on every shelf | the rows run `KidFilter` over this kid's channels only; the deep check still runs at the press, and only that fails open. The browser's autoplay draws from `catalogueFor`, the same filter | `KidFilter`, `PlayerActivity.channelCandidates` / `loadSimilar`, `HubKidHome.nextAfter` |
| A parent-added home row whose source this kid cannot see, or a playlist none of their channels is known to own | **closed**, on every face: not drawn, not fetched, and its id not sent to the browser | a row is the parent's arrangement, never a way round who a channel is for | `HomeRows.rowSource`, `MainViewModel.customRows`, `HubKidHome.customRowsJson` |
| An enrolment `kind` an old or new build does not recognise | **DEVICE** (no API key) | failing open hands a credential to a television | `HubTokens` |
| The hub's clock half with no `homeZone` | **closed**, and said on the console (a banner naming the kids, each kid's day bar), with the browser's own zone one click away | thirteen hours wrong is worse than a refusal | `ScreenTime.decide`, `HubWeb.todayJson` |
| A pause on a hub with no zone | checked anyway | an instant needs no calendar | `ScreenTime.decide` |
| A browser's sitting on a hub with no zone | measured anyway | a break needs no calendar | `ScreenTime.decide`, `HubWatchMeter` |
| A hub restart mid-sitting | **more time** (a fresh sitting; a skipped-break pass usable again) | in memory, like the minutes meter | `HubWatchMeter` |
| Signing in again mid-sitting (a new session, a private tab) | **the same sitting**: the break still running, the pass still spent | a child who knows their own password mints a session at will; one sitting per kid, as the minutes are one group | `HubWatchMeter` |
| Budget edges; peers out of touch; a browser that stops beating | **more time** | a wrongly taken minute cannot be debugged | `UsageSync`, `HubWatchMeter` |
| An orphaned `profileIds` | **closed** (Reserved), everywhere: every stamped write and every merge, by one rule | empty means everyone, so widening a list a removed kid owned shows a sibling what was not meant for them | `KidRefs`, `ConfigStamp.stamped`, `ConfigMerge.scrubReferences` |
| A channel not fetched yet | **a door, not a count**: it may be a pin or a search scope, and it is "N more loading…" until its first page, on both faces | a cold channel must appear on first launch, and a number that moves is worse than none | `KidHome.standing` / `tally`, through `MainViewModel.standings` and `HubPolicy.catalogueFor` |
| A channel whose feed all waits on screening | **settling**: no tile, no pin, counted as loading | an all-held tile opens onto an empty grid, which reads as broken | `KidHome.Standing.CHECKING` |
| A download no source on this device holds | **shown** on the offline shelf | the parent approved it, as they did a sideloaded file; a sibling's download is placed by video id and hidden | `MainViewModel.visibleDownloads`, `KidReach.siblingsOnly` |
| An unreadable `config.json` | **refuse** a console edit (503 on the hub; the worker is a no-op on a device) — except two ways out on the hub, both of which keep the unreadable bytes as `config.json.unreadable` first. A restore is stamped against the newest version the ring can still read (up to one burst of edits older than what the hub last held; with none, the file's own bookkeeping, minting nothing) and answers `repaired`; whatever changed after that stand-in and is the same in the backup — an added channel, but also a raised limit or a lifted block — comes back from the devices. A device's `POST /config` is adopted whole, as `ConfigMerge` adopts a peer over any local text it cannot read. On a device, a save made from the last good copy or a push adopted whole keeps the bytes the same way, because the write that keeps them is the hub's too. A backup download on that hub hands out the restore's stand-in, marked `versionAt`, and answers 503 with a reason when nothing reads; both faces' restore confirms date a stand-in by `versionAt` (`BackupFile.versionAt`), never by its download. A phone's Back up on a damaged file refuses with a reason instead of writing an empty family | writing emptiness over a real file is the one destructive outcome; a restore and a push bring their own content | `HubStore.degraded`, `HubStore.edit(overUnreadable)`, `HubStore.merge`, `ConfigStore`, `ConfigFile.commit`, `HubVersions.backupSource` |
| A `devices.json` or `browsers.json` that does not parse | **read as empty**, and the next write keeps the damaged bytes as `<name>.unreadable` before it replaces them | refusing to write would lock a parent out of the hub they are recovering; the copy is what a hand edit one comma from readable needs | `HubTokens.write`, `HubBrowsers.write`, `writeAtomically(keepUnreadable)` |
| A guessed kid password, direction PIN or parent PIN | **closed** after five wrong for a minute, doubling to fifteen (five for the parent PIN), per kid and per door owner; a lock file that does not parse forgives everyone | a door that does not count is a door a sibling can try all afternoon; a lock nobody can open is worse than one more round of five | `GuessLock`, `DeviceLocks` |
| An enforcer mirror that does not parse | **rebuilt** from `config.json` where it is read; with the config unreadable too, the legacy keys — gone after the first write, so no rules | the mirror is a cache whose truth is on the same disk | `SessionGuard.limits` |
| A mirror write from a config that does not parse | **skipped**; the last rules that parsed stay in force | an empty read written over the mirror is no rules on the box that does the stopping | `SessionGuard.mirrorEveryKid` |
| The first-admin bootstrap | **open** to the first well-formed requester while the TV's QR screen is up, and only until a phone is approved (a managed TV never re-arms it) | physical possession of the remote is the gate | `LanServer.pairVerdict` (guard 89), `PairingWindow` |
| A hub older than a peer that syncs with it | **warned, never blocked**, on the phone and on the console | the loss happens in the hub's own rewrite (`HubStore.edit`), not in a push, so refusing to sync protects nothing and stalls every device that sweeps the hub | `BuildSkew`, `DeviceFleet.hubBehind`, `HubWeb.behindJson` |
| `/sync-now` | unauthenticated | carries nothing, grants nothing | `nudgeVerdict`; open in `LanServer.Route` (guard 105) |
| The hub's outbound allow-list | **closed** at every hop of a call, not only the request as asked: a redirect to a name is refused before DNS, one to a bare address before any byte of its request. A refusal is never retried, and one met under the extractor reads as a bot wall | a redirect is a second request, to wherever YouTube's answer says; refused, it must not make the hub ask YouTube more often than the wall it usually is | `Http.HostAllowList`, `Http.Refused`, `OkHttpDownloader` (guard 7(g)); `HubAllowListLiveTest` in the extractor canary arms it against real YouTube |

---

## 9. Households — what each shape gets, and loses

| Shape | Gets | Loses |
| --- | --- | --- |
| One device, the phone is the kid's too | everything local | never elects a master, so the deep crawl never runs; search covers browsed depth only; nothing to sync with |
| Phone(s) + TVs, no hub | push and pull, grants, the ledger relayed by the phone, co-parents meeting on a TV | convergence while nobody is home; the browser face; the five-slot rollback ring; the diagnostics drain; playlists in any browser |
| Phone(s) + TVs + hub, Android parents | everything | — (the browser's few deliberate rule differences, §7: no device pause, no sound-only window, a stricter minimum length; the catalogue is screened at 30 a quarter hour by a phone that opted in) |
| Hub + an iPhone parent (console is the only admin surface) | the console and the browser face; names the home zone (the console's banner and Kids page); the console by decision rather than as a stopgap, since no native Apple app is planned (`OPEN-QUESTIONS.md` §3) | no grant is ever tombstoned; no restyle is ever adopted; **no verdict is ever minted** (screening on means an empty browser; the console says how many videos wait for a phone, and each channel how many of its own are waiting for a verdict, and the hub's own screener is designed, not built); a household with no Android device at all never arms the hub, so it has no index either |
| Apple child devices (iPad as a PWA) | the kid page, Guided Access as the lock; Favorites, Watch later and hearted channels that reach the TV through the hub (`/watchstate`); decided as the Apple answer, no native app (`OPEN-QUESTIONS.md` §3) | per-device pause; Up next and recent searches stay on the iPad. AirPlay covers the television |

---

## 10. Where state lives

**A device** (`files/` unless marked prefs; `{sfx}` is `""` for the first kid
a device registered and `_<profileId>` after — `ProfileNamespace`;
`docs/ARCHITECTURE.md`'s data-on-disk table says what each one holds):
`config.json` (and `config.json.unreadable`, only after a write displaced
bytes that would not parse) · `screening.json` · `usage.json` +
`usage-day.txt` (the ledger — not curation, guard 44) ·
`lists/` (`watchlist{sfx}.tsv`, `watchlater{sfx}.tsv`,
`channels{sfx}.tsv` and their `_removed` twins, moved in from the files root
on first open; a root `watchlist.tsv` is only ever an old backup's, adopted the
same way) · `queue{sfx}.tsv` ·
`video_cache/` · `search-index/` · `playlist_cache/` · `stats_cache/` and
`digest` (parent's phone) · `local/` and downloads · prefs `pairing` (with
`hub_leave_owed`, devices still to be told to leave a hub),
`settings`, `limits{sfx}`, `watch_history{sfx}`, `usage{sfx}` (tile opens, not
minutes), `channel_usage{sfx}`, `kid_prefs{sfx}`, `search_history{sfx}`,
`profile_ns`, `active_profile`, `profile_looks`, `source_cache`,
`source_first_seen`, `sync_notices`, `updater`, `downloads`, `diag`, `backup`,
`player`, `guess_lock` (the picker's and the parent PIN's counts of wrong
guesses — device-local, not backed up), `hub_catalogue` (a parent's phone's
opt-in to screening the hub's catalogue, its last batch and spend — not
backed up), and `secrets` / `secrets_plain` (the
key; excluded from backup, guard 9) · WorkManager's own
`androidx.work.util.*` prefs. Three different things are called "usage".
Every one of these is a row in `DeviceStores.kt` with its three decisions
(per kid, backed up, travels) and why, and nothing else in the app opens a
prefs file or a path under `filesDir` (guard 9). The backup rules are written
from the rows and guard 9 compares them: every kid's prefs and `lists/` ride,
and so do `config.json`, `screening.json`, `settings`, `pairing`,
`profile_ns`, `player` and `downloads`; the caches, counters, locks, the
ledger, Up next and the AI key stay.

**The hub's `/data`:** `config.json` · `devices.json` (self token, recovery
token, password record, every enrolment — four credentials in one file, the
one a locked-out parent is told to hand-edit) · `secrets.json` · `usage.json` ·
`screening.json` · `browsers.json` · `kid-history.json` · `kid-searches.json` ·
`kid-lists/` · `versions/` · `search-index/` (+ `playlists/`, `refresh.json`) · `crawl-paused` ·
`config.json.unreadable` (only after a restore or a device's push wrote over a
file that would not parse: its bytes, served by nothing) ·
`devices.json.unreadable` and `browsers.json.unreadable` (only after the hub
wrote over a copy it could not parse, a hand edit with a typo say: those
bytes, read by nothing, for the parent to fix and move back).
Lose the volume and `config.json` refills from the first device that syncs;
`devices.json` does not — everyone re-enrols, the password is gone, a new self
token re-elects the master. A browser's lists and history have copies on every
device that trades `/watchstate`, and `GET /api/backup` carries them too:
the config, every kid's lists and history as `watchState` (the wire the
devices trade, `HubWatchState.exportJson`), and each kid's recent searches as
`searches`, the one hub-only field. A restore merges the lists and history
through `HubWatchState.mergeJson`, so nothing removed since comes back, and
fills searches only for a kid that has none on that hub (they carry no
stamps). Up next, enrolments, `browsers.json` and AI verdicts stay out. On a
hub that cannot read its
`config.json` it carries the newest version in `versions/` that still reads,
marked `versionAt`, and with none it answers 503 with a reason, never a 500.
A restore on either face dates such a file by `versionAt`, so "made today"
never sits over rules days older. A kid's browser sitting and the
unsettled seconds live in memory only (`HubWatchMeter`), so a restart is a
fresh sitting.

Both faces write every document a store reads back through `AtomicWrite`
(guard 107): a temp file, synced, then moved over the document by one atomic
rename. On a volume that refuses that rename, the old document is renamed
aside to `<name>.old`, the new one takes the name and the aside copy is
deleted, or renamed back if the new one cannot take the name - never the
JDK's own non-atomic replace, which deletes the document first. A finished
download and the index's quarantine are moved with its `moveOver`.
Thumbnails, subtitle files and the update APK are streamed to their own
names and are outside it: a torn one is a broken picture or a failed
install, never a document read as empty. The hub's key file does not keep a
failed write's temp file, which would hold the key past a clear. Twelve stores used to hand-roll it with no fsync, seven of
them deleting the document before a second rename with nothing behind it,
and thirteen wrote whole files with a plain truncating `writeText` - a kid's
lists and their tombstones, the feed caches, a restore slot, the pause
marker. None does now but the hub's write probe, which must create the very
file it tests.
`devices.json` and `browsers.json` also keep bytes that will not parse as
`<name>.unreadable` before the next write replaces them, because their
readers take such a file for an empty one and the boot's next write would
otherwise erase every enrolment and the password. `config.json` does the
same on both faces, through the one core both stores hold (`ConfigFile`,
guard 108): a device's save on its last good copy, a push adopted whole
and a restore each keep the damaged bytes, where only a hub restore and a
hub push used to. Most other stores still
read a damaged file as empty and write over it — the ledgers, the screening
cache, a browser child's history and searches, the key file — and opting one
in is one argument.

---

## 11. The image and the release chain

**The hub image.** It is built only behind the gate. When **Build** succeeds
on a push to `main`, `hub-image.yml` runs on its `workflow_run` — and does
anything only if that run succeeded, was a push, and came from this
repository — and checks out the commit that run tested
(`workflow_run.head_sha`). It hashes the files the image is built from; if
GHCR already holds an image of exactly that content (`:in-<hash>`) the commit
only gets tags, otherwise it builds from the repo root (the image carries
`:core` and `:crawl`) — the Gradle stage once, natively, on `$BUILDPLATFORM`,
the runtime stage per platform — for `linux/amd64` and `linux/arm64`. Every
run tags its commit `:<sha>`, the rollback (`YOSEMITE_KIDS_IMAGE` in the
compose `.env`); `:latest` moves only to a commit that is still main's tip
and whose gate passed. Runs take turns in one queue that holds a single
waiting run, so a commit whose run was displaced by a newer one has no
`:<sha>`: a rollback takes a tag GHCR lists. Guards 92 and 93 hold that
shape. The NAS only pulls (`docker compose pull && up -d`). On start the
entrypoint runs as root, *proves* `/data`
writable by creating a file under each candidate identity (a Synology share can
be mode 000 with an ACL carrying the real permissions, where `chown` lies),
then `setpriv`s so the JVM is PID 1; `DataDir` repeats the probe in-process;
`Main` arms `Http.restrictTo(HUB_HOSTS)` before anything can fetch; one
listener on 8765 carries `/`, `/kid` and every device route. `/health` →
`{ok, version, configOk}` — `configOk` is a flag `load` and `commit` keep,
keyed by the file's stamp, so the probe never waits on the store lock.

**The app.** Bump `versionCode`, `versionName` and `hubVersion` together
(guard 39), gate, commit, fast-forward `main`, push; `assembleRelease` with the
one release key (the sole trust anchor for self-update); a GitHub release
`vX.Y.Z` carrying the constant asset name; `version.json` at the repo root
points at it. A device fetches `version.json` once per process; a phone can
make a TV download and raise the installer (`POST /check-updates`) but cannot
press it. `Updater` never installs an older `versionCode`, so a config format
can never walk back — **plan every format change forward-only.**

**Skew.** `HubStore.edit` re-serializes the whole document through the model,
and it is not only the console that calls it: a restore, setting the AI key
and — while the hub holds the search-index slot — its own six-hourly
heartbeat (`HubMaster`) do too. So a hub behind a peer that has written a
newer field drops it; the unit's stamp does not move, and the next merge with
a phone settles that unit by the tie-break (`ConfigMerge.pickValue`), which
can carry the loss to the family. New fields ride a two-release gate, which
nothing enforces. The hub's version is read on both faces, through one rule
in `:core` (`BuildSkew`, by name: the hub has no versionCode). The phone
folds `/status.hubVersion` into the peer's `versionName` and judges the peer
it filed as the hub by it: the hub's row and card say *older than this phone*
in amber, a banner over Devices & sync says what that costs, and Push names an
older hub as the reason a pair stays apart. Every device sends
`X-Device-Build` on each LAN call, the hub keeps it per enrolment
(`HubTokens.noteSeen`), and `/api/state` carries `hub.behind`, which the
console draws as a banner. Neither face blocks anything: a push is merged as
JSON and drops nothing the hub holds, so the phone keeps syncing and warns.
The cure, every face keeping what it does not model, is ROADMAP §10.18. A
legacy device's `GET /config` re-serializes through *its* model and launders
the sync blob out, so a delete does not cross a legacy hop (the change log
makes it visible).

---

## 12. The seams this map found

Each is designed in `ROADMAP.md` §10; this is the index.

- The unmaking half, the revoked state and the phone's inventory landed
  (§2.3); a phone's pairing token doubles as its credential at its
  televisions. → §10.3
- Two devices that edit one channel before they sync resolve it whole, by
  one stamp, so the restriction can lose to a note; a kid, a card or a row a
  parent did not touch is still written back from the form's copy; channel
  notes and two phone lookups still join by tile name, which a label
  renames. → §10.4, which is done and names these as what it left
- The hub's catalogue is screened only by a parent's Android phone that opted
  in; a household with none has nothing to screen it with. → §10.5
- Every door counts attempts with one `RateWindow` now (guard 109; wrong
  answers to a guessable secret are `GuessLock`'s), the two short codes are
  one machine, `CodeBook` (guard 110), "fifteen minutes" is written once, in `SyncCadence`
  (guard 106), every store writes through `AtomicWrite` (guard 107), and the
  two config stores share one core, `ConfigFile` (guard 108); every face
  reads the caps, empty lines and titles `KidSurface` declares (guard 111),
  and a KDoc sits on what it describes (guard 112). What is left is the
  playlist caps, which still differ per face. → §10.8, which is done and
  names that as what it left
- A peer older than the newest field in use drops it on its next local write;
  the hub's case is now seen on both faces, not cured. → §10.18
