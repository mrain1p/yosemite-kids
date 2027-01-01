# Yosemite Kids pre-commit check: compile, offline unit tests, worker tests.
# Usage: .\scripts\check.ps1 [-Quick|-Guards]
#
#   -Quick    step 0 + compile
#   -Guards   step 0 only: the source guards, no SDK, no Gradle, no
#             local.properties. Mirrors check.sh --guards.
param([switch]$Quick, [switch]$Guards)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if (-not $Guards -and -not (Test-Path "local.properties")) {
    Write-Host "local.properties is missing — create it with sdk.dir=<path to Android SDK>" -ForegroundColor Red
    exit 1
}

# --- 0/4 invariants a test cannot state ------------------------------------
# Each of these is a property that has to hold across a whole file, so no
# assertion can pin it. See docs/archive/PLAN-sync.md.
Write-Host "== 0/6 source invariants" -ForegroundColor Cyan

function Fail-Guard($message) {
    Write-Host "guard FAILED: $message" -ForegroundColor Red
    exit 1
}

# The merge must read no clock. That is what makes idempotence and
# associativity structural rather than artifacts that hold only while a test
# freezes the clock, and it is why a TV with a bad RTC cannot drop a parent's
# active pause into the shared document.
# The master election is held to the same rule: a "day later" has to be a
# number a test passes in, not a moment the machine running the test is at.
# UsageLedger joins them because its join is a merge in exactly the same
# sense - and see guard 44, which counts merge()'s parameters, because a
# `today: String` argument would sail straight past the match below while
# being precisely the clock this rule exists to keep out.
# ScreenTime joins them because it decides for a device and for a container
# with no zone of its own, so the instant and the week arrive as parameters.
# SyncCadence joins them because every face reads its periods (guard 106):
# it is numbers, and a clock in it would be a period that differs by machine.
# RateWindow joins them because every door counts with it (guard 109): the
# time is a parameter, so a test drives the window and its doubling.
foreach ($clockless in @("Budget", "ConfigMerge", "MasterElection", "UsageLedger", "ScreenTime", "SyncCadence", "RateWindow")) {
    $src = Get-Content "core\src\main\kotlin\io\yosemitekids\app\data\$clockless.kt" -Raw
    if ($src -match "currentTimeMillis|Instant\.now|System\.nanoTime") {
        Fail-Guard "$clockless.kt reads a clock. Take the time as a parameter (see ConfigStamp.stamped)."
    }
}

# Every config write goes through one commit, which strips the API key. That
# is guard 108 now; it replaced the writer count that stood here.

# buildCurrentConfig must copy the baseline, never construct a Whitelist: a
# positional constructor silently defaults out any field the form does not
# name, which would erase the sync blob from every save and every push.
# The shaping lives in SettingsForm.toConfig now, so both files are held to it.
$settingsSrc = Get-Content "app\src\main\java\io\yosemitekids\app\ui\Settings.kt" -Raw
foreach ($formFile in @("app\src\main\java\io\yosemitekids\app\ui\Settings.kt", "app\src\main\java\io\yosemitekids\app\ui\SettingsForm.kt")) {
    if ((Get-Content $formFile -Raw) -match "return Whitelist\(") {
        Fail-Guard "$formFile constructs a Whitelist. Use baseline.copy(...) so new fields are inherited."
    }
}

# :core is the code the Android app and the Docker hub both run. The moment it
# imports Android the hub cannot build it — and that failure would surface in
# the hub's build, a long way from the edit that caused it.
$androidInCore = Get-ChildItem -Recurse -File -Filter *.kt core\src\main\kotlin, crawl\src\main\kotlin |
    Select-String -Pattern '^import (android|androidx)\.' -List | ForEach-Object { $_.Path }
if ($androidInCore) {
    Fail-Guard "a shared module imports Android ($androidInCore). :core and :crawl must stay plain JVM so the hub can use them."
}

# The same rule one level up: an Android plugin here would let the above in
# without tripping the import check.
if (Select-String -Path "core\build.gradle.kts", "crawl\build.gradle.kts" -Pattern 'com\.android|kotlin-android|libs\.plugins\.android' -Quiet) {
    Fail-Guard ":core or :crawl applies an Android plugin. Both must stay plain JVM modules."
}

# The merge's tests belong in :core. In :app they still pass, but they prove
# the merge works *on Android* — and the hub, the other consumer of the exact
# same code, would be running it with nothing covering it.
foreach ($t in @("ConfigMergeTest", "ConfigStampTest", "ConfigSyncFormatTest", "SyncDecisionTest")) {
    if (-not (Test-Path "core\src\test\kotlin\io\yosemitekids\app\$t.kt")) {
        Fail-Guard "$t.kt must live in core\src\test — there it covers the hub too, in :app it does not."
    }
}

# The hub must not depend on :app. :app is Android, and the whole reason the
# hub can share this logic is that the shared half was lifted into :core. A
# dependency here would drag the Android SDK into a container build.
if (Select-String -Path "hub\build.gradle.kts", "crawl\build.gradle.kts" -Pattern 'project\(":app"\)' -Quiet) {
    Fail-Guard ":hub or :crawl depends on :app. Anything they need belongs in :core or :crawl."
}
# And the layering inside the shared code: :crawl (network, disk, clock)
# builds on :core (the pure rules), never the reverse.
if (Select-String -Path "core\build.gradle.kts" -Pattern 'project\(":crawl"\)' -Quiet) {
    Fail-Guard ":core depends on :crawl. The rules must not depend on the crawler; move the shared piece down into :core."
}

# The hub answers /status with the keys LanClient.fullStatus parses. The hub
# cannot depend on :app to check that, so the contract lives in a test — and
# this makes sure the test is still there to check it.
if (-not (Test-Path "hub\src\test\kotlin\io\yosemitekids\hub\HubServerTest.kt")) {
    Fail-Guard "HubServerTest.kt is missing — it pins the /status wire contract with :app."
}

# Every text file in the working tree ends its lines with LF, and only `.bat`
# is allowed not to.
#
# Two failures, and the second is the one that hid.
#
# A CRLF shell script has a shebang ending in a carriage return, which the
# kernel cannot resolve, and the error is "not found" for a file that is
# visibly present. That cost half an hour on gradlew during the hub's first
# container build — and this check runs on Windows, which is where such a
# file is created in the first place.
#
# The second: THE GATE READS THOSE FILES. `* text=auto` left 334 of the 451
# tracked text files CRLF in a Windows checkout (527 tracked in all, the rest
# declared binary), and a bash guard's pattern — a `$` anchor, an awk range
# ending `^}$` — matches a line that now ends in a character it was never
# written to expect. A guard that greps one reports clean on a tree it cannot
# see into.
$crlf = @(git ls-files --eol) |
    Where-Object { $_ -match 'w/(crlf|mixed)' -and $_ -notmatch '\.bat$' } |
    ForEach-Object { ($_ -split "`t")[-1] }
if ($crlf) {
    Fail-Guard "CRLF line endings in: $($crlf -join ', ')
A container cannot run a CRLF script, and the gate cannot READ a CRLF file the
way its patterns expect - a guard that greps one reports clean on a tree it
cannot see into. Check .gitattributes says eol=lf, then renormalise the index in place:
  git add --renormalize .
NOT 'git reset --hard': this gate runs before a commit, which is exactly when
there is uncommitted work for it to destroy."
}

# The hub's container must be able to take ownership of its bind-mounted
# /data. A USER instruction would start it unprivileged, the chown would be
# impossible, and the container would crash-loop on its first write with a
# permission error and no admin token in the log. Privilege is dropped in
# docker-entrypoint.sh instead, after the volume is repaired.
if (Select-String -Path hub/Dockerfile -Pattern '^USER ' -Quiet) {
    Fail-Guard "hub/Dockerfile has a USER line. It must drop privileges in docker-entrypoint.sh, after chowning /data."
}
if (-not (Select-String -Path hub/Dockerfile -Pattern 'docker-entrypoint.sh' -SimpleMatch -Quiet)) {
    Fail-Guard "hub/Dockerfile no longer installs docker-entrypoint.sh — nothing will fix /data ownership or drop root."
}
# The entrypoint must prove the volume is writable, not infer it. Its first
# version chowned and exec'd, assuming a successful chown meant a writable
# directory — on a NAS share of mode 000 with an ACL, it does not, and the
# hub died on its first write in a restart loop. can_write() actually
# creates a file; nothing else is an answer.
if (-not (Select-String -Path hub/docker-entrypoint.sh -Pattern 'can_write' -SimpleMatch -Quiet)) {
    Fail-Guard "hub/docker-entrypoint.sh no longer tests writability. A chown that succeeds does not mean the volume is writable."
}

# A doc path named in source is a promise. Renaming the doc leaves the
# pointer behind, and the place it is read is a container log at 3am.
$docRefs# node_modules excluded: scripts/smoke installs Playwright there, and its own
# docs and error strings are not this repo's promises.
$docRefs = Get-ChildItem -Recurse -File app/src, core/src, crawl/src, hub/src, scripts |
    Where-Object { $_.FullName -notmatch 'node_modules' } |
    Select-String -Pattern 'docs/[A-Za-z0-9_.-]+[.]md' -AllMatches |
    ForEach-Object { $_.Matches.Value } | Sort-Object -Unique
foreach ($d in $docRefs) {
    if (-not (Test-Path $d)) { Fail-Guard "source points at $d, which does not exist." }
}

# includeSecrets must default to true. The settings form autosaves on a
# fingerprint change and nothing else, so a key edit that stopped moving the
# default fingerprint would never be saved at all — the key lost on the phone
# itself, not merely unpropagated.
if (-not (Select-String -Path core/src/main/kotlin/io/yosemitekids/app/data/ConfigJson.kt -Pattern 'includeSecrets: Boolean = true' -SimpleMatch -Quiet)) {
    Fail-Guard "ConfigJson.fingerprint must keep includeSecrets defaulting to true. Only a secretless peer passes false."
}

# The word `secretless` is the phone's own vocabulary and must not appear in
# :hub at all. A hub says whether it holds a key (`holdsKey` on /status) — a
# fact about its own storage, which it is the only party that knows — and the
# phone decides what that means for its checks. Spelling the phone's flag on
# the hub is how a peer starts asserting the phone's conclusions.
# Counted, not -Quiet: with pipeline input Select-String -Quiet emits one
# boolean PER FILE, and a non-empty array is truthy, so the guard would fire
# on every build no matter what the files contained.
if (@(Get-ChildItem -Recurse -File hub/src/main | Select-String -Pattern 'secretless' -SimpleMatch).Count -gt 0) {
    Fail-Guard ":hub must not advertise secretless. A hub reports holdsKey about itself; what that means for a fingerprint is the phone's conclusion."
}

# `secretless` and `isHub` answer two different questions and were one flag
# until a hub could hold an API key of its own. `secretless` is only ever
# "which fingerprint is this peer judged on"; `isHub` is "what kind of thing
# is this". Reading the first to answer the second fails silently and in four
# directions at once: rediscovery sweeps the /24 for a NAS, the hub card
# cannot find it, the index relay pushes at a peer that answers 405, and
# POST /leave-hub removes nothing. PairedDevice.kt declares the flag,
# PairingStore.kt parses and writes it, and LanClient.kt's DeviceStatus.hashFor
# names it; ConfigSync picks the fingerprint to compare against and
# SettingsDevices computes it. Anywhere else, someone meant isHub.
$keylessReaders = @(Get-ChildItem -Recurse -File app/src/main |
    Select-String -Pattern '[A-Za-z_)]\.secretless' |
    ForEach-Object { $_.Path } | Sort-Object -Unique |
    Where-Object { $_ -notmatch '[\\/](PairedDevice|PairingStore|LanClient|ConfigSync|SettingsDevices)\.kt$' })
if ($keylessReaders.Count -ne 0) {
    Fail-Guard "$($keylessReaders -join ', ') reads PairedDevice.secretless. That flag only picks a fingerprint; to ask whether a peer is the hub, read isHub."
}

# One comparison rule, in matches(). A hand-rolled copy in the push-result
# message was missed when the secretless case was added, so the tile said
# "in sync" while the note underneath blamed an old version.
if (Select-String -Path app/src/main/java/io/yosemitekids/app/ui/SettingsDevices.kt -Pattern '[.]hash == local' -Quiet) {
    Fail-Guard "SettingsDevices.kt compares a peer hash outside matches(). Route it through matches(expectedHash(...), ...)."
}

# The hub's name is load-bearing twice over: the settings screen finds the
# hub by it, and pre-flag entries are migrated by it. Two copies drift.
$hubName = @(Get-ChildItem -Recurse -File app/src/main/java, core/src/main/kotlin |
    Select-String -Pattern '"Yosemite Kids hub"' -SimpleMatch | ForEach-Object { $_.Path } | Sort-Object -Unique)
if ($hubName.Count -ne 1) {
    Fail-Guard "the literal `"Yosemite Kids hub`" must appear only in PairedDevice.HUB_NAME (found in $($hubName.Count) files)."
}

# And nothing decides "is this the hub" by that name. A parent can rename the
# hub (its card, its device page), and a name check then reads it as a TV:
# rediscovery would sweep the subnet for it, the hub form would offer to join
# a second one. The flag is PairedDevice.isHub; the migration in
# parsePaired is the one place the name may still stand in for it.
$hubByName = @(Get-ChildItem -Recurse -File app/src/main/java, core/src/main/kotlin |
    Select-String -Pattern '[A-Za-z_]\.name == PairedDevice\.HUB_NAME' |
    ForEach-Object { "$($_.Path):$($_.LineNumber)" })
if ($hubByName.Count -ne 0) {
    Fail-Guard "a hub is recognised by name ($($hubByName -join ', ')). Test PairedDevice.isHub instead; the name is editable."
}

# --- phone/hub settings parity ---------------------------------------------
#
# SettingsSurface is the single list of settings groups, read in both
# directions. Keyed on FIELDS rather than composables: the Playback page has
# no section composable at all, so a composable-counting guard was blind to a
# whole page.
$manifest = Get-Content core/src/main/kotlin/io/yosemitekids/app/data/SettingsSurface.kt -Raw
$settingsSrc = Get-Content app/src/main/java/io/yosemitekids/app/ui/Settings.kt -Raw
$hubWeb = Get-Content hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt -Raw

# 1. Every field the settings form writes is claimed by some group.
$build = [regex]::Match($settingsSrc, 'fun buildCurrentConfig[\s\S]*?\n    \}').Value
$written = @([regex]::Matches($build, '(?m)^\s+([a-zA-Z]+) = ') | ForEach-Object { $_.Groups[1].Value }) | Sort-Object -Unique
foreach ($f in $written) {
    if ($manifest -notlike "*`"$f`"*") {
        Fail-Guard "Settings writes $f and no SettingsSurface group claims it. Add it to a group and say whether the hub gets it."
    }
}

# 2. Every settings composable is declared, both spellings, every ui file.
$composables = @(Get-ChildItem app/src/main/java/io/yosemitekids/app/ui/*.kt |
    Select-String -Pattern 'fun ([A-Za-z]+Section)\(' -AllMatches |
    ForEach-Object { $_.Matches } | ForEach-Object { $_.Groups[1].Value }) | Sort-Object -Unique
foreach ($fn in $composables) {
    if ($manifest -notlike "*`"$fn`"*") {
        Fail-Guard "$fn is not in SettingsSurface. Add it and say whether it belongs on the hub."
    }
}

# 3. The hub serves exactly the pages the phone navigates. Page ids are the
#    Page enum lowercased, so a page invented on one side and not the other
#    fails here rather than being noticed by a parent.
$hubPages = @([regex]::Matches($hubWeb, 'HubPage\("([^"]+)"') | ForEach-Object { $_.Groups[1].Value })
$phonePages = @([regex]::Matches($manifest, '(?m)^    ([A-Z]+)\("') | ForEach-Object { $_.Groups[1].Value })
foreach ($id in $hubPages) {
    if ($phonePages -notcontains $id.ToUpper()) {
        Fail-Guard "the hub serves a page called $id, which is not a Page in SettingsSurface."
    }
}
foreach ($pg in $phonePages) {
    if ($hubPages -notcontains $pg.ToLower()) {
        Fail-Guard "the phone has a $pg settings page and the hub serves none."
    }
}

# Named, not counted: what is still missing should be readable. The id is the
# last SettingsSection("id" at or above the Where.BOTH, false line. A parser
# that names fewer groups than the raw count has gone blind, and fails.
$todo = ([regex]::Matches($manifest, 'Where\.BOTH, false')).Count
$todoNames = @()
$last3 = $null
foreach ($line in ($manifest -split "`n")) {
    if ($line -cmatch '^\s*(//|\*|/\*)') { continue }
    $m3 = [regex]::Match($line, 'SettingsSection\("([a-z-]+)"')
    if ($m3.Success) { $last3 = $m3.Groups[1].Value }
    if (($line -cmatch 'Where\.BOTH, false') -and $last3) { $todoNames += $last3 }
}
if ($todoNames.Count -lt $todo) {
    Fail-Guard "guard 3 counts $todo settings groups still to reach the hub and can name only $($todoNames.Count); its parser no longer reads SettingsSection(`"id`" in SettingsSurface.kt."
}
if ($todo -gt 0) { Write-Host "   settings groups still to reach the hub: $($todoNames -join ', ')" }

# 4. The reconcile stays runnable without a UI.
#    It was lifted out of MainViewModel so a background worker could run it;
#    reaching back into ViewModel state would quietly re-strand it there and
#    nothing would fail until a TV stopped syncing while closed.
$syncPath = "app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt"
$syncSrc = Get-Content $syncPath -Raw
if ($syncSrc -match 'androidx\.lifecycle|viewModelScope|_state\.value') {
    Fail-Guard "ConfigSync.kt reaches into the ViewModel. Take a callback instead (see onSweeping)."
}

# 5. One copy of what happens when a config arrives.
#    Three paths land a config now — an inbound push, this device's own
#    sweep, and the background worker. These bodies lived in MainActivity
#    under a comment reading "one lambda, both callers, so they cannot
#    drift"; a third caller is exactly when that stops being true.
$arrivalFns = @(
    @{ Name = "ProfileLooks(..).ack("; Pattern = 'ProfileLooks\([^)]*\)\.ack\(' },
    @{ Name = "KidNotices.configChange("; Pattern = 'KidNotices\.configChange\(' },
    @{ Name = "ProfileLooks.mergeInto("; Pattern = 'ProfileLooks\.mergeInto\(' }
)
foreach ($fn in $arrivalFns) {
    $offenders = Get-ChildItem -Path "app/src/main/java" -Recurse -Filter *.kt |
        Where-Object { $_.Name -ne "ConfigSync.kt" -and $_.Name -ne "ProfileLooks.kt" } |
        Where-Object { (Get-Content $_.FullName -Raw) -match $fn.Pattern }
    if ($offenders) {
        $where = ($offenders | ForEach-Object { $_.Name }) -join ", "
        Fail-Guard "$($fn.Name) is called outside ConfigSync.kt (in $where). Call ConfigSync.applyArrived/adoptLooks so the arrival paths cannot drift."
    }
}

# 7. The hub may reach exactly two things: YouTube, for the crawl, and the
#    devices' /sync-now, for the nudge. It holds no credential on a device and
#    must not acquire one: it is the box on the NAS, the one meant to face the
#    internet eventually. So the nudge carries no data and the device pulls
#    and authenticates as it always does, and the crawl goes through the
#    shared client with its host allow-list armed. Four clauses, because a
#    substring scan for "HttpClient" cannot tell the crawler's one client from
#    a second, unarmed one.
#    (a) hub/src opens no connection of its own outside HubNudge.kt.
$outbound = Get-ChildItem -Path "hub/src/main/kotlin" -Recurse -Filter *.kt |
    Where-Object { $_.Name -ne "HubNudge.kt" } |
    Where-Object { (Get-Content $_.FullName -Raw) -match 'openConnection|HttpClient|Socket\(' }
if ($outbound) {
    $where = ($outbound | ForEach-Object { $_.Name }) -join ", "
    Fail-Guard "the hub makes an outbound call outside HubNudge.kt (in $where). The hub crawls through :crawl's Http and nudges through HubNudge; nothing else."
}
if ((Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubNudge.kt" -Raw) -notmatch "sync-now") {
    Fail-Guard "HubNudge no longer posts to /sync-now. That route is the whole contract."
}
#    (b) :crawl builds exactly one client, in Http.kt, and opens no raw socket.
$clients = Get-ChildItem -Path "crawl/src/main/kotlin" -Recurse -Filter *.kt |
    Where-Object { $_.Name -ne "Http.kt" } |
    Where-Object { (Get-Content $_.FullName -Raw) -match 'OkHttpClient\.Builder\(|OkHttpClient\(' }
if ($clients) {
    Fail-Guard ":crawl builds an OkHttpClient outside Http.kt (in $(($clients | ForEach-Object { $_.Name }) -join ', ')). One client, so the hub's allow-list covers every fetch."
}
$rawnet = Get-ChildItem -Path "crawl/src/main/kotlin" -Recurse -Filter *.kt |
    Where-Object { (Get-Content $_.FullName -Raw) -match 'openConnection|Socket\(' }
if ($rawnet) {
    Fail-Guard ":crawl opens a connection around the shared client (in $(($rawnet | ForEach-Object { $_.Name }) -join ', ')). Everything goes through Http.client."
}
#    (c) the hub arms the allow-list before anything fetches.
if (-not (Select-String -Path "hub/src/main/kotlin/io/yosemitekids/hub/Main.kt" -Pattern 'Http.restrictTo(io.yosemitekids.app.data.Http.HUB_HOSTS)' -SimpleMatch -Quiet)) {
    Fail-Guard "hub Main.kt does not arm Http.restrictTo(Http.HUB_HOSTS) at startup. Without it the crawler could reach any host."
}
#    (d) the allow-list names YouTube's hosts and nothing else.
$httpSrc = Get-Content "crawl/src/main/kotlin/io/yosemitekids/app/data/Http.kt"
$hostsStart = [array]::IndexOf($httpSrc, ($httpSrc | Where-Object { $_ -match 'val HUB_HOSTS' } | Select-Object -First 1))
$hostLines = if ($hostsStart -ge 0) { $httpSrc[$hostsStart..([Math]::Min($hostsStart + 3, $httpSrc.Count - 1))] } else { @() }
$hosts = @($hostLines | Select-String -Pattern '"([a-z0-9.-]+)"' -AllMatches | ForEach-Object { $_.Matches } | ForEach-Object { $_.Groups[1].Value })
if ($hosts.Count -eq 0) { Fail-Guard "Http.HUB_HOSTS is empty or unreadable; the hub's allow-list must name YouTube's hosts." }
foreach ($h in $hosts) {
    if ($h -notin @("youtube.com", "youtu.be", "googlevideo.com", "ytimg.com", "ggpht.com", "googleusercontent.com", "youtubei.googleapis.com")) {
        Fail-Guard "Http.HUB_HOSTS names $h, which is not one of YouTube's hosts. The hub reaches YouTube and nothing else."
    }
}
#    (g) every hop of a call is checked, not only the first. OkHttp follows
#    a redirect below the interceptors a call passes through once, so with
#    HostAllowList registered only there a 3xx from an allowed host was
#    followed to any host at all. A fifth clause, lettered (g) because (e)
#    and (f) are held for the one AI host ROADMAP 10.5 leaves to its owner.
#    A code line, not a mention: a comment naming the call would satisfy a
#    plain substring match.
if (-not ($httpSrc | Where-Object { $_ -cmatch '^\s*\.addNetworkInterceptor\(HostAllowList\)' })) {
    Fail-Guard "Http's allow-list checks only the first hop: a redirect from an allowed host would carry the hub anywhere. Register HostAllowList as a network interceptor too."
}
# 6. A worker that nothing schedules is dead code that reads as shipped.
$mainActivity = Get-Content "app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt" -Raw
foreach ($w in @("IndexCrawlWorker", "ConfigSyncWorker", "ContentWarmWorker")) {
    if ($mainActivity -notmatch ([regex]::Escape("$w.schedule("))) {
        Fail-Guard "$w is never scheduled from MainActivity, so it never runs."
    }
}
# 8. The roadmap must not outlive the code it points at.
#    docs/ROADMAP.md ends in an Anchors table: each row names code an item
#    depends on. When an anchor stops resolving, that item was almost
#    certainly finished and nobody deleted it — which is precisely how the
#    old roadmap came to claim the hub had three settings pages after six
#    had shipped. Prose cannot be guarded; a reference to real code can.
if (Test-Path "docs/ROADMAP.md") {
    $roadmapSrc = Get-Content "docs/ROADMAP.md"
    $haystack = $null
    foreach ($line in $roadmapSrc) {
        if ($line -notmatch '^\|') { continue }
        $cells = $line.Split("|")
        if ($cells.Count -lt 4) { continue }
        $item = $cells[1].Trim()
        $anchor = $cells[2].Trim().Trim([char]96)
        $kind = $cells[3].Trim()
        if (-not $anchor) { continue }
        if ($kind -ne "code" -and $kind -ne "path") { continue }
        if ($kind -eq "path") {
            if (-not (Test-Path $anchor)) {
                Fail-Guard "ROADMAP.md item $item cites $anchor, which no longer exists. Is that item done? Delete it and its anchor row."
            }
        } elseif ($kind -eq "code") {
            if ($null -eq $haystack) {
                $haystack = Get-ChildItem -Path "app/src","core/src","crawl/src","hub/src","scripts" -Recurse -File |
                    ForEach-Object { Get-Content $_.FullName -Raw }
            }
            $found = $false
            foreach ($text in $haystack) { if ($text -and $text.Contains($anchor)) { $found = $true; break } }
            if (-not $found) {
                Fail-Guard "ROADMAP.md item $item cites ``$anchor``, which is gone from the codebase. Is that item done? Delete it and its anchor row."
            }
        }
    }
}
# 9. Backup carries exactly what DeviceStores decides, and the AI API key never rides.
#    The rules were the only record of what a backup carries: ten paths,
#    while the app opened about forty stores, with nothing to say whether one
#    left out was left out on purpose, and the AI key stayed home only
#    because no line named it. DeviceStores.kt is the record now, one row per
#    store with its three decisions, the only door to a store, and the XML is
#    written from it. Prefs ride by default (the whole prefs domain is the only
#    rule that reaches a sibling's prefs file), so the key is kept home by an
#    exclude, and an unlisted prefs file would ride: which is why the door
#    matters. secrets_plain is the Keystore-failure fallback and is NOT
#    encrypted, the worse of the two to ship.
#
#    The clauses run in this order. (a) Every row is written in one shape so
#    its decisions can be read from its first line, no store is named twice
#    (a file and a folder share filesDir, so they share names too), and
#    there are enough rows for this to be the registry rather than a blind
#    read. (b) secrets and secrets_plain are rows that are never backed up
#    and never travel. (c) SecretStore opens exactly those two rows and no
#    other, or (b) guards names nobody uses. (d) No rule includes either
#    file, with or without .xml, however the element is wrapped: the XML is
#    read whole. (e) Nothing outside DeviceStores.kt opens a prefs file or a
#    path under filesDir. (f) Every per-kid prefs row rides, since the grammar
#    cannot leave one kid's file out, and every per-kid file at the files root
#    does not, since no rule can name it. (g) backup_rules.xml and
#    <cloud-backup> hold exactly the rules the rows' backedUp derives, and
#    <device-transfer> exactly what travels derives, each element in the one
#    shape so none is read past. (h) The manifest points at both files and
#    names no backup agent, under which the files would stop being the
#    decision while still gating what a restore keeps. Case-sensitive
#    throughout, as grep is, and sorted ordinally, as LC_ALL=C sort is.
$storesPath = "app/src/main/java/io/yosemitekids/app/data/DeviceStores.kt"
$backupXml = "app/src/main/res/xml/backup_rules.xml"
$extractXml = "app/src/main/res/xml/data_extraction_rules.xml"
$secretStorePath = "app/src/main/java/io/yosemitekids/app/data/SecretStore.kt"
$appManifest = "app/src/main/AndroidManifest.xml"
# (a)
if (-not (Test-Path $storesPath)) {
    Fail-Guard "$storesPath is gone. It is the registry of every store this device keeps and what a backup does with each; guard 9 reads its rows."
}
$rowRe = '^ *val [A-Z_]+ = store\("([^"]+)", Domain\.(PREFS|FILE|DIR), perKid = (true|false), backedUp = (true|false), travels = (true|false),'
$storeLines = @(Get-Content $storesPath)
$storeRows = @($storeLines | ForEach-Object {
    if ($_ -cmatch $rowRe) { "$($Matches[1])|$($Matches[2])|$($Matches[3])|$($Matches[4])|$($Matches[5])" }
})
$storeCalls = @($storeLines | Where-Object { $_ -cmatch '= store\(' }).Count
if ($storeRows.Count -lt 20) {
    Fail-Guard "guard 9 read only $($storeRows.Count) DeviceStores rows, so it is blind: every prefs file and filesDir path the app opens is a row there."
}
if ($storeRows.Count -ne $storeCalls) {
    Fail-Guard "a DeviceStores row is not written on one line in the row shape (name, Domain, perKid, backedUp, travels, then why), so guard 9 cannot read its decisions: $($storeRows.Count) rows read, $storeCalls store( calls."
}
# Store.file() is File(filesDir, name) for a FILE row and a DIR row alike, so
# those two are one namespace; only a prefs file may share a name with a path
# ("downloads", the quality prefs and the folder of videos).
$storeDup = @($storeRows | ForEach-Object { $k = $_ -split '\|'; "$($k[0])|$(if ($k[1] -ceq 'PREFS') { 'prefs' } else { 'path' })" } |
    Group-Object -CaseSensitive | Where-Object { $_.Count -gt 1 } | ForEach-Object { $_.Name })
if ($storeDup.Count) {
    Fail-Guard "DeviceStores names a store twice: $($storeDup -join ' '). Two rows for one file are two backup decisions for one file."
}
# (b)
foreach ($c in @('secrets', 'secrets_plain')) {
    if ($storeRows -cnotcontains "$c|PREFS|false|false|false") {
        Fail-Guard "DeviceStores must hold ""$c"" as a prefs store, one per device, that is neither backed up nor carried by a transfer. It holds the AI API key, a credential with a balance, and it stays on the install it was typed into."
    }
}
# (c) Code lines only: the KDoc names both rows, and would keep this green
# after the code stopped opening them.
$secretStoreSrc = (Get-Content $secretStorePath | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
if (($secretStoreSrc -cnotmatch 'DeviceStores\.SECRETS[^_]') -or ($secretStoreSrc -cnotmatch 'DeviceStores\.SECRETS_PLAIN')) {
    Fail-Guard "SecretStore no longer opens DeviceStores.SECRETS and DeviceStores.SECRETS_PLAIN, so guard 9's credential rows guard names the AI key is not kept under. Open the key's store through those rows."
}
$otherRows = @([regex]::Matches($secretStoreSrc, 'DeviceStores\.[A-Z][A-Z0-9_]*\b') | ForEach-Object { $_.Value } |
    Where-Object { $_ -cnotmatch '^DeviceStores\.SECRETS(_PLAIN)?$' } | Sort-Object -CaseSensitive -Unique)
if ($otherRows.Count) {
    Fail-Guard "SecretStore opens $($otherRows -join ' ') besides DeviceStores.SECRETS and DeviceStores.SECRETS_PLAIN. The AI key is kept in those two rows and no other: they are the two that no backup and no transfer carries."
}
# (d)
foreach ($f in @($backupXml, $extractXml)) {
    if ((Get-Content $f -Raw) -cmatch '<include[^>]*path="secrets(_plain)?(\.xml)?"') {
        Fail-Guard "$f backs up the AI API key store. Only its exclude keeps that credential on the device - remove the line."
    }
}
# (e)
$storeDoor = @(Get-ChildItem app/src/main -Recurse -Filter *.kt | Where-Object { $_.Name -ne 'DeviceStores.kt' } |
    Select-String -CaseSensitive -Pattern 'getSharedPreferences\(|EncryptedSharedPreferences\.create\(|\bfilesDir\b|openFileOutput\(' |
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' } |
    ForEach-Object { "$($_.Filename):$($_.LineNumber): $($_.Line.Trim())" })
if ($storeDoor.Count) {
    Fail-Guard "a store is opened outside DeviceStores. Every prefs file and every path under filesDir is a row there, with its backup decision; open it through the row (or add one): $($storeDoor -join '; ')"
}
if (-not (Select-String -Path $storesPath -CaseSensitive -SimpleMatch -Pattern 'getSharedPreferences(' -Quiet)) {
    Fail-Guard "DeviceStores.kt no longer calls getSharedPreferences itself, so guard 9's door check is blind: it cannot tell the one door from no door."
}
# (f)
$storeFields = @($storeRows | ForEach-Object { , ($_ -split '\|') })
$leftOut = @($storeFields | Where-Object { $_[1] -ceq 'PREFS' -and $_[2] -ceq 'true' -and ($_[3] -cne 'true' -or $_[4] -cne 'true') } | ForEach-Object { "$($_[0]) " })
if ($leftOut.Count) {
    Fail-Guard "per-kid prefs store $($leftOut -join '')cannot be left out: the backup grammar reaches a sibling's prefs file only through the whole prefs domain, so every kid's prefs ride. Make the row backedUp = true, travels = true, or keep the data somewhere else."
}
$atRoot = @($storeFields | Where-Object { $_[1] -ceq 'FILE' -and $_[2] -ceq 'true' -and ($_[3] -cne 'false' -or $_[4] -cne 'false') } | ForEach-Object { "$($_[0]) " })
if ($atRoot.Count) {
    Fail-Guard "per-kid file $($atRoot -join '')sits at the files root, where no rule can name a kid's file, so it cannot ride. Give it a folder row (as lists) to carry it."
}
# (g) The derived set and the read set, each sorted ordinally and joined by
# spaces, so both mirrors print the same strings.
function Join-Rules9([string[]] $items) {
    $set = [System.Collections.Generic.SortedSet[string]]::new([System.StringComparer]::Ordinal)
    foreach ($i in $items) { [void]$set.Add($i) }
    if ($set.Count -eq 0) { return '' }
    return (@($set) -join ' ') + ' '
}
function Get-Derived9([int] $col) {
    $out = @('include|sharedpref|.')
    foreach ($r in $storeFields) {
        if ($r[1] -ceq 'PREFS' -and $r[2] -ceq 'false' -and $r[$col] -ceq 'false') { $out += "exclude|sharedpref|$($r[0]).xml" }
        if (($r[1] -ceq 'FILE' -or $r[1] -ceq 'DIR') -and $r[$col] -ceq 'true') { $out += "include|file|$($r[0])" }
    }
    return Join-Rules9 $out
}
$shape9 = '<(include|exclude) domain="([^"]+)" path="([^"]+)" />'
$backupRaw = (Get-Content $backupXml -Raw) -replace "`r", ''
$extractRaw = (Get-Content $extractXml -Raw) -replace "`r", ''
$cloudBlock = [regex]::Match($extractRaw, '(?s)<cloud-backup>.*?</cloud-backup>').Value
$transferBlock = [regex]::Match($extractRaw, '(?s)<device-transfer>.*?</device-transfer>').Value
foreach ($blk in @(
        @('backup_rules.xml', $backupRaw, 3),
        @('data_extraction_rules.xml <cloud-backup>', $cloudBlock, 3),
        @('data_extraction_rules.xml <device-transfer>', $transferBlock, 4))) {
    $label = $blk[0]; $text = $blk[1]; $col = $blk[2]
    $nEl = [regex]::Matches($text, '<(include|exclude)\b').Count
    $shaped = [regex]::Matches($text, $shape9)
    if ($nEl -ne $shaped.Count) {
        Fail-Guard "$label holds a rule that is not written in the one shape (<include domain="".."" path="".."" />, on one line), so guard 9 cannot read it: $nEl elements, $($shaped.Count) read."
    }
    $found = Join-Rules9 @($shaped | ForEach-Object { "$($_.Groups[1].Value)|$($_.Groups[2].Value)|$($_.Groups[3].Value)" })
    $want = Get-Derived9 $col
    if ($found -cne $want) {
        Fail-Guard "$label does not say what DeviceStores decides. Write it from the rows (DeviceStores.rules). Expected: $want Found: $found"
    }
}
# (h)
$manifestRaw = Get-Content $appManifest -Raw
if (-not $manifestRaw.Contains('android:fullBackupContent="@xml/backup_rules"') -or
    -not $manifestRaw.Contains('android:dataExtractionRules="@xml/data_extraction_rules"')) {
    Fail-Guard "AndroidManifest.xml no longer points android:fullBackupContent at @xml/backup_rules and android:dataExtractionRules at @xml/data_extraction_rules, so the rules guard 9 holds to DeviceStores are not the rules Android reads."
}
if ($manifestRaw.Contains('android:backupAgent')) {
    Fail-Guard "AndroidManifest.xml names a custom backup agent. Under one the rule files stop being the decision while they still gate what a restore keeps; DeviceStores and the two rule files are the backup."
}
# 10. The two gate scripts must declare the same guards.
#     They are mirrors by convention and nothing checked it, so they had
#     already drifted once. CI runs only the bash one — which makes this
#     mirror the half that can rot unnoticed, and it is the half the author
#     of this project actually runs before committing.
#
#     Compares the numbered headings, not the logic: two languages cannot be
#     diffed, but "a guard was added to one file and not the other" is the
#     failure that actually happens, and a heading is enough to catch it.
$shNums = ((Get-Content "scripts/check.sh" |
    Where-Object { $_ -match '^# (\d+)\.' } |
    ForEach-Object { [int]$Matches[1] }) | Sort-Object -Unique) -join ","
$psNums = ((Get-Content "scripts/check.ps1" |
    Where-Object { $_ -match '^# (\d+)\.' } |
    ForEach-Object { [int]$Matches[1] }) | Sort-Object -Unique) -join ","
if ($shNums -ne $psNums) {
    Fail-Guard "check.sh declares guards [$shNums] and check.ps1 declares [$psNums]. They are mirrors; add it to both."
}
# 11. Every page the hub serves must have something to render.
#     index.html dispatches through a PAGES map and falls back to Kids for
#     an unknown id, so a page added to HubWeb.pages without a renderer
#     shows a tab with the WRONG PAGE UNDER IT rather than an error. Guard 3
#     only proves the page exists on both sides; this proves it was built.
$hubHtml = Get-Content "hub/src/main/resources/web/index.html" -Raw
foreach ($id in $hubPages) {
    if ($hubHtml -notmatch "(^|[ ,{])$id`: page") {
        Fail-Guard "the hub serves a page called $id with no renderer in index.html ROUTES - it would silently show the root."
    }
}
#     And every hash route the page links to, which is the same failure from
#     the other end. The GUI navigates by location.hash now, because it is
#     installed and the system Back button is the only navigation an installed
#     page has; an unknown route falls through to the root, so a parent taps a
#     row and lands back where they started with nothing to read. The root is
#     a key of its own, or the page cannot answer its own front door.
if ($hubHtml -notmatch '""\s*: page') {
    Fail-Guard "index.html has no ROUTES entry for the root (a """" key). Every unknown route falls back to it, including #/."
}
$linked = @([regex]::Matches($hubHtml, '"#/([a-z]+)') | ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique)
foreach ($seg in $linked) {
    if ($hubHtml -notmatch "(^|[ ,{])$seg`: page") {
        Fail-Guard "index.html links to #/$seg and ROUTES has no renderer for it. The route falls back to the root, so the row appears to do nothing."
    }
}
# The gate discovers tests by globbing *Test.kt, in this script, check.sh and
# CI alike. A file named anything else is skipped by all three and looks green.
$misnamed = Get-ChildItem app\src\test\java\io\yosemitekids\app, core\src\test\kotlin\io\yosemitekids\app, crawl\src\test\kotlin\io\yosemitekids\app -File |
    Where-Object { $_.Name -notlike "*Test.kt" }
if ($misnamed) {
    Fail-Guard "these test files will never run: $($misnamed.Name -join ', ') — rename to *Test.kt"
}

# 12. MainViewModel's working init block sits below every property.
#     It launches work that reads those properties from other threads, and
#     Kotlin runs property initialisers and init blocks in textual order: a
#     declaration below the init re-runs after it (the kid's chip choices
#     init had just loaded reset to null, every time), and a property the IO
#     thread reads before its initialiser has run is null (orderChannels got
#     sort = null and the app died at launch). Move the block, never the
#     property.
$vmLines = Get-Content "app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt"
$lastInit = 0; $lastProp = 0
for ($i = 0; $i -lt $vmLines.Count; $i++) {
    if ($vmLines[$i] -cmatch '^    init \{') { $lastInit = $i + 1 }
    if ($vmLines[$i] -cmatch '^    (private |internal |public )?(override )?(lateinit )?(var|val) ') { $lastProp = $i + 1 }
}
if ($lastInit -eq 0 -or $lastProp -eq 0 -or $lastInit -le $lastProp) {
    Fail-Guard "MainViewModel.kt: the init block (line $lastInit) must come after the last property declaration (line $lastProp) - it starts work that reads them from other threads."
}

# 13. The hub's build context is an allow-list. The image is built from the
#     repo root (CI, or a docker build on the NAS), which on the NAS also holds data/ — the family's
#     config and tokens, owned by the hub's uid and unreadable by the user
#     running the build: the build died on it before compiling anything.
#     .dockerignore must start by excluding everything and let in only what
#     the Dockerfile copies, one line per COPY source.
$diFirst = Get-Content .dockerignore -ErrorAction SilentlyContinue | Where-Object { $_ -notmatch '^\s*(#|$)' } | Select-Object -First 1
if ($diFirst -ne '*') {
    Fail-Guard ".dockerignore must begin with a bare '*' (exclude everything) - the hub build context would otherwise include data/ and .git."
}
$diAllowed = Get-Content .dockerignore | Where-Object { $_ -like '!*' } | ForEach-Object { $_.TrimStart('!').TrimEnd('/') }
foreach ($copyLine in (Get-Content hub/Dockerfile | Where-Object { $_ -cmatch '^COPY ' -and $_ -notmatch '--from=' })) {
    $parts = ($copyLine -replace '^COPY +', '') -split ' +'
    foreach ($src in $parts[0..($parts.Count - 2)]) {
        if ($diAllowed -notcontains $src.TrimEnd('/')) {
            Fail-Guard "hub/Dockerfile copies '$src' but .dockerignore does not allow it (add '!$src') - the image build would fail with 'not found'."
        }
    }
}

# 14. Every route LanServer answers has a row in docs/LAN-API.md.
#     The table is where the phone side, the hub and a parent with curl learn
#     what a device does; a route added to LanServer.handle and not to the
#     table exists for nobody but its author. /join-hub and /leave-hub had
#     been missing for a whole round before this guard existed.
#     Routes are read out of LanServer.kt in both spellings a route has had,
#     a `path == "/x"` test and a `"GET", "/x"` LanServer.Route entry, and a
#     read that finds none fails (the bash loop would otherwise pass over
#     nothing). [regex]::Matches and -cnotmatch, because grep is
#     case-sensitive and Select-String is not.
$lanApi = Get-Content docs/LAN-API.md -Raw
$lanSrv14 = Get-Content "app/src/main/java/io/yosemitekids/app/data/LanServer.kt" -Raw
$routes = @([regex]::Matches($lanSrv14, '(?:path == |"(?:GET|POST)", )"(/[a-z0-9._-]+)"') |
    ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique)
if ($routes.Count -eq 0) { Fail-Guard "guard 14 read no routes out of LanServer.kt; it is blind." }
foreach ($r in $routes) {
    if ($lanApi -cnotmatch "(GET|POST) $([regex]::Escape($r))[^a-z-]") {
        Fail-Guard "LanServer answers $r and docs/LAN-API.md has no row for it. Add it to the route table."
    }
}

# 15. The settings form adopts the whole of what it saved.
#     A save returns the STAMPED document, which is not the form: it carries
#     units a co-parent's push landed under the open form and keeps the
#     disk's copy of sections the editor left alone. Adopt that as the
#     baseline while the form keeps its own lists, and the next save shows
#     the stamper a unit in `base` and not in `next` - a deletion. A
#     co-parent's channel was tombstoned by this phone's second tap, and
#     every tap re-minted the AI unit. So `baseline` is assigned in exactly
#     one place, adopt(), which moves the form's fields in the same snapshot.
#     SettingsFormSaveTest proves the path is idempotent; this proves the
#     screen still goes through it.
$settingsLines = Get-Content "app/src/main/java/io/yosemitekids/app/ui/Settings.kt"
$baselineWrites = @($settingsLines | Where-Object { $_ -cmatch '^\s*baseline = ' }).Count
if ($baselineWrites -ne 1 -or -not ($settingsSrc -match 'fun adopt\(result: FormSave\)')) {
    Fail-Guard "Settings.kt assigns baseline in $baselineWrites places (must be exactly one, inside adopt(result: FormSave)). Route every save through saveForm() and adopt(), so the form takes the carried units too."
}
$directSaves = @($settingsLines | Where-Object { $_ -cmatch 'configStore\.save\(' }).Count
if ($directSaves -gt 1) {
    Fail-Guard "Settings.kt calls configStore.save() directly $directSaves times (the kid migration before the form exists is the one allowed). The form's saves go through saveForm() so the stamped result is adopted."
}

# 16. Today's bonus minutes come from two stores, each read in exactly one
#     place. The legacy LAN grant lands in prefs "bonusMs"; the config's
#     grants are taken by id into prefs "grants". SessionGuard.bonusMs() is
#     the one sum. A second reader of either store would add the two up its
#     own way, and the settings root, the stats screen and the enforcement
#     path could then disagree about how much time a kid has today.
$guardSrc = Get-Content "app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt"
foreach ($pair in @('getLong("bonusMs"', 'getString("grants"')) {
    $reads = @($guardSrc | Where-Object { $_.Contains($pair) }).Count
    if ($reads -ne 1) {
        Fail-Guard "SessionGuard.kt reads $pair in $reads places (must be exactly one). Sum the two stores in bonusMs() and read that."
    }
}

# 17. One crawler, one version stamp. The crawl loop lives in :crawl
#     (IndexCrawlRun) so the hub and the phone run the same batch; a second
#     copy of the loop in the app is the drift CLAUDE.md warns about. And the
#     cursor stamp is the generated ExtractorVersion: a BuildConfig field for
#     it would let the app and the hub stamp cursors differently while
#     believing they agree, and a cursor is readable only by its own stamp.
if (Select-String -Path "app/build.gradle.kts" -Pattern 'EXTRACTOR_VERSION' -SimpleMatch -CaseSensitive -Quiet) {
    Fail-Guard "app/build.gradle.kts defines EXTRACTOR_VERSION again. The stamp is :crawl's generated ExtractorVersion.VALUE; there is one."
}
# Not -Quiet: on piped files it emits one boolean per file, and an array of
# $false is still truthy in an if, so the guard would fire on every tree.
if (@(Get-ChildItem -Recurse -File -Filter *.kt app/src/main/java | Select-String -Pattern 'PAGES_PER_RUN\s*=' -CaseSensitive).Count -gt 0) {
    Fail-Guard "the app defines its own PAGES_PER_RUN. The crawl loop is IndexCrawlRun in :crawl; the worker only calls it."
}

# 18. The mirror must at least parse. Guard 10 compares the two scripts'
#     headings, not their syntax, and the PowerShell one sat unparseable for
#     a whole round (guard 14's foreach never closed) while the bash one, the
#     only one CI runs, stayed green. So each script syntax-checks the other
#     when the other's interpreter is on this machine. On a Linux runner with
#     no PowerShell this is a no-op, which is exactly why the author's own
#     machine has to run the gate before a commit.
# Git's bash, not WSL's: System32\bash.exe is a launcher for a Linux distro
# that may not exist. PATH usually resolves to Git's own bash; when it does
# not, Git for Windows keeps one under its install directory.
$bashCandidates = @(
    (Get-Command bash -ErrorAction SilentlyContinue | Where-Object { $_.Source -notmatch 'System32' } | ForEach-Object { $_.Source }),
    (Join-Path $env:ProgramFiles "Git\bin\bash.exe"),
    (Join-Path $env:ProgramFiles "Git\usr\bin\bash.exe")
) | Where-Object { $_ -and (Test-Path $_) }
$bashExe = $bashCandidates | Select-Object -First 1
if ($bashExe) {
    & $bashExe -n scripts/check.sh
    if ($LASTEXITCODE -ne 0) { Fail-Guard "scripts/check.sh does not parse (bash -n)." }
}

# 19. The hub's service worker caches the shell and never the family.
#     This origin serves a family's whole configuration behind a session
#     cookie, and anything a worker caches lands in Cache Storage, which
#     outlives the session, the sign-out and the tab. SHELL is therefore an
#     allow-list of static assets, and every other request is passed through
#     untouched — /api included.
$swSrc = Get-Content "hub/src/main/resources/web/sw.js" -Raw
$shellBlock = [regex]::Match($swSrc, '(?s)var SHELL = \[(.*?)\]').Groups[1].Value
$shellPaths = @([regex]::Matches($shellBlock, '"(/[A-Za-z0-9./-]*)"') | ForEach-Object { $_.Groups[1].Value })
if ($shellPaths.Count -eq 0) { Fail-Guard "cannot read SHELL out of sw.js; guard 19 is blind." }
foreach ($p in $shellPaths) {
    if ($p -ne "/" -and $p -ne "/manifest.webmanifest" -and $p -ne "/parent-tokens.css" -and $p -notmatch '^/icon-[A-Za-z0-9-]+\.png$') {
        Fail-Guard "the hub's service worker caches $p. SHELL is a static-asset allow-list — caching anything else puts family data in Cache Storage."
    }
}
if ($swSrc -notmatch [regex]::Escape("SHELL.indexOf(url.pathname) === -1")) {
    Fail-Guard "the hub's service worker no longer skips paths outside SHELL, so every request would pass through its cache."
}

# 20. Every asset the GUI names is actually served.
#     "/" answers anything with no route of its own, so a renamed icon does
#     not 404 — it returns the page's HTML with a 200, and the app quietly
#     stops being installable.
$srvSrc = Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt" -Raw
$named = @()
$named += [regex]::Matches((Get-Content "hub/src/main/resources/web/manifest.webmanifest" -Raw), '"src"\s*:\s*"(/[A-Za-z0-9.-]+)"') | ForEach-Object { $_.Groups[1].Value }
$named += [regex]::Matches((Get-Content "hub/src/main/resources/web/index.html" -Raw), 'href="(/[A-Za-z0-9.-]+)"') | ForEach-Object { $_.Groups[1].Value }
$named = @($named | Sort-Object -Unique)
if ($named.Count -eq 0) { Fail-Guard "neither the manifest nor index.html names a single asset; guard 20 is blind." }
foreach ($a in $named) {
    if ($srvSrc -notmatch [regex]::Escape('"' + $a + '"')) {
        Fail-Guard "the hub GUI references $a and HubServer serves no such route — the catch-all would answer it with the page HTML, and the icon or manifest would fail silently."
    }
}

# 21. A grant that arrives in the config has to be applied by the device
#     that receives it.
#     Grants were moved into the merged config so a television asleep when a
#     parent tapped "Add time" would find the minutes when it woke. Nothing
#     read them: Whitelist.grantsFor had no caller anywhere, and every path
#     that computes a budget takes grants as a defaulted empty list, so only
#     the granting phone and the LAN fast path ever applied one. The feature
#     was shipped, documented and dead. Nothing failed, because a function
#     with no caller breaks no test.
if (-not (Select-String -Path "app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt" -Pattern 'applyGrants(' -SimpleMatch -Quiet)) {
    Fail-Guard "ConfigSync no longer applies the config's grants on arrival - a device that was asleep when the parent granted time silently never gets it."
}
if (@(Get-ChildItem -Recurse -File -Filter *.kt app/src/main/java | Select-String -Pattern 'grantsFor(' -SimpleMatch).Count -eq 0) {
    Fail-Guard "nothing in the app reads Whitelist.grantsFor, so config-carried grants reach every device and are applied by none."
}

# 22. The hub answers a device's routes, or refuses them by name. Never with
#     the page.
#     HubServer registers "/" last so an unknown path lands on the admin GUI
#     rather than a 404 a parent has to interpret. For a human that is right;
#     for a device it is a lie. A phone sweeps /watchstate, /verdicts and
#     /stats across EVERY paired peer including the hub: all three answered
#     200 with HTML, the two mergers parsed it to nothing, and StatsCache
#     wrote index.html into files/stats_cache/ on every sweep for ever.
#     Nothing failed, because a 200 is a success.
$hubSrvSrc = Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt" -Raw
$deviceOnly = ([regex]::Match($hubSrvSrc, '(?s)val DEVICE_ONLY = setOf\((.*?)\)')).Groups[1].Value
if (-not $deviceOnly) { Fail-Guard "HubServer.kt declares no DEVICE_ONLY set; guard 22 is blind." }
# The device's routes, read as guard 14 reads them.
$lanRoutes = @([regex]::Matches(
    (Get-Content "app/src/main/java/io/yosemitekids/app/data/LanServer.kt" -Raw), '(?:path == |"(?:GET|POST)", )"(/[a-z0-9._-]+)"') |
    ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique)
if ($lanRoutes.Count -eq 0) { Fail-Guard "guard 22 read no routes out of LanServer.kt; it is blind." }
foreach ($r in $lanRoutes) {
    if ($hubSrvSrc -match [regex]::Escape('createContext("' + $r + '")')) { continue }
    if ($deviceOnly -notmatch [regex]::Escape('"' + $r + '"')) {
        Fail-Guard "LanServer answers $r and the hub neither implements it nor names it in HubServer.DEVICE_ONLY - its catch-all would hand a device the admin page with a 200."
    }
}

# 23. The browser mints no identifiers.
#     A kid id is a merge key - `kid|<id>`, and the key of every per-kid
#     overlay, grant, verdict and device assignment filed under that child.
#     The GUI minted them from the clock (the low eight hex of Date.now()),
#     which is sequential, guessable and identical for two kids added in the
#     same millisecond on two faces of one household. A collision does not
#     fail; it merges two children into one profile with one set of rules.
#     Reading a clock in the browser is still fine and will be needed (the
#     hub takes a grant's local date from the parent's browser on purpose,
#     PLAN-hub-parity D22) - minting an id from one is not.
$hubUiPath = "hub/src/main/resources/web/index.html"
$hubUi = Get-Content $hubUiPath -Raw
foreach ($mint in @('toString(16)', 'Math.random', 'randomUUID')) {
    if ($hubUi.Contains($mint)) {
        Fail-Guard "$hubUiPath mints an id with $mint. Ids are merge keys: leave the id off and let HubWeb mint it with Profile.newId(), or two faces of one household collide and two children become one profile."
    }
}
if (-not (Select-String -Path "hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt" -Pattern 'Profile.newId(' -SimpleMatch -Quiet)) {
    Fail-Guard "HubWeb no longer mints kid ids with Profile.newId(). Something has to: the browser deliberately sends a kid with no id at all."
}

# 24. A device tells the hub who it is, and the hub reads the same header.
#     The hub authenticates a device by a token IT minted at enrolment, which
#     no device has ever heard of; every device resolves
#     config.deviceProfiles by its own pairing token. X-Device-Id is the only
#     bridge between the two, and it spans two modules with nothing tying the
#     spelling together - rename it on one side and everything still
#     compiles, every test still passes, and "this device is for Emma" goes
#     back to doing nothing at all, silently, because a map lookup that
#     misses is indistinguishable from a device nobody assigned.
foreach ($f in @(
    "app/src/main/java/io/yosemitekids/app/data/LanClient.kt",
    "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt")) {
    if (-not (Select-String -Path $f -Pattern '"X-Device-Id"' -SimpleMatch -Quiet)) {
        Fail-Guard "$f no longer names ""X-Device-Id"". Both ends must spell it the same, or the hub cannot key a device to a kid by anything the device will ever read."
    }
}

# 25. One door to the hub's admin secret, and nothing that prints it.
#     Four clauses, because "the credential is handled carefully" is four
#     different properties and each fails on its own.
#
#     Before the password there was no gate: /approve and /pending compared the
#     header themselves with no rate limit at all. Against 96 bits of hex that
#     was harmless; behind a key derivation it is an unmetered guessing oracle
#     four threads wide AND a processor-exhaustion attack, because the
#     derivation is the expensive half. adminGate() checks mayAttempt() BEFORE
#     reading a body and BEFORE deriving anything, which is what bounds the
#     cost of guessing - and a second route that verified the secret its own
#     way would restore both holes without failing a single test.
$hubMain = @(Get-ChildItem -Recurse -File -Filter *.kt "hub/src/main/kotlin")
#    (a) One header name, named once. A second spelling is a second gate.
$adminHdr = 0
foreach ($f in $hubMain) {
    $adminHdr += @([regex]::Matches((Get-Content $f.FullName -Raw), [regex]::Escape('"X-Admin-Token"'))).Count
}
if ($adminHdr -ne 1) {
    Fail-Guard """X-Admin-Token"" appears $adminHdr times in hub/src/main (must be exactly once, in adminGate). Every presentation of the admin secret goes through that one gate."
}
#    (b) The throttle is consulted in exactly one place, and that place is the
#        gate. A route that asked mayAttempt() itself would be a route that
#        could forget to.
$strayAttempt = @($hubMain |
    Where-Object { $_.Name -ne "HubSessions.kt" -and $_.Name -ne "HubServer.kt" } |
    Select-String -Pattern 'mayAttempt()' -SimpleMatch |
    ForEach-Object { $_.Path })
if ($strayAttempt.Count -gt 0) {
    Fail-Guard "mayAttempt() is called in $($strayAttempt -join ' '). Only adminGate() may ask; everything else goes through it."
}
$srvLines = Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt"
$attempts = @($srvLines | Where-Object { $_.Contains("mayAttempt()") })
if ($attempts.Count -ne 1) {
    Fail-Guard "HubServer.kt calls mayAttempt() $($attempts.Count) times (must be exactly one, inside adminGate)."
}
$gateOwner = ""
foreach ($line in $srvLines) {
    if ($line -match ' fun ') { $gateOwner = $line }
    if ($line.Contains("mayAttempt()")) { break }
}
if (-not $gateOwner.Contains("adminGate(")) {
    Fail-Guard "mayAttempt() is called from '$gateOwner', not from adminGate(. The throttle must run before any derivation, in the one gate."
}
#    (c) Nothing prints a credential. The boot line may name the regime - "a
#        password is set" - but a VALUE reaches a println only by interpolation
#        or concatenation, and a container log is a broadcast: docker logs
#        replays it from the beginning, Container Manager shows it in a web UI,
#        and a log driver ships it to a file whose permissions have nothing to
#        do with /data.
$printed = @($hubMain | Select-String -Pattern 'println|print\(|System\.err' |
    Where-Object { $_.Line -match '(?i)password|secret' -and $_.Line -match '[\$\+]' })
if ($printed.Count -gt 0) {
    Fail-Guard "the hub prints something on a line naming a password or secret ($($printed[0].Path):$($printed[0].LineNumber)) - name the regime, never the value."
}
#    (d) Recovery is a token you already hold, not a route. A reset endpoint on
#        a box whose stated future is facing the internet is a second front
#        door, and every one of these names is what that door gets called.
foreach ($door in @("/forgot", "/reset", "/recover")) {
    if (@($hubMain | Select-String -Pattern ('createContext("' + $door + '")') -SimpleMatch).Count -gt 0) {
        Fail-Guard "the hub serves $door. Recovery is the token from the log, deliberately not a route - a reset endpoint is a second front door on a box meant to face the internet."
    }
}

# 26. Parity per CONTROL, not per group.
#     Guards 1-3 hold the two faces to the same GROUPS, and a group is too
#     coarse to be a promise: hubReady is permanent, so a control added inside
#     a group the hub already renders slips through with nothing to notice.
#     That is not hypothetical. It had happened twice and both were live:
#     screen-time-rules claimed the hub while the hub drew four of a kid's
#     rules - no minVideoMinutes, no pause - and blocked-times claimed the hub
#     with no windows editor at all. Four clauses, because "the two faces
#     agree" is four separate properties and each fails on its own.
$whitelistSrc = Get-Content "core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt" -Raw
$uiSrc = (Get-ChildItem "app/src/main/java/io/yosemitekids/app/ui" -Filter *.kt |
    ForEach-Object { Get-Content $_.FullName -Raw }) -join "`n"

function Get-ClassProps($src, $name) {
    $m = [regex]::Match($src, "(?sm)^data class $name\((.*?)^\)")
    if (-not $m.Success) { return @() }
    @([regex]::Matches($m.Groups[1].Value, '(?m)^    val ([A-Za-z]+)') |
        ForEach-Object { $_.Groups[1].Value })
}

#    (a) Every config leaf is claimed by exactly one control, or exempted by
#        name WITH a reason. A field with nothing to set it is a field a parent
#        cannot reach on either face, and it fails here on the day it is added
#        rather than in a message from a family six months later.
#        Whitelist, Limits and AiConfig only: the classes nested inside them
#        (WhitelistEntry, Profile, TimeWindow, Grant, Pin) are not walked, so
#        a leaf like Pin.rank is covered only by whatever claims its
#        container. Extend this list, and its twin in check.sh, if that ever
#        stops being enough.
foreach ($cls in @(@("Whitelist", ""), @("Limits", "limits."), @("AiConfig", "ai."))) {
    $props = Get-ClassProps $whitelistSrc $cls[0]
    if ($props.Count -eq 0) {
        Fail-Guard "guard 26 cannot read $($cls[0])'s properties out of Whitelist.kt; it is blind."
    }
    foreach ($p in $props) {
        $path = $cls[1] + $p
        $claimed = if ($manifest.Contains('writes = "' + $path + '"')) { 1 } else { 0 }
        $exempt = if ($manifest.Contains('"' + $path + '" to ')) { 1 } else { 0 }
        if (($claimed + $exempt) -ne 1) {
            Fail-Guard "$path is claimed by $claimed control and exempted $exempt times in SettingsSurface - want exactly one. Give it a SettingsControl with writes = ""$path"", or add it to NOT_A_CONTROL with the reason there is nothing to set it."
        }
    }
}

#    (e) Every kind the manifest can declare has a branch in the generic
#        renderer. Clause (b) asks only CUSTOM controls to prove themselves,
#        because everything else is supposed to be drawn from the declaration -
#        so a kind added to the enum and not to renderControl() falls through
#        to null and the control is absent from a page that still passes every
#        other check here.
$kindLine = [regex]::Match($manifest, '(?m)^enum class ControlKind \{([^}]*)\}')
if (-not $kindLine.Success) { Fail-Guard "guard 26 cannot read ControlKind out of SettingsSurface.kt; it is blind." }
foreach ($k in ($kindLine.Groups[1].Value -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ })) {
    if ($k -eq "CUSTOM") { continue }
    if (-not $hubHtml.Contains('c.kind === "' + $k + '"')) {
        Fail-Guard "ControlKind.$k has no branch in renderControl() in index.html, so a control of that kind draws nothing at all. Give it one - the manifest must not be able to declare something the hub silently drops."
    }
}

#    (b)-(d), per control, read in file order: a control belongs to the section
#        declared above it, which is what lets the section's own where/hubReady
#        decide whether the hub owes it anything.
$declared = @()
$ready = $false
# From the list down, so the `data class SettingsControl(` declaration above it
# is not read as a control of its own.
$listAt = $manifest.IndexOf('val sections: List<SettingsSection> = listOf(')
if ($listAt -lt 0) { Fail-Guard "guard 26 cannot find SettingsSurface.sections; it is blind." }
$sectionsBlock = $manifest.Substring($listAt)
foreach ($t in [regex]::Matches($sectionsBlock, '(?s)(SettingsSection|SettingsControl)\((.*?)(?=SettingsSection\(|SettingsControl\(|\z)')) {
    $body = $t.Groups[2].Value
    if ($t.Groups[1].Value -eq "SettingsSection") {
        $ready = $body -cmatch 'Where\.(BOTH|HUB), true,'
        continue
    }
    $idMatch = [regex]::Match($body, '"([a-z0-9-]+)"')
    if (-not $idMatch.Success) { Fail-Guard "guard 26 cannot read a control id out of SettingsSurface." }
    $id = $idMatch.Groups[1].Value
    $declared += $id
    # -cmatch, not -match: bash's `case` in check.sh is case-sensitive, and
    # since honourWhy a case-insensitive 'why = "' reads a control's honourWhy
    # as its why, so (d) would pass here and fail in bash.
    $custom = $body -cmatch 'kind = ControlKind\.CUSTOM'
    $face = if ($body -cmatch 'where = Where\.PHONE') { "PHONE" }
        elseif ($body -cmatch 'where = Where\.HUB') { "HUB" }
        else { "BOTH" }
    $hasWhy = ($body -cmatch 'why = "') -and -not ($body -cmatch 'why = ""')

    #  (b) A control the hub is expected to have is either drawn generically
    #      from the manifest or hand-written and marked. Nothing may be merely
    #      claimed.
    if ($face -ne "PHONE" -and $ready -and $custom) {
        if ($hubHtml -notmatch ('data(-|set\.)control ?= ?"' + [regex]::Escape($id) + '"')) {
            Fail-Guard "the control ""$id"" is on the hub's list and index.html does not build it. A CUSTOM control is hand-written, so mark its card data-control=""$id""; anything a generic renderer could draw should not be CUSTOM."
        }
    }
    #  (c) A control the phone is expected to have is asked for by id. The
    #      manifest owns the words, so the reference is load-bearing rather
    #      than ceremonial - without it there is no label to render. CUSTOM
    #      controls are exempt on purpose: their words are their own, which is
    #      what CUSTOM means, so a reference there would prove nothing.
    if ($face -ne "HUB" -and -not $custom) {
        if (-not $uiSrc.Contains('ctl("' + $id + '")')) {
            Fail-Guard "the control ""$id"" is declared for the phone and no ui/*.kt asks for it. Render it with ctl(""$id""), or move it to Where.HUB and say why."
        }
    }
    #  (d) "Specific to each" is a decision, and one with no recorded reason is
    #      re-argued every round by someone who cannot tell it from an omission.
    if ($face -ne "BOTH" -and -not $hasWhy) {
        Fail-Guard "the control ""$id"" is $face-only with a blank why. Say what the other face cannot do, where the next session will meet it."
    }
}
if ($declared.Count -eq 0) { Fail-Guard "guard 26 read no controls out of SettingsSurface.kt; it is blind." }
#        And the other direction, which (c) alone does not cover: an id the
#        phone asks for and the manifest does not declare. control() throws,
#        and it throws at render time on a screen a parent just opened.
foreach ($asked in @([regex]::Matches($uiSrc, 'ctl\("([a-z0-9-]+)"\)') |
        ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique)) {
    if ($declared -notcontains $asked) {
        Fail-Guard "the phone asks for a settings control called ""$asked"", which SettingsSurface does not declare. SettingsSurface.control() throws - on the screen, in front of a parent."
    }
}

# 27. The hub reads the family's calendar, and never its own.
#     A container runs UTC and the family does not. A hub in UTC and a family
#     in Auckland disagree for thirteen hours of every day, so the symptom of
#     getting this wrong is bonus minutes that stop working in the evening,
#     for some households, some of the time. Nothing throws; the container is
#     right about its own clock and wrong about the family's.
#
#     This guard used to say "the hub reads no calendar" and ban four names.
#     The prose was already ahead of the code - a ZoneId.of(cfg.homeZone) call
#     would have passed it while the comment claimed it could not - and the
#     watch ledger has since made that path a real one: HubUsage windows the
#     family's minutes by the family's own day, taken from Whitelist.homeZone.
#     So the rule is now stated as what it actually is, in two clauses.
#
#     (a) The container's OWN calendar stays unreachable. Every local day and
#         local midnight the hub *stores* still arrives from the parent's
#         browser, bounded and never computed: HubWeb.PAUSE_MAX_AHEAD_MS for a
#         pause, GRANT_MAX_DAYS_AWAY for the day a grant names. Same rule
#         ConfigStamp.stamped(today = null) encodes, and the reason
#         HubStore.edit passes null - a day that ends hours early on the NAS
#         tombstones a grant at teatime and takes a kid's minutes away.
foreach ($cal in @("LocalDate", "LocalDateTime", "Calendar", "SimpleDateFormat", "ZoneId.systemDefault", "TimeZone.getDefault")) {
    $dated = @(Get-ChildItem "hub/src" -Recurse -File | Select-String -Pattern $cal -SimpleMatch -CaseSensitive |
        ForEach-Object { $_.Path } | Sort-Object -Unique)
    if ($dated.Count -gt 0) {
        Fail-Guard "$($dated -join ' ') names $cal. The container's clock is UTC and the family's is not - that is why HubStore.edit passes today = null. A day or a midnight arrives from the parent's browser and the hub only checks how far away it is (HubWeb.PAUSE_MAX_AHEAD_MS, HubWeb.GRANT_MAX_DAYS_AWAY); a day the hub needs for itself comes from Whitelist.homeZone through FamilyDay.zoneOrNull, which answers null rather than guessing."
    }
}
#     (b) A zone reaches this box from the family's config or not at all.
#         Nothing above would stop the next person writing ZoneId.of("UTC") or
#         reading one out of an environment variable - both of which look
#         local and correct and are the same bug in a different hat. A
#         YOSEMITE_KIDS_TZ env var was considered and rejected for exactly
#         that reason: one more thing to get wrong on the NAS, and silently
#         wrong the week a family travels.
$zoned = @(Get-ChildItem "hub/src/main" -Recurse -File | Select-String -Pattern 'ZoneId|ZoneOffset|atZone\(' -CaseSensitive |
    Where-Object { $_.Line -notmatch 'homeZone' } |
    ForEach-Object { "$($_.Path):$($_.LineNumber)" })
if ($zoned.Count -gt 0) {
    Fail-Guard "the hub names a time zone that did not come from the family's config: $($zoned -join '; '). A zone on this box is Whitelist.homeZone or it is nothing. Route it through FamilyDay.zoneOrNull(cfg.homeZone), which answers null when the family has named none - a container that guessed would trim a household in Auckland a day early, every day, with nothing to show for it."
}

# 28. One backup envelope, because two faces write it and two faces read it.
#     The phone exports through Backup and the hub serves GET /api/backup, and
#     the whole point of taking a file off the NAS is the day the NAS is gone
#     and a phone is all that is left. Two copies of `kind` and `schema` drift
#     in one release and the file silently stops crossing - with the symptom
#     arriving on the worst day it could. So the envelope is declared once, in
#     :core, and every other file reads the constants from there.
$envelope = "core/src/main/kotlin/io/yosemitekids/app/data/BackupFile.kt"
foreach ($word in @("yosemite-kids-backup", "pickwick-backup")) {
    $homes = @(Get-ChildItem "app/src/main", "core/src/main", "crawl/src/main", "hub/src/main" -Recurse -File |
        Select-String -Pattern ('"' + $word + '"') -SimpleMatch |
        ForEach-Object { (Resolve-Path -Relative $_.Path) -replace '\\', '/' -replace '^\./', '' } |
        Sort-Object -Unique)
    if ($homes.Count -ne 1 -or $homes[0] -ne $envelope) {
        Fail-Guard "the backup envelope's ""$word"" is spelled out in [$($homes -join ' ')]. It belongs in $envelope alone - a phone must be able to open a file the hub wrote, and the reverse."
    }
}


# 29. A device route the hub answers is authenticated, every time.
#     Guard 22 holds the hub to answering a device's routes or refusing them
#     by name; this is the other half of the same decision. The moment a route
#     moves off DEVICE_ONLY it stops being a 404 to the whole LAN and starts
#     serving a body, and /verdicts is the first one whose body is about the
#     family's VIEWING rather than their settings - a verdict carries the
#     title, channel and thumbnail of something a child watched or was stopped
#     from watching. Forgetting authorised(ex) in a new handler compiles,
#     passes every other check here, and is invisible from outside unless
#     someone thinks to call the route with no token.
$hubSrvLines = Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt"
$hubSrvText = ($hubSrvLines -join "`n")
# The device's routes, read as guard 14 reads them.
$lanRoutes29 = @([regex]::Matches(
    (Get-Content "app/src/main/java/io/yosemitekids/app/data/LanServer.kt" -Raw), '(?:path == |"(?:GET|POST)", )"(/[a-z0-9._-]+)"') |
    ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique)
if ($lanRoutes29.Count -eq 0) { Fail-Guard "guard 29 read no routes out of LanServer.kt; it is blind." }
foreach ($r in $lanRoutes29) {
    $reg = @($hubSrvLines | Where-Object { $_.Contains('createContext("' + $r + '")') })
    if ($reg.Count -eq 0) { continue }
    $m = [regex]::Match(($reg -join ' '), 'guarded\(ex\) \{ ([a-zA-Z]+)\(ex\)')
    if (-not $m.Success) {
        Fail-Guard "the hub registers $r in a shape guard 29 cannot read. Keep it as createContext(""$r"") { ex -> guarded(ex) { <handler>(ex) } } so the handler can be found."
    }
    $fn = $m.Groups[1].Value
    $body = [regex]::Match($hubSrvText, '(?sm)^    private fun ' + [regex]::Escape($fn) + '\(ex: HttpExchange\).*?^    \}')
    if (-not $body.Success) {
        Fail-Guard "guard 29 cannot find $fn(ex: HttpExchange) in HubServer.kt; it is blind."
    }
    if (-not $body.Value.Contains('authorised(ex)')) {
        Fail-Guard "the hub answers $r in $fn() without calling authorised(ex). That route is open to every peer on the LAN - take it back to DEVICE_ONLY or gate it on an enrolled token."
    }
}
# 30. Every route the HUB registers has a row in docs/LAN-API.md too.
#     Guard 14 does this for LanServer by reading LanServer.kt, and has done
#     since /join-hub went a whole round undocumented. The hub's own routes
#     were never covered by it, and the omission is not academic: /enrol,
#     /pending, /health, /login, /logout and "/" had all been live for rounds
#     with five of them named in one sentence of prose and one not mentioned
#     at all. The hub is the half a second implementer and a parent with curl
#     meet first, because it is the box with a URL.
#
#     Scoped to the hub's own section, so a hub route cannot be excused by a
#     device row that happens to share its path - /status, /config and
#     /verdicts all appear in both tables and mean different things.
#
#     Table ROWS only, not the whole section: /status, /config and /verdicts
#     are all named in the paragraph introducing the table, so a section-wide
#     grep would count the sentence that says a route exists as documentation
#     of what it answers, which is the thing this guard is for.
$hubApiLines = Get-Content "docs/LAN-API.md"
$hubApiStart = -1
for ($i = 0; $i -lt $hubApiLines.Count; $i++) {
    if ($hubApiLines[$i] -match "^## The hub.s routes") { $hubApiStart = $i; break }
}
if ($hubApiStart -lt 0) {
    Fail-Guard "docs/LAN-API.md has no ""## The hub's routes"" heading with a route table under it; guard 30 is blind."
}
$hubDoc = (($hubApiLines[$hubApiStart..($hubApiLines.Count - 1)] |
    Where-Object { $_ -like "| *" }) -join "`n")
$hubRoutes = @([regex]::Matches($hubSrvText, 'createContext\("(/[a-z0-9._/-]*)"') |
    ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique)
if ($hubRoutes.Count -eq 0) {
    Fail-Guard "guard 30 read no createContext(""/..."") routes out of HubServer.kt; it is blind."
}
foreach ($r in $hubRoutes) {
    # A /kid path registered on this listener is guard 57's violation, not a
    # missing doc row: the kid's routes are documented in their own section and
    # are registered by HubKidServer. "Add it to the route table" would be the
    # wrong instruction, and it would fire ahead of the guard that has the right
    # one. (Before route patterns learned about digits, this was skipped here by
    # accident rather than on purpose.)
    if ($r -eq "/kid" -or $r -like "/kid/*") { continue }
    # A prefix context ("/api/") is documented by the routes underneath it, so
    # match on the stem. "/" is the page and the catch-all, and has a row of
    # its own saying exactly that.
    $stem = if ($r -eq "/") { $r } else { $r.TrimEnd("/") }
    if ($hubDoc -notmatch "(GET|POST) $([regex]::Escape($stem))[^a-z-]") {
        Fail-Guard "the hub registers $r and docs/LAN-API.md's hub section has no row for it. Add it to the route table - that table is the only place the hub's wire is written down."
    }
}

# 31. The form factor is decided in exactly one place.
#     The same two-line UiModeManager check was inlined in four files and the
#     answer travelled onward under four different names (cards, rounded,
#     greet, voice), so no call site could tell whether two screens were
#     making the same decision or two different ones. FormFactor.kt is now the
#     only place that asks, and DeviceKind.kt is the deliberate exception: it
#     looks identical but answers "what kind of device is this on the LAN",
#     which decides whether a device auto-assumes the KID role. Folding them
#     together would couple pairing behaviour to a layout concern.
$ffHits = @(Get-ChildItem -Recurse -Filter *.kt app/src/main |
    Where-Object { (Get-Content $_.FullName -Raw) -match "UI_MODE_TYPE_TELEVISION" } |
    ForEach-Object { $_.Name } | Sort-Object)
$ffWant = @("DeviceKind.kt", "FormFactor.kt")
if (($ffHits -join ",") -ne ($ffWant -join ",")) {
    Fail-Guard "the form factor is detected somewhere new. Call formFactorOf() (or read LocalFormFactor in a container) instead of asking UiModeManager again. Found in: $($ffHits -join ', ')"
}

# 32. Containers read LocalFormFactor; leaves take a parameter.
#     This is the rule that keeps every @Preview and Compose test able to
#     render the other shape. Break it and nothing fails - the app compiles,
#     runs on a device, and quietly becomes impossible to check in the shape
#     you are not holding. That silence is exactly why it is a guard and not a
#     comment. A leaf wanting the form factor takes it as a parameter whose
#     default is LocalFormFactor.current, so the caller can always override.
$ffBad = @(Get-ChildItem -Recurse -Filter *.kt app/src/main |
    Where-Object { $_.Name -notin @("FormFactor.kt", "YosemiteScreen.kt") } |
    ForEach-Object {
        $f = $_
        Get-Content $f.FullName | Where-Object { $_ -match "LocalFormFactor\.current" -and $_ -notmatch ":\s*FormFactor\s*=\s*LocalFormFactor\.current" } |
            ForEach-Object { "$($f.Name): $($_.Trim())" }
    })
if ($ffBad.Count -gt 0) {
    Fail-Guard "LocalFormFactor.current is read outside a default-parameter expression. Containers may read it; a leaf takes 'formFactor: FormFactor = LocalFormFactor.current' so a preview or test can pass the other one: $($ffBad -join '; ')"
}

# 33. Every shelf the home screen names is a shelf the home can draw.
#     The home is one list of shelves now, ordered by string id, and the walk
#     that draws it is a `when` on that id. Name a shelf in HomeShelf and
#     forget either half - the catalogue it must appear in, or the branch that
#     renders it - and nothing fails: the id is a legal thing to save, the
#     parent's future editor will offer to move it, and it draws nothing at
#     all, silently, on both form factors. The compiler cannot help: `when`
#     over a String has no exhaustiveness, which is the price of ids that
#     survive a build inserting a shelf in the middle.
$shelfSrc = Get-Content "core/src/main/kotlin/io/yosemitekids/app/ui/HomeSections.kt" -Raw
$shelvesSrc = Get-Content "app/src/main/java/io/yosemitekids/app/ui/HomeShelves.kt" -Raw
$shelfObj = [regex]::Match($shelfSrc, 'object HomeShelf \{[\s\S]*?\n\}').Value
$shelfIds = @([regex]::Matches($shelfObj, 'const val ([A-Z_]+)') | ForEach-Object { $_.Groups[1].Value })
if ($shelfIds.Count -eq 0) { Fail-Guard "no ids found in object HomeShelf; guard 33 is blind." }
$shelfCatalogue = [regex]::Match($shelfSrc, 'val HOME_SHELVES[\s\S]*?\n\)').Value
foreach ($id in $shelfIds) {
    if ($shelfCatalogue -notmatch "HomeShelf\.$id\b") {
        Fail-Guard "HomeShelf.$id is not in HOME_SHELVES, so no home ever draws it. Add it to the catalogue, or delete the id."
    }
    if ($shelvesSrc -notmatch "HomeShelf\.$id ->") {
        Fail-Guard "HomeShelf.$id has no branch in HomeShelves.kt. A shelf a parent can order and the home cannot draw fails silently, on both form factors."
    }
}

# 34. The chrome's time-left ticks by interpolation, never by re-reading.
#     SessionGuard.remainingAll() runs rolloverIfNewDay(), which WRITES to
#     preferences. The number it feeds now rides permanent chrome on every
#     screen and updates once a second, so the obvious "fix" for a stale
#     figure - ask again, faster - is a disk write per second on a television
#     that may sit on one page for hours. It would also look completely
#     correct in review and in a screenshot.
#
#     So TimeLeft.kt owns the tick and is forbidden to call the guard: it ages
#     the last authoritative read through interpolateRemaining (or its number
#     alone, interpolateRemainingMs) and nothing else. Since 10.6 the pill
#     names its clock, so the tick carries the binding rule and not just its
#     milliseconds - the same pure function, one shape wider. Comments may
#     name SessionGuard - explaining why is the point - so only code lines
#     are searched.
$tlPath = "app/src/main/java/io/yosemitekids/app/ui/TimeLeft.kt"
if (-not (Test-Path $tlPath)) {
    Fail-Guard "$tlPath is gone; guard 34 is blind. The chrome's live time-left value lives there."
}
$tlCode = @(Get-Content $tlPath | Where-Object { $_.Trim() -notmatch '^(//|\*|/\*)' })
$tlBad = @($tlCode | Where-Object { $_ -match "SessionGuard|sessionGuard" })
if ($tlBad.Count -gt 0) {
    Fail-Guard "TimeLeft.kt reads SessionGuard. The 1 Hz value must be interpolated from the last authoritative read (interpolateRemainingMs), not re-read - remainingAll() writes to prefs through rolloverIfNewDay(). Found: $($tlBad -join '; ')"
}
if (($tlCode -join "`n") -cnotmatch "interpolateRemaining(Ms)?\(") {
    Fail-Guard "TimeLeft.kt no longer calls interpolateRemaining. Whatever now produces the chrome's time-left must be a pure function with a test, or the value goes stale again."
}

# 35. A focus modifier only sees what comes AFTER it in the chain.
#     Two of them, and both fail in total silence.
#
#     onFocusChanged reports on the focus targets that FOLLOW it, so a
#     container watching its own subtree writes `.onFocusChanged { }
#     .focusGroup()`. Written the other way round it observes its ancestor
#     instead, the callback never fires for anything inside, and the feature
#     built on it — the TV nav rail collapsing when the remote leaves it —
#     simply never happens. Nothing throws, nothing logs, and it reads in
#     review as a design decision rather than as a bug.
#
#     focusRestorer has the same shape: it needs a focus target after it to
#     restore INTO, so it is `.focusRestorer().focusGroup()` (or straight onto
#     a lazy container, which supplies its own). Alone at the end of a chain
#     it is dead code that looks like a fix for the exact bug it is not
#     fixing.
#
#     And it may not sit on the page beside the rail at all. It was put there
#     so a dismissed dialog would hand the remote back to the kid's tile; on
#     the emulator its exit hook swallowed the LEFT press that should have
#     reached the rail, and the focus loss it was guarding against was then
#     measured and does not happen (the content Box in YosemiteScreen.kt says
#     what was pressed). Anyone putting it back there is fixing a bug that is
#     not there and breaking the one thing the rail must do.
#
#     The rail's own pair has to exist, not just be in the right order: take
#     the focusGroup off the rail's Column and onFocusChanged has nothing
#     after it to observe, and the rail never collapses — same silence.
#
#     Only the reversed adjacency is flagged, so this cannot fire on an
#     unrelated onFocusChanged somewhere else in the same file.
#     Whitespace is stripped first, so a chain broken over four lines - which
#     is every chain in this codebase - reads as one string.
foreach ($f in @(Get-ChildItem -Recurse -Filter *.kt app/src/main)) {
    $flat = (Get-Content $f.FullName -Raw) -replace '\s', ''
    if ($flat -match "focusGroup\(\)\.onFocusChanged") {
        Fail-Guard "$($f.Name) writes .focusGroup().onFocusChanged. onFocusChanged only observes focus targets that FOLLOW it, so that order watches the ancestor and never fires for the group's own children. Write .onFocusChanged { }.focusGroup()."
    }
    $all = @([regex]::Matches($flat, '\.focusRestorer\([^)]*\)'))
    $ok = @([regex]::Matches($flat, '\.focusRestorer\([^)]*\)\.(focusGroup|focusTarget|focusProperties)\('))
    if ($all.Count -ne $ok.Count) {
        Fail-Guard "$($f.Name) applies .focusRestorer() with no focus target after it. It restores into the NEXT focus target in the chain; on its own it does nothing at all. Write .focusRestorer().focusGroup()."
    }
    if ($all.Count -gt 0 -and $f.Name -eq "YosemiteScreen.kt") {
        Fail-Guard "YosemiteScreen.kt applies .focusRestorer(). On the page beside the TV nav rail its exit hook ate the LEFT press into the rail, and the focus loss it was meant to cure was measured on the emulator and does not happen. Leave the page a plain focusGroup; the content Box there says what was pressed."
    }
}
$railFlat = (Get-Content "app/src/main/java/io/yosemitekids/app/ui/TvNavRail.kt" -Raw) -replace '\s', ''
if ($railFlat -notmatch '\.onFocusChanged\{[^}]*\}\.focusGroup\(\)') {
    Fail-Guard "TvNavRail.kt no longer has .onFocusChanged { }.focusGroup() on the rail's Column. That pair is how the host learns the remote has left the rail; without it the rail never collapses and nothing says so."
}

# 36. No colour literal on a kid-facing screen.
#     Every hue a kid sees comes from the scheme (the three looks and the
#     per-kid tint) or from KidTokens (action, timeWarning, watched, offline,
#     artworkScrim, onArtwork). A literal at the point of use is how the amber
#     warning came to exist twice at two alphas, and how a white label on the
#     light look's paper went invisible - it reviews fine and fails on a
#     screen the author was not holding. Theme.kt and KidTokens.kt are where
#     literals live on purpose. Icons.kt builds ImageVectors whose path fill
#     is a placeholder every Icon() call tints over. The Settings*.kt family,
#     KidsSettings, StatsScreen, SyncActivityScreen and DigestScreen are the
#     parent's face, on the named palette in Theme.kt. Comment lines are
#     skipped, so a comment may explain a literal it replaced.
#
#     $colourTemp (colour_temp in check.sh) is the TEMPORARY exemption list,
#     empty since YosemiteScreen.kt and HomeScreens.kt were migrated. A file
#     put on it is NAMED on every run rather than hidden in the pattern, and
#     the guard fails the moment an exempt file is clean, so an exemption
#     cannot outlive its reason.
$colourExempt = @("Theme.kt", "KidTokens.kt", "Icons.kt", "KidsSettings.kt", "StatsScreen.kt", "SyncActivityScreen.kt", "DigestScreen.kt")
$colourTemp = @()
$colourPat = 'Color\(0x|Color\.White|Color\.Black'
foreach ($f in Get-ChildItem app/src/main/java/io/yosemitekids/app/ui/*.kt) {
    if ($colourExempt -contains $f.Name -or $f.Name -like "Settings*.kt") { continue }
    $hits = @(Get-Content $f.FullName | Select-String -Pattern $colourPat -CaseSensitive |
        Where-Object { $_.Line.Trim() -notmatch '^(//|\*|/\*)' } |
        ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
    if ($colourTemp -contains $f.Name) {
        if ($hits.Count -eq 0) {
            Fail-Guard "$($f.Name) is clean now: remove it from guard 36's temporary exemption (colourTemp in check.ps1, colour_temp in check.sh)."
        }
        Write-Host "   guard 36: $($f.Name) still carries colour literals - TEMPORARY exemption, remove at merge ($($hits.Count) line(s))"
        continue
    }
    if ($hits.Count -gt 0) {
        Fail-Guard "colour literal on a kid-facing screen in $($f.Name). Use MaterialTheme.colorScheme, or kidTokens: artworkScrim/onArtwork over a picture or a scrim, timeWarning for time running out, action for the one thing to press. Found: $($hits -join '; ')"
    }
}

# 37. The player has no focusables.
#     Every key on the TV player goes through PlayerActivity.onKeyDown: one
#     integer cursor walks the toolbar slots, the two-button cards and the
#     track sheet. A focus modifier anywhere under the player's setContent
#     takes the d-pad away from that path - OK stops toggling playback - and
#     no screenshot catches it, because the controls still draw.
#     docs/SCREENS.md states the rule; this enforces it over every Player*.kt
#     file, comment lines excluded.
$focusBad = @(Get-ChildItem app/src/main/java/io/yosemitekids/app/ui/Player*.kt | ForEach-Object {
    $pf = $_
    Get-Content $pf.FullName |
        Select-String -Pattern 'focusable\(|[fF]ocusRequester|onFocusChanged|tvFocusHighlight\(|focusTarget|focusProperties|focusGroup' -CaseSensitive |
        Where-Object { $_.Line.Trim() -notmatch '^(//|\*|/\*)' } |
        ForEach-Object { "$($pf.Name):$($_.LineNumber): $($_.Line.Trim())" }
})
if ($focusBad.Count -gt 0) {
    Fail-Guard "a focus modifier in the player. Its keys are the single onKeyDown cursor (TvToolbarSlot, handleTwoButtonKey); give the new control a cursor slot instead. Found: $($focusBad -join '; ')"
}

# 38. Every unit ConfigStamp can mint is a unit ConfigMerge.merge decides.
#     A field can be added to Whitelist, toJson and fromJson, stamped in
#     ConfigStamp, claimed or exempted in SettingsSurface, and pass guard
#     26(a) and every test - and still never merge. The merge is a set of
#     hand-written loops, one per namespace, and a namespace with no loop is
#     rebuilt from the local document and never read from the peer. Nothing
#     throws: a co-parent's edit in that namespace is dropped by the first
#     device that merges it, silently, forever - which is exactly how per-kid
#     blocks and device assignments were once lost (the stamper's "Per-kid
#     overlays" comment records it). So every key ConfigStamp mints - a
#     `fun x(...) = "ns|..."` or a `const val X = "ns"` - must be named below
#     `fun merge(` in ConfigMerge.kt: as ConfigStamp.x, ConfigStamp::x, or the
#     bare "ns" literal the overlay loops take. Only the namespace is checked;
#     whether the loop is RIGHT is what core/src/test is for.
$stampSrc38 = Get-Content "core/src/main/kotlin/io/yosemitekids/app/data/ConfigStamp.kt" -Raw
$mergeSrc38 = Get-Content "core/src/main/kotlin/io/yosemitekids/app/data/ConfigMerge.kt" -Raw
$mergeAt38 = $mergeSrc38.IndexOf("fun merge(")
if ($mergeAt38 -lt 0) { Fail-Guard "guard 38 cannot find fun merge( in ConfigMerge.kt; it is blind." }
$mergeBody38 = $mergeSrc38.Substring($mergeAt38)
$units38 = @()
foreach ($m in [regex]::Matches($stampSrc38, '(?m)^    fun ([a-zA-Z]+)\([^)]*\)\s*=\s*"([a-z.]+)\|')) {
    $units38 += ,@($m.Groups[1].Value, $m.Groups[2].Value)
}
foreach ($m in [regex]::Matches($stampSrc38, '(?m)^    const val ([A-Z_]+)\s*=\s*"([a-z.]+)"')) {
    $units38 += ,@($m.Groups[1].Value, $m.Groups[2].Value)
}
if ($units38.Count -lt 10) { Fail-Guard "guard 38 read only $($units38.Count) unit keys out of ConfigStamp.kt; it is blind." }
foreach ($u in $units38) {
    $name38 = $u[0]; $ns38 = $u[1]
    if ($mergeBody38 -notmatch "ConfigStamp(\.|::)$name38\b" -and -not $mergeBody38.Contains('"' + $ns38 + '"')) {
        Fail-Guard "ConfigStamp mints the unit ""$ns38"" (ConfigStamp.$name38) and nothing in ConfigMerge.merge decides it, so a co-parent's edit there is dropped by the first peer that merges it. Give the namespace a loop in merge() - the grants or pinned-hero block is the shape - and prove it in core/src/test."
    }
}


# 39. The hub advertises the project's version, not one of its own.
#     The hub is a relay and never an authority, but HubStore.edit round-trips
#     the document through ConfigJson.toJson on every admin save - so an image
#     left behind does not merely lack a new control, it DROPS the config key
#     behind it the first time a parent saves anything on the NAS (or, while
#     it builds the search index, on its own six-hourly heartbeat). Config
#     fields ride a two-release gate so that window is survivable, and the
#     version on GET /health is what lets a stale hub be detected rather than
#     discovered.
#
#     Held equal to the app's versionName because the gate is counted in the
#     project's releases, and because bumping it changes a file the image is
#     built from, which .github/workflows/hub-image.yml hashes after every
#     green Build on main: a release therefore rebuilds the image instead of
#     leaving it advertising the version before it. Two numbers that may drift would be a version field that lies, which
#     is worse than none.
$hubGradle39 = Get-Content "hub/build.gradle.kts" -Raw
$hubVersion39 = ([regex]::Match($hubGradle39, '(?m)^val hubVersion = "([^"]+)"')).Groups[1].Value
$appVersion39 = ([regex]::Match((Get-Content "app/build.gradle.kts" -Raw), 'versionName = "([^"]+)"')).Groups[1].Value
if (-not $hubVersion39) {
    Fail-Guard "cannot read 'val hubVersion = ""...""' out of hub/build.gradle.kts; guard 39 is blind. That literal is what GET /health advertises."
}
if (-not $appVersion39) {
    Fail-Guard "cannot read versionName out of app/build.gradle.kts; guard 39 is blind."
}
if ($hubVersion39 -ne $appVersion39) {
    Fail-Guard "the hub says it is $hubVersion39 and this release is $appVersion39. Set hubVersion in hub/build.gradle.kts to $appVersion39 - a hub that reports the wrong version is worse than one that reports none, because the two-release config gate is checked against it."
}

# 40. The hub's service worker evicts only the caches it owns.
#     Cache Storage is per ORIGIN, not per worker. The activate handler used
#     to delete every key that was not its own, which is fine while this is
#     the only app here and a mutual wipe on every activation the moment it is
#     not - and a second app on this origin is the plan (the kid-facing web
#     player). The symptom would be two apps that are mysteriously never
#     available offline, in a file nobody looks at.
$swRaw40 = Get-Content "hub/src/main/resources/web/sw.js" -Raw
$swPrefix40 = ([regex]::Match($swRaw40, '(?m)^var PREFIX = "([^"]+)"')).Groups[1].Value
if (-not $swPrefix40) {
    Fail-Guard "cannot read 'var PREFIX = ""...""' out of hub/src/main/resources/web/sw.js; guard 40 is blind. The worker names what it owns there."
}
if ($swRaw40 -notmatch 'var CACHE = PREFIX \+') {
    Fail-Guard "hub/src/main/resources/web/sw.js builds CACHE without PREFIX, so what it owns and what it deletes are no longer the same thing."
}
$swActivate40 = ([regex]::Match($swRaw40, '(?s)addEventListener\("activate".*?\r?\n\}\);')).Value
if (-not $swActivate40) {
    Fail-Guard "guard 40 cannot find the activate handler in hub/src/main/resources/web/sw.js; it is blind."
}
if ($swActivate40 -notmatch 'caches\.delete\(') {
    Fail-Guard "the activate handler in hub/src/main/resources/web/sw.js evicts nothing; guard 40 is blind."
}
if ($swActivate40 -notmatch 'indexOf\(PREFIX\) === 0') {
    Fail-Guard "the hub's service worker deletes caches it does not own. Cache Storage is per origin - filter on PREFIX before caches.delete, or the next app served from this hub and this one wipe each other's shells for ever."
}

# 41. Every response the hub makes carries the baseline security headers.
#     They were on the admin page alone, which is backwards: the page is the
#     one reply that is plainly ours, while a JSON error a browser was steered
#     into fetching is the one a sniffed content type or a frame has something
#     to work with. There is one funnel (respond) plus the page and the
#     assets, and each calls securityHeaders(ex) - so a fourth response path
#     added without it shows up here as a count that no longer matches.
#     HubServerTest.everyResponseCarriesTheBaselineSecurityHeaders proves the
#     three that exist actually send them; this is what notices a new one.
$hubSrv41 = Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt" -Raw
$sends41 = ([regex]::Matches($hubSrv41, [regex]::Escape('ex.sendResponseHeaders('))).Count
$headed41 = ([regex]::Matches($hubSrv41, [regex]::Escape('securityHeaders(ex)'))).Count
if ($sends41 -lt 1) {
    Fail-Guard "guard 41 found no ex.sendResponseHeaders( in hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt; it is blind."
}
if ($sends41 -ne $headed41) {
    Fail-Guard "HubServer.kt writes $sends41 responses and only $headed41 of them call securityHeaders(ex). Every reply this server makes carries X-Content-Type-Options, X-Frame-Options and Referrer-Policy - route the new one through respond(), or call securityHeaders(ex) before sending its headers."
}



# 42. One place mints a pinned card, and one number is the row's ceiling.
#     Two faces edit the pinned hero - the phone's settings form and the
#     hub's browser - and the row's rules are arithmetic: ranks spaced by
#     Pins.RANK_STEP so an insert touches only the cards that moved, a cap of
#     Pins.MAX on growing a row but never on parsing one, and the same
#     visibleTo filter resolvePins applies at draw time. A second copy of any
#     of that does not throw. It drifts, and the symptom is a home screen
#     whose order differs between the television and the NAS, or a pin that
#     saves and never appears. Guard 26(a) cannot see this: it reads the
#     declared properties of Whitelist, Limits and AiConfig, and every field
#     of a Pin is nested a level below `pins`.
#     (a) Nothing outside :core builds a Pin. Every add, move and remove goes
#         through Pins.withRow.
$pinNew = @(Get-ChildItem -Recurse -Include *.kt -Path app/src/main, hub/src/main | ForEach-Object {
    $pf = $_
    Get-Content $pf.FullName |
        Select-String -Pattern '[^A-Za-z]Pin\(' -CaseSensitive |
        ForEach-Object { "$($pf.Name):$($_.LineNumber): $($_.Line.Trim())" }
})
if ($pinNew.Count -gt 0) {
    Fail-Guard "a pinned card is built outside :core. The cap, the RANK_STEP spacing and the fail-closed filter live in Pins.withRow, and a card minted anywhere else has none of them. Found: $($pinNew -join '; ')"
}
#     (b) The renderer's ceiling and the editor's cap are one number. Two
#         would mean a card that saves, syncs and is never drawn.
$pinsMaxLine = @(Get-Content "core/src/main/kotlin/io/yosemitekids/app/ui/HomeSections.kt" |
    Select-String -Pattern '^const val HOME_PINS_MAX = Pins\.MAX$' -CaseSensitive)
if ($pinsMaxLine.Count -eq 0) {
    Fail-Guard "HOME_PINS_MAX must be Pins.MAX. A second 3 is a cap the home screen and the editor can disagree about, and the editor is the one a parent watches."
}
#     (c) The hub mints the ranks a browser sends it. index.html sends ids in
#         the parent's order and nothing else; HubWeb.applyPatch runs them
#         through Pins.withRow. Without that the page becomes the second
#         authority this guard exists to prevent.
$hubWeb40 = Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt" -Raw
if (-not $hubWeb40.Contains("Pins.withRow")) {
    Fail-Guard "HubWeb no longer runs an incoming home patch through Pins.withRow, so whatever ranks a browser sent are what the family gets. See HubWeb.normalisedPins."
}
if (-not (Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt" -Raw).Contains("pins = normalisedPins(current, next)")) {
    Fail-Guard "HubWeb's home patch no longer stores normalisedPins(current, next): the cards land as the browser sent them instead of being re-minted through Pins.withRow. Having the function in the file is not the same as calling it on the patch."
}

# 43. One spelling of a family day.
#     A day is a bucket key, and a value put in one bucket and read out of
#     another is not an error anybody sees - it is a budget that resets at the
#     wrong hour, or a grant that stops counting at teatime, for some
#     households, some of the time. Four things now bucket by day (a grant's
#     date, SessionGuard's tally, the digest's channel totals, UsageLedger's
#     cells) and until FamilyDay they each spelled it themselves.
#     (a) FamilyDay is the only file in :core that formats or parses one.
#         TimeWindows keeps java.util.Calendar deliberately and is not in the
#         pattern: a window is a stretch of CLOCK on a day of the WEEK, and it
#         buckets nothing.
$famDay = "core/src/main/kotlin/io/yosemitekids/app/data/FamilyDay.kt"
if (-not (Test-Path $famDay)) {
    Fail-Guard "$famDay is gone; guard 43 is blind. The family day is minted in one place or it is minted in four."
}
foreach ($cal in @("LocalDate", "SimpleDateFormat")) {
    $stray = @(Get-ChildItem "core/src/main" -Recurse -File -Filter *.kt |
        Select-String -Pattern $cal -SimpleMatch -CaseSensitive |
        ForEach-Object { $_.Path } | Sort-Object -Unique |
        Where-Object { (Split-Path $_ -Leaf) -ne "FamilyDay.kt" })
    if ($stray.Count -gt 0) {
        Fail-Guard "$cal is spelled out in [$($stray -join ' ')]. In :core it belongs in $famDay alone - a second spelling of a day splits buckets with no visible symptom."
    }
}
#     (b) The two stores that bucket a kid's minutes take their day from
#         FamilyDay, never from a format string of their own. The display-only
#         formatters in DigestScreen, KidStats, StatsScreen and
#         SettingsImportExport are deliberately left alone: if those disagree
#         by a day the symptom is a chart, not a lockout.
foreach ($dayFile in @("app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt",
                       "app/src/main/java/io/yosemitekids/app/data/Stats.kt")) {
    if ((Get-Content $dayFile -Raw).Contains('"yyyyMMdd"')) {
        Fail-Guard "$dayFile spells a day out for itself. Take it from FamilyDay.compact(FamilyDay.of(...)) - this file decides whether a child may watch, and it must bucket the same way everything else does."
    }
}

# 44. The watch ledger is a counter, and a counter is not curation.
#     Prohibition 12 in .claude/skills/yosemite-kids-sync is the argument and
#     this is the enforcement. A `use|<kid>|<day>` unit would look exactly
#     like `grant|<id>`, slot into the unit table without anything looking
#     odd, and cost the family a status-fetch-merge-push between every pair of
#     peers plus a hub nudge to every enrolled device, once a minute, for as
#     long as anyone is watching - while a usage line a minute wiped their
#     30-line change log in half an hour.
#     (a) The merge, the stamper, the serializer and the model do not know
#         this type exists.
foreach ($cfgFile in @("ConfigMerge", "ConfigStamp", "ConfigJson", "Whitelist", "SyncDecision")) {
    if ((Get-Content "core/src/main/kotlin/io/yosemitekids/app/data/$cfgFile.kt" -Raw).Contains("UsageLedger")) {
        Fail-Guard "$cfgFile.kt names UsageLedger. A counter has no winner, it has a join - put it back in its own document, its own file and its own lock, and read prohibition 12 in the sync skill before arguing otherwise."
    }
}
#     (b) merge() takes exactly two ledgers and nothing else. A `today`
#         parameter would sail straight past the clockless check at the top of
#         this file while being precisely the clock that check exists to keep
#         out - and the laws only hold for a FIXED today, which is never the
#         case across two devices whose windows differ. The window is trim(),
#         and it is local.
$mergeSig = @(Get-Content "core/src/main/kotlin/io/yosemitekids/app/data/UsageLedger.kt" |
    Select-String -Pattern '^    fun merge\(a: Ledger, b: Ledger\): Ledger( \{)?$' -CaseSensitive)
if ($mergeSig.Count -ne 1) {
    Fail-Guard "UsageLedger.merge is no longer 'fun merge(a: Ledger, b: Ledger): Ledger'. Two ledgers, no clock, no window: a third parameter is a tombstone TTL in disguise, and two devices pruning different sets push at each other for ever."
}
#     (c) The hub's config store knows nothing about watch traffic. Config
#         commits, the fingerprint, sync.log and the five-slot version ring
#         must be unmoved by a minute of viewing.
$hubStoreSrc = Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubStore.kt" -Raw
foreach ($word in @("UsageLedger", "HubUsage", "usage.json")) {
    if ($hubStoreSrc.Contains($word)) {
        Fail-Guard "HubStore.kt names $word. The ledger has its own file and its own lock for a reason: watch traffic must not move a fingerprint, rotate a restore slot, or push a family's change history out of a 30-line log."
    }
}

# 45. One reader of the daily tally.
#     Copied from guard 16's shape, which holds the two bonus stores to one
#     reader each for exactly this reason. There are seven enforcement sites
#     in SessionGuard and half a dozen screens that show a number derived from
#     them; the moment one of them reads the raw counter while the rest read
#     spentTodayMs(), a home screen promises forty minutes in front of a
#     player that stops at ten. Nothing throws, and the parent cannot explain
#     it.
$tally = @(Get-Content "app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt" |
    Select-String -Pattern 'getLong("dailyWatchedMs"' -SimpleMatch).Count
if ($tally -ne 1) {
    Fail-Guard "SessionGuard.kt reads dailyWatchedMs in $tally places; there is exactly one (ownWatchedMs). Anything asking what a kid has spent goes through spentTodayMs(), so the enforcer and every screen work from one number."
}


# 46. One answer to "may this child see this video".
#     The predicate used to sit in :app, on the class that also owns the
#     coroutine scope and the retry backoff, and the hub had no way to reach
#     it - so the moment the hub serves a kid's catalogue to a browser there
#     would be two of them. A second copy of this does not throw and does not
#     log. It lets a video the television hides appear on a tablet, and what
#     a parent reports is "the filter doesn't work", with nothing anywhere
#     saying which of the two answered.
#
#     So the decision lives in :crawl beside the verdict store it reads, and
#     :app keeps only the delegation. Both halves are checked: the predicate
#     has to still be there, and :app may not grow one of its own.
$scrPred = "crawl/src/main/kotlin/io/yosemitekids/app/data/Screening.kt"
if (-not (Test-Path $scrPred)) {
    Fail-Guard "$scrPred is gone; guard 46 is blind. The visibility predicate lives there so the app and the hub run the same one."
}
$scrPredSrc = Get-Content $scrPred -Raw
foreach ($pred in @("isVisible", "needsScreening")) {
    if (-not $scrPredSrc.Contains("fun $pred(")) {
        Fail-Guard "$scrPred no longer declares fun $pred. That is the one place deciding what a child may see; :app's Screener and the hub both call it."
    }
}
$scrApp = @(Get-ChildItem -Recurse -Include *.kt -Path app/src/main | ForEach-Object {
    $sf = $_
    Get-Content $sf.FullName |
        Select-String -Pattern 'fun (isVisible|needsScreening)\(' |
        Where-Object { $_.Line -notmatch '= Screening\.' } |
        ForEach-Object { "$($sf.Name):$($_.LineNumber): $($_.Line.Trim())" }
})
if ($scrApp.Count -gt 0) {
    Fail-Guard "a visibility predicate in :app that is not a one-line delegation to Screening in :crawl. Two copies of this rule do not throw - they let a video the television hides appear on a tablet. Found: $($scrApp -join '; ')"
}
#     (b) And every row asks it through ONE door. Blocks, the minimum length
#         and screening were spelled out seventeen times in MainViewModel and
#         once more in the hub, and the player's two rows tested the blocks
#         alone - so a video the title screen had BLOCKED could autoplay
#         whenever the provider was down and the deep check failed open.
#         KidFilter in :crawl is that door: every shelf, both player rows,
#         the home rows, search and the hub's catalogue.
$kidFilter = "crawl/src/main/kotlin/io/yosemitekids/app/data/KidFilter.kt"
if (-not (Test-Path $kidFilter)) {
    Fail-Guard "$kidFilter is gone; guard 46(b) is blind. Every row a child is shown is judged there."
}
$kidFilterSrc = Get-Content $kidFilter -Raw
foreach ($decl in @("fun passes(", "fun refusal(", "Screening.isVisible(")) {
    if (-not $kidFilterSrc.Contains($decl)) {
        Fail-Guard "$kidFilter no longer has '$decl'. KidFilter is blocks, the length rule AND screening; a filter without the third is the autoplay defect this guard was extended for."
    }
}
#     (c) Nothing outside it spells a row rule. A membership test against
#         the block list, a length test or a per-kid fold of blockedFor in
#         :app, :crawl or the hub is a second KidFilter, and the copy is the
#         one that drifts. An edit of the list is a set difference, never a
#         membership test.
$rowRulePattern = '(^|[^A-Za-z0-9_])!?in [A-Za-z0-9_.?]*blockedVideoIds([^A-Za-z0-9_]|$)|blockedVideoIds\.contains\(|tooShort\(|durationSeconds !?in 1 until|blockedFor\.(any|filter|filterValues|get)\b|blockedFor\['
$rowRules = @(Get-ChildItem -Recurse -Include *.kt -Path app/src/main, crawl/src/main, hub/src/main/kotlin |
    Where-Object { $_.Name -ne "KidFilter.kt" } | ForEach-Object {
        $ruleFile = $_
        Get-Content $ruleFile.FullName |
            Select-String -CaseSensitive -Pattern $rowRulePattern |
            Where-Object { $_.Line -notmatch '^\s*(//|\*)' } |
            ForEach-Object { "$($ruleFile.Name):$($_.LineNumber): $($_.Line.Trim())" }
    })
if ($rowRules.Count -gt 0) {
    Fail-Guard "a row rule spelled outside KidFilter. Blocks, the minimum length and screening are one decision with one home, or the shelf and the player disagree about what a child may see. Found: $($rowRules -join '; ')"
}
#     (d) And nothing judges a kid's row with half of it. isBlockedFor is the
#         config's own question and stays in :core, but a kid-facing filter
#         built on it instead of KidFilter is exactly what the player's two
#         rows were. The one caller allowed is MainActivity's cast handler,
#         and only that one: a parent sending a video lifts screening by
#         sending it, and the player's deep check still runs at the press.
$halfFilter = @(Get-ChildItem -Recurse -Include *.kt -Path app/src/main, crawl/src/main, hub/src/main/kotlin |
    Where-Object { $_.FullName -notmatch '[\\/]ui[\\/]MainActivity\.kt$' } | ForEach-Object {
        $halfFile = $_
        Get-Content $halfFile.FullName |
            Select-String -CaseSensitive -SimpleMatch -Pattern 'isBlockedFor(' |
            Where-Object { $_.Line -notmatch '^\s*(//|\*)' } |
            ForEach-Object { "$($halfFile.Name):$($_.LineNumber): $($_.Line.Trim())" }
    })
if ($halfFilter.Count -gt 0) {
    Fail-Guard "decides what a kid sees without KidFilter: isBlockedFor answers only the block half, and a row filtered by it alone skips the length rule and screening. Use KidFilter.passes. Found: $($halfFilter -join '; ')"
}
#         The exemption is one call, not one file: MainActivity is the kid's
#         own home activity, and a second filter there - a deep link, a
#         notification row - is the same half-filter with an alibi.
$castFile = "app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt"
$castCalls = @(Get-Content $castFile | Where-Object { $_ -notmatch '^\s*(//|\*)' -and $_.Contains('isBlockedFor(') })
if ($castCalls.Count -gt 1) {
    Fail-Guard "$castFile has $($castCalls.Count) isBlockedFor calls; 46(d) exempts only the cast handler's one. Any other kid-facing filter there uses KidFilter.passes."
}
#     (e) The three files that judge rows still go through it. A file that
#         stops naming KidFilter has stopped filtering, or filters by hand -
#         and an import left behind names it without filtering anything, so
#         import lines count no more than comments do.
foreach ($judge in @("app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt", "app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt", "hub/src/main/kotlin/io/yosemitekids/hub/HubPolicy.kt")) {
    $named = @(Get-Content $judge | Where-Object { $_ -notmatch '^\s*(//|\*|import\s)' -and $_.Contains("KidFilter") })
    if ($named.Count -eq 0) {
        Fail-Guard "$judge no longer names KidFilter. It draws or answers rows a child sees, and KidFilter is the one filter they all run."
    }
}

# 47. One home, one shelf model.
#     The shelves, the saved order, the pinned hero and the opening focus are
#     data, not drawing, and they moved to :core so a browser renders from the
#     same list the phone does. Add a shelf and both faces get it; keep a copy
#     in :app and the web home is a second implementation that is right until
#     the day somebody edits one of them. Only homeShelfCounts stayed behind,
#     because it reads UiState.
$homeSrc = "core/src/main/kotlin/io/yosemitekids/app/ui/HomeSections.kt"
if (-not (Test-Path $homeSrc)) {
    Fail-Guard "$homeSrc is gone; guard 47 is blind. The shared shelf model lives there."
}
$homeSrcText = Get-Content $homeSrc -Raw
foreach ($decl in @("object HomeShelf", "val HOME_SHELVES", "resolvePins(", "fun homeSections(", "fun firstFocusableShelf(")) {
    if (-not $homeSrcText.Contains($decl)) {
        Fail-Guard "$homeSrc no longer declares '$decl'. Moving a piece of the shelf model back into :app makes the browser's home a second implementation of it."
    }
}
$homeApp = @(Get-ChildItem -Recurse -Include *.kt -Path app/src/main | ForEach-Object {
    $hf = $_
    Get-Content $hf.FullName |
        Select-String -Pattern 'object HomeShelf|val HOME_SHELVES|fun homeSections\(|fun resolvePins\(|fun pinMeta\(|fun firstFocusableShelf\(|data class HomeSection|data class PinnedItem' |
        ForEach-Object { "$($hf.Name):$($_.LineNumber): $($_.Line.Trim())" }
})
if ($homeApp.Count -gt 0) {
    Fail-Guard "the shelf model is being declared in :app as well as :core. It belongs to :core so the phone, the television and the browser draw one list. Found: $($homeApp -join '; ')"
}
#     And no file may be named the same in both halves of that package. Two
#     files called HomeSections.kt, one in :core and one in :app, both compile
#     to io.yosemitekids.app.ui.HomeSectionsKt - and whichever loses the
#     classpath race takes its functions with it. The build is clean; the
#     failure is a NoSuchMethodError at runtime, in a test that had nothing to
#     do with the edit. That happened while this guard was being written.
$shadowed = @(Get-ChildItem "core/src/main/kotlin/io/yosemitekids/app/ui" -Filter *.kt |
    Where-Object { Test-Path (Join-Path "app/src/main/java/io/yosemitekids/app/ui" $_.Name) } |
    ForEach-Object { $_.Name })
if ($shadowed.Count -gt 0) {
    Fail-Guard "$($shadowed -join ' ') exists in both core/.../ui and app/.../ui. Same package, same file name, same JVM class - one shadows the other on the classpath and nothing says so. Rename one for what is actually in it."
}

# 48. The kid's colours and type scale are generated for the browser, never
#     retyped for it.
#     The palette is one table in :core. The Android app binds it through
#     Compose; the stylesheet the hub serves is written from it by
#     :hub:generateKidTokensCss on every build. Neither may state a colour of
#     its own, and there is deliberately no copy of the stylesheet under
#     version control - it exists only in build/, so it cannot go stale and a
#     hand edit cannot survive the next build. This is the amber-warning
#     failure one level up: the same colour existing twice, in two files, at
#     two different alphas, with nothing to say which one was right.
$tok = "core/src/main/kotlin/io/yosemitekids/app/ui/DesignTokens.kt"
if (-not (Test-Path $tok)) {
    Fail-Guard "$tok is gone; guard 48 is blind. The one palette lives there."
}
#     (a) Nothing hand-written may be served as a stylesheet.
$cssChecked = @(Get-ChildItem -Recurse -Path hub/src -Filter *.css -ErrorAction SilentlyContinue |
    ForEach-Object { $_.FullName })
if ($cssChecked.Count -gt 0) {
    Fail-Guard "a stylesheet is checked in under hub/src ($($cssChecked -join ' ')). The kid palette is generated from $tok into build/ - a copy here is a second palette that agrees until somebody changes a colour."
}
#     (b) The generator is wired to the resources, and what it writes is served.
$hubBuildText = Get-Content "hub/build.gradle.kts" -Raw
if (-not $hubBuildText.Contains("generateKidTokensCss")) {
    Fail-Guard "hub/build.gradle.kts no longer registers generateKidTokensCss. Without it the hub serves no tokens at all and every colour on the kid's page is the browser default."
}
if (-not $hubBuildText.Contains("resources.srcDir(kidTokensCssDir)")) {
    Fail-Guard "hub/build.gradle.kts no longer puts the generated stylesheet on the hub's resources. It would be written and then never packaged."
}
if (-not $hubBuildText.Contains("dependsOn(generateKidTokensCss)")) {
    Fail-Guard "processResources no longer depends on generateKidTokensCss in hub/build.gradle.kts, so a clean build packages whatever was there last time - or nothing."
}
$hubSrvText = Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt" -Raw
if (-not $hubSrvText.Contains('"/kid-tokens.css"')) {
    Fail-Guard "HubServer serves no /kid-tokens.css. `"/`" answers anything without a route of its own with the admin page's HTML and a 200, so the stylesheet would arrive as HTML and every colour would silently be the browser default."
}
#     (c) The Android binding states no colour and no size of its own.
$kidTokPath = "app/src/main/java/io/yosemitekids/app/ui/KidTokens.kt"
$kidTokLit = @(Get-Content $kidTokPath |
    Select-String -Pattern 'Color\(0x' |
    ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
if ($kidTokLit.Count -gt 0) {
    Fail-Guard "a colour literal in $kidTokPath. The hues live in :core's KidHues so the browser gets the same ones; a hex here is the second table. Found: $($kidTokLit -join '; ')"
}
$themeText = Get-Content "app/src/main/java/io/yosemitekids/app/ui/Theme.kt" -Raw
foreach ($block in @("YosemiteDarkColors", "YosemiteLightColors", "YosemiteTypography")) {
    $blk = [regex]::Match($themeText, "(?m)^val $block = [\s\S]*?^\)").Value
    if ($blk -eq "") { Fail-Guard "guard 48 cannot find $block in Theme.kt; it is blind." }
    if ($blk -match 'Color\(0x' -or $blk -match 'TextUnit\(') {
        Fail-Guard "$block in Theme.kt states its own values. The kid-facing palette and type scale are :core's KID_DARK, KID_LIGHT and KidType, so the generated stylesheet and the app cannot disagree."
    }
}
#     (d) Every field of the table actually reaches the browser. A role added
#         to KidScheme and forgotten in roles() is not an error: it is a
#         var(--yk-...) that falls back to nothing, a card drawn on
#         transparent, and a page that looks almost right.
$tokText = Get-Content $tok -Raw
$schemeBlock = [regex]::Match($tokText, '(?m)^data class KidScheme\([\s\S]*?^\)').Value
$tokFields = ([regex]::Matches($schemeBlock, '(?m)^    val [a-zA-Z]+: Int')).Count
$rolesBlock = [regex]::Match($tokText, '(?m)^    fun roles\(\): List<Pair<String, Int>> = listOfNotNull\([\s\S]*?^    \)').Value
$tokRoles = ([regex]::Matches($rolesBlock, '" to ')).Count
if ($tokFields -ne $tokRoles) {
    Fail-Guard "KidScheme declares $tokFields roles and roles() names $tokRoles. Every role has to be listed, or it simply is not in the stylesheet."
}
$tokStyles = ([regex]::Matches($tokText, '(?m)^    val [a-zA-Z]+ = TypeStyle\(')).Count
$allBlock = [regex]::Match($tokText, '(?m)^    val all: List<TypeStyle> = listOf\([\s\S]*?^    \)').Value
$tokListed = @((($allBlock -replace '(?m)^.*listOf\(', '') -replace '(?m)^\s*\)\s*$', '') -split ',' |
    ForEach-Object { $_.Trim() } |
    Where-Object { $_ -match '^[a-z][a-zA-Z]+$' }).Count
if ($tokStyles -ne $tokListed) {
    Fail-Guard "KidType declares $tokStyles type styles and KidType.all lists $tokListed. A step missing from the list is a step the browser does not have."
}

# 49. One answer to "does this kid share a budget", and the ledger never
#     authors the shared number.
#     Limits.budgetScope is a STRING so a mode a later build invents falls back
#     to today's behaviour on the televisions that predate it. That only holds
#     while every reader asks Limits.sharesBudget: a second `== "shared"`
#     written somewhere else is how a build that meets a scope it does not know
#     starts answering two different ways in the same house - strict on the
#     television and lenient on the tablet, with nothing to say which was
#     right. Assignment is fine; the settings switch has to write the constant.
$wl = "core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt"
if (-not (Get-Content $wl -Raw).Contains("val sharesBudget: Boolean")) {
    Fail-Guard "$wl no longer declares Limits.sharesBudget; guard 49 is blind. Unknown scopes fall back to per-device in ONE place or in as many places as there are readers."
}
$srcMain = @("app/src/main", "core/src/main", "crawl/src/main", "hub/src/main")
$wlLeaf = Split-Path $wl -Leaf
$scopeCmp = @(Get-ChildItem -Recurse -Include *.kt -Path $srcMain |
    Where-Object { $_.Name -ne $wlLeaf } |
    ForEach-Object {
        $sf = $_
        Get-Content $sf.FullName |
            Select-String -Pattern '[!=]=\s*BUDGET_SCOPE_SHARED|BUDGET_SCOPE_SHARED\s*[!=]=' |
            ForEach-Object { "$($sf.Name):$($_.LineNumber): $($_.Line.Trim())" }
    })
if ($scopeCmp.Count -gt 0) {
    Fail-Guard "a budget scope is compared against BUDGET_SCOPE_SHARED outside $wl. Ask Limits.sharesBudget - it is where a scope this build does not recognise is decided to mean per-device, and a second test of it is a second answer. Found: $($scopeCmp -join '; ')"
}
$scopeLit = @(Get-ChildItem -Recurse -Include *.kt -Path $srcMain | ForEach-Object {
    $sf = $_
    Get-Content $sf.FullName |
        Select-String -Pattern 'budgetScope\s*[!=]=\s*"' |
        ForEach-Object { "$($sf.Name):$($_.LineNumber): $($_.Line.Trim())" }
})
if ($scopeLit.Count -gt 0) {
    Fail-Guard "a budget scope is compared against a string literal: $($scopeLit -join '; '). That is the same rule spelled a second time, and it will not be the one that gets updated. Use Limits.sharesBudget."
}
#     (b) The scope reaches the enforcer by construction now: SessionGuard's
#         mirror is the wire's own limits object, and guard 79 proves
#         budgetScope - like every scalar - is written and read through it.
#     (c) A device's own ledger cell is authored from its OWN minutes.
#         watchedTodayMin() is own + peers; recordOwn writes what other devices
#         then read back and add to their own live counters. Feeding one to the
#         other is a budget that consumes itself in an afternoon, with every
#         number on every screen agreeing with every other. It has no symptom
#         short of a child being stopped at ten minutes.
Get-ChildItem -Recurse -Include *.kt -Path app/src/main | ForEach-Object {
    $lf = $_
    $text = Get-Content $lf.FullName -Raw
    if ($text.Contains("recordOwn(")) {
        $bad = @(Get-Content $lf.FullName |
            Select-String -Pattern '\.watchedTodayMin\(' |
            ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
        if ($bad.Count -gt 0) {
            Fail-Guard "$($lf.Name) authors a watch-ledger cell and also reads the SHARED total: $($bad -join '; '). A cell carries this device's own minutes - SessionGuard.ownWatchedTodayMin(). The shared figure is what peers add their own minutes to."
        }
    }
}

# 50. The day's allowance is computed in exactly one place.
#     Budget in :core answers three questions - how long today is, what the
#     bonus adds up to, and whether today is a weekend - and the hub, the
#     phone and the television all have to reach the same numbers, because a
#     child told forty minutes on the home screen and stopped at ten is the
#     failure the whole screen-time chain exists to avoid. SessionGuard kept
#     its own copies of all three for a season; Budget.kt and HubPolicy.kt
#     both cited "guard 50" while no such guard existed, which is what a
#     claimed invariant looks like when nothing enforces it.
$budgetFile = "core/src/main/kotlin/io/yosemitekids/app/data/Budget.kt"
if (-not (Test-Path $budgetFile)) {
    Fail-Guard "$budgetFile is gone; guard 50 is blind. The day's allowance lives there so three faces cannot disagree about it."
}
$budgetText = Get-Content $budgetFile -Raw
foreach ($want in @("fun dayMs(", "fun bonusMs(", "fun isWeekend(")) {
    if (-not $budgetText.Contains($want)) {
        Fail-Guard "$budgetFile no longer declares $want; guard 50 is blind, and whatever replaced it is now free to be copied."
    }
}
#     The three shapes, each distinctive enough that a second implementation
#     cannot avoid them: picking the weekday or weekend sitting count, summing
#     a grant's minutes into a bonus, and naming the two weekend days.
$budgetCopies = @(Get-ChildItem -Recurse -File -Filter *.kt app/src/main, core/src/main, crawl/src/main, hub/src/main |
    Where-Object { $_.FullName -notmatch 'Budget\.kt$' } |
    Select-String -CaseSensitive -Pattern 'weekendSessions else|Calendar\.SATURDAY' |
    ForEach-Object { "$($_.Path):$($_.LineNumber)" })
if ($budgetCopies.Count -gt 0) {
    Fail-Guard "the day's allowance is computed outside Budget.kt:`n$($budgetCopies -join "`n")`nCall Budget.dayMs / Budget.bonusMs / Budget.isWeekend. Two implementations of this arithmetic is a home screen promising minutes a player will not honour."
}

# 51. A child meets one vocabulary, not one per face.
#     KidWords in :core says what a refusal sounds like to a five-year-old,
#     and its whole KDoc is that the television, the phone and the tablet say
#     the same thing about the same rule. Only the hub called it. SessionGuard
#     - which is what the phone and the television actually refuse with - kept
#     its own sentences, so a child paused at teatime read "A parent paused
#     screen time" on the TV and "A grown-up paused watching" on the tablet,
#     about one rule, in one afternoon. A child cannot tell that those are the
#     same thing; they can only tell that one of the two devices is lying.
$guardSrc = "app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt"
if (-not (Test-Path $guardSrc)) {
    Fail-Guard "$guardSrc is gone; guard 51 is blind. It is what the phone and the television refuse with."
}
$guardText = Get-Content $guardSrc -Raw
if (-not $guardText.Contains("KidWords.")) {
    Fail-Guard "$guardSrc no longer renders any refusal through KidWords; guard 51 is blind, and the phone is free to invent its own words again."
}
#     The tell is a sentence rather than a call: kid-facing copy is a quoted
#     string that starts with a capital - after `return`, `=`, `else`, or the
#     `)` that closes an `if` - and runs on. The debug lines are not that.
#     The last two shapes are new: SessionGuard.windowMessage spelled bedtime
#     as `return if (...) "It's ..." else "It's ..."` for a season, and a
#     pattern that knew only `return "` and `= "` read straight past it.
#     ScreenTime decides and never speaks, so it is held to the same rule.
foreach ($wordsSrc in @($guardSrc, "core/src/main/kotlin/io/yosemitekids/app/data/ScreenTime.kt")) {
    $ownWords = @(Get-Content $wordsSrc |
        Select-String -CaseSensitive -Pattern '(return|=|else|\)) "[A-Z][^"]{14,}"' |
        Where-Object { $_.Line -notmatch 'KidWords|Log\.|Diag\.|println' } |
        ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
    if ($ownWords.Count -gt 0) {
        Fail-Guard "$wordsSrc writes its own kid-facing sentences:`n$($ownWords -join "`n")`nPut the words in KidWords (core/.../ui/KidWords.kt) and call it. One rule, one sentence, three faces - which is what that file's KDoc already promises and what nothing was holding it to."
    }
}
#     (c) One clock vocabulary. How much time is left, and on which clock,
#         is KidWords.timeLeft on every face. The walk found the pill saying
#         "15m", the picker "45 min left today" and the browser "30 minutes
#         left" - three spellings, two clocks, one child. Theme.kt's
#         remainingShort and remainingLabel are gone; no kid face spells
#         time left again. Parent screens may (they are the parent's words:
#         the settings, a kid's page and its stats, the digest).
$gone51 = @(Get-ChildItem -Recurse -File -Filter *.kt app/src/main, core/src/main, hub/src/main |
    Select-String -CaseSensitive -Pattern 'fun remaining(Short|Label)\(' |
    ForEach-Object { "$($_.Path):$($_.LineNumber)" })
if ($gone51.Count -gt 0) {
    Fail-Guard "a second spelling of time left is back:`n$($gone51 -join "`n")`nKidWords.timeLeft(seconds, kind) is the one: it names the clock (today, this sitting, till bedtime) on every face."
}
$clockFiles = @(Get-ChildItem app/src/main/java/io/yosemitekids/app/ui/*.kt |
    Where-Object { $_.Name -cnotmatch '^(Settings[A-Za-z]*|KidsSettings|KidPage|KidStats|StatsScreen|SyncActivityScreen|DigestScreen)\.kt$' } |
    ForEach-Object { $_.FullName })
if ($clockFiles.Count -eq 0) { Fail-Guard "guard 51(c) found no kid-facing ui files; it is blind." }
$clockFiles += @("app/src/main/java/io/yosemitekids/app/data/KidNotices.kt", "hub/src/main/resources/web/kid.html")
$clockWords = @($clockFiles | ForEach-Object {
        Select-String -Path $_ -CaseSensitive -Encoding UTF8 -Pattern '"[^"]*(min left|minutes? left|seconds? left|left today|this sitting|<1m)[^"]*"|\}m"|\}h \$\{' } |
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*|<!--)' } |
    ForEach-Object { "$($_.Filename):$($_.LineNumber): $($_.Line.Trim())" })
if ($clockWords.Count -gt 0) {
    Fail-Guard "a kid face spells time left itself:`n$($clockWords -join "`n")`nSay it with KidWords.timeLeft(seconds, kind) - the amount and the clock it is on - so the pill, the picker, the player and the browser cannot drift apart again."
}

# 52. A channel's own words reach a child with every way out already gone.
#     A YouTube channel description is a paragraph followed by a list of
#     places to go: a shop, a Discord, a second channel, an e-mail address.
#     This app's promise is that what a child can reach is what a parent
#     allowed, so the links, bare domains, @handles and e-mail addresses come
#     out - and they come out at the BOUNDARY, in Source.about, not at the
#     point of drawing. That is the whole reason this is a guard: stripping
#     at the draw site is one `Text(source.description)` away from being
#     bypassed by a screen written next year, and nothing would fail. Strip
#     it where it enters and there is no raw description in the model to
#     render by accident. SafeTextTest covers what the stripper removes;
#     this covers that nothing skips it.
$aboutDeclFile = "crawl/src/main/kotlin/io/yosemitekids/app/data/YouTubeRepository.kt"
if ((Get-Content $aboutDeclFile -Raw) -notmatch 'val about: String\?') {
    Fail-Guard "Source no longer declares 'val about: String?' in $aboutDeclFile; guard 52 is blind. If the kid-facing blurb was renamed, rename it in guard 52 in check.ps1 AND check.sh."
}
$aboutRaw = @(Get-ChildItem -Recurse -Filter *.kt app/src/main, crawl/src/main |
    ForEach-Object {
        $af = $_
        Get-Content $af.FullName |
            Select-String -Pattern 'about\s*=' |
            Where-Object { $_.Line -notmatch 'SafeText' -and $_.Line.Trim() -notmatch '^(//|\*|/\*)' } |
            ForEach-Object { "$($af.Name):$($_.LineNumber): $($_.Line.Trim())" }
    })
if ($aboutRaw.Count -gt 0) {
    Fail-Guard "a Source is given a description that has not been through SafeText.forKids. A kid-facing surface must carry no tappable (or readable-aloud) route out of the app. Found: $($aboutRaw -join '; ')"
}
$aboutStripped = @(Get-ChildItem -Recurse -Filter *.kt app/src/main, crawl/src/main |
    ForEach-Object { Get-Content $_.FullName | Select-String -Pattern 'about\s*=\s*SafeText' }).Count
if ($aboutStripped -lt 2) {
    Fail-Guard "guard 52 found $aboutStripped stripped description site(s); the extractor and the source cache are both meant to be there. It is blind."
}

# 53. One key derivation in the product, at one cost.
#     Pbkdf2 in :core derives the hub's admin password, a kid's web password
#     and - since 1.12.x - the parent PIN. HubPassword's KDoc has always said
#     "there is one KDF in the product rather than a hub copy and a phone copy
#     that drift apart in cost"; there were two, and they had drifted: the PIN
#     guarding every setting in the house ran at 120,000 iterations beside the
#     shared 210,000. A second derivation is not a second implementation of a
#     harmless helper. It is a second answer to "how expensive is guessing".
$kdfFile = "core/src/main/kotlin/io/yosemitekids/app/data/PasswordRecord.kt"
if (-not (Test-Path $kdfFile)) {
    Fail-Guard "$kdfFile is gone; guard 53 is blind. The one derivation lives there."
}
if (-not ((Get-Content $kdfFile -Raw).Contains("const val ITERATIONS"))) {
    Fail-Guard "$kdfFile no longer states an iteration count; guard 53 is blind, and the cost of guessing is no longer written anywhere."
}
#     SettingsStore is the one file allowed to name the primitive besides
#     Pbkdf2 itself, and only to READ the two formats it used to write - a
#     family whose PIN predates the move must still be able to open their own
#     settings screen. Nothing may WRITE one: that is what stored() is for.
$pinStore = "app/src/main/java/io/yosemitekids/app/data/SettingsStore.kt"
$newKdf = @(Get-ChildItem -Recurse -File -Filter *.kt app/src/main, core/src/main, crawl/src/main, hub/src/main |
    Where-Object { $_.FullName -notmatch 'PasswordRecord\.kt$' -and $_.FullName -notmatch 'SettingsStore\.kt$' } |
    Select-String -CaseSensitive -Pattern 'SecretKeyFactory\.getInstance' |
    ForEach-Object { "$($_.Path):$($_.LineNumber)" })
if ($newKdf.Count -gt 0) {
    Fail-Guard "a key derivation outside Pbkdf2:`n$($newKdf -join "`n")`nCall Pbkdf2.record / Pbkdf2.verify (core/.../data/PasswordRecord.kt). Two derivations is two answers to how expensive guessing a family's password is, and the weaker one is the one an attacker uses."
}
$legacyWrites = @(Get-Content $pinStore |
    Select-String -CaseSensitive -Pattern 'putString\("pin"' |
    Where-Object { $_.Line -notmatch 'stored\(' } |
    ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
if ($legacyWrites.Count -gt 0) {
    Fail-Guard "SettingsStore writes a PIN by a path other than stored():`n$($legacyWrites -join "`n")`nThe legacy derivations in that file are read-only, for families whose PIN predates the shared one. Everything written goes through Pbkdf2."
}

# 55. Every way into the little window asks pipEligible() first, and the
#     gesture that opens it can be argued with on a laptop.
#     There are two ways in now — the ⤢ button and the swipe down the finger
#     makes on the picture — and there will be a third. That is the shape of
#     this: enterPictureInPictureMode() is a system call that cannot be taken
#     back, and fired over a blocked card, the pre-play check or a time-up
#     screen it hands a child a floating window of something the rules had
#     just said no to. Nothing throws and nothing on screen says so.
#     enterPip() is the one door, and it asks first.
$playerSrc = "app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt"
if (-not (Test-Path $playerSrc)) {
    Fail-Guard "$playerSrc is gone; guard 55 is blind. The player's one door into picture-in-picture lives there."
}
$pipCalls = @(Get-Content $playerSrc |
    Select-String -Pattern "enterPictureInPictureMode(" -SimpleMatch).Count
if ($pipCalls -ne 1) {
    Fail-Guard "$playerSrc calls enterPictureInPictureMode() on $pipCalls lines. It is called once, inside enterPip(), which asks pipEligible() first. Route the new gesture, button or key through enterPip() and read its false."
}
$pipDoor = [regex]::Match((Get-Content $playerSrc -Raw), '(?ms)^    private fun enterPip\(\).*?^    \}').Value
if ($pipDoor -notmatch 'pipEligible\(\)') {
    Fail-Guard "enterPip() in $playerSrc no longer asks pipEligible(). That check is the only thing standing between a blocked card and a floating window of the video it blocked."
}
#     And the half of the swipe that is arithmetic stays arithmetic. Touch
#     handling needs a finger; the threshold, the flick velocity and how big
#     the picture is on the way down do not, and those are the numbers that
#     get nudged. One androidx import in there and the test needs a device.
$gestureSrc = "app/src/main/java/io/yosemitekids/app/ui/PlayerGestures.kt"
if (-not (Test-Path $gestureSrc)) {
    Fail-Guard "$gestureSrc is gone; guard 55 is blind. The swipe-to-shrink policy lives there so a JVM test can state it."
}
$gestureText = Get-Content $gestureSrc -Raw
if ($gestureText -notmatch 'object PlayerDismiss') {
    Fail-Guard "$gestureSrc no longer declares 'object PlayerDismiss'. Inlining the threshold back into PlayerActivity puts it where nothing can assert on it."
}
$gestureAndroid = @(Get-Content $gestureSrc |
    Select-String -Pattern '^import (androidx|android)\.').Count
if ($gestureAndroid -ne 0) {
    Fail-Guard "$gestureSrc imports Android on $gestureAndroid line(s). It is reached from a plain JVM unit test; a Compose or framework type in there turns the one testable half of the gesture into another thing only a device can check."
}
$dismissTest = "app/src/test/java/io/yosemitekids/app/PlayerDismissTest.kt"
if (-not (Test-Path $dismissTest) -or
    (Get-Content $dismissTest -Raw) -notmatch 'PlayerDismiss') {
    Fail-Guard "PlayerDismissTest is gone or no longer exercises PlayerDismiss. The gesture's numbers are only pinned while something reads them."
}

# 56. One implementation of the range arithmetic, and the browser's header
#     stops at the hub.
#     googlevideo serves a range=<start>-<end> QUERY parameter at link speed
#     and throttles an RFC-7233 Range: HEADER on the same URL to roughly
#     playback speed. The television learned that the expensive way - the
#     measurements are in ChunkedStreamDataSource - and the hub's media proxy
#     now makes the same translation on behalf of a browser, which can only
#     ever emit the header and cannot be taught otherwise. Two copies of that
#     arithmetic would not throw. They would drift, and the symptom is a video
#     that stalls on one face and not the other, with nothing anywhere to say
#     which of the two is wrong.
#     (a) StreamChunker is declared once, in :crawl, where both callers reach it.
$chunkerSrc = "crawl/src/main/kotlin/io/yosemitekids/app/data/StreamChunker.kt"
if (-not (Test-Path $chunkerSrc)) {
    Fail-Guard "$chunkerSrc is gone; guard 56 is blind. The shared range arithmetic lives there so :app and :hub run one copy of it."
}
$chunkerMain = @("app/src/main", "core/src/main", "crawl/src/main", "hub/src/main")
$chunkerDecls = @(Get-ChildItem -Recurse -Filter *.kt $chunkerMain |
    ForEach-Object {
        # One entry per DECLARATION, not per file: a second copy pasted into
        # the same file is the drift too.
        $rel = $_.FullName.Replace((Get-Location).Path + "\", "").Replace("\", "/")
        $n = ([regex]::Matches((Get-Content $_.FullName -Raw), 'object StreamChunker')).Count
        for ($i = 0; $i -lt $n; $i++) { $rel }
    } | Sort-Object)
if ($chunkerDecls.Count -ne 1 -or $chunkerDecls[0] -ne $chunkerSrc) {
    Fail-Guard "guard 56 wanted exactly one 'object StreamChunker', in $chunkerSrc, and found: $(if ($chunkerDecls.Count) { $chunkerDecls -join ', ' } else { 'none' }). The television and the hub translate a position into a URL the same way or they do not; move it back and let both import it."
}
#     (b) Nothing else builds a range= query by hand.
$chunkerCopy = @(Get-ChildItem -Recurse -Filter *.kt $chunkerMain |
    ForEach-Object {
        $cf = $_
        $rel = $cf.FullName.Replace((Get-Location).Path + "\", "").Replace("\", "/")
        if ($rel -eq $chunkerSrc) { return }
        Get-Content $cf.FullName |
            Select-String -Pattern '["?&]range=' |
            ForEach-Object { "${rel}:$($_.LineNumber): $($_.Line.Trim())" }
    })
if ($chunkerCopy.Count -gt 0) {
    Fail-Guard "a range= query is built outside ${chunkerSrc}: $($chunkerCopy -join '; ') — call StreamChunker.chunkUrl(). The rn numbering and the inclusive end are part of the form googlevideo serves fast, and a second spelling of them is the drift this guard exists for."
}
#     (c) The hub never forwards a Range HEADER upstream. Header in, query
#         out: sending both asks one question in two languages, and the
#         language that answers is the slow one. (:app's DownloadService does
#         set one, deliberately and against a different concern, which is why
#         this clause is scoped to the hub.)
$chunkerFwd = @(Get-ChildItem -Recurse -Filter *.kt "hub/src/main" |
    ForEach-Object {
        $cf = $_
        Get-Content $cf.FullName |
            Select-String -Pattern '(addHeader|header)\("Range"' |
            ForEach-Object { "$($cf.Name):$($_.LineNumber): $($_.Line.Trim())" }
    })
if ($chunkerFwd.Count -gt 0) {
    Fail-Guard "the hub sets a Range request header: $($chunkerFwd -join '; ') — that is the throttled form. Translate the browser's header into StreamChunker.chunkUrl() and send the query instead."
}
#     (d) The arithmetic keeps its tests, beside the code and not beside the
#         module it used to live in.
if (-not (Test-Path "crawl/src/test/kotlin/io/yosemitekids/app/StreamChunkerTest.kt")) {
    Fail-Guard "crawl/src/test/.../StreamChunkerTest.kt is gone. The range maths moved to :crawl and its coverage moves with it - :app's test task no longer runs it."
}

# 57. The kid app lives under /kid on the hub's one origin, and nothing else answers there.
#     The web player used to be a second listener on a second port. On one
#     origin the wall is built from credentials (guard 59); this guard holds
#     the other half - the kid's routes are exactly the ones somebody has
#     thought about, all under one prefix, and the console registers none.
$hubSrv = "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt"
$kidSrv = "hub/src/main/kotlin/io/yosemitekids/hub/HubKidServer.kt"
if (-not (Test-Path $kidSrv)) {
    Fail-Guard "$kidSrv is gone; guard 57 is blind. The kid's routes live there, registered on the hub's one listener under /kid."
}
$kidText = Get-Content $kidSrv -Raw
$hubText = Get-Content $hubSrv -Raw
#     (a) HubKidServer registers EXACTLY these paths, every one under /kid.
$kidRoutes = @(Get-Content $kidSrv |
    Select-String -Pattern 'createContext\((KID_PATH|"(/[a-z0-9/.-]*)")' -AllMatches |
    ForEach-Object { $_.Matches } |
    ForEach-Object { if ($_.Groups[1].Value -eq "KID_PATH") { "/kid" } else { $_.Groups[2].Value } } |
    Sort-Object -Unique)
$expected = "/kid /kid/channel /kid/channels /kid/claim /kid/dash /kid/dash.js /kid/home /kid/icon /kid/kids /kid/list /kid/manifest.webmanifest /kid/media /kid/playlist /kid/playlists /kid/progress /kid/report /kid/search /kid/surprise /kid/thumb /kid/whoami /kid/you"
if (($kidRoutes -join " ") -ne $expected) {
    Fail-Guard "HubKidServer registers [$($kidRoutes -join ' ')] and guard 57 expects [$expected]. Adding one is a decision: it must fail closed to the sign-in screen (guard 60), get a row in docs/LAN-API.md's kid section, and be named here."
}
foreach ($r in $kidRoutes) {
    if ($r -ne "/kid" -and -not $r.StartsWith("/kid/")) {
        Fail-Guard "HubKidServer registers $r, which is not under /kid. Every kid route lives under the one prefix the kid cookie is scoped to."
    }
}
#     (b) The console registers no kid path.
$consoleKid = @(Get-Content $hubSrv | Select-String -Pattern 'createContext("/kid' -SimpleMatch | ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
if ($consoleKid.Count -gt 0) {
    Fail-Guard "a /kid path is registered from HubServer: $($consoleKid -join '; ') - every kid route is registered by HubKidServer.register, under /kid, behind watching(ex). The console registers none."
}
#     (c) Every kid route has a row in its own section of docs/LAN-API.md.
$kidDoc = @()
$inKidDoc = $false
foreach ($line in Get-Content docs/LAN-API.md) {
    if ($line -match "^## The kid.s routes") { $inKidDoc = $true }
    if ($inKidDoc -and $line.StartsWith("| ")) { $kidDoc += $line }
}
if ($kidDoc.Count -eq 0) {
    Fail-Guard "docs/LAN-API.md has no kid routes heading with a route table under it; guard 57 is blind."
}
foreach ($r in $kidRoutes) {
    if (-not (@($kidDoc | Select-String -Pattern ("(GET|POST) " + [regex]::Escape($r) + "[^a-z-]")).Count)) {
        Fail-Guard "HubKidServer serves $r and docs/LAN-API.md's kid section has no row for it. That table is the only place the kid app's wire is written down."
    }
}
#     (d) One port, and one variable for it. The second port is gone.
$portFiles = @("hub/Dockerfile", "hub/docker-compose.yml", "docs/HUB.md", "docs/SETUP.md") + @(Get-ChildItem -Recurse -File hub/src/main/kotlin | ForEach-Object { $_.FullName })
$secondPort = @(foreach ($pf in $portFiles) {
    Get-Content $pf | Select-String -Pattern "YOSEMITE_KIDS_KID_PORT|8766" | ForEach-Object { "${pf}:$($_.LineNumber)" }
})
if ($secondPort.Count -gt 0) {
    Fail-Guard "something still names the retired kid port: $($secondPort -join '; ') - the kid app is /kid on the one port. Publish 8765 and nothing else."
}
$compose = Get-Content "hub/docker-compose.yml" -Raw
if (-not $compose.Contains('YOSEMITE_KIDS_PORT:-8765}:${YOSEMITE_KIDS_PORT:-8765}')) {
    Fail-Guard "hub/docker-compose.yml does not publish the port through YOSEMITE_KIDS_PORT on both sides of the ports line. The two halves read one variable or they drift."
}
#     (e) One code alphabet.
$alphabet = @(Get-ChildItem -Recurse -File hub/src/main |
    Where-Object { (Get-Content $_.FullName -Raw).Contains("ABCDEFGHJKMNPQRSTUVWXYZ23456789") } |
    ForEach-Object { $_.FullName.Replace((Get-Location).Path + "\", "").Replace("\", "/") } | Sort-Object)
if ($alphabet.Count -ne 1 -or $alphabet[0] -ne "hub/src/main/kotlin/io/yosemitekids/hub/CodeBook.kt") {
    Fail-Guard "the code alphabet is declared in [$(if ($alphabet.Count) { $alphabet -join ', ' } else { 'nothing' })]; it belongs once, in CodeBook.ALPHABET, where the one code minter reads it."
}

# 58. Neither origin ever tells a browser it may read the other.
#     The second listener is only half the defence. The other half is that a
#     cross-origin request which is NOT refused still cannot be read: with no
#     CORS header the browser withholds the body from the calling page. One
#     Access-Control-Allow-Origin added in good faith - to make some future
#     fetch "work" - takes that down without failing a single test, and the
#     symptom is nothing at all until somebody looks.
#     Comment lines are skipped, so the KDoc in HubKidServer may go on saying
#     which header it is that must never appear.
$cors = @(Get-ChildItem -Recurse -File hub/src/main |
    ForEach-Object {
        $cf = $_
        $rel = $cf.FullName.Replace((Get-Location).Path + "\", "").Replace("\", "/")
        Get-Content $cf.FullName |
            Select-String -Pattern "Access-Control-" -SimpleMatch |
            Where-Object { $_.Line.Trim() -notmatch '^(//|\*|/\*|<!--)' } |
            ForEach-Object { "${rel}:$($_.LineNumber): $($_.Line.Trim())" }
    })
if ($cors.Count -gt 0) {
    Fail-Guard "the hub sets a CORS header: $($cors -join '; ') — the kid origin and the admin origin exist precisely so they cannot read each other. If something needs data across them, move the data, not the wall."
}

# 59. No credential is ambient across the wall, and a child's wrong password cannot lock their parent out.
#     The parents' session is a HEADER the console attaches, never a cookie;
#     the kid's cookie is scoped to /kid/ and the console never reads it; and
#     the kid's throttle is its own object, never HubSessions.
#     Matched on the CLAIM bucket specifically. A second RateWindow in this file
#     — the poster meter — would satisfy a bare "RateWindow(" and leave this clause
#     answering a question nobody asked. The per-kid password lock is :core's
#     GuessLock (guard 83), matched on the kidLock instance for the same reason.
if (-not $kidText.Contains("RateWindow(MAX_CLAIMS_PER_WINDOW")) {
    Fail-Guard "$kidSrv has no RateWindow of its own. /kid/claim is unauthenticated and must be throttled - in ITS OWN bucket, never on HubSessions' counter, which is what a parent signs in against."
}
if (-not $kidText.Contains("val kidLock = GuessLock(")) {
    Fail-Guard "$kidSrv has no per-kid GuessLock (val kidLock = GuessLock). A password is guessable in a way a one-shot code is not; the per-kid lock is what bounds that, and it must never be HubSessions."
}
$kidSessions = @(Get-Content $kidSrv |
    Select-String -Pattern "HubSessions" -SimpleMatch |
    Where-Object { $_.Line.Trim() -notmatch '^(//|\*|/\*)' } |
    ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
if ($kidSessions.Count -gt 0) {
    Fail-Guard "$kidSrv names HubSessions: $($kidSessions -join '; ') - that object is the admin lockout and the admin session. A kid route that can reach it is a kid route that can lock a parent out, or worse, one a parent's credential satisfies."
}
if (-not ($hubText -match 'const val SESSION_HEADER = "[A-Za-z-]+"')) {
    Fail-Guard "guard 59 cannot read SESSION_HEADER in $hubSrv; it is blind. The parents' session travels in that header and in nothing else."
}
$hubCookies = @(Get-Content $hubSrv |
    Select-String -Pattern 'Set-Cookie|getFirst\("Cookie"\)' |
    Where-Object { $_.Line.Trim() -notmatch '^(//|\*|/\*)' } |
    ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
if ($hubCookies.Count -gt 0) {
    Fail-Guard "$hubSrv sets or reads a cookie: $($hubCookies -join '; ') - the kid app shares this origin. A cookie the console sets is one the browser attaches to a request a child's page makes; the parents' session is the X-Session header and nothing ambient."
}
$kidCookie = [regex]::Match($kidText, 'const val CLAIM_COOKIE = "([a-z_]+)"').Groups[1].Value
if (-not $kidCookie) {
    Fail-Guard "guard 59 cannot read CLAIM_COOKIE in $kidSrv; it is blind."
}
if (-not $kidText.Contains('Path=$KID_PATH/; Max-Age=')) {
    Fail-Guard "the kid cookie in $kidSrv is not scoped to Path=KID_PATH/. Without the path scope the browser attaches it to /api and the page at /, and a kid credential arrives where nothing should see one - the wall coming down from the other side."
}
if ($hubText.Contains("`"$kidCookie`"")) {
    Fail-Guard "$hubSrv reads `"$kidCookie`", the kid's claim cookie. A kid credential must never satisfy an admin route."
}

# 60. A kid route fails closed, and the child it plays as comes from the
#     credential.
#     Two halves of one rule. Forgetting the gate in a new handler compiles,
#     passes every other check here, and is invisible from outside unless
#     someone thinks to call the route with no cookie - which is guard 29's
#     lesson, one origin along. And reading the kid from the QUERY, as this
#     route did while it was a placeholder on the admin origin, lets a child
#     name their older sibling and watch on their bedtime, their budget and
#     their block list.
foreach ($fn in @("whoami", "media", "home", "channel", "search", "progress", "thumb", "report", "list", "you", "playlists", "playlist", "dash")) {
    $kidFn = [regex]::Match($kidText, "(?ms)^    private fun $fn\(ex: HttpExchange\).*?^    \}").Value
    if (-not $kidFn) {
        Fail-Guard "guard 60 cannot find $fn(ex: HttpExchange) in $kidSrv; it is blind."
    }
    if ($kidFn -notmatch "watching\(ex\)") {
        Fail-Guard "$fn() in $kidSrv does not call watching(ex). Every kid route that says anything about the family resolves the kid cookie first and fails closed to the sign-in screen."
    }
}
$kidQuery = @(Get-ChildItem -Recurse -Filter *.kt hub/src/main |
    ForEach-Object {
        $cf = $_
        $rel = $cf.FullName.Replace((Get-Location).Path + "\", "").Replace("\", "/")
        Get-Content $cf.FullName |
            Select-String -Pattern 'kidIn\(|[?&]kid=' |
            ForEach-Object { "${rel}:$($_.LineNumber): $($_.Line.Trim())" }
    })
if ($kidQuery.Count -gt 0) {
    Fail-Guard "the kid is parsed out of a request: $($kidQuery -join '; ') — whose rules apply is a property of the credential, bound when the parent minted the claim code (HubBrowsers). A parameter naming the kid is a sibling's budget one URL edit away."
}
#     And every reply this listener makes carries the same three headers every
#     hub reply does. Guard 41 counts them in HubServer; this is the same
#     count for the origin a child's browser actually talks to.
$kidSends = @(Get-Content $kidSrv | Select-String -Pattern "ex.sendResponseHeaders(" -SimpleMatch).Count
$kidHeaded = @(Get-Content $kidSrv | Select-String -Pattern "securityHeaders(ex)" -SimpleMatch).Count
if ($kidSends -lt 1) {
    Fail-Guard "guard 60 found no ex.sendResponseHeaders( in $kidSrv; it is blind."
}
if ($kidSends -ne $kidHeaded) {
    Fail-Guard "$kidSrv writes $kidSends responses and only $kidHeaded of them call securityHeaders(ex). Every reply on the kid origin carries X-Content-Type-Options, X-Frame-Options and Referrer-Policy - route the new one through respond(), or call securityHeaders(ex) before sending its headers."
}


# 61. The kid page draws; it does not decide.
#     Everything a child sees is chosen by shared code - homeSections() and
#     resolvePins() in :core, KidHome and SearchRank in :crawl, catalogueFor()
#     in HubPolicy - and shipped to the page as an answer. A rule implemented
#     in the page instead would be a rule with two implementations, and the
#     one a child's browser runs is the one nobody can inspect: it does not
#     throw, it does not log, and the symptom is a tablet showing a video the
#     television hides.
$kidPage = "hub/src/main/resources/web/kid.html"
if (-not (Test-Path $kidPage)) {
    Fail-Guard "$kidPage is gone; guard 61 is blind. The kid page is the one thing on that origin a child looks at."
}
$kidPageText = Get-Content $kidPage -Raw
#     (a) No filter, no sort, no cap. These are the JavaScript spellings of a
#         rule. A page that trims a shelf to what fits is a page that has
#         started deciding what a child may see.
$pageRules = @(Get-Content $kidPage | Select-String -Pattern '\.(filter|sort|slice|splice|reverse)\(')
if ($pageRules.Count -gt 0) {
    Fail-Guard "the kid page filters, sorts or caps something:
$($pageRules -join "`n")
Those belong in :core or :crawl, where the phone and the television read the same answer. The page renders what the hub hands it."
}
#     (b) No colour of its own. The two brand looks are generated from :core
#         (guard 48) and the kid's own tinted ground arrives per-request from
#         kidTinted(); a literal here would be the second palette this project
#         has already had once, and it would agree with the first until
#         somebody changed a colour.
$pageColours = @(Get-Content $kidPage | Select-String -Pattern '#[0-9a-fA-F]{3}\b|#[0-9a-fA-F]{6}\b|#[0-9a-fA-F]{8}\b|rgba?\(|hsla?\(')
if ($pageColours.Count -gt 0) {
    Fail-Guard "the kid page names a colour:
$($pageColours -join "`n")
Every hue is a --yk-* custom property, from /kid-tokens.css or from /home's theme. Add the role to DesignTokens.kt if the page needs one it has not got."
}
#     (c) Every shelf the shared catalogue knows, the page can draw. A shelf
#         added to HOME_SHELVES that this file has no branch for would simply
#         not appear in a browser - no error, no test failure, and nobody
#         looking at a tablet would know a row was missing.
$kidHomeSrc = "hub/src/main/kotlin/io/yosemitekids/hub/HubKidHome.kt"
if (-not (Test-Path $kidHomeSrc)) {
    Fail-Guard "$kidHomeSrc is gone; guard 61 is blind."
}
$kidHomeText = Get-Content $kidHomeSrc -Raw
$shelfDecls = @([regex]::Matches(
    (Get-Content "core/src/main/kotlin/io/yosemitekids/app/ui/HomeSections.kt" -Raw),
    'const val ([A-Z_]+) = "([a-z-]+)"'))
if ($shelfDecls.Count -lt 1) {
    Fail-Guard "guard 61 found no shelf ids in HomeSections.kt; it is blind."
}
foreach ($decl in $shelfDecls) {
    $name = $decl.Groups[1].Value
    $shelf = $decl.Groups[2].Value
    #         The page is JavaScript and has no constant to import, so it is
    #         held to the literal. The hub is Kotlin and must use the constant:
    #         a bare "keep-watching" in Kotlin would satisfy a literal check and
    #         still be the second spelling of an id whose whole KDoc is about
    #         not having one.
    if ($kidPageText -notmatch [regex]::Escape("`"$shelf`"")) {
        Fail-Guard "HomeShelf names the shelf `"$shelf`" and the kid page has no branch for it, so a browser draws every shelf but that one - silently. Add it to renderHome(), or take it out of the shared catalogue."
    }
    if ((Get-Content "core/src/main/kotlin/io/yosemitekids/app/ui/HomeSections.kt" -Raw) -notmatch [regex]::Escape("HomeShelf.$name")) {
        Fail-Guard "HomeShelf.$name (`"$shelf`") is a shelf homeShelfTitle in HomeSections.kt never names, so every face would draw it untitled. Give it a title there."
    }
}
#     (d) The page beats at the hub's cadence. How often a playing page says
#         "still watching" is HubKidServer.BEAT_SECONDS, which /kid/home sends
#         as beatMs. The page used to carry its own 20000 while BEAT_SECONDS
#         was read by nothing: two copies of one number, and the one the
#         meter's arithmetic assumes was the one nobody saw.
$beatTimers = @(Get-Content $kidPage | Select-String -CaseSensitive -Pattern 'setInterval\(.*beat\(')
if ($beatTimers.Count -eq 0) {
    Fail-Guard "guard 61(d) finds no beat timer in $kidPage; it is blind."
}
$ownCadence = @($beatTimers | Where-Object { -not $_.Line.Contains("beatMs()") } | ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
if ($ownCadence.Count -gt 0) {
    Fail-Guard "the kid page beats at a cadence of its own:
$($ownCadence -join "`n")
How often a playing page says still watching is HubKidServer.BEAT_SECONDS, sent on /kid/home as beatMs. Time the beat with beatMs()."
}
if (-not $kidPageText.Contains("state.home.beatMs")) {
    Fail-Guard "the kid page's beatMs() no longer reads beatMs from /kid/home, so its beat is a number of its own again."
}
if ($kidHomeText -cnotmatch '"beatMs", *HubKidServer\.BEAT_SECONDS') {
    Fail-Guard "HubKidHome no longer sends beatMs from HubKidServer.BEAT_SECONDS on /kid/home; the page's beat has nothing to read."
}


# 62. Every kid-facing surface is declared, and the browser's gaps are named.
#     The web player shipped with four of the app's fourteen screens and
#     NOTHING complained - not a test, not a guard, not a review. There was no
#     list of what a kid-facing product is made of, so "the browser has no
#     History screen" was indistinguishable from "the browser is finished".
#     This is SettingsSurface's mechanism one product surface along: a manifest
#     in :core that both faces read, checked from both ends, with what is still
#     missing NAMED on every run rather than counted.
$kidManifest = "core/src/main/kotlin/io/yosemitekids/app/ui/KidSurface.kt"
$kidHomeState = "app/src/main/java/io/yosemitekids/app/ui/HomeState.kt"
if (-not (Test-Path $kidManifest)) {
    Fail-Guard "$kidManifest is gone; guard 62 is blind. It is the only list of what a kid-facing product is made of, and without it a face can silently lack a screen."
}
$kidManifestText = Get-Content $kidManifest -Raw
$screenBlock = [regex]::Match((Get-Content $kidHomeState -Raw), '(?ms)^sealed interface Screen.*?^\}').Value
$screenNames = @([regex]::Matches($screenBlock, '(?:data object|data class) ([A-Za-z]+)') | ForEach-Object { $_.Groups[1].Value })
if ($screenNames.Count -lt 1) {
    Fail-Guard "guard 62 found no Screen subtypes in $kidHomeState; it is blind."
}
#     (a) EVERY Screen IS CLAIMED, EXACTLY ONCE - by a surface or by an
#         exemption with a reason. This is the clause that makes adding a
#         fifteenth screen the moment the "does the browser get this?" decision
#         gets made, instead of six months later when somebody asks.
foreach ($s in $screenNames) {
    $claimed = ([regex]::Matches($kidManifestText, [regex]::Escape("screen = `"$s`""))).Count
    $exempt = ([regex]::Matches($kidManifestText, '(?m)^        "' + [regex]::Escape($s) + '" to')).Count
    if (($claimed + $exempt) -ne 1) {
        Fail-Guard "Screen.$s is claimed by $claimed surfaces and exempted $exempt times in $kidManifest; it must be exactly one. Declare it as a KidSurfaceDef, or put it in NOT_A_SURFACE with the reason there is no browser equivalent."
    }
}
#     (b) A SURFACE THAT SAYS IT IS DRAWN IS DRAWN - outside a comment. See
#         check.sh: a comment naming an id is a note, not a view, so block and
#         HTML comments and whole-line // comments are taken out first.
$kidPagePath = "hub/src/main/resources/web/kid.html"
$kidPageBody = Get-Content $kidPagePath -Raw
$kidPageCode = [regex]::Replace($kidPageBody, '(?s)/\*.*?\*/|<!--.*?-->', '')
$kidPageCode = [regex]::Replace($kidPageCode, '(?m)^[ \t]*//.*$', '')
if (-not $kidPageCode.Trim()) { Fail-Guard "guard 62 read nothing out of $kidPagePath once its comments were taken out; it is blind." }
$surfaceBlocks = @([regex]::Matches($kidManifestText, '(?s)KidSurfaceDef\((.*?)\n        \)'))
foreach ($blk in $surfaceBlocks) {
    $body = $blk.Groups[1].Value
    $idMatch = [regex]::Match($body, 'id = "([a-z-]+)"')
    if (-not $idMatch.Success) { continue }
    $id = $idMatch.Groups[1].Value
    if ($body -match 'webReady = true') {
        if ($kidPageCode -notmatch [regex]::Escape("`"$id`"")) {
            Fail-Guard "KidSurface says `"$id`" is drawn in a browser and $kidPagePath never mentions it outside a comment. Either the page lost a view or the manifest is claiming one it does not have - the second is worse, because the gate then reports no work left."
        }
    }
}
#     (c) A NON-BOTH OR NOT-YET-READY SURFACE HAS A REASON. Verbatim guard
#         26(d)'s rule: a decision with no recorded reason is re-litigated every
#         round by someone who cannot tell it from an omission.
$missingWhy = @()
foreach ($blk in $surfaceBlocks) {
    $body = $blk.Groups[1].Value
    $needs = ($body -match 'webReady = false') -or ($body -match 'face = KidFace\.APP') -or ($body -match 'face = KidFace\.WEB')
    if ($needs -and ($body -notmatch 'why = ')) {
        $idMatch = [regex]::Match($body, 'id = "([a-z-]+)"')
        if ($idMatch.Success) { $missingWhy += $idMatch.Groups[1].Value }
    }
}
if ($missingWhy.Count -gt 0) {
    Fail-Guard "these kid surfaces are not on both faces, or not yet in the browser, and say nothing about why: $($missingWhy -join ' ')
A reason is what stops the next session re-deciding it, and what tells the owner whether it is work or a policy."
}
#     (d) A DRAWN SURFACE'S RULES ARE SHARED. Every name in a `rules` list is
#         a function or constant the surface's contents are decided by, and for
#         a surface the BROWSER draws it must live in :core or :crawl - the hub
#         cannot call anything in :app. A surface not yet in a browser is
#         allowed to name a rule still stranded there, and (f) reports those.
$sharedRuleText = (@(Get-ChildItem -Recurse -File -Filter *.kt core/src/main, crawl/src/main) |
    ForEach-Object { Get-Content $_.FullName -Raw }) -join "`n"
foreach ($blk in $surfaceBlocks) {
    $body = $blk.Groups[1].Value
    if ($body -notmatch 'webReady = true') { continue }
    $idMatch = [regex]::Match($body, 'id = "([a-z-]+)"')
    if (-not $idMatch.Success) { continue }
    $id = $idMatch.Groups[1].Value
    $rulesMatch = [regex]::Match($body, 'rules = listOf\(([^)]*)\)')
    if (-not $rulesMatch.Success) { continue }
    foreach ($m in [regex]::Matches($rulesMatch.Groups[1].Value, '"([A-Za-z][A-Za-z0-9_.]*)"')) {
        $fn = $m.Groups[1].Value
        $leaf = $fn.Split('.')[-1]
        # The generic arm matters - `fun <S : PinnableSource> resolvePins(` puts
        # a type parameter between the keyword and the name - and so does
        # `object`: a rule may name a whole module of them (RecentSearches).
        # Found by its declaration line, so a KDoc or a commented-out line
        # that spells "fun forKids" declares nothing; [ \t] rather than \s so
        # a match cannot run across a line break.
        if ($sharedRuleText -notmatch "(?m)^[ \t]*([A-Za-z@]+[ \t]+)*(fun|val|var|object|class|interface)[ \t]+(<[^>\r\n]+>[ \t]+)?([A-Za-z0-9_]+\.)?$([regex]::Escape($leaf))\b") {
            Fail-Guard "KidSurface says `"$id`" is drawn in a browser and decided by $fn, and no fun/val called $leaf exists in :core or :crawl. The hub cannot call anything in :app, so either that rule has not moved yet - in which case the surface is not webReady - or the name is wrong and the manifest is describing a rule nobody runs."
        }
    }
}
#     (e) THE PHONE READS IT TOO. The manifest's own KDoc says a shelf cannot
#         be described differently on two faces, and HubKidHome builds the You
#         tab from YOU_SHELVES - but :app had no reference to KidSurface at
#         all, and spelled the same four shelves, their glyphs and their order
#         out by hand. A file nobody reads holds nothing: a shelf renamed in
#         :core would have kept its old name on the phone, and only there.
#         It asks for that read by name, on a code line. Any file that so much
#         as mentioned KidSurface used to satisfy it - a comment included -
#         and since 10.6 the You tab's schedule card reads the manifest for its
#         heading too, so the You tab could have gone back to spelling its own
#         shelves with this clause still green.
$appReadsManifest = @(Get-ChildItem -Recurse -File -Filter *.kt app/src/main |
    Select-String -CaseSensitive -SimpleMatch -Pattern 'KidSurface.YOU_SHELVES' |
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' })
if ($appReadsManifest.Count -eq 0) {
    Fail-Guard "nothing in app/src/main reads KidSurface.YOU_SHELVES. The manifest says which faces draw a surface and what it is called; a face that does not read it is a face free to disagree with it, silently. HubKidHome builds the You tab from KidSurface.YOU_SHELVES - :app does the same."
}

#     (f) Named, not counted. A number tells you there is work; a list tells you
#         WHICH child-facing thing is missing on the iPad this week.
$todo = @()
foreach ($blk in $surfaceBlocks) {
    $body = $blk.Groups[1].Value
    if (($body -match 'webReady = false') -and ($body -notmatch 'face = KidFace\.APP') -and ($body -notmatch 'face = KidFace\.WEB')) {
        $idMatch = [regex]::Match($body, 'id = "([a-z-]+)"')
        if ($idMatch.Success) { $todo += $idMatch.Groups[1].Value }
    }
}
if ($todo.Count -gt 0) {
    Write-Host "   kid surfaces still to reach the browser: $(($todo | Sort-Object) -join ' ')"
}

#     (g) THE TELEVISION IS A FACE TOO, AND A SURFACE IT SKIPS SAYS WHY.
$tvMissingWhy = @()
$tvSkips = @()
foreach ($blk in $surfaceBlocks) {
    $body = $blk.Groups[1].Value
    if ($body -match 'onTv = false') {
        $idMatch = [regex]::Match($body, 'id = "([a-z-]+)"')
        if ($idMatch.Success) {
            $tvSkips += $idMatch.Groups[1].Value
            if ($body -notmatch 'tvWhy = ') { $tvMissingWhy += $idMatch.Groups[1].Value }
        }
    }
}
if ($tvMissingWhy.Count -gt 0) {
    Fail-Guard "these kid surfaces are not drawn on the television and say nothing about why: $($tvMissingWhy -join ' ') - the television is a face of its own. A gap with no reason beside it cannot be told from an oversight."
}
if ($tvSkips.Count -gt 0) {
    Write-Host "   kid surfaces the television skips (each with a reason): $(($tvSkips | Sort-Object) -join ' ')"
}

# 63. The two faces draw a card from ONE set of numbers.
#     The palette and the type scale have been shared since KidTokensCss was
#     written and the browser STILL did not look like the app: every geometry
#     number was an :app literal with no token behind it and an independent
#     literal in kid.html. They had already diverged in six places on the day
#     the web player shipped - the card corner, the poster corner, the badge,
#     the rail gap, the grid gap, and most visibly the progress track, which
#     was 40% white in the app and 80% BLACK in the browser. None of it failed
#     anything, because both faces were using legal tokens for colour and no
#     token at all for shape.
$tokensFile = "core/src/main/kotlin/io/yosemitekids/app/ui/DesignTokens.kt"
$tilesFile = "app/src/main/java/io/yosemitekids/app/ui/Tiles.kt"
$tokensText = Get-Content $tokensFile -Raw
if ($tokensText -notmatch 'object KidGeometry') {
    Fail-Guard "KidGeometry is gone from $tokensFile; guard 63 is blind and the two faces are free to draw different cards again."
}
#     (a) The generator ships it. A table :core holds and the stylesheet does
#         not carry is a table only one face can read.
$genFile = "core/src/main/kotlin/io/yosemitekids/app/ui/KidTokensCss.kt"
$genText = Get-Content $genFile -Raw
if ($genText -notmatch [regex]::Escape('KidGeometry.roles()')) {
    Fail-Guard "$genFile does not emit KidGeometry.roles(), so the browser cannot read the geometry and will go back to inventing it."
}
if ($genText -notmatch 'watched-track') {
    Fail-Guard "$genFile no longer emits the watched-track colour. Without it the page reaches for artwork-scrim, and the same progress bar is pale on a television and dark on a tablet."
}
if ($genText -notmatch 'FEED_ONE_UP_BELOW') {
    Fail-Guard "$genFile no longer writes the feed's breakpoint from KidGeometry.FEED_ONE_UP_BELOW, so the browser's home feed has no rule for one card a row on a phone."
}
#     (b) NO BARE LENGTH in the card code on either face. The card, its poster,
#         the badge, the rail, the grid and the progress bar are the objects
#         both faces draw, so their numbers come from KidGeometry or they will
#         drift again - silently, and legally. The chrome around the card is
#         held the same way since 10.11: the header bar, the mark, the time
#         pill, the header circles, the kid's face, the channel tiles and the
#         who's-watching row, each drawn on the phone from KidGeometry too.
#         A one-pixel hairline (` 1px solid`) is a line, not a shape.
$webLengths = @()
$inCardRule = $false
$lineNo = 0
foreach ($line in (Get-Content $kidPagePath)) {
    $lineNo++
    # A new top-level rule closes the previous one, and not only a lone brace: a
    # one-liner like `.hero { ... }` never produces a `  }` of its own, so a
    # range keyed on that alone stays open and reports the rest of the
    # stylesheet as card code.
    if (($line -match '^  [.#@a-zA-Z]') -and ($line -match '\{')) {
        $inCardRule = ($line -match '^  \.(card|badge|rail|grid|progress|hero|chan|bar|mark|pill|icon-btn|face|who-grid|who-tile|who-face)[ .,:{]')
    }
    if ($line -match '^  \}') { $inCardRule = $false }
    if ($inCardRule -and ($line -match '[0-9]+px') -and ($line -notmatch 'var\(--yk-') -and ($line -notmatch '999px') -and ($line -notmatch ' 1px solid')) {
        $webLengths += "${kidPagePath}:${lineNo}: $line"
    }
}
if ($webLengths.Count -gt 0) {
    Fail-Guard "the kid page writes a bare length in card geometry:
$($webLengths -join "`n")
Those numbers are KidGeometry in :core, emitted into kid-tokens.css. A literal here is the second copy, and the app has the first."
}
#     (d) NO BREAKPOINT of the page's own. Where the layout changes is a
#         KidGeometry number too (FEED_ONE_UP_BELOW is the phone's own
#         PhoneHomeGrid), and a media query cannot read a custom property, so
#         the generator writes the rule into kid-tokens.css. A 700px block here
#         had already overridden KidGeometry with literals of its own.
$webBreaks = @(Select-String -Path $kidPagePath -Pattern '@media[^{]*[0-9]+px' | ForEach-Object { "${kidPagePath}:$($_.LineNumber): $($_.Line)" })
if ($webBreaks.Count -gt 0) {
    Fail-Guard "the kid page sets a breakpoint of its own:
$($webBreaks -join "`n")
Breakpoints are KidGeometry numbers, written into kid-tokens.css by KidTokensCss (see --yk-feed-columns)."
}
$videoCard = [regex]::Match((Get-Content $tilesFile -Raw), '(?ms)^internal fun VideoCard\(.*?^\}').Value
$appLengths = @([regex]::Matches($videoCard, 'RoundedCornerShape\([0-9]'))
if ($appLengths.Count -gt 0) {
    Fail-Guard "VideoCard writes a bare corner radius. It belongs in KidGeometry, where the browser can read it too."
}
#     (c) One threshold for "finished". It was written in EIGHT places - :app
#         twice as a property and four times as a literal, the hub's history
#         store, and the browser's own JavaScript. Eight copies do not throw
#         when one moves; they make a television and a tablet disagree about
#         whether a child has seen something, which reads as the app losing
#         their place.
$finishedCopies = @(Get-ChildItem -Recurse -File -Include *.kt, *.html -Path app/src/main, hub/src/main, crawl/src/main, core/src/main |
    Select-String -Pattern '0\.98' |
    # Comment lines are skipped, so the KDoc that explains what the eight copies
    # cost may go on saying the number out loud - guard 58 does the same for the
    # CORS header it forbids.
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*|<!--)' } |
    Where-Object { $_.Line -notmatch 'const val FINISHED_FRACTION = 0\.98f' })
if ($finishedCopies.Count -gt 0) {
    Fail-Guard "the finished threshold is spelled outside KidHome.FINISHED_FRACTION:
$(($finishedCopies | ForEach-Object { "$($_.Path):$($_.LineNumber)" }) -join "`n")
One number decides Keep watching, the feed, the dim, the resume and a channel's watched screen. Read the constant."
}


#     (e) EVERY ROLE THE STYLESHEET CARRIES IS DRAWN, or says why not. A role
#         in kidTokenRoles() or KidGeometry.roles() is drawn when kid.html
#         reads it (`var(--yk-<role>` then `,` or `)`) or when KidTokensCss
#         consumes its constant itself (`KidGeometry.<NAME>`). The rest are
#         keys of DesignTokens' APP_ONLY_ROLES, each with its reason. The
#         WATCHED tag sat unread for a year this way: the page drew its own
#         white badge while the app drew the watched colour beside the line.
#         An exemption the page has started to draw fails too, and so does one
#         naming a role the stylesheet does not carry: an excuse outlives the
#         thing it excused unless something reads it.
if ($tokensText -cnotmatch 'val APP_ONLY_ROLES') {
    Fail-Guard "APP_ONLY_ROLES is gone from $tokensFile; guard 63(e) cannot tell a role only the app draws from one the page forgot."
}
$rolePairs = @()
$appOnly = @()
$inColour = $false; $inGeo = $false; $inRoles = $false; $inAppOnly = $false
foreach ($line in ($tokensText -split "`n")) {
    if ($line -cmatch '^fun kidTokenRoles\(') { $inColour = $true }
    if ($inColour -and ($line -cmatch '^\)')) { $inColour = $false }
    if ($inColour -and ($line -cmatch '^    "([a-z-]+)" to')) { $rolePairs += ,@($Matches[1], '-') }
    if ($line -cmatch '^object KidGeometry') { $inGeo = $true }
    if ($inGeo -and ($line -cmatch 'fun roles\(\)')) { $inRoles = $true }
    if ($inRoles -and ($line -cmatch '^    \)')) { $inRoles = $false; $inGeo = $false }
    if ($inRoles -and ($line -cmatch '"([a-z-]+)" to ([A-Z_]+)')) { $rolePairs += ,@($Matches[1], $Matches[2]) }
    if ($line -cmatch 'val APP_ONLY_ROLES') { $inAppOnly = $true; continue }
    if ($inAppOnly -and ($line -cmatch '^\)')) { $inAppOnly = $false }
    if ($inAppOnly -and ($line -cmatch '^    "([a-z-]+)" to')) { $appOnly += $Matches[1] }
}
if (@($rolePairs | Where-Object { $_[1] -ne '-' }).Count -le 10) {
    Fail-Guard "guard 63(e) read no roles from kidTokenRoles() and KidGeometry.roles() in $tokensFile; it is blind."
}
$kidPageRaw = Get-Content $kidPagePath -Raw
$roleFindings = @()
foreach ($pair in $rolePairs) {
    $role = $pair[0]; $const = $pair[1]
    $drawn = ($kidPageRaw -cmatch ('var\(--yk-' + [regex]::Escape($role) + '[,)]'))
    if (($const -ne '-') -and ($genText -cmatch ('KidGeometry\.' + $const + '\b'))) { $drawn = $true }
    $exempt = ($appOnly -ccontains $role)
    if ((-not $drawn) -and (-not $exempt)) {
        $roleFindings += "   --yk-${role}: the page never draws it, and APP_ONLY_ROLES does not say why"
    } elseif ($drawn -and $exempt) {
        $roleFindings += "   --yk-${role}: the page draws it now, so its APP_ONLY_ROLES entry is stale"
    }
}
$roleNames = @($rolePairs | ForEach-Object { $_[0] })
foreach ($r in $appOnly) {
    if ($roleNames -cnotcontains $r) { $roleFindings += "   ${r}: an APP_ONLY_ROLES key the stylesheet does not carry" }
}
if ($roleFindings.Count -gt 0) {
    Fail-Guard "a stylesheet role and the page disagree:
$($roleFindings -join "`n")
Draw it in kid.html, or record in DesignTokens.APP_ONLY_ROLES why only the app draws it."
}
#     (f) ONE FINISHED DIM. A finished card sits back by
#         KidGeometry.WATCHED_DIM_PERCENT through cardDim, and nowhere by a
#         number of its own: two tiles once dimmed by a literal 0.48f each,
#         right only until the shared number moved.
$finishedDims = @(Get-ChildItem -Recurse -File -Include *.kt -Path app/src/main |
    Select-String -CaseSensitive -Pattern 'finished[^)]*\) *0[.][0-9]+f' |
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' })
if ($finishedDims.Count -gt 0) {
    Fail-Guard "a finished card is dimmed by a number of its own:
$(($finishedDims | ForEach-Object { "$($_.Path):$($_.LineNumber): $($_.Line)" }) -join "`n")
Read cardDim (KidGeometry.WATCHED_DIM_PERCENT), the one the browser's --yk-watched-dim is written from."
}

# 64. The page does not move under the child's thumb.
#     Reported twice by the family, and fixed twice in different places, which
#     is the signal to stop relying on whoever edits next remembering why.
#
#     Two ways a kid's channel page used to jump. A sort chip set scrollTo = 0,
#     so the chips moved out from under the finger that had just tapped them -
#     survivable when the header was a line of text, most of a screen once the
#     page grew a block, a rail and a pill. And the playlist rows arrive a
#     second AFTER the page paints, so both the ViewModel's scrollTo and the
#     grid's own header snap yanked a child who had started scrolling back to
#     the top, with no chip pressed and nothing to blame.
$viewModel = "app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt"
$videoGrid = "app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt"
if (-not (Test-Path $viewModel) -or -not (Test-Path $videoGrid)) {
    Fail-Guard "MainViewModel.kt or VideoGrid.kt is gone; guard 64 is blind."
}
$vmText = Get-Content $viewModel -Raw
$gridText = Get-Content $videoGrid -Raw
#     (a) THE CHIPS DO NOT SCROLL. setChannelFilter, setSearchOrder and
#         setChannelSort change an order, never a position. The comments saying
#         so have been there since the first fix and enforced nothing.
foreach ($fn in @("setChannelFilter", "setSearchOrder", "setHomeFilter")) {
    $m = [regex]::Match($vmText, "(?ms)fun $fn\(.*?^    \}")
    if (-not $m.Success) { continue }
    if ($m.Value -match 'scrollTo = 0') {
        Fail-Guard "$fn sets scrollTo = 0. A sort applies to the list BELOW the chips, so the chips must not move out from under the finger that just tapped them - that is the bug the family reported, twice."
    }
}
#     (b) A LATE ROW DOES NOT YANK A SCROLLED CHILD. The grid must hold the
#         drag flag and both jump paths must consult it. Keyed on
#         DragInteraction and not on the scroll position, because a
#         programmatic scrollToItem moves the position and emits no drag - a
#         position-watcher would set the flag on the very snap it suppresses.
if ($gridText -notmatch 'DragInteraction\.Start') {
    Fail-Guard "VideoGrid no longer watches DragInteraction.Start, so it cannot tell the child scrolling from its own snap. Without that a playlist row arriving late throws a reading child back to the header."
}
if ($gridText -notmatch 'childScrolled') {
    Fail-Guard "VideoGrid lost childScrolled. Both jump paths - UiState.scrollTo and the header snap - have to consult it or the page moves under the kid again."
}
$snap = [regex]::Match($gridText, "(?ms)LaunchedEffect\(hasHeader\).*?^    \}")
if ($snap.Success -and ($snap.Value -notmatch 'childScrolled')) {
    Fail-Guard "the header snap in VideoGrid does not check childScrolled. It is the SECOND path to the same jump: fixing only the ViewModel's scrollTo leaves this one behind."
}

# 65. A guard is not finished until something proves it can fail.
#     Each guard was negative-tested once, by hand, by its author, and then
#     never again - and three had gone blind before anyone looked. The canary
#     (scripts/guard-canary.sh) breaks the tree on purpose and asserts the
#     gate notices; this clause makes a case there mandatory for every guard
#     (from 56 until roadmap 10.16 gave guards 1-55 their cases).
$canaryScript = "scripts/guard-canary.sh"
if (-not (Test-Path $canaryScript)) {
    Fail-Guard "scripts/guard-canary.sh is gone. It is the only thing that proves a guard can still fail; put it back before adding to the gate."
}
$canaryText = Get-Content $canaryScript
$declared = (Get-Content "scripts/check.sh" | Where-Object { $_ -match '^# (\d+)\.' } | ForEach-Object { [int]$Matches[1] }) | Sort-Object -Unique
foreach ($n in $declared) {
    if (-not ($canaryText | Where-Object { $_ -match "^canary(_new)? $n " })) {
        Fail-Guard "guard $n has no case in scripts/guard-canary.sh. A guard nobody has watched fail is indistinguishable from one that cannot fail; add a mutation there that makes it fire (every guard has one)."
    }
}
# 66. Finished plans live in docs/archive, and docs/ holds only what is live.
#     A plan that has shipped is a record and moves to docs/archive/; a plan
#     that has not shipped is a section of docs/ROADMAP.md, never a file.
$stalePlans = @(Get-ChildItem -Path "docs" -Filter "PLAN-*.md" -File -ErrorAction SilentlyContinue | ForEach-Object { "docs/$($_.Name)" })
if ($stalePlans.Count -gt 0) {
    Fail-Guard "$($stalePlans -join ' ') sits in docs/ beside the live documents. A plan that shipped moves to docs/archive/; one that has not is a section of docs/ROADMAP.md, the only forward-looking document."
}
# 67. The guard index is generated, and it is current.
#     docs/GUARDS.md is written by scripts/guard-index.sh from check.sh's
#     headings. The bash gate diffs the whole file; this mirror holds the
#     rows to the headings and the canary column to the canary script, which
#     is what can go stale without a regeneration.
$guardIndex = "docs/GUARDS.md"
if (-not (Test-Path $guardIndex)) {
    Fail-Guard "docs/GUARDS.md is missing. Generate it: bash scripts/guard-index.sh > docs/GUARDS.md"
}
$indexRows = @{}
foreach ($line in Get-Content $guardIndex) {
    if ($line -match '^\| (\d+) \| .* \| (yes|-) \|$') { $indexRows[[int]$Matches[1]] = $Matches[2] }
}
$indexNums = ($indexRows.Keys | Sort-Object) -join ","
$declaredNums = ($declared) -join ","
if ($indexNums -ne $declaredNums) {
    Fail-Guard "docs/GUARDS.md is behind the guards. Regenerate it: bash scripts/guard-index.sh > docs/GUARDS.md"
}
foreach ($n in $declared) {
    $has = if ($canaryText | Where-Object { $_ -match "^canary(_new)? $n " }) { "yes" } else { "-" }
    if ($indexRows[$n] -ne $has) {
        Fail-Guard "docs/GUARDS.md is behind the guards. Regenerate it: bash scripts/guard-index.sh > docs/GUARDS.md"
    }
}

# 68. What goes wrong on a device reaches the hub, and nothing goes wrong silently.
#     Every warning and error the app logs goes through Diag, which keeps a
#     ring the next hub contact drains into POST /report. A raw Log.w or
#     Log.e is a failure the hub never hears about.
$diagSrc = "app/src/main/java/io/yosemitekids/app/data/Diag.kt"
if (-not (Test-Path $diagSrc)) {
    Fail-Guard "$diagSrc is gone; guard 68 is blind. The device's diagnostic ring lives there."
}
$rawLogs = @(Get-ChildItem -Recurse -Filter *.kt app/src/main/java |
    Where-Object { $_.Name -ne "Diag.kt" } |
    ForEach-Object {
        $lf = $_
        $rel = $lf.FullName.Replace((Get-Location).Path + "\", "").Replace("\", "/")
        Get-Content $lf.FullName | Select-String -Pattern '(android\.util\.)?\bLog\.(w|e)\(' |
            ForEach-Object { "${rel}:$($_.LineNumber)" }
    })
if ($rawLogs.Count -gt 0) {
    Fail-Guard "the app logs a warning or an error past the diagnostic ring: $($rawLogs -join '; ') - use Diag.w / Diag.e (app/.../data/Diag.kt). A raw Log.w is a failure the hub is never told about."
}
if (-not (Get-Content "app/src/main/java/io/yosemitekids/app/YosemiteKidsApp.kt" -Raw).Contains("Diag.install(this)")) {
    Fail-Guard "YosemiteKidsApp no longer calls Diag.install(this). Without it the ring has no file and the crash handler is never in front of the default one."
}
if (-not (Get-Content "app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt" -Raw).Contains("Diag.pendingReport(")) {
    Fail-Guard "ConfigSync no longer drains the diagnostic ring (Diag.pendingReport). The sweep is the one path that already talks to the hub; a ring nobody drains is a log nobody reads."
}
if (-not (Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt" -Raw).Contains('createContext("/report")')) {
    Fail-Guard "HubServer no longer answers POST /report. A device draining its ring at a hub without it gets a page in reply and keeps the ring forever."
}
if (-not (Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubReports.kt" -Raw).Contains('println("report ')) {
    Fail-Guard "HubReports no longer prints each report to stdout. The container log is the half of this that survives a restart, and the half a parent without the console can reach."
}

#     AND THE RING IS READ ON THE DEVICE ITSELF. It drains to a hub, and the
#     documented default is a family without one - so for those families
#     everything above wrote to a file nobody could open. Diag.entries() had
#     no caller anywhere in :app: the ring existed, filled, capped itself and
#     was never shown to the person it was recorded for.
$ringRead = @(Get-ChildItem -Recurse -File -Filter *.kt app/src/main/java/io/yosemitekids/app/ui |
    Where-Object { (Get-Content $_.FullName -Raw) -match 'Diag\.entries\(\)' })
if ($ringRead.Count -eq 0) {
    Fail-Guard "nothing in app/.../ui reads Diag.entries(). The ring drains to a hub, and a family without one - which is the default - then has no way to see what went wrong short of adb logcat. The Devices page shows the last few."
}

# 69. Every setting says which kid faces obey it, and the browser obeys what it says.
#     The mirror of check.sh's guard 69, clause for clause: every control
#     declares honouredBy (KID_FACES, a listOf the FACE_ constants, or
#     PARENT_ONLY); a PARENT_ONLY one says why and is not read on the hub's
#     kid path; a gap says why; one the browser obeys is read on the kid path
#     directly or through each honouredVia rule, called there and declared in
#     :core or :crawl - as Object.fn( when the rule is an object's or a
#     companion's, by its name after a dot only for an instance method.
#     Comment lines are dropped first on both sides, and the gate prints the
#     browser's gaps beside the first string of each reason.
$settingsManifest = "core/src/main/kotlin/io/yosemitekids/app/data/SettingsSurface.kt"
$kidPathFiles = @(
    "hub/src/main/kotlin/io/yosemitekids/hub/HubKidHome.kt",
    "hub/src/main/kotlin/io/yosemitekids/hub/HubKidServer.kt",
    "hub/src/main/kotlin/io/yosemitekids/hub/HubPolicy.kt",
    "hub/src/main/kotlin/io/yosemitekids/hub/HubDash.kt",
    "hub/src/main/kotlin/io/yosemitekids/hub/HubWatchMeter.kt"
)
foreach ($f in @($settingsManifest) + $kidPathFiles) {
    if (-not (Test-Path $f)) { Fail-Guard "guard 69 reads $f and it is gone; it is blind to what the browser obeys." }
}
$commentLine = '^\s*(//|\*|/\*)'
$kidPathCode = (@($kidPathFiles | ForEach-Object { Get-Content $_ }) | Where-Object { $_ -notmatch $commentLine }) -join "`n"
# Ordinal sets, as bash's case patterns are: a PowerShell @{} ignores case,
# and a declared count would answer its .Count.
function New-NameSet { , (New-Object 'System.Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)) }
$kidReads = New-NameSet; foreach ($m in [regex]::Matches($kidPathCode, '\.[A-Za-z_][A-Za-z0-9_]*')) { [void]$kidReads.Add($m.Value) }
$kidCalls = New-NameSet; foreach ($m in [regex]::Matches($kidPathCode, '[A-Za-z_][A-Za-z0-9_]*\(')) { [void]$kidCalls.Add($m.Value) }
# Every receiver.fn( on the kid path, whole ("KidFilter.of("), and its tail
# alone (".of(") for an instance method's call.
$kidQCalls = New-NameSet; $kidMCalls = New-NameSet
foreach ($m in [regex]::Matches($kidPathCode, '[A-Za-z0-9_]+\.[A-Za-z_][A-Za-z0-9_]*\(')) {
    [void]$kidQCalls.Add($m.Value)
    [void]$kidMCalls.Add($m.Value.Substring($m.Value.IndexOf('.')))
}
$sharedFiles = @(Get-ChildItem -Recurse -File -Filter *.kt core/src/main, crawl/src/main)
$sharedText = ($sharedFiles | ForEach-Object { Get-Content $_.FullName -Raw }) -join "`n"
$sharedDecls = New-NameSet
foreach ($m in [regex]::Matches($sharedText, '(?m)^[ \t]*([A-Za-z@]+[ \t]+)*(fun|val|var|object|class|interface)[ \t]+(<[^>\r\n]+>[ \t]+)?([A-Za-z0-9_]+\.)?([A-Za-z0-9_]+)')) { [void]$sharedDecls.Add($m.Groups[5].Value) }
# Which names are called through their object: every object, and every class
# that owns a companion object - the class declared one level out from the
# companion, by indentation, as check.sh's awk reads it.
$staticOwners = New-NameSet
foreach ($file in $sharedFiles) {
    $owner = @{}
    foreach ($line in [System.IO.File]::ReadAllLines($file.FullName)) {
        $ind = [regex]::Match($line, '^[ \t]*').Length
        $o = [regex]::Match($line, '^[ \t]*([A-Za-z@]+[ \t]+)*object[ \t]+([A-Z][A-Za-z0-9_]*)')
        if ($o.Success) { [void]$staticOwners.Add($o.Groups[2].Value) }
        $c = [regex]::Match($line, '^[ \t]*([A-Za-z@]+[ \t]+)*(class|interface)[ \t]+([A-Z][A-Za-z0-9_]*)')
        if ($c.Success) { $owner[$ind] = $c.Groups[3].Value }
        if (($line -match '^[ \t]*companion[ \t]+object') -and $owner.ContainsKey($ind - 4)) { [void]$staticOwners.Add($owner[$ind - 4]) }
    }
}
if ($kidCalls.Count -lt 10 -or $kidQCalls.Count -lt 10 -or $sharedDecls.Count -lt 10 -or $staticOwners.Count -lt 3) {
    Fail-Guard "guard 69 gathered nothing from the hub's kid path or from :core and :crawl; it is blind."
}
$manifestCode = (@(Get-Content $settingsManifest) | Where-Object { $_ -notmatch $commentLine }) -join " "
$from = $manifestCode.IndexOf("val sections: List<SettingsSection> = listOf(")
$to = $manifestCode.IndexOf("val NOT_A_CONTROL")
if ($from -lt 0 -or $to -lt $from) { Fail-Guard "guard 69 cannot find the sections list in $settingsManifest; it is blind." }
$records = @(($manifestCode.Substring($from, $to - $from) -split 'SettingsControl\(') | Select-Object -Skip 1 | ForEach-Object { ($_ -split 'SettingsSection\(')[0] })
if ($records.Count -eq 0) { Fail-Guard "guard 69 read no controls out of $settingsManifest; it is blind." }
$notOnWeb = @()
foreach ($rec in $records) {
    $id = [regex]::Match($rec, '"([^"]*)"').Groups[1].Value
    #     The whole value, up to the next , or ) - not its leading name alone,
    #     or `KID_FACES - FACE_WEB` read as KID_FACES (every face, no gap) and
    #     never reached the refusal below.
    $by = [regex]::Match($rec, 'honouredBy = ([A-Za-z_]+(\([^)]*\))?)([^,)]*)')
    if (-not $by.Success) {
        Fail-Guard "the control `"$id`" declares no honouredBy. Every control says which kid faces obey it - KID_FACES, a listOf the FACE_ constants - or that none does (PARENT_ONLY). An opt-in declaration is how two switches the browser ignored went unseen."
    }
    $spelled = ($by.Groups[1].Value + $by.Groups[3].Value).TrimEnd()
    $web = $false; $gap = $true; $parent = $false
    if ($spelled -eq 'KID_FACES') { $web = $true; $gap = $false }
    elseif ($spelled -eq 'PARENT_ONLY') { $parent = $true }
    elseif ($spelled -match '^listOf\(.*FACE_.*\)$') {
        $web = $spelled.Contains('FACE_WEB')
        if ($web -and $spelled.Contains('FACE_PHONE') -and $spelled.Contains('FACE_TV')) { $gap = $false }
    }
    else {
        Fail-Guard "the control `"$id`" spells honouredBy as $spelled. Write KID_FACES, a listOf the FACE_ constants, or PARENT_ONLY: an empty list reads as an oversight, and the spelling is the decision."
    }
    $whyMatch = [regex]::Match($rec, 'honourWhy = "([^"]*)"')
    $why = if ($whyMatch.Success) { $whyMatch.Groups[1].Value.TrimEnd(' ') } else { "" }
    $writes = [regex]::Match($rec, 'writes = "([A-Za-z.]+)"').Groups[1].Value
    $leaf = if ($writes) { $writes.Split('.')[-1] } else { "" }
    $hubReads = $leaf -and ($kidReads.Contains(".$leaf") -or $kidCalls.Contains("${leaf}For("))
    if ($parent) {
        if (-not $why) { Fail-Guard "the control `"$id`" is PARENT_ONLY with no honourWhy. Say what it changes instead of a child's screen; a parent-only control with no reason cannot be told from a kid-facing one nobody classified." }
        if ($hubReads) { Fail-Guard "the control `"$id`" is declared PARENT_ONLY, and the hub's kid path reads .$leaf - a child's browser obeys it. Declare the kid faces that obey it." }
        continue
    }
    if ($gap -and -not $why) {
        Fail-Guard "the control `"$id`" is obeyed by some kid faces and not others ($spelled), and says nothing about why. A gap with no reason beside it cannot be told from an oversight; put the reason in honourWhy."
    }
    if ($web) {
        $via = [regex]::Match($rec, 'honouredVia = listOf\(([^)]*)\)')
        if ($via.Success) {
            $vias = @($via.Groups[1].Value -split '[",\s]+' | Where-Object { $_ })
            if ($vias.Count -eq 0) { Fail-Guard "the control `"$id`" names an empty honouredVia." }
            foreach ($fn in $vias) {
                $vobj = $fn.Split('.')[0]
                $vleaf = $fn.Split('.')[-1]
                if ($staticOwners.Contains($vobj)) { $call = "$vobj.$vleaf("; $called = $kidQCalls.Contains($call) }
                else { $call = ".$vleaf("; $called = $kidMCalls.Contains($call) }
                if (-not $called) { Fail-Guard "the control `"$id`" says the browser obeys it through $fn, and nothing on the hub's kid path calls $call. Call the shared rule there, or take web out of honouredBy and say why." }
                if (-not $sharedDecls.Contains($vobj)) { Fail-Guard "the control `"$id`" says the browser obeys it through $fn, and no class or object called $vobj is declared in :core or :crawl. The rule the browser obeys is the one the phone runs, in a module both can reach." }
                if (-not $sharedDecls.Contains($vleaf)) { Fail-Guard "the control `"$id`" says the browser obeys it through $fn, and no fun/val called $vleaf is declared in :core or :crawl. The rule the browser obeys is the one the phone runs, in a module both can reach." }
            }
        } else {
            if (-not $leaf) { Fail-Guard "the control `"$id`" says the browser obeys it, writes no config field and names no honouredVia, so nothing can show the browser obeying it. Name the shared rule the hub calls for it in honouredVia." }
            if (-not $hubReads) { Fail-Guard "the control `"$id`" says the browser obeys `"$writes`", and nothing on the hub's kid path (HubKidHome, HubKidServer, HubPolicy, HubDash, HubWatchMeter) reads .$leaf. Read it there - through the phone's own function, named in honouredVia, never a second rule - or take web out of honouredBy and say why in honourWhy." }
        }
    } else {
        $notOnWeb += "     ${id}: $why"
    }
}
if ($notOnWeb.Count -gt 0) {
    Write-Host "   kid-facing settings the browser does not honour, and why:"
    $notOnWeb | ForEach-Object { Write-Host $_ }
}

# 70. One place arranges a home screen's rows, and every face draws the one list.
#     The pinned hero's rule (guard 42), one field along: HomeRows.withOrder
#     in :core mints every rank on both faces, and both faces read the list
#     through Whitelist.homeRowsFor.
$rowsSrc = "core/src/main/kotlin/io/yosemitekids/app/data/HomeRows.kt"
if (-not (Test-Path $rowsSrc)) {
    Fail-Guard "$rowsSrc is gone; guard 70 is blind. The home's rows live there, in :core, for every face."
}
$rowNew = @(Get-ChildItem -Recurse -Filter *.kt app/src/main, hub/src/main |
    ForEach-Object {
        $rf = $_
        $rel = $rf.FullName.Replace((Get-Location).Path + "\", "").Replace("\", "/")
        Get-Content $rf.FullName | Select-String -Pattern '[^A-Za-z]HomeRow\(' | ForEach-Object { "${rel}:$($_.LineNumber)" }
    })
if ($rowNew.Count -gt 0) {
    Fail-Guard "a home row is built outside :core: $($rowNew -join '; ') - the rank spacing, the catalogue check and the reset-to-nothing live in HomeRows.withOrder, and a row minted anywhere else has none of them."
}
if (-not (Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt" -Raw).Contains("HomeRows.withOrder")) {
    Fail-Guard "HubWeb no longer runs an incoming home patch through HomeRows.withOrder, so whatever ranks a browser sent are what the family gets. See HubWeb.normalisedRows."
}
if (-not (Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt" -Raw).Contains("homeRows = normalisedRows(current, next)")) {
    Fail-Guard "HubWeb's home patch no longer stores normalisedRows(current, next): the rows land as the browser sent them, ranks and all, instead of being re-minted through HomeRows.withOrder. Having the function in the file is not the same as calling it on the patch."
}
if (-not (Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubKidHome.kt" -Raw).Contains("homeRowsFor(")) {
    Fail-Guard "HubKidHome no longer reads the parent's arrangement (Whitelist.homeRowsFor). The browser would draw the default while the television draws what the parent saved."
}
if (-not (Get-Content "app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt" -Raw).Contains("homeRowsFor(")) {
    Fail-Guard "MainViewModel no longer reads the parent's arrangement (Whitelist.homeRowsFor). The phone and the television would draw the default while the browser draws what the parent saved."
}
if (-not (Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubKidHome.kt" -Raw).Contains("homeShelfTitle")) {
    Fail-Guard "HubKidHome titles a shelf with words of its own. homeShelfTitle in :core is the one spelling; a second is a shelf called two things on two faces."
}
#     (d) A parent-added row resolves through one fail-closed join on both
#         faces: MainViewModel.customRows and HubKidHome.customRowsJson each
#         call HomeRows.rowSource inside their own bodies.
$vmRows = [regex]::Match((Get-Content "app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt" -Raw), '(?s)private fun customRows\(.*?\r?\n    \}\r?\n').Value
if (-not $vmRows) { Fail-Guard "MainViewModel.customRows is gone; guard 70(d) is blind." }
if (-not $vmRows.Contains("HomeRows.rowSource(")) {
    Fail-Guard "MainViewModel's customRows no longer resolves a parent's row through HomeRows.rowSource, so a row can draw - and fetch - a source this kid cannot see."
}
$hubRows = [regex]::Match((Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubKidHome.kt" -Raw), '(?s)private fun customRowsJson\(.*?\r?\n    \}\r?\n').Value
if (-not $hubRows) { Fail-Guard "HubKidHome.customRowsJson is gone; guard 70(d) is blind." }
if (-not $hubRows.Contains("HomeRows.rowSource(")) {
    Fail-Guard "HubKidHome's customRowsJson no longer resolves a parent's row through HomeRows.rowSource, so the browser and the television can disagree about what a row may show."
}

# 71. The channel page's rails hold their slot.
#     Reported by the family as "something is missing": New for you appeared
#     only with three or more new videos and the playlist strip only once it
#     had loaded, so a channel with two new videos looked half-built and the
#     strip pushed the grid down a second after the page painted. The rule
#     (roadmap 8C.2): a rail's placeholder occupies the slot AND the keys the
#     real row will take, so nothing below moves when it lands.
$rails = "app/src/main/java/io/yosemitekids/app/ui/PlaylistShelves.kt"
$railpage = "app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt"
if (-not (Test-Path $rails) -or -not (Test-Path $railpage)) {
    Fail-Guard "PlaylistShelves.kt or YosemiteScreen.kt is gone; guard 71 is blind."
}
$railsText = Get-Content $rails -Raw
#     (a) The pending strip uses the real strip's key. Heading and row are one
#         item since a television settles a shelf whole (guard 103), so one key
#         carries both.
foreach ($k in @("pl:row")) {
    $n = ([regex]::Matches($railsText, [regex]::Escape("key = `"$k`""))).Count
    if ($n -ne 2) {
        Fail-Guard "guard 71 wanted key `"$k`" twice in $rails (the real playlist strip and its pending placeholder) and found $n. A placeholder in different keys pushes the grid down when the real row lands."
    }
}
#     (b) New for you never returns early on an empty list: the slot is drawn.
$nfy = [regex]::Match($railsText, '(?s)fun LazyGridScope\.newForYouRow\(.*?\r?\n\}\r?\n').Value
if (-not $nfy) { Fail-Guard "newForYouRow is gone from $rails; guard 71 is blind." }
if ($nfy.Contains("isEmpty()) return")) {
    Fail-Guard "newForYouRow returns early on an empty list. The slot is always drawn - a short row, a line saying there is nothing new, or a skeleton - because a rail that comes and goes reads as breakage."
}
#     (c) The page does not gate the rail on a count, and draws the pending strip.
$pageText = Get-Content $railpage -Raw
if ($pageText -match 'if \(fresh\.size (>=|>) [0-9]') {
    Fail-Guard "YosemiteScreen gates New for you on a count of new videos again. Two new videos are a short row, not a missing rail."
}
if (-not $pageText.Contains("playlistRowPending(")) {
    Fail-Guard "YosemiteScreen no longer draws playlistRowPending while the strip loads, so the strip lands a second after the paint in a slot that was not there."
}


# 72. The crawl and the warm run at the pace the numbers say, on every box.
#     CRAWL_DELAY_MS (four seconds between fetches), PAGES_PER_RUN (sixty a
#     run) and the playlist pass's FETCHES_PER_RUN are the anti-ban
#     mitigation, and CrawlPacingTest pins their values. What a test cannot
#     see is a caller quietly passing its own: every crawl test runs with
#     delayMs = 0 to be fast, and a production caller doing the same would
#     pass the suite. So only the loops themselves and the hub class that
#     forwards its constructor value may name those parameters; Main.kt, the
#     worker and everything else take the defaults.
#     The page-1 warm is the other loop that asks YouTube for pages, and it
#     was the bigger one: every channel, back to back, after every refresh.
#     WarmPace holds its numbers (DELAY_MS, PER_RUN, FRESH_MS) and its loop,
#     CrawlPacingTest pins them, perRun joins the names nobody may pass, and
#     both warm paths - the worker's ContentWarm.run and the home's
#     MainViewModel.warmCaches - must pick through WarmPace.pick and walk
#     through WarmPace.walk. Per function, not per file: MainViewModel walks
#     three times (warmNew, the bare-tile pass, warmCaches) and only
#     warmCaches is the page-1 warm, so a file-wide check stayed green with it
#     back to a raw loop. And both calls, because walk alone is only the
#     delay: the cap and the window are pick's. Code lines only: the KDocs
#     name the loop, and a comment that names it is not a call.
#     The hub keeps its own index current: HubCrawl runs RefreshRun after the
#     index pass, out of the playlist pass's twelve, and real() hands it the
#     extractor. Lose either and a hub-mastered family's catalogue freezes at
#     the crawl's high-water mark again - no error and no failed test, since
#     every HubCrawl test builds its own. HubCrawl may also name the smaller
#     budgets it hands its passes (PAGES_WHILE_WATCHING, the playlist pass's
#     remainder): it is the one forwarder, as it was for pacingMs.
#     -CaseSensitive, as bash's grep is: retryDelayMs is not delayMs.
$warmPaths = @("app/src/main/java/io/yosemitekids/app/data/ContentWarm.kt", "app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt")
foreach ($f in @("crawl/src/main/kotlin/io/yosemitekids/app/data/IndexCrawlRun.kt", "crawl/src/main/kotlin/io/yosemitekids/app/data/PlaylistCrawlRun.kt", "crawl/src/main/kotlin/io/yosemitekids/app/data/WarmPace.kt", "crawl/src/main/kotlin/io/yosemitekids/app/data/RefreshRun.kt", "crawl/src/test/kotlin/io/yosemitekids/app/CrawlPacingTest.kt") + $warmPaths) {
    if (-not (Test-Path $f)) { Fail-Guard "$f is gone; guard 72 is blind." }
}
$paceOverrides = @(Get-ChildItem -Recurse -Filter *.kt @("hub/src/main", "app/src/main") |
    Where-Object { $_.FullName -notlike "*HubCrawl.kt" } |
    ForEach-Object {
        $pf = $_
        $rel = $pf.FullName.Replace((Get-Location).Path + "\", "").Replace("\", "/")
        Get-Content $pf.FullName | Select-String -CaseSensitive -Pattern '(pacingMs|delayMs|pagesPerRun|fetchesPerRun|perRun)\s*=' | ForEach-Object { "$rel`:$($_.LineNumber): $($_.Line.Trim())" }
    })
if ($paceOverrides.Count -gt 0) {
    Fail-Guard "a crawl caller sets its own pace: $($paceOverrides -join '; '). Only the loops in :crawl and HubCrawl (forwarding its own constructor value) may name delayMs, pagesPerRun, fetchesPerRun, perRun or pacingMs. Take the defaults - CRAWL_DELAY_MS, PAGES_PER_RUN and WarmPace's numbers are the mitigation against the family's address being walled, and CrawlPacingTest holds their values."
}
# The body runs from the signature to the first line that is a member's
# closing brace (four spaces and a brace), as check.sh's awk slices it.
foreach ($spec in @("app/src/main/java/io/yosemitekids/app/data/ContentWarm.kt|suspend fun run(", "app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt|private suspend fun warmCaches(")) {
    $f = $spec.Split('|')[0]
    $fn = $spec.Split('|')[1]
    $warmCode = @()
    $inside = $false
    foreach ($line in (Get-Content $f)) {
        if (-not $inside -and $line.Contains($fn)) { $inside = $true }
        if (-not $inside) { continue }
        if ($line.Trim() -notmatch '^(//|\*)') { $warmCode += $line }
        if ($line -ceq '    }') { break }
    }
    if ($warmCode.Count -eq 0) {
        Fail-Guard "guard 72 cannot find '$fn' in $f, so it is blind to that warm. If it was renamed, rename it in guard 72 in check.sh AND check.ps1."
    }
    if (-not ($warmCode | Where-Object { $_.Contains("WarmPace.pick(") })) {
        Fail-Guard "'$fn' in $f no longer picks through WarmPace.pick. Both warm paths choose with it - PER_RUN at most, nothing younger than FRESH_MS - or the warm is back to every channel after every refresh."
    }
    if (-not ($warmCode | Where-Object { $_.Contains("WarmPace.walk(") })) {
        Fail-Guard "'$fn' in $f warms page 1 without WarmPace.walk. Both warm paths go through the paced loop - DELAY_MS between channels - or the warm is back to back."
    }
}
#     HubCrawl.real() is the production constructor; it must not pass a pace.
$realBody = [regex]::Match((Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubCrawl.kt" -Raw), '(?s)fun real\(.*?\r?\n        \}\r?\n').Value
if ($realBody -match 'pacingMs\s*=') {
    Fail-Guard "HubCrawl.real() passes a pacingMs of its own. The production hub crawls at CRAWL_DELAY_MS, full stop; the parameter exists for tests."
}
$hubCrawlCode = (Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubCrawl.kt" | Where-Object { $_.Trim() -notmatch '^(//|\*)' }) -join "`n"
if (-not $hubCrawlCode.Contains("RefreshRun.run(")) {
    Fail-Guard "HubCrawl no longer refreshes the index: nothing calls RefreshRun.run(. A channel the crawl finished never gains another upload in the browser's catalogue without it."
}
#     real() hands RefreshRun the extractor itself, a lambda or a function
#     reference: `refreshOnce = null` compiles, matched a bare assignment,
#     and is the production hub built without the refresh. Code lines only.
$realCode = ($realBody -split "\r?\n" | Where-Object { $_ -notmatch '^\s*(//|\*)' }) -join "`n"
if ($realCode -cnotmatch 'refreshOnce\s*=\s*(\{|crawler::)') {
    Fail-Guard "HubCrawl.real() does not wire refreshOnce, so the production hub never asks for page 1 of a finished source."
}


# 73. A heart pressed on the You tab redraws the You tab, on every face.
#     The lists persist and every visit re-reads them, which hid the gap: a
#     toggle from the hold menu on one of the You tab's OWN shelves updated
#     the store and the badge but not the shelves, so a video removed from
#     Favourites stayed on the Favourites shelf until the kid left and came
#     back. Found on both faces on the same day, which is the signal.
$vmYou = "app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt"
$kidYou = "hub/src/main/resources/web/kid.html"
if (-not (Test-Path $vmYou) -or -not (Test-Path $kidYou)) {
    Fail-Guard "MainViewModel.kt or kid.html is gone; guard 73 is blind."
}
$vmText = Get-Content $vmYou -Raw
foreach ($fn in @("toggleSaved", "toggleQueue")) {
    $body = [regex]::Match($vmText, "(?s)fun $fn\(.*?\r?\n    \}\r?\n").Value
    if (-not $body) { Fail-Guard "guard 73 cannot find $fn in $vmYou; it is blind." }
    if (-not $body.Contains("reloadYou()")) {
        Fail-Guard "$fn in MainViewModel no longer reloads the You shelves. A heart pressed on a You shelf must redraw that shelf now, not when the kid next comes back to the tab."
    }
}
$listToggle = [regex]::Match((Get-Content $kidYou -Raw), '(?s)post\("/kid/list", \{ list: row\.list.*?\r?\n        \}\);\r?\n').Value
if (-not $listToggle) { Fail-Guard "guard 73 cannot find the hold menu's /kid/list toggle in $kidYou; it is blind." }
if (-not $listToggle.Contains('showTab("you")')) {
    Fail-Guard "the kid page's list toggle no longer redraws the You tab when it is the page on screen. Removing a video from Favourites on the Favourites shelf must take it off the shelf now."
}



# 74. Both pages a family touches declare the same floor under a tap target.
#     The kid page has said `min-height: 44px` since it was written, with the
#     reason beside it: a five-year-old hits the thing they meant to hit.
#     The parent console never did, and every control on it was between 25
#     and 39px tall — on the page a parent uses one-handed, standing up,
#     while a child waits for the answer. A missed tap there is a rule not
#     changed, a pause not lifted, a bonus not granted.
#
#     Held to the literal number on both sides rather than to a shared token,
#     and deliberately: KidGeometry's own KDoc says 44 is not a number the
#     two faces share, it is a number two platforms happen to agree on
#     (Android's dp guideline and iOS's 44pt), so it is a floor each page
#     declares rather than a value :core hands down. What this checks is that
#     neither page quietly stops declaring it.
foreach ($page in @("hub/src/main/resources/web/kid.html", "hub/src/main/resources/web/index.html")) {
    if ((Get-Content $page -Raw) -notmatch 'min-height: 44px') {
        Fail-Guard "$(Split-Path $page -Leaf) no longer declares a 44px floor under its tap targets. Both pages are used by a hand in a hurry — a child's on a tablet, a parent's on a phone — and 44 is the one figure Android and iOS agree on. If a control genuinely cannot be that tall, say so beside it rather than dropping the rule for the page."
    }
}


# 75. A reply from somewhere else is read with a limit on it.
#     `ResponseBody.string()` reads whatever arrives. The LAN server,
#     LanServer.kt, has bounded every read since it was written — request
#     line, header count, body, discard — with a comment saying why, because
#     it faces the whole LAN before any token is checked. The client,
#     LanClient.kt, faced the same LAN and read without a limit at fifteen
#     call sites, and the hub enrolment at two more: a peer that answers with
#     an endless body takes the phone down with it, and the phone is where a
#     parent goes to fix things.
#
#     The exemptions are the clients that talk to the internet rather than to
#     the house, and they are NAMED rather than pattern-matched away, so the
#     gate prints them on every run and the list can only shrink on purpose.
$bodyExempt = @("Captions.kt", "Directory.kt", "DirectorySubmitter.kt", "SponsorBlock.kt",
    "Updater.kt", "AiScreener.kt", "OkHttpDownloader.kt", "YouTubeRepository.kt")
$bodySeen = @()
foreach ($hit in @(Get-ChildItem -Recurse -File -Filter *.kt app/src/main, crawl/src/main, core/src/main, hub/src/main |
        Select-String -Pattern 'body\?\.string\(\)|body!!\.string\(\)')) {
    $base = Split-Path $hit.Path -Leaf
    if ($bodyExempt -contains $base) { $bodySeen += $base; continue }
    Fail-Guard "unbounded body read in ${base}: $($hit.Line.Trim())
A reply from a device on the LAN is read into memory whole by body.string(), and
what answered is whatever was on the port a QR once named. Use peekBody(cap) with
a cap the other end would not have exceeded — LanClient.REPLY_CAP is the pattern.
If this client talks to the internet rather than to the house, add it to
`$bodyExempt in both gates and say so."
}
$bodySeen = @($bodySeen | Sort-Object -Unique)
foreach ($base in $bodyExempt) {
    if ($bodySeen -notcontains $base) {
        Fail-Guard "$base no longer reads a body unbounded: take it out of guard 75's exemption list in check.sh and check.ps1. An exemption that outlives its reason is how the list stops meaning anything."
    }
}
if ($bodySeen.Count -gt 0) {
    Write-Host "   guard 75: still reading a reply unbounded (internet clients, each wants a cap): $($bodySeen -join ' ')"
}


# 76. The map names every file it is a map of.
#     docs/ARCHITECTURE.md exists so a session can answer "which file do I
#     open for this?" without reading the tree. It is hand-maintained, and it
#     had fallen thirty-four files behind: a parent-settings page split into
#     nine files that the tree still called `Settings*.kt`, the whole config
#     reconcile, hub enrolment, the shared-budget sync, the kid-facing search
#     field, the player's countdown and its drag gesture, the surface manifest
#     that FAILS THE BUILD, and `Budget.kt`, which is where a daily limit is
#     decided on both faces.
#
#     Which is worse than a gap: a map missing a road reads exactly like a map
#     of a place with no road there. Every one of those files landed in 1.9.0
#     or later, so a session with only CLAUDE.md and the map skill could find
#     the entry point for almost nothing added in three releases — and would
#     then write a second one beside it.
# Whole names, not substrings. `KidHome.kt` is inside `HubKidHome.kt` and
# `Pins.kt` is inside `SettingsPins.kt`, so both passed for free while being
# absent from the map.
$archNames = [System.Collections.Generic.HashSet[string]]::new(
    [string[]]((Get-Content docs/ARCHITECTURE.md -Raw) -split '[^A-Za-z0-9_.]+'))
$unmapped = @(Get-ChildItem -Recurse -File -Filter *.kt app/src/main, core/src/main, crawl/src/main, hub/src/main |
    Where-Object { -not $archNames.Contains($_.Name) } | ForEach-Object { $_.Name })
if ($unmapped.Count -gt 0) {
    Fail-Guard "docs/ARCHITECTURE.md does not name: $($unmapped -join ' ')
That file is how a session finds where to make a change, and a map missing a road
reads exactly like a map of a place with no road there — so the next person writes
a second copy of what is already here. Add a line to the right module's tree
saying what the file is for; grouping several on one line with slashes is fine."
}


# 77. A test that reaches real YouTube says so in its own first lines.
#     Some tests here reach live YouTube, and both gates and the PR build
#     exclude them: a bot wall must not fail a check for something the
#     change being tested did not do.
#
#     That exclusion used to be two class names spelled out in check.sh, in
#     check.ps1 and in build.yml. Three copies of one list is three chances
#     for one of them to be a rename behind — and the consequence is not a
#     failing gate but an intermittently failing one, blamed on the change in
#     front of whoever is looking.
#
#     So the marker lives in the file that needs it and all three derive from
#     it. This is the other end: the marker cannot be forgotten on a test that
#     imports the extractor, which is the tell for reaching YouTube at all.
$extractorTests = @(Get-ChildItem -Recurse -File app\src\test\java -Filter *.kt |
    Select-String -Pattern 'org\.schabi\.newpipe\.extractor' | ForEach-Object { $_.Path } | Sort-Object -Unique)
foreach ($f in $extractorTests) {
    # -cnotmatch, not -notmatch: PowerShell's comparison operators are
    # case-insensitive by default, so the phrase "live-YouTube" in a KDoc
    # satisfied this and the guard could not fire at all. The bash half is
    # grep, which is case-sensitive - and the canary defaults to GATE=sh, so
    # the half that was dead is the half the author runs before every commit.
    if ((Get-Content $f -Raw) -cnotmatch 'LIVE-YOUTUBE') {
        Fail-Guard "$(Split-Path $f -Leaf) imports the extractor and carries no LIVE-YOUTUBE marker, so both gates and the PR build will run it against real YouTube. A bot wall would then fail a check for something the change being tested did not do. Put the marker in its first lines, beside ExtractorSmokeTest's."
    }
}
$liveMarked = @(Get-ChildItem -Recurse -File app\src\test\java -Filter *.kt |
    Select-String -CaseSensitive -Pattern 'LIVE-YOUTUBE' | ForEach-Object { $_.Path } | Sort-Object -Unique)
if ($liveMarked.Count -eq 0) {
    Fail-Guard "no test carries a LIVE-YOUTUBE marker any more, so the exclusion every gate derives from it now excludes nothing. If the live tests are gone, take the derivation out too rather than leaving a mechanism that reads as working."
}


# 78. Neither page works out a day for itself.
#     Guard 50 holds the hub to :core's Budget and greps `--include=*.kt`, so
#     it never looked at the two files a family actually reads. And guard 61
#     inspects kid.html alone, so the parent console was unpoliced entirely.
#
#     Both gaps were already being used. index.html had `bonusToday()`, a
#     JavaScript re-implementation of Grants.forKid plus Budget.bonusMs,
#     bucketed by `new Date()` — the PARENT's clock, in whatever zone that
#     phone happens to be in, where every other face buckets by the family's
#     homeZone. The file contains no mention of homeZone at all.
#
#     A page may DISPLAY a number the hub sent, and may stamp a grant with the
#     parent's own day (the hub refuses one nowhere near its own). It may not
#     read the grant list, and it may not multiply a session length by a
#     session count.
foreach ($page in @("hub/src/main/resources/web/kid.html", "hub/src/main/resources/web/index.html")) {
    $base = Split-Path $page -Leaf
    $lines = @(Get-Content $page | Select-String -Pattern '(cfg\(\)|config|state)\.grants|"grants"|''grants''' |
        Where-Object { $_.Line -notmatch '^\s*[*/]' })
    if ($lines.Count -gt 0) {
        Fail-Guard "$base reads the grant list:
$($lines -join "`n")
Summing grants is Budget.bonusMs, and which grants are today's is Grants.forKid
— both in :core, both keyed on the family's homeZone, neither of which a browser
knows. Read the hub's answer instead (/api/state's ``today`` block, or the kid
page's time block), which is built by the same Budget.today the countdown is."
    }
    $mult = @(Get-Content $page | Select-String -Pattern '(weekdaySessions|weekendSessions|sessionMinutes)[^)]*\*|\*[^;]*(weekdaySessions|weekendSessions)' |
        Where-Object { $_.Line -notmatch '^\s*[*/]' })
    if ($mult.Count -gt 0) {
        Fail-Guard "$base multiplies a session length by a session count:
$($mult -join "`n")
That is Budget.dayMs, which also decides that BOTH halves are required and that
a missing one means no rule rather than a limit of zero. A page that guessed the
missing half would invent a limit a parent never set."
    }
}

# 79. Every scalar on Limits reaches every place that carries it.
#     A rule added to the data class and left out of one of them fails
#     SILENTLY, differently per place, and all four failures are in the sync
#     skill's "what breaks silently" table:
#
#       limitsToJson    the value never leaves the device at all.
#       limitsFromJson  it round-trips to null, so the parent's NEXT save
#                       erases the rule they set a minute earlier.
#       limitsCanon     the fingerprint does not move, so the offline
#                       reconcile never re-pushes and a television that slept
#                       through the push enforces the old rule forever.
#       sameRules       the stamper mints nothing, so the merge has no stamp
#                       to resolve by and a co-parent's stale copy wins the
#                       next sweep.
#
#     There was a fifth place: SessionGuard's prefs mirror, the copy of the
#     rules the player actually enforces from, hand-written key by key. The
#     daily cap walked into it with the document side perfect - wire,
#     fingerprint, stamp, hub, both consoles - while the phone went on
#     allowing sittings x length. Nothing failed. The compile was clean, every
#     test passed, and the only symptom would have been a parent reporting
#     that the limit does not work.
#
#     So the mirror stopped being a list. It is the wire's own limits object
#     (ConfigJson.limitsMirror and limitsFromMirror, over limitsToJson and
#     limitsFromJson), so a scalar that reaches the first two places reaches
#     the player with them. That is checked as structure, once, on code lines
#     only - a comment naming the call is not the call - and the per-field
#     loop covers the four places that remain.
#
#     The PROPERTY name is what is greppable in all of them - sessionMinutes
#     is written `session` on the wire, so the JSON key is no use here.
#
#     Exemptions are per place rather than per field, because the three
#     fields that have merge units of their own are each deliberately absent
#     from exactly one place, and a blanket exemption would stop checking the
#     other three for them.
$cj = "core/src/main/kotlin/io/yosemitekids/app/data/ConfigJson.kt"
$cs = "core/src/main/kotlin/io/yosemitekids/app/data/ConfigStamp.kt"
$limSrc = "core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt"
$limBlock = [regex]::Match((Get-Content $limSrc -Raw), '(?sm)^data class Limits\(.*?\n\) \{')
if (-not $limBlock.Success) {
    Fail-Guard "could not read the fields of Limits from $limSrc. The regex (data class Limits( .. ) {) no longer matches, so this guard was checking nothing at all. Fix the regex rather than deleting the guard."
}
$limFields = @([regex]::Matches($limBlock.Value, '(?m)^    val ([a-zA-Z]+)') | ForEach-Object { $_.Groups[1].Value })
if ($limFields.Count -eq 0) { Fail-Guard "no fields parsed out of Limits in $limSrc" }
function Kt-Section($path, $start, $end) {
    $m = [regex]::Match((Get-Content $path -Raw), "(?s)private fun $start" + $end)
    return $m.Value
}
# Code lines only, as check.sh's `grep -v '^[[:space:]]*//'`: a comment that
# names a call is not the call.
function Kt-CodeLines($text) { (($text -split "`n") | Where-Object { $_ -notmatch '^\s*//' }) -join "`n" }
# Each range ends where check.sh's sed range ends - a closing brace alone on
# its line, or a blank line - and tolerates a trailing CR, so the two gates
# cut the same text out of the same file.
$limToJson = Kt-Section $cj 'limitsToJson' '.*?\n        \}[ \t]*\r?(\n|$)'
$limFromJson = Kt-Section $cj 'limitsFromJson' '.*?\n        \}[ \t]*\r?(\n|$)'
$limCanon = Kt-Section $cj 'limitsCanon' '.*?\n        \}[ \t]*\r?(\n|$)'
$limSame = Kt-Section $cs 'sameRules' '.*?\n[ \t]*\r?\n'
foreach ($sec in @($limToJson, $limFromJson, $limCanon, $limSame)) {
    if (-not $sec) { Fail-Guard "guard 79 could not find one of limitsToJson / limitsFromJson / limitsCanon / sameRules. A renamed or reformatted function makes this guard pass vacuously, which is worse than it failing." }
}
$limSg = "app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt"
$limSgText = Get-Content $limSg -Raw
$cjText = Get-Content $cj -Raw
$limSave = Kt-CodeLines ([regex]::Match($limSgText, '(?s)fun saveLimits\(.*?\n    \}[ \t]*\r?(\n|$)').Value)
$limRead = Kt-CodeLines ([regex]::Match($limSgText, '(?s)    private fun limits\(\).*?\n    \}[ \t]*\r?(\n|$)').Value)
$limMirror = [regex]::Match($cjText, '(?s)        fun limitsMirror\(.*?\n[ \t]*\r?\n').Value
$limUnmirror = [regex]::Match($cjText, '(?s)        fun limitsFromMirror\(.*?\n[ \t]*\r?\n').Value
if (-not $limSave -or -not $limRead -or -not $limMirror -or -not $limUnmirror) {
    Fail-Guard "guard 79 could not find SessionGuard.saveLimits, SessionGuard.limits(), ConfigJson.limitsMirror or ConfigJson.limitsFromMirror. A rename makes this guard pass vacuously, which is worse than failing: the prefs mirror is the only copy of the rules the player actually enforces."
}
if (-not $limMirror.Contains("limitsToJson(")) {
    Fail-Guard "ConfigJson.limitsMirror no longer writes through limitsToJson. The mirror is complete only because it is the wire's own object; a second serialiser is a second list for the next rule to be left out of."
}
if (-not $limUnmirror.Contains("limitsFromJson(")) {
    Fail-Guard "ConfigJson.limitsFromMirror no longer reads through limitsFromJson. A second parser is a second list for the next rule to be left out of."
}
if (-not $limSave.Contains("ConfigJson.limitsMirror(")) {
    Fail-Guard "SessionGuard.saveLimits no longer writes the mirror through ConfigJson.limitsMirror. Every enforcement path rebuilds its rules from that mirror, so a hand-written list there is a rule a parent sets, watches sync, and watches do nothing."
}
if (-not $limRead.Contains("ConfigJson.limitsFromMirror(")) {
    Fail-Guard "SessionGuard.limits() no longer reads the mirror through ConfigJson.limitsFromMirror. A rule written and never read back is the same silence as not storing it."
}
# The pause is hashed at the Whitelist level, in one term over every kid, so
# limitsCanon does not name it. And neither the pause nor the break pass nor
# the window list is a recurring RULE: sameRules must not see them, or an
# ordinary pause would stamp lim.rules and read to every peer as a parent
# rewriting the schedule.
foreach ($name in $limFields) {
    $skipCanon = $name -eq 'pausedUntilMillis'
    $skipSame = $name -in @('pausedUntilMillis', 'breakPassUntilMillis', 'windows')
    if (-not $limToJson.Contains("l.$name")) {
        Fail-Guard "Limits.$name is not written by ConfigJson.limitsToJson. The value never leaves the device: no peer, no backup and no hub ever sees it. Write it omitted at its default, as every other scalar there is."
    }
    if (-not $limFromJson.Contains("$name = ")) {
        Fail-Guard "Limits.$name is not read back by ConfigJson.limitsFromJson. It round-trips to null, so the NEXT save a parent makes erases the rule they set a minute ago - and ConfigStore.save round-trips on every save."
    }
    if (-not $skipCanon -and -not $limCanon.Contains("l.$name")) {
        Fail-Guard "Limits.$name is not in ConfigJson.limitsCanon. The fingerprint does not move when it changes, and SyncDecision only re-pushes on a mismatch - so a television that slept through the push enforces the old rule forever. Append it at the tail, only when set (rule 6 of the sync skill)."
    }
    if (-not $skipSame -and -not $limSame.Contains("a.$name")) {
        Fail-Guard "Limits.$name is not compared by ConfigStamp.sameRules. The save mints no stamp, so the merge has nothing to resolve by: the phone of a co-parent, carrying the OLD value, wins the next sweep and silently undoes the edit."
    }
}

# 80. On a device, rules are resolved FOR that device.
#     Whitelist.limitsFor(profileId, deviceId) has to default deviceId to
#     null, because the hub serves browsers and a browser is not a paired
#     device with a token. On a phone or a television that default is always
#     wrong, and it is wrong in silence: a parent turns off the lounge
#     television, the config syncs, the fingerprint moves, the merge resolves
#     - and the television rebuilds its rules without ever asking whether it
#     is the device that was turned off. Everything reports success.
#
#     So :app does not call limitsFor. It calls Whitelist.limitsHere or
#     SessionGuard.rulesFor, which resolve PairingStore.deviceToken() - the
#     same identity deviceProfiles is keyed by and X-Device-Id carries, so
#     there is no second notion of which device this is.
#
#     A call that names a device explicitly is fine, which is what the
#     deviceToken() test below allows: limitsHere is itself one.
# UsageSync.sharedKids is the one exemption, and it is structural rather than
# a preference: it is a pure function over a config, it holds no Context to
# resolve an identity with, and the only field it reads is sharesBudget - a
# rules scalar that no pause of any kind can change. Threading a Context
# through it to reach a field a freeze cannot touch would be worse code for
# no behaviour at all. Anything added here needs that whole argument, not
# just the first clause.
$devRules = @(Get-ChildItem -Recurse -Include *.kt -Path app/src/main | ForEach-Object {
    $df = $_
    $rel = $df.FullName.Replace((Get-Location).Path + "\", "").Replace("\", "/")
    if ($rel -eq "app/src/main/java/io/yosemitekids/app/data/UsageSync.kt") { return }
    # -SimpleMatch takes the pattern LITERALLY, so an escaped paren here hunts
    # for a backslash and matches nothing: this guard was vacuous on the
    # PowerShell side from the moment it was written, and nothing but
    # GATE=both could show that - the bash half fired correctly the whole
    # time, so the canary passed and the gate passed. The -notmatch below IS
    # a regex, which is why its escapes are right and these were not.
    Get-Content $df.FullName | Select-String -Pattern "limitsFor(" -SimpleMatch |
        Where-Object { $_.Line -notmatch "deviceToken\(\)" } |
        ForEach-Object { "${rel}:$($_.LineNumber): $($_.Line.Trim())" }
})
if ($devRules.Count -gt 0) {
    Fail-Guard ":app resolves rules without saying which device it is: $($devRules -join '; ') - the deviceId argument of limitsFor defaults to null for the sake of the hub, and on a device that default means 'no screen is turned off' however many are. Use Whitelist.limitsHere(context, kid) or SessionGuard.rulesFor(config, kid)."
}

# 81. A rule that lands on a device reaches the player, on every path.
#     SessionGuard enforces from a per-kid prefs mirror, not from config.json.
#     For a season only MainViewModel.refresh() wrote it, and refresh ran only
#     where a screen was up to ask: the hub's nudge and the worker reconciled
#     with no redraw, and with no activity alive even a phone's push missed
#     it. Each merged a rule, told the child it had changed, and went on
#     enforcing the old one - from the same device, in the same minute.
#
#     So the mirror has one writer, SessionGuard.mirrorEveryKid: a fresh read
#     of the file under one lock, every kid, never from a config that did not
#     parse. It is called where every arrival meets (ConfigSync.applyArrived)
#     and by refresh, for a save made on this device, which arrives by no
#     merge. saveLimits is private, so nothing writes around it. Code lines
#     only, as in guard 79: a comment naming the call is not the call.
$cs81 = Get-Content "app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt" -Raw
$sg81 = Get-Content "app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt" -Raw
$vm81 = Get-Content "app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt" -Raw
# Ranges end as check.sh's do: a closing brace alone at the function's indent,
# a trailing CR tolerated - not at the first `    }` that merely starts a line.
$arrived = Kt-CodeLines ([regex]::Match($cs81, '(?s)    fun applyArrived\(.*?\n    \}[ \t]*\r?(\n|$)').Value)
$writer = Kt-CodeLines ([regex]::Match($sg81, '(?s)    fun mirrorEveryKid\(.*?\n    \}[ \t]*\r?(\n|$)').Value)
$refreshed = Kt-CodeLines ([regex]::Match($vm81, '(?s)    fun refresh\(userInitiated.*?\n    \}[ \t]*\r?(\n|$)').Value)
if (-not $arrived -or -not $writer -or -not $refreshed) {
    Fail-Guard "guard 81 could not find ConfigSync.applyArrived, SessionGuard.mirrorEveryKid or MainViewModel.refresh. A rename makes this guard pass vacuously - rename it here and in check.sh."
}
if (-not $arrived.Contains("mirrorEveryKid()")) {
    Fail-Guard "ConfigSync.applyArrived no longer rewrites the enforcer's mirror (SessionGuard.mirrorEveryKid). Every arrival runs applyArrived - a phone's push, the hub's nudge, the worker - and two may have no screen to refresh. Without it a rule lands on disk, the child is told it changed, and the player enforces the old one."
}
if (-not $refreshed.Contains("mirrorEveryKid()")) {
    Fail-Guard "MainViewModel.refresh no longer rewrites the enforcer's mirror (SessionGuard.mirrorEveryKid). A rule saved on this device arrives by no merge, so refresh is the only thing that tells the player."
}
# Anchored at the declaration's own indent, so a comment that spells it cannot
# stand in for it.
if ($sg81 -notmatch '(?m)^    private fun saveLimits\(') {
    Fail-Guard "SessionGuard.saveLimits is no longer private. mirrorEveryKid is the mirror's one writer: fresh read, one lock, every kid, never from a config that did not parse. A second caller writes around all four."
}
if (-not $writer.Contains("saveLimits(")) {
    Fail-Guard "SessionGuard.mirrorEveryKid no longer writes the mirror (saveLimits)."
}
if (-not $writer.Contains("degraded")) {
    Fail-Guard "SessionGuard.mirrorEveryKid no longer refuses a config that did not parse (store.degraded). An empty read written over the mirror is no rules on the box that does the stopping."
}

# 82. A log line names the things it is about.
#     Four log lines shipped with a blank where every value should have been:
#     LanClient.attempt's refusal and its unreachable line (no payload, no
#     device, no HTTP code), ChannelIndex's quarantine (no channel, no file)
#     and PlaylistCrawlRun's parked playlist (no playlist, no channel). The
#     refusal is drawn on the Devices page, so a parent read it blank. Each
#     was blank in the very commit that wrote it - not a refactor, and not
#     rename.js, which rewrites only the old product name and cannot delete
#     a dollar sign. It is what a Kotlin string template looks like after a
#     PowerShell double-quoted string or an unquoted heredoc expanded it to
#     nothing on the way into the file. The compiler is satisfied, no test
#     read the text, and a log line is read only on the day something went
#     wrong - which is the day these said nothing.
#
#     So, in every string literal inside a Diag.i/w/e, println (System.err's
#     too) or Log.* call - its continuation lines included, up to four - three
#     shapes fail: two spaces between two non-spaces; a space against the
#     quote that ends an argument; a space against the quote that opens one.
#     A space before a + is concatenation and fine. Log calls only, not every
#     literal: the faces put two spaces around a middot or after a button
#     glyph on purpose, and those are read by someone looking at them. A gap
#     a log line means is written some other way - one space, or a separator.
#     The guard holds the shape; two :crawl tests hold the values of the
#     crawl's two lines, which is the half a pattern cannot see.
#
#     Line-based, like check.sh: a literal holding a nested literal (a
#     template with a quoted default) is read in pieces, which can only make
#     the guard see less, never invent a finding. Its canary strips one value
#     from a single-line Diag.w and one from a continuation line.
$logCall = '(Diag[.][iwe]|println|Log[.][iwedv])[(]'
$logFiles = @(Get-ChildItem -Recurse -File -Filter *.kt -Path @("app/src/main", "core/src/main", "crawl/src/main", "hub/src/main/kotlin") |
    Select-String -CaseSensitive -Pattern $logCall -List | ForEach-Object { $_.Path })
if ($logFiles.Count -eq 0) {
    Fail-Guard "guard 82 found no log call in any module, so it is checking nothing. The way this codebase logs has changed; teach the guard the new call before trusting the gate."
}
$blankDiag = @(foreach ($lf in $logFiles) {
    $rel = $lf.Replace((Get-Location).Path + "\", "").Replace("\", "/")
    $logLines = @(Get-Content $lf)
    $depth = 0
    $left = 0
    for ($i = 0; $i -lt $logLines.Count; $i++) {
        $line = $logLines[$i]
        $text = $null
        if ($left -gt 0) {
            $text = $line
            $depth += ([regex]::Matches($line, '[(]')).Count - ([regex]::Matches($line, '[)]')).Count
            $left--
            if ($depth -le 0) { $left = 0 }
        } else {
            $call = [regex]::Match($line, $logCall)
            if ($call.Success) {
                $text = $line.Substring($call.Index)
                $depth = ([regex]::Matches($text, '[(]')).Count - ([regex]::Matches($text, '[)]')).Count
                if ($depth -gt 0) { $left = 4 } else { $left = 0 }
            }
        }
        if ($null -eq $text) { continue }
        # Escaped quotes out first; then every other piece between quotes is a literal.
        $pieces = ($text -replace '\\"', '') -split '"'
        for ($k = 1; $k -lt $pieces.Count - 1; $k += 2) {
            if (($pieces[$k] -match '[^ ]  +[^ ]') -or
                (($pieces[$k] -match ' $') -and ($pieces[$k + 1] -match '^ *[),]')) -or
                (($pieces[$k] -match '^ ') -and ($pieces[$k - 1] -match '[(,] *$'))) {
                "${rel}:$($i + 1): $($line.Trim())"
                break
            }
        }
    }
})
if ($blankDiag.Count -gt 0) {
    Fail-Guard "a log line has lost an interpolation: $($blankDiag -join '; ') - two spaces in a row, or a space against the quote that opens or closes a message, is the gap a value leaves when a shell expanded it to nothing on its way into the file (a PowerShell double-quoted string or an unquoted heredoc). Put the value back, and write Kotlin with an editor rather than through a shell string. A gap that is meant is written some other way: one space, or a separator."
}

# 83. A wrong guess at a credential is counted, on every face that takes one.
#     Three doors take something a sibling can guess - /kid/claim on the hub,
#     the device picker (the arrows or the typed password) and the parent PIN
#     - and until this guard only the hub counted. A throttle on one door of a
#     pair is a throttle on neither. The line that verifies one is the line
#     that counts it (GuessLock.attempt: ask, check, count), code lines only;
#     and the direction PIN goes through directionPinMatches, never == or !=.
#     The first two checks are the anchors; without them the third passes on
#     a tree with nothing left to count. They anchor the lock and the
#     direction PIN only, so a floor follows the scan: every door's call -
#     checkPin, the picker's KidPassword.verify and directionPinMatches, the
#     hub's KidPassword.verify - must still be found on a code line, or a
#     rename takes a door out of the scan's sight.
$guessLock ="core/src/main/kotlin/io/yosemitekids/app/data/GuessLock.kt"
if (-not (Test-Path $guessLock) -or -not (Select-String -Path $guessLock -CaseSensitive -Pattern '^class GuessLock\(' -Quiet)) {
    Fail-Guard "$guessLock no longer declares class GuessLock; guard 83 is blind. It is the one lock every face counts a wrong guess with."
}
$profileKt = "core/src/main/kotlin/io/yosemitekids/app/data/Profile.kt"
if (-not (Select-String -Path $profileKt -CaseSensitive -Pattern '^fun directionPinMatches\(' -Quiet)) {
    Fail-Guard "directionPinMatches is gone from $profileKt; guard 83 is blind to the picker's PIN. If it was renamed, rename it in guard 83 in check.sh AND check.ps1."
}
# A regex on purpose, never -SimpleMatch: guard 80 went vacuous on this side by
# taking an escaped paren literally.
$uncounted = @(Get-ChildItem -Recurse -File -Filter *.kt -Path @("app/src/main", "hub/src/main") | ForEach-Object {
    $vf = $_
    $rel = $vf.FullName.Replace((Get-Location).Path + "\", "").Replace("\", "/")
    Get-Content $vf.FullName | Select-String -CaseSensitive -Pattern 'KidPassword[.]verify[(]|[.]checkPin[(]|directionPinMatches[(]' |
        Where-Object { $_.Line -notmatch '^\s*(//|[*]|/[*])' -and -not $_.Line.Contains(".attempt(") } |
        ForEach-Object { "${rel}:$($_.LineNumber): $($_.Line.Trim())" }
})
if ($uncounted.Count -gt 0) {
    Fail-Guard "a credential is checked without counting the guess: $($uncounted -join '; ') - check it inside GuessLock.attempt(key) { ... } on the same line: DeviceLocks.kids or DeviceLocks.parent on a device, the per-kid GuessLock in HubKidServer. A door that does not count is a door a sibling can try all afternoon."
}
$picker = "app/src/main/java/io/yosemitekids/app/ui/ProfilePicker.kt"
$pinText = @(Get-Content $picker | Select-String -CaseSensitive -Pattern '(==|!=)\s*[A-Za-z_.]*[.]pin\b|[.]pin\s*(==|!=)\s*([^n\s]|n[^u])' |
    Where-Object { $_.Line -notmatch '^\s*(//|[*]|/[*])' } |
    ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
if ($pinText.Count -gt 0) {
    Fail-Guard "$picker compares a direction PIN with == or !=: $($pinText -join '; ') - use directionPinMatches(stored, entered), which compares in constant time."
}
# The floor, last: a PIN compared with == has also lost its
# directionPinMatches call, and the sentence that says which is the one above.
$credHits = @(Get-ChildItem -Recurse -File -Filter *.kt -Path @("app/src/main", "hub/src/main") | ForEach-Object {
    $cf = $_
    $rel = $cf.FullName.Replace((Get-Location).Path + "\", "").Replace("\", "/")
    Get-Content $cf.FullName | Select-String -CaseSensitive -Pattern 'KidPassword[.]verify[(]|[.]checkPin[(]|directionPinMatches[(]' |
        Where-Object { $_.Line -notmatch '^\s*(//|[*]|/[*])' } |
        ForEach-Object { "${rel}:$($_.LineNumber): $($_.Line.Trim())" }
})
# (^|/) rather than check.sh's ^: a rel path that kept its drive would
# otherwise read as every door gone.
foreach ($door in @('app:[.]checkPin[(]', 'app:KidPassword[.]verify[(]', 'app:directionPinMatches[(]', 'hub:KidPassword[.]verify[(]')) {
    $face = $door.Split(':')[0]
    $call = $door.Substring($face.Length + 1)
    if (-not ($credHits | Where-Object { $_ -cmatch "(^|/)$face/src/main/.*$call" })) {
        Fail-Guard "guard 83 finds no code-line call matching $call in $face/src/main, so that door is not being checked by it. Renamed? Update guard 83 in check.sh AND check.ps1."
    }
}

# 84. One screen-time engine, and both enforcers run it.
#     For a season the browser enforced a strict subset of the rules and
#     nothing said so: HubPolicy re-derived the clock half from the raw window
#     list while SessionGuard ran its own engine, so a tablet had no sitting,
#     no break, no "skip the next break", no skipped bedtime, and a grant that
#     never waived a window. ScreenTime in :core is the one engine now;
#     SessionGuard holds a device's state over prefs and HubWatchMeter holds a
#     browser's in memory, and both decide through it. A second spelling would
#     not throw - it would let a tablet play through a bedtime the television
#     keeps, with nothing to say which of the two answered.
$st84 = "core/src/main/kotlin/io/yosemitekids/app/data/ScreenTime.kt"
$sg84 = "app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt"
$hp84 = "hub/src/main/kotlin/io/yosemitekids/hub/HubPolicy.kt"
$wm84 = "hub/src/main/kotlin/io/yosemitekids/hub/HubWatchMeter.kt"
foreach ($f in @($st84, $sg84, $hp84, $wm84)) {
    if (-not (Test-Path $f)) { Fail-Guard "$f is gone; guard 84 is blind. The screen-time engine and its three callers live there." }
}
#     (a) The rules' arithmetic is called from the engine and nowhere else.
#         Budget.kt and TimeWindows.kt define it. SettingsScreenTime may SHOW a
#         parent how long a weekday is under the rules being edited
#         (Budget.dayMs, no bonus): a sentence about a rule, not a decision.
$engineCalls = @(Get-ChildItem -Recurse -File -Filter *.kt -Path @("app/src/main", "core/src/main", "crawl/src/main", "hub/src/main") |
    Where-Object { @("ScreenTime.kt", "Budget.kt", "TimeWindows.kt") -notcontains $_.Name } |
    Select-String -CaseSensitive -Pattern 'Budget\.dayMs\(|TimeWindows\.(activeAt|blockedForMin)\(' |
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' } |
    Where-Object { -not ($_.Filename -eq "SettingsScreenTime.kt" -and $_.Line -match 'Budget\.dayMs\(') } |
    ForEach-Object { "$($_.Path):$($_.LineNumber): $($_.Line.Trim())" })
if ($engineCalls.Count -gt 0) {
    Fail-Guard "a screen-time rule is evaluated outside ScreenTime:`n$($engineCalls -join "`n")`nAsk ScreenTime.decide, ScreenTime.remaining or ScreenTime.activeWindow. A window or a day's length worked out beside the engine is the browser's old subset in a new place."
}
#     (b) Both enforcers run it - on code lines, because a comment naming the
#         call is not the call - and the device declares no rule of its own.
$sg84Code = ((Get-Content $sg84) | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
foreach ($want in @("ScreenTime.decide(", "ScreenTime.afterTick(", "ScreenTime.remaining(")) {
    if (-not $sg84Code.Contains($want)) {
        Fail-Guard "SessionGuard no longer calls $want. The device is ScreenTime's state holder: prefs in, prefs out, the rules decided in :core where the hub decides them too."
    }
}
$sg84Rules = @(Get-Content $sg84 | Select-String -CaseSensitive -Pattern 'fun (liveWindows|activeWindow|breakPassActive|startFreshSittingAfterGap|msUntilWindow)\(' |
    ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
if ($sg84Rules.Count -gt 0) {
    Fail-Guard "SessionGuard declares a screen-time rule of its own again:`n$($sg84Rules -join "`n")`nThat is ScreenTime's, in :core, where the browser's enforcer can reach it."
}
$hp84Code = ((Get-Content $hp84) | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
if (-not $hp84Code.Contains("ScreenTime.decide(")) {
    Fail-Guard "HubPolicy no longer decides the clock half through ScreenTime.decide. A browser judged by a second engine plays through whatever that engine forgot."
}
$wm84Code = ((Get-Content $wm84) | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
if (-not $wm84Code.Contains("ScreenTime.afterTick(")) {
    Fail-Guard "HubWatchMeter no longer measures a browser's sitting through ScreenTime.afterTick. Without it a browser never takes a break."
}
#     (c) A browser has no sound-only mode, so the hub never asks as if it had:
#         a window marked Allow listening blocks it outright, as it blocks a
#         television.
if ($hp84Code -cmatch 'listening\s*=\s*true') {
    Fail-Guard "HubPolicy asks ScreenTime as if a browser were listening with the screen off. It cannot, so an Allow-listening window must block it outright."
}
# 85. A kid who is gone is resolved in one place, and never to everyone.
#     A deleted kid used to be resolved three ways. The merge wrote the
#     PROFILE_NONE sentinel (hidden from every kid), the console kept the
#     stale id (hidden by accident), and the phone's autosave intersected the
#     list down to EMPTY - which means everyone - on the first tap after the
#     merge, stamped it, and won. One rule now says what a kid list becomes
#     when kids go, KidRefs.scrub in core's Whitelist.kt, and exactly two
#     traversals call it: ConfigStamp.stamped through Whitelist.withKidRefsTo
#     (every write, on every face) and ConfigMerge.scrubReferences (the JSON
#     twin the sync skill requires, after every merge). So the sentinel is
#     declared once, both traversals name the rule, and no main source
#     intersects a kid list by hand. DeletedKidTest holds the two traversals
#     to one answer; this holds them to the rule.
$krModel = "core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt"
$krMerge = "core/src/main/kotlin/io/yosemitekids/app/data/ConfigMerge.kt"
$krStamp = "core/src/main/kotlin/io/yosemitekids/app/data/ConfigStamp.kt"
$krRoot = (Get-Location).Path + "\"
if (-not ((Get-Content $krModel) -cmatch '^object KidRefs')) {
    Fail-Guard "guard 85 cannot find object KidRefs in $krModel; it is blind."
}
$krDecl = @(Get-ChildItem -Recurse -File -Filter *.kt -Path @("app/src/main", "core/src/main", "crawl/src/main", "hub/src/main") |
    Where-Object { Select-String -Path $_.FullName -CaseSensitive -SimpleMatch -Quiet -Pattern "const val PROFILE_NONE" } |
    ForEach-Object { $_.FullName.Replace($krRoot, "").Replace("\", "/") })
if ($krDecl.Count -ne 1 -or $krDecl[0] -ne $krModel) {
    $krWhere = if ($krDecl.Count -gt 0) { $krDecl -join " " } else { "nowhere" }
    Fail-Guard "the PROFILE_NONE sentinel must be declared exactly once, in KidRefs ($krModel). Declared in: $krWhere"
}
#     On code lines, because a comment naming the call is not the call.
$krMergeLines = @(Get-Content $krMerge)
$krAt = -1
for ($i = 0; $i -lt $krMergeLines.Count; $i++) {
    if ($krMergeLines[$i].Contains("fun scrubReferences(")) { $krAt = $i; break }
}
if ($krAt -lt 0) { Fail-Guard "guard 85 cannot find fun scrubReferences( in $krMerge; it is blind." }
$krScrub = New-Object System.Collections.Generic.List[string]
for ($i = $krAt; $i -lt $krMergeLines.Count; $i++) {
    $krLine = $krMergeLines[$i]
    if ($krLine -notmatch '^\s*(//|\*|/\*)') { $krScrub.Add($krLine) }
    if ($i -gt $krAt -and $krLine -match '^    \}') { break }
}
if (-not (($krScrub -join "`n").Contains("KidRefs.scrub("))) {
    Fail-Guard "ConfigMerge.scrubReferences resolves a kid list without KidRefs.scrub, so the merge and the stamper can disagree about a deleted kid again."
}
$krStampCode = ((Get-Content $krStamp) | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
if (-not $krStampCode.Contains("withKidRefsTo(")) {
    Fail-Guard "ConfigStamp.stamped resolves a kid list without KidRefs (no withKidRefsTo call), so a save on one face can widen a deleted kid's channel to everyone."
}
$krHand = @(Get-ChildItem -Recurse -File -Filter *.kt -Path @("app/src/main", "core/src/main", "hub/src/main") |
    Where-Object { $_.FullName.Replace($krRoot, "").Replace("\", "/") -ne $krModel } |
    Select-String -CaseSensitive -Pattern 'profileIds[^=]*[.]intersect[(]|[.]intersect[(]valid' |
    ForEach-Object { "$($_.Path.Replace($krRoot, '').Replace('\', '/')):$($_.LineNumber): $($_.Line.Trim())" })
if ($krHand.Count -gt 0) {
    Fail-Guard "a main source resolves a kid list without KidRefs:`n$($krHand -join "`n")`nAn intersect with the kids who are left turns a list that lost its last kid into`nan empty one, and empty means everyone. Use KidRefs.scrub (what a document stores)`nor KidRefs.live (what a chip row draws)."
}

# 86. A channel enters the list through one door, and the door asks who it is for.
#     Six places appended to the family's list and four of them asked nobody,
#     so a bulk add landed on every kid. SourceDoor in core is the one append
#     and the one rule for what the parent's answer becomes; the phone's
#     rememberSourceAdder and the hub's addChannels are its two callers, and
#     the console sends the answer. Read on code lines, because a comment
#     naming the call is not the call.
#     (a) No code line in app/src/main or hub/src/main/kotlin appends to the
#         list by hand.
$doorRoot = (Get-Location).Path + "\"
$doorHits = @(Get-ChildItem -Recurse -File -Filter *.kt -Path @("app/src/main", "hub/src/main/kotlin") |
    Select-String -CaseSensitive -Pattern '(^|[^A-Za-z0-9_])(entries|sources) *([+]=|[+] *[A-Za-z(])' |
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' } |
    ForEach-Object { "$($_.Path.Replace($doorRoot, '').Replace('\', '/')):$($_.LineNumber): $($_.Line.Trim())" })
if ($doorHits.Count -gt 0) {
    Fail-Guard "a source is appended to the list outside SourceDoor.withAdded, so it lands for every kid without anyone being asked. Go through rememberSourceAdder on the phone or HubWeb.addChannels on the hub. Found:`n$($doorHits -join "`n")"
}
#     (b) Both doors add through SourceDoor.withAdded.
$adderBody = [regex]::Match((Get-Content "app/src/main/java/io/yosemitekids/app/ui/SettingsChannels.kt" -Raw), '(?s)fun rememberSourceAdder\(.*?\r?\n\}\r?\n').Value
if (-not $adderBody) { Fail-Guard "rememberSourceAdder is gone from SettingsChannels.kt; guard 86 is blind." }
$adderCode = (($adderBody -split "\r?\n") | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
if (-not $adderCode.Contains("SourceDoor.withAdded(")) {
    Fail-Guard "rememberSourceAdder no longer adds through SourceDoor.withAdded: the phone's door has its own idea of what a new channel's audience is."
}
$hubAdd = [regex]::Match((Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt" -Raw), '(?s)fun addChannels\(.*?\r?\n    \}\r?\n').Value
if (-not $hubAdd) { Fail-Guard "HubWeb.addChannels is gone; guard 86 is blind." }
$hubAddCode = (($hubAdd -split "\r?\n") | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
if (-not $hubAddCode.Contains("SourceDoor.withAdded(")) {
    Fail-Guard "HubWeb.addChannels no longer adds through SourceDoor.withAdded: the console's paste lands channels outside SourceDoor."
}
#     (c) The console's add call sends the answer.
if (-not (Get-Content "hub/src/main/resources/web/index.html" -Raw).Contains('api("/api/channels", { add: v, kids: addFor })')) {
    Fail-Guard "the console's Add channels card no longer sends who the channels are for (kids: addFor), so a paste lands for every kid."
}

# 87. A ruling on one video is decided in one place, on every face.
#     The phone wrote a per-kid ruling by hand, so an allow for one kid sat
#     behind a family block and a second ruling replaced the first; the
#     console toggled its own copy of the maps and patched them back whole.
#     VideoRulings in core is the one rule: the phone's review queue calls
#     it, and the console posts its answer to /api/rule, where HubWeb runs
#     it under the store lock. Read on code lines, because a comment naming
#     the call is not the call.
#     (a) No code line in app/src/main or hub/src/main/kotlin rewrites a
#         per-kid ruling map from itself.
$ruleRoot = (Get-Location).Path + "\"
$ruleHits = @(Get-ChildItem -Recurse -File -Filter *.kt -Path @("app/src/main", "hub/src/main/kotlin") |
    Select-String -CaseSensitive -Pattern '(^|[^A-Za-z0-9_])(allowedFor|blockedFor) *= *(allowedFor|blockedFor) *[-+]' |
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' } |
    ForEach-Object { "$($_.Path.Replace($ruleRoot, '').Replace('\', '/')):$($_.LineNumber): $($_.Line.Trim())" })
if ($ruleHits.Count -gt 0) {
    Fail-Guard "a per-kid ruling is rewritten by hand outside VideoRulings, which is how an allow for one kid stayed behind a family block and a second ruling silently replaced the first. Found:`n$($ruleHits -join "`n")"
}
#     (b) Both faces rule through VideoRulings.
$vrSettings = ((Get-Content "app/src/main/java/io/yosemitekids/app/ui/Settings.kt") | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
if (-not ($vrSettings.Contains("VideoRulings.allow(") -and $vrSettings.Contains("VideoRulings.block("))) {
    Fail-Guard "the phone's review queue no longer rules through VideoRulings.allow and VideoRulings.block."
}
$vrHub = ((Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt") | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
if (-not $vrHub.Contains("VideoRulings.")) {
    Fail-Guard "HubWeb no longer rules through VideoRulings: /api/rule and the review items would decide a ruling of their own."
}
#     (c) The console decides no ruling: it names no ruling map in code, and
#         it posts its answer to /api/rule.
$consoleRule = @(Get-Content "hub/src/main/resources/web/index.html" |
    Select-String -CaseSensitive -Pattern 'allowedFor|blockedFor' |
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' } |
    ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
if ($consoleRule.Count -gt 0) {
    Fail-Guard "the console names allowedFor/blockedFor in code again, so it is deciding a ruling the hub's /api/rule decides. Draw allowFor/blockFor from /api/state instead. Found:`n$($consoleRule -join "`n")"
}
if (-not (Get-Content "hub/src/main/resources/web/index.html" -Raw).Contains('api("/api/rule", body)')) {
    Fail-Guard "the console no longer rules through /api/rule."
}
# 88. Three identities are three types, and every seam where two of them meet keeps them apart.
#     A device's pairing token, a hub enrolment token and the hub's self token
#     are all 32 characters, and for a season the hub filed assignments under
#     the enrolment token it had minted - a key no device reads - with nothing
#     failing. Since ROADMAP 10.3 they are three value classes in :core
#     (Identities.kt) and the seams take them by type. A compile error lasts
#     only while the types do, so this holds: (a) the three value classes;
#     (b) the seam declarations; (c) the hub reads X-Token and X-Device-Id
#     once each, through the parser; (d) no main source wraps one identity in
#     another to quiet the compiler. noteSeen's seam is a prefix with no
#     closing paren, so a later parameter may be appended to that line.
#     (d) reads a bare `token` as well as `x.token`: the hub's enrolment
#     token is most often a local named token (authorised(), noteSeen), and
#     only the dotted form was caught. And a HubSelfToken's `me.value` is not
#     an enrolment.
# -cmatch, not -match: PowerShell matches case-insensitively by default and
# grep does not, and the two halves must find the same lines. .Contains is a
# literal like grep -F; never -SimpleMatch with an escape in it (guard 80's
# PowerShell half was blind for exactly that).
$idsMiss = @()
$idsCmt = '^\s*(//|\*|/\*)'
$idsFile = "core/src/main/kotlin/io/yosemitekids/app/data/Identities.kt"
if (Test-Path $idsFile) {
    $idsSrc = @(Get-Content $idsFile)
    foreach ($t in @("PairingToken", "EnrolmentToken", "HubSelfToken")) {
        if (@($idsSrc | Where-Object { $_ -cmatch "^value class $t\(val value: String\)" }).Count -eq 0) {
            $idsMiss += "${idsFile}: no 'value class $t(val value: String)'"
        }
    }
    if (@($idsSrc | Where-Object { $_ -cmatch '^@JvmInline' }).Count -lt 3) {
        $idsMiss += "${idsFile}: each identity must be @JvmInline"
    }
} else {
    $idsMiss += "$idsFile is gone"
}
$idsSeams = @(
    @("core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt", "val deviceProfiles: Map<PairingToken, String>"),
    @("core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt", "val devicePaused: Map<PairingToken, Long>"),
    @("core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt", "fun limitsFor(profileId: String?, deviceId: PairingToken?"),
    @("hub/src/main/kotlin/io/yosemitekids/hub/HubTokens.kt", "val token: EnrolmentToken,"),
    @("hub/src/main/kotlin/io/yosemitekids/hub/HubTokens.kt", "val deviceId: PairingToken? = null,"),
    @("hub/src/main/kotlin/io/yosemitekids/hub/HubTokens.kt", "fun noteSeen(token: EnrolmentToken, host: String?, port: Int, deviceId: PairingToken?, now: Long"),
    @("app/src/main/java/io/yosemitekids/app/data/PairingStore.kt", "fun deviceToken(): PairingToken")
)
foreach ($s in $idsSeams) {
    $hit = @(Get-Content $s[0] -ErrorAction SilentlyContinue | Where-Object { $_ -cnotmatch $idsCmt -and $_.Contains($s[1]) })
    if ($hit.Count -eq 0) { $idsMiss += "$($s[0]): no '$($s[1])' - a seam between two identities is a String again" }
}
$idsRoot = (Get-Location).Path + [System.IO.Path]::DirectorySeparatorChar
$idsHub = @(Get-ChildItem -Recurse -File -Include *.kt -Path hub/src/main/kotlin)
foreach ($h in @(@("X-Token", "EnrolmentToken.parse("), @("X-Device-Id", "PairingToken.parse("))) {
    $needle = 'getFirst("' + $h[0] + '")'
    $reads = @($idsHub | ForEach-Object {
        $rel = $_.FullName.Replace($idsRoot, "").Replace("\", "/")
        $n = 0
        foreach ($line in (Get-Content $_.FullName)) {
            $n++
            if ($line -cnotmatch $idsCmt -and $line.Contains($needle)) { "${rel}:${n}: $($line.Trim())" }
        }
    })
    if ($reads.Count -ne 1 -or -not $reads[0].Contains($h[1])) {
        $idsMiss += "$($h[0]) must be read once, through $($h[1]) - found $($reads.Count) read(s): $($reads -join '; ')"
    }
}
$idsWrapRe = '(PairingToken|HubSelfToken)(\.parse)?\([^()]*\btoken(\.value)?\)|EnrolmentToken(\.parse)?\([^()]*(deviceId|deviceToken|selfToken|\bme\.value)'
$idsWrapped = @(Get-ChildItem -Recurse -File -Include *.kt -Path app/src/main, core/src/main, hub/src/main/kotlin | ForEach-Object {
    $rel = $_.FullName.Replace($idsRoot, "").Replace("\", "/")
    $n = 0
    foreach ($line in (Get-Content $_.FullName)) {
        $n++
        if ($line -cnotmatch $idsCmt -and $line -cmatch $idsWrapRe) { "${rel}:${n}: $($line.Trim())" }
    }
})
if ($idsWrapped.Count -gt 0) { $idsMiss += "one identity is wrapped in another: $($idsWrapped -join '; ')" }
if ($idsMiss.Count -gt 0) {
    Fail-Guard "identities are mixed at a seam: $($idsMiss -join ' | '). A pairing token names a screen (deviceProfiles, devicePaused, X-Device-Id); an enrolment token is a hub credential (X-Token at the hub); the self token names the hub in masterDeviceToken. Keep the seam typed: when the compiler refuses, the code is about to file something under a key nothing reads."
}

# 89. The one door that grants admin with no credential is decided in one tested place.
#     (Same paragraph as check.sh: the first-admin bootstrap is the only grant
#     made to a caller holding nothing; LanServer.pairVerdict decides it and
#     PairBootstrapTest states it. Three ways back: the branch deciding inline,
#     a second reader of the window, a third caller of approvePhone. The window
#     is read on the verdict's own line, which is how a line-based check knows
#     the one is the other's argument.)
# Case-sensitive throughout (.Contains, -cnotmatch), as grep is.
$pairing89 = @(Get-Content "app/src/main/java/io/yosemitekids/app/data/LanServer.kt")
# The slice is the POST_PAIR_REQUEST arm of LanServer.serve, up to the next
# arm or the close of the `when`; no end found is blind, as in check.sh.
$prStart89 = -1; $prEnd89 = -1
for ($i = 0; $i -lt $pairing89.Count; $i++) {
    if ($prStart89 -lt 0) { if ($pairing89[$i].Contains('Route.POST_PAIR_REQUEST ->')) { $prStart89 = $i }; continue }
    if ($pairing89[$i] -cmatch '^            Route\.' -or $pairing89[$i] -cmatch '^        \}') { $prEnd89 = $i; break }
}
if ($prStart89 -lt 0 -or $prEnd89 -lt 0) { Fail-Guard "guard 89 cannot find the /pair-request arm (Route.POST_PAIR_REQUEST) in LanServer.kt; it is blind." }
$prBranch89 = ($pairing89[$prStart89..($prEnd89 - 1)] -join "`n")
if (-not $prBranch89.Contains('pairVerdict(')) {
    Fail-Guard "the /pair-request branch no longer asks LanServer.pairVerdict. The first-admin bootstrap is the one grant made to a caller holding nothing: decide it in the pure function PairBootstrapTest pins, never inline in the route."
}
$cmt89 = '^\s*(//|\*|/\*)'
$root89 = (Get-Location).Path + [System.IO.Path]::DirectorySeparatorChar
$appKt89 = @(Get-ChildItem -Recurse -File -Include *.kt -Path app/src/main)
function Find-Lines89($needle, $skip) {
    @($appKt89 | ForEach-Object {
        $rel = $_.FullName.Replace($root89, "").Replace("\", "/")
        $n = 0
        foreach ($line in (Get-Content $_.FullName)) {
            $n++
            if ($line -cnotmatch $cmt89 -and $line.Contains($needle) -and -not ($skip -and $line.Contains($skip))) { "${rel}:${n}: $($line.Trim())" }
        }
    })
}
$windowReads89 = @(Find-Lines89 'PairingWindow.isOpen(' $null)
$windowArg89 = @($windowReads89 | Where-Object { $_.Contains('pairVerdict(') })
if ($windowReads89.Count -ne 1 -or $windowArg89.Count -ne 1) {
    Fail-Guard "PairingWindow.isOpen( is read $($windowReads89.Count) time(s) in app/src/main and must be read exactly once, as pairVerdict's argument on the same line: $($windowReads89 -join '; '). A second reader of the window is a second door to the admin slot."
}
$approvers89 = @(Find-Lines89 'approvePhone(' 'fun approvePhone(')
if ($approvers89.Count -ne 2) {
    Fail-Guard "approvePhone( is called $($approvers89.Count) time(s) in app/src/main; want 2 - pairVerdict's BOOTSTRAP arm and POST /pair-approve, where an admin approves: $($approvers89 -join '; '). Any other approval is a grant nobody decided."
}
$bootTest89 = "app/src/test/java/io/yosemitekids/app/PairBootstrapTest.kt"
if (-not (Test-Path $bootTest89) -or -not (Get-Content $bootTest89 -Raw).Contains('pairVerdict(')) {
    Fail-Guard "$bootTest89 is missing or no longer calls pairVerdict(. The one grant made to a caller holding nothing is stated by a test, not only by the route."
}

# 90. Every credential has an unmaking half, and every half has a caller.
#     (Same paragraph as check.sh: the phone's Disconnect posted /admin-leave,
#     which the hub answers 404; clearHub had no caller; a revoked phone read
#     as asleep; the console's Approve minted a token nobody collected. Five
#     clauses: (a) /unenrol revokes the caller's own token and nobody else's;
#     (b) LanClient.leave says the right word to each kind of peer; (c) both
#     callers of clearHub; (d) a refusal is read on both paths that ask;
#     (e) no console control mints a credential nobody collects.)
# Case-sensitive throughout (.Contains, -cnotmatch), as grep is.
$cmt90 = '^\s*(//|\*|/\*)'
function Code-Lines90($path) { @(Get-Content $path | Where-Object { $_ -cnotmatch $cmt90 }) }
$hubSrv90 = @(Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt")
#    (a) Registered in guard 29's one-line shape, so the handler can be found.
$unenrolReg90 = @($hubSrv90 | Where-Object { $_.Contains('createContext("/unenrol")') })
if ($unenrolReg90.Count -eq 0) {
    Fail-Guard "the hub no longer registers /unenrol. Without it a phone's Disconnect revokes nothing, and its PARENT enrolment keeps being served the API key."
}
$m90 = [regex]::Match(($unenrolReg90 -join ' '), 'guarded\(ex\) \{ ([a-zA-Z]+)\(ex\)')
$fn90 = if ($m90.Success) { $m90.Groups[1].Value } else { 'none' }
$body90 = [regex]::Match(($hubSrv90 -join "`n"), '(?sm)^    private fun ' + [regex]::Escape($fn90) + '\(ex: HttpExchange\).*?^    \}$')
if (-not $body90.Success) { Fail-Guard "guard 90 cannot find the /unenrol handler in HubServer.kt; it is blind." }
if (-not $body90.Value.Contains('authorised(ex)') -or -not $body90.Value.Contains('tokens.revokeSelf(enrolmentOf(ex))')) {
    Fail-Guard "/unenrol must call authorised(ex) and revoke exactly the token it authenticated, on one line: tokens.revokeSelf(enrolmentOf(ex)). A token from anywhere else lets one device end another's access."
}
$root90 = (Get-Location).Path + [System.IO.Path]::DirectorySeparatorChar
$selfCallers90 = @(Get-ChildItem -Recurse -File -Include *.kt -Path hub/src/main/kotlin | ForEach-Object {
    $rel = $_.FullName.Replace($root90, "").Replace("\", "/")
    $n = 0
    foreach ($line in (Get-Content $_.FullName)) {
        $n++
        if ($line -cnotmatch $cmt90 -and $line.Contains('revokeSelf(') -and -not $line.Contains('fun revokeSelf(')) { "${rel}:${n}: $($line.Trim())" }
    }
})
if ($selfCallers90.Count -ne 1) {
    Fail-Guard "revokeSelf( is called $($selfCallers90.Count) time(s) under hub/src/main/kotlin (want 1, in the /unenrol handler): $($selfCallers90 -join '; '). Removing somebody else is the console's Remove, behind a session."
}
#    (b) /unenrol to a hub, /admin-leave to a television.
$lanSrvPath90 = "app/src/main/java/io/yosemitekids/app/data/LanServer.kt"
$lanCliPath90 = "app/src/main/java/io/yosemitekids/app/data/LanClient.kt"
$leave90 = [regex]::Match(((Get-Content $lanCliPath90) -join "`n"), '(?sm)^    suspend fun leave\(.*?^    \}$')
if (-not $leave90.Success) { Fail-Guard "guard 90 cannot find LanClient.leave in $lanCliPath90; it is blind." }
foreach ($w in @('"/unenrol"', '"/admin-leave"', 'isHub')) {
    if (-not $leave90.Value.Contains($w)) {
        Fail-Guard "LanClient.leave no longer names $w. It sends /unenrol to a hub and /admin-leave to a device; a hub answers /admin-leave with a 404 and revokes nothing."
    }
}
# Counted across both halves of what was one file: the route is in
# LanServer.kt and the one sender in LanClient.kt.
$adminLeave90 = @(@(Code-Lines90 $lanSrvPath90) + @(Code-Lines90 $lanCliPath90) | Where-Object { $_.Contains('"/admin-leave"') })
if ($adminLeave90.Count -ne 2) {
    Fail-Guard """/admin-leave"" appears on $($adminLeave90.Count) code lines of $lanSrvPath90 and $lanCliPath90 (want 2: the device's route and LanClient.leave). Anything else sending it is a Disconnect that might be pointed at a hub."
}
#    (c) The disconnect tells the devices, and the sweep tells the ones that were off.
foreach ($f in @("app/src/main/java/io/yosemitekids/app/data/HubEnrolment.kt", "app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt")) {
    if (@(Code-Lines90 $f | Where-Object { $_.Contains('LanClient.clearHub(') }).Count -eq 0) {
        Fail-Guard "$f no longer calls LanClient.clearHub(. HubEnrolment.leave tells every device this phone manages to leave the hub, and ConfigSync tells the ones that were off; without either, removing a hub leaves TVs pointed at it."
    }
}
#    (d) A refusal is not silence.
foreach ($f in @("app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt", "app/src/main/java/io/yosemitekids/app/ui/SettingsDevices.kt")) {
    if (@(Code-Lines90 $f | Where-Object { $_.Contains('StatusAnswer.Refused') }).Count -eq 0) {
        Fail-Guard "$f no longer reads StatusAnswer.Refused. A device that answers and refuses this phone is not asleep: the row says so, and the sweep stops scanning the /24 for it."
    }
}
#    (e) A code is approved by the phone that is joining, never from the console.
if (($hubSrv90 -join "`n").Contains('has("approve")')) {
    Fail-Guard "/api/devices accepts {approve} again. A code is approved where the admin secret is typed, by the phone that is joining; a token minted from the console is handed to no device."
}
if ((Get-Content "hub/src/main/resources/web/index.html" -Raw) -cmatch '[{,] *approve *:') {
    Fail-Guard "the console posts an approval again. A code is approved by the joining phone; the console's pending list is read-only."
}

# 91. The hub's catalogue is screened from one queue, by a screener a parent turned on, and the console says how much is still hidden.
#     (Same paragraph as check.sh: the browser fails closed on a missing
#     verdict and the hub mints none, so a catalogue nobody screens is an
#     empty page and a queue that loops spends the parent's money. (a) one
#     queue, on the one row rule: KidFilter.of and KidFilter.awaits in
#     CatalogueQueue.waiting, and no needsScreening of the hub's own; (b) the
#     route is registered, authorised(ex), parents only; (c) a phone spends
#     only where a parent turned it on, at most once per
#     CatalogueQueue.MIN_GAP_MS - CatalogueSweep.before decides both, run asks
#     it first, and nothing else in :app asks the hub for its rows; (d) the
#     count reaches the console.)
# Case-sensitive throughout (.Contains, -cmatch), as grep is.
$cmt91 = '^\s*(//|\*)'
$cqPath91 = "crawl/src/main/kotlin/io/yosemitekids/app/data/CatalogueQueue.kt"
$hubSrvPath91 = "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt"
if (-not (Test-Path $cqPath91)) { Fail-Guard "$cqPath91 is gone; guard 91 is blind. The hub's catalogue queue lives there." }
#    (a)
$cqText91 = (@(Get-Content $cqPath91) | Where-Object { $_ -cnotmatch $cmt91 }) -join "`n"
$waiting91 = [regex]::Match($cqText91, '(?sm)^    fun waiting\(.*?^    \}')
if (-not $waiting91.Success) { Fail-Guard "guard 91 cannot find CatalogueQueue.waiting( in $cqPath91; it is blind." }
if (-not $waiting91.Value.Contains('KidFilter.of(')) {
    Fail-Guard "CatalogueQueue.waiting no longer builds its filters with KidFilter.of(. A second spelling of who may see a row lets the queue and the browser disagree, and the parent pays to screen videos no child is shown."
}
if (-not $waiting91.Value.Contains('.awaits(')) {
    Fail-Guard "CatalogueQueue.waiting no longer asks KidFilter.awaits(. What still needs a verdict is decided where what may be shown is decided."
}
$twice91 = @(Get-ChildItem -Recurse -File -Include *.kt -Path hub/src/main/kotlin | Where-Object { (Get-Content $_.FullName -Raw).Contains('Screening.needsScreening(') })
if ($twice91.Count -gt 0) {
    Fail-Guard "the hub decides what still needs screening outside CatalogueQueue (in $(($twice91 | ForEach-Object { $_.Name }) -join ' ')). One queue, or the console's count and the screeners disagree."
}
#    (b)
$hubSrv91 = @(Get-Content $hubSrvPath91)
if (@($hubSrv91 | Where-Object { $_.Contains('createContext("/index-unscreened") { ex -> guarded(ex) { indexUnscreened(ex) } }') }).Count -eq 0) {
    Fail-Guard "the hub no longer registers /index-unscreened to indexUnscreened(ex). Without it a parent's phone that opted in has nothing to screen, and the browser's catalogue stays hidden."
}
$iu91 = [regex]::Match((@($hubSrv91 | Where-Object { $_ -cnotmatch $cmt91 }) -join "`n"), '(?sm)^    private fun indexUnscreened\(ex: HttpExchange\).*?^    \}')
if (-not $iu91.Success) { Fail-Guard "guard 91 cannot find indexUnscreened(ex: HttpExchange) in $hubSrvPath91; it is blind." }
if (-not $iu91.Value.Contains('authorised(ex)')) {
    Fail-Guard "the hub answers /index-unscreened without calling authorised(ex). Guard 29 covers only routes a device also answers; this one is the hub's own."
}
if (-not $iu91.Value.Contains('!= HubTokens.Kind.PARENT) return respond(ex, 403')) {
    Fail-Guard "/index-unscreened no longer refuses a caller that is not a parent's phone. Only a parent's phone is handed the key to screen with; a television that leased rows would sit on them unscreened."
}
#    (c)
$sweepPath91 = "app/src/main/java/io/yosemitekids/app/data/CatalogueSweep.kt"
if (-not (Test-Path $sweepPath91)) { Fail-Guard "$sweepPath91 is gone; guard 91 is blind. A phone's share of the catalogue lives there." }
$asks91 = @(Get-ChildItem -Recurse -File -Include *.kt -Path app/src/main/java | Where-Object { $_.Name -ne "CatalogueSweep.kt" -and (Get-Content $_.FullName -Raw).Contains('LanClient.indexUnscreened(') })
if ($asks91.Count -gt 0) {
    Fail-Guard "something other than CatalogueSweep asks the hub for its unscreened rows (in $(($asks91 | ForEach-Object { $_.Name }) -join ' ')). One door, so the opt-in and the gap cannot be walked around."
}
$swText91 = (@(Get-Content $sweepPath91) | Where-Object { $_ -cnotmatch $cmt91 }) -join "`n"
$gate91 = [regex]::Match($swText91, '(?sm)^        internal fun before\(.*?^        \}')
if (-not $gate91.Success) { Fail-Guard "guard 91 cannot find CatalogueSweep.before( in $sweepPath91; it is blind." }
if (-not $gate91.Value.Contains('!optedIn -> Outcome.OFF')) {
    Fail-Guard "CatalogueSweep no longer refuses to run without the parent's opt-in. Screening the hub's catalogue spends the parent's API balance, so it runs only on a phone where a parent turned it on."
}
if (-not $gate91.Value.Contains('CatalogueQueue.MIN_GAP_MS')) {
    Fail-Guard "CatalogueSweep no longer waits CatalogueQueue.MIN_GAP_MS between batches. One call a quarter hour is the ceiling the AI page promises."
}
$run91 = [regex]::Match($swText91, '(?sm)^        suspend fun run\(.*?^        \}')
if (-not ($run91.Success -and $run91.Value.Contains('before(sweep.optedIn'))) {
    Fail-Guard "CatalogueSweep.run no longer asks before(sweep.optedIn, ...) first; the opt-in and the gap are decided there."
}
#    (d)
if (-not (Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt" -Raw).Contains('.put("catalogue"')) {
    Fail-Guard "GET /api/state no longer carries the catalogue block. The console is where a household learns how many of the hub's videos are hidden for want of a verdict."
}
if (-not (Get-Content "hub/src/main/resources/web/index.html" -Raw).Contains('state.catalogue')) {
    Fail-Guard "index.html no longer reads state.catalogue, so the hidden count reaches nobody."
}

# 92. The hub image publishes only from a commit whose gate passed.
#     `:latest` is what every NAS pulls. hub-image.yml used to run on a push
#     trigger of its own, beside build.yml rather than after it, so an image
#     could publish from a commit whose guards or tests had failed. It now
#     runs on Build's workflow_run, and its job does anything only when that
#     run succeeded, was a push, and came from this repository: workflow_run
#     carries this repo's packages:write token even after a pull request's
#     Build, and `branches: [main]` cannot tell a fork's branch called main
#     from ours. It checks out workflow_run.head_sha, the commit the gate
#     tested (github.sha there is main's tip when the job starts). :latest is
#     never an unconditional tag, and every path .dockerignore lets into the
#     image is in the hash that decides whether to build it.
$hubWf92 = ".github/workflows/hub-image.yml"
$buildWf92 = ".github/workflows/build.yml"
if (-not (Test-Path $hubWf92) -or -not (Test-Path $buildWf92)) {
    Fail-Guard "guard 92 is blind: $hubWf92 or $buildWf92 is missing."
} else {
    $wf92 = (Get-Content $hubWf92 -Raw) -replace "`r", ""
    $bw92 = (Get-Content $buildWf92 -Raw) -replace "`r", ""
    $buildName92 = ([regex]::Match($bw92, '(?m)^name: *"?([^"\n]*[^" \n])"? *$')).Groups[1].Value
    if (-not $buildName92) {
        Fail-Guard "guard 92 cannot read build.yml's name: line, so it cannot check what hub-image.yml waits for."
    }
    if (-not [regex]::IsMatch($bw92, '(?m)^  push:')) {
        Fail-Guard "build.yml no longer runs on a push, so hub-image.yml, which waits for it, would never publish."
    }
    if (-not [regex]::IsMatch($wf92, '(?m)^  workflow_run:')) {
        Fail-Guard "hub-image.yml is not triggered by workflow_run: nothing makes the image wait for the gate."
    }
    if (-not [regex]::IsMatch($wf92, '(?m)^    workflows: \[ *"?' + [regex]::Escape($buildName92) + '"? *\]')) {
        Fail-Guard "hub-image.yml waits on a workflow that is not called '$buildName92' (build.yml's name), so it would never run."
    }
    if (-not [regex]::IsMatch($wf92, '(?m)^    types: \[ *completed *\]')) {
        Fail-Guard "hub-image.yml's workflow_run is not limited to types: [completed]."
    }
    if (-not [regex]::IsMatch($wf92, '(?m)^    branches: \[ *main *\]')) {
        Fail-Guard "hub-image.yml's workflow_run is not limited to branches: [main]."
    }
    if (-not [regex]::IsMatch($wf92, '(?m)^  workflow_dispatch:')) {
        Fail-Guard "hub-image.yml lost workflow_dispatch, the way to force a rebuild without an empty commit."
    }
    $own92 = @([regex]::Matches($wf92, '(?m)^  (push|pull_request|pull_request_target|schedule|release):') | ForEach-Object { $_.Groups[1].Value })
    if ($own92.Count -gt 0) {
        Fail-Guard ("hub-image.yml publishes on its own trigger again (" + ($own92 -join " ") + "). An image built beside the gate can publish from a commit whose guards or tests failed; trigger it from Build's workflow_run only.")
    }
    foreach ($clause92 in @("github.event.workflow_run.conclusion == 'success'", "github.event.workflow_run.event == 'push'", "github.event.workflow_run.head_repository.full_name == github.repository")) {
        if (-not $wf92.Contains($clause92)) {
            Fail-Guard "hub-image.yml's job no longer requires $clause92, so :latest could publish from a red gate or from someone else's code."
        }
    }
    if (-not $wf92.Contains('github.event.workflow_run.head_sha') -or -not [regex]::IsMatch($wf92, '(?m)^ +ref: \$\{\{ *env\.SHA *\}\}')) {
        Fail-Guard "hub-image.yml does not check out workflow_run.head_sha. On a workflow_run github.sha is main's tip when the job starts, a commit the gate may never have tested."
    }
    if ([regex]::IsMatch($wf92, '(?m)^ +\$\{\{ *steps\.name\.outputs\.image *\}\}:latest *$')) {
        Fail-Guard "hub-image.yml tags :latest unconditionally. It may move only to main's tip, and only when Build passed there (steps.plan.outputs.latest)."
    }
    $hashed92 = ([regex]::Match(($wf92 -replace "`n", " "), 'git ls-tree -r "\$SHA" -- (.*)\| *sha256sum')).Groups[1].Value -replace '\\', ' '
    $hashedSet92 = @($hashed92 -split '\s+' | Where-Object { $_ })
    if ($hashedSet92.Count -eq 0) {
        Fail-Guard "guard 92 cannot find the git ls-tree list in hub-image.yml's Decide step."
    } else {
        foreach ($line92 in (Get-Content .dockerignore)) {
            $m92 = [regex]::Match($line92.TrimEnd("`r"), '^!(\S+)')
            if ($m92.Success) {
                $top92 = ($m92.Groups[1].Value -split '/')[0]
                if ($hashedSet92 -notcontains $top92) {
                    Fail-Guard "hub-image.yml's Decide step does not hash '$top92', which .dockerignore lets into the image: a change there would never rebuild it."
                }
            }
        }
    }
}

# 93. The image builds its jar once, and runs on every platform the docs invite.
#     The jar is the same bytes on every architecture, so the stage that runs
#     Gradle is pinned to the machine doing the build ($BUILDPLATFORM) and
#     runs once, natively; only the runtime stage follows the target. That is
#     what makes linux/arm64 cheap enough to build at all: before, adding it
#     meant the whole Gradle build again under emulation. docs/HUB.md and the
#     phone's hub card invite "a Pi", so arm64 is built beside amd64, with
#     QEMU for the runtime stage's few RUN lines. And a base image that stops
#     shipping a tool the entrypoint (setpriv) or the HEALTHCHECK (/bin/bash)
#     runs fails the build, per platform, rather than the container.
$df93 = (Get-Content hub/Dockerfile -Raw) -replace "`r", ""
$wf93 = (Get-Content .github/workflows/hub-image.yml -Raw) -replace "`r", ""
$froms93 = @([regex]::Matches($df93, '(?m)^FROM .*$') | ForEach-Object { $_.Value })
if ($froms93.Count -eq 0) {
    Fail-Guard "guard 93 finds no FROM line in hub/Dockerfile."
} else {
    if (-not [regex]::IsMatch($froms93[0], '--platform=\$\{?BUILDPLATFORM')) {
        Fail-Guard "hub/Dockerfile's first stage (the one that runs Gradle) is not pinned to --platform=`$BUILDPLATFORM, so a multi-platform build compiles the jar again under emulation for every platform."
    }
    if (@($froms93 | Select-Object -Skip 1 | Where-Object { $_ -match '--platform' }).Count -gt 0) {
        Fail-Guard "hub/Dockerfile pins a later stage's --platform. The runtime stage must follow the target platform, or every image in the manifest is the builder's architecture."
    }
}
$platforms93 = ([regex]::Match($wf93, '(?m)^ +platforms: .*linux/.*$')).Value
foreach ($p93 in @("linux/amd64", "linux/arm64")) {
    if (-not $platforms93.Contains($p93)) {
        Fail-Guard "hub-image.yml's platforms do not include $p93. An x86 NAS (amd64) and a Pi or ARM NAS (arm64) are both what docs/HUB.md tells a family to run this on."
    }
}
if ($platforms93.Contains("linux/arm") -and -not $wf93.Contains("docker/setup-qemu-action")) {
    Fail-Guard "hub-image.yml builds an ARM image without docker/setup-qemu-action: the runtime stage's RUN lines cannot execute on the amd64 runner."
}
if (-not [regex]::IsMatch($df93, '(?m)^RUN .*command -v setpriv')) {
    Fail-Guard "hub/Dockerfile no longer asserts setpriv at build time; the entrypoint drops root with it."
}
if ($df93.Contains('CMD ["/bin/bash"') -and -not [regex]::IsMatch($df93, '(?m)^RUN .*test -x /bin/bash')) {
    Fail-Guard "hub/Dockerfile's HEALTHCHECK runs /bin/bash and nothing asserts it at build time. A base image without it marks a working hub unhealthy for ever."
}
$invitesPi93 = (Get-Content docs/HUB.md -Raw).Contains("a Pi") -or (Get-Content app/src/main/java/io/yosemitekids/app/ui/SettingsHub.kt -Raw).Contains("a Pi")
if ($invitesPi93 -and -not $platforms93.Contains("linux/arm64")) {
    Fail-Guard "docs/HUB.md or the phone's hub card invites a Pi, and hub-image.yml does not build linux/arm64 for it."
}

# 94. The family's clock is a parent's to name on either parent face, and the console says when it is missing.
#     Whitelist.homeZone is the day every budget counts in and the clock every
#     blocked time reads: on the hub always, and on a phone or a television
#     since 10.2. For a season nothing offered it. It sat in NOT_A_CONTROL, a
#     phone's save stamped it once, and a family whose only admin surface is
#     the console set a bedtime and turned every browser into "Something is not
#     set up. Ask a grown-up" - with no switch anywhere, and no bar on the
#     console to say why, because todayJson skipped the kid.
#     (a) SettingsSurface declares it as a control, not an exemption.
#     (b) The phone draws that control. It is CUSTOM, so guard 26(c) does not
#         ask for it; this does.
#     (c) The hub stores only a zone it can read: HubWeb's patch path names
#         homeZone and refuses one FamilyDay.zoneOrNull cannot resolve.
#     (d) The console is told, and says it: HubWeb sends needsHomeZone per kid
#         and homeZoneNeeded for the family, and index.html reads both.
#         HubWeb is matched on the quoted wire key: needsHomeZoneFor( and
#         homeZoneNeeded( are code that is not the key, and a bare name
#         passed with the key itself gone.
#     Code lines only: a comment that names a field is not the field.
$hzCode = { param($p) ((Get-Content $p) | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n" }
$hzManifest = & $hzCode "core/src/main/kotlin/io/yosemitekids/app/data/SettingsSurface.kt"
$hzWeb = & $hzCode "hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt"
$hzPage = & $hzCode "hub/src/main/resources/web/index.html"
if (-not $hzManifest -or -not $hzWeb -or -not $hzPage) {
    Fail-Guard "guard 94 could not read SettingsSurface.kt, HubWeb.kt or index.html; it is blind."
}
if (-not $hzManifest.Contains('writes = "homeZone"')) {
    Fail-Guard "SettingsSurface declares no control that writes homeZone. The family's clock decides every bedtime and every daily limit on all three kid faces; a field no face offers is the dead end a console-only family walks into."
}
if ($hzManifest.Contains('"homeZone" to ')) {
    Fail-Guard "SettingsSurface exempts homeZone in NOT_A_CONTROL again. It has an editor on both parent faces (the home-zone control); the exemption is the excuse that kept it unreachable."
}
$hzPhone = @(Get-ChildItem -Recurse -Include *.kt -Path app/src/main/java/io/yosemitekids/app/ui | Select-String -Pattern 'ctl("home-zone")' -SimpleMatch | Where-Object { $_.Line -notmatch '^\s*//' })
if ($hzPhone.Count -eq 0) {
    Fail-Guard "no phone screen asks for the home-zone control (ctl(`"home-zone`")). It is CUSTOM, so guard 26(c) does not ask; the phone must still show the zone it named and let a parent change it."
}
if (-not $hzWeb.Contains('"homeZone"')) {
    Fail-Guard "HubWeb no longer patches homeZone, so the console cannot name the family's clock and a console-only family has no way out of a refused browser."
}
if (-not $hzWeb.Contains('FamilyDay.zoneOrNull(')) {
    Fail-Guard "HubWeb stores homeZone and refuses no zone it cannot read (FamilyDay.zoneOrNull). Every reader resolves it that way; a name that resolves to nothing is a family with no clock on this box."
}
foreach ($k in @("needsHomeZone", "homeZoneNeeded")) {
    if (-not $hzWeb.Contains('"' + $k + '"')) {
        Fail-Guard "HubWeb no longer sends $k, so the console cannot say a kid needs a home zone - todayJson used to skip them and draw no bar at all."
    }
    if (-not $hzPage.Contains($k)) {
        Fail-Guard "the console never reads $k. The hub refuses every browser play for a kid with a bedtime or a daily limit until a zone is named; the page has to say so where the parent is looking."
    }
}

# 95. A nudge that lands mid-sweep is a sweep owed, never a sweep dropped.
#     The hub nudges every device after any change, the device whose own push
#     caused it included, and a device that was already sweeping returned at
#     once: the nudge was "only latency". It was latency of up to the worker's
#     fifteen minutes, on the one path a console-only family has, and nothing
#     anywhere said a nudge was gone. So ConfigSync claims the sweep through
#     SweepGate; a nudge that finds one running leaves word, the owner goes
#     round once more (config only) before it lets go, and the nudge path says
#     it is a nudge. Many nudges during one pass owe one pass, so no peer is
#     asked for more than the sweep a nudge a second later would have caused.
$cs95 = Get-Content "app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt" -Raw
$rec95 = Kt-CodeLines ([regex]::Match($cs95, '(?s)    suspend fun reconcile\(.*?\n    \}[ \t]*\r?(\n|$)').Value)
if (-not $rec95) {
    Fail-Guard "guard 95 could not find ConfigSync.reconcile. A rename makes this guard pass vacuously - rename it here and in check.sh."
}
if (-not $rec95.Contains("gate.claim(")) {
    Fail-Guard "ConfigSync.reconcile no longer claims the sweep through SweepGate (gate.claim). A nudge that finds a sweep running must leave word for it, or it is dropped until the next tick."
}
if (-not $rec95.Contains("gate.again()")) {
    Fail-Guard "ConfigSync.reconcile no longer goes round for a nudge left owed (gate.again). The word is left and nobody reads it - the old drop, with extra steps."
}
if ($rec95.Contains("compareAndSet(")) {
    Fail-Guard "ConfigSync.reconcile claims the sweep with a compareAndSet of its own again. SweepGate is the one claim; a second one is how a nudge mid-sweep was dropped."
}
$nudge95 = @(Get-Content "app/src/main/java/io/yosemitekids/app/ui/LanServers.kt" | Where-Object { $_ -notmatch '^\s*//' -and $_.Contains("nudged = true") })
if ($nudge95.Count -eq 0) {
    Fail-Guard "the nudge path no longer says it is a nudge (nudged = true in LanServers' onSyncRequested). Without it a nudge that lands mid-sweep is dropped, exactly as before."
}

# 96. A resting page is one state, from :core, drawn by every face.
#     A break left the home fully lit, ▶ and all, under a banner in the app's
#     "go" colour, and the banner (and the player's card) found its glyph by
#     matching emoji in the sentence. KidState in :core is the one answer -
#     watching, or resting and why - built by KidState.of from the same
#     refusal code on the device and on the hub, and each face draws it: the
#     neutral banner with an icon from the set, the dimmed videos, the hidden
#     ▶. The icon set ships to the browser as --yk-icon-* masks, so the shape
#     beside a break is one shape on three faces.
$ks96 = "core/src/main/kotlin/io/yosemitekids/app/ui/KidState.kt"
if (-not (Test-Path $ks96)) { Fail-Guard "$ks96 is gone; guard 96 is blind." }
if (-not ((Get-Content $ks96 -Raw -Encoding UTF8).Contains("fun of("))) { Fail-Guard "KidState.of is gone from $ks96; guard 96 is blind." }
foreach ($f in @("app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt", "hub/src/main/kotlin/io/yosemitekids/hub/HubKidHome.kt")) {
    $code96 = @(Get-Content $f -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
    if (-not $code96.Contains("KidState.of(")) { Fail-Guard "$f no longer computes the page's state through KidState.of. A face that works out 'resting' for itself rests on a different rule from the other face." }
}
$sniff96 = @(Get-ChildItem -Recurse -File -Filter *.kt app/src/main |
    Select-String -Encoding UTF8 -Pattern 'listOf\("(🌙|⏰|🌟|🎉|💛)"' |
    ForEach-Object { "$($_.Path):$($_.LineNumber)" })
if ($sniff96.Count -gt 0) { Fail-Guard "a face picks a glyph out of a child's sentence:`n$($sniff96 -join "`n")`nDraw KidState.icon (a name in IconSet) beside the sentence, whole." }
if (-not ((Get-Content app/src/main/java/io/yosemitekids/app/ui/Tiles.kt -Raw -Encoding UTF8) -cmatch 'fun RestBanner\(state: KidState')) { Fail-Guard "RestBanner no longer takes a KidState; the banner would be back to reading a sentence." }
if (-not ((Get-Content hub/src/main/resources/web/kid.html -Raw -Encoding UTF8).Contains('classList.toggle("rest"'))) { Fail-Guard "the kid page no longer rests its home from the hub's block; a tablet on a break would stay fully lit." }
if (-not ((Get-Content core/src/main/kotlin/io/yosemitekids/app/ui/KidTokensCss.kt -Raw -Encoding UTF8).Contains("IconSet.cssUrl("))) { Fail-Guard "kid-tokens.css no longer carries the icon set (IconSet.cssUrl in KidTokensCss.kt); the browser's banner would draw an empty square where the other faces draw the icon." }

# 97. A picture-in-picture window cannot spend a child's day unseen.
#     The corner window played on through a channel with nobody watching: at
#     each video's end the channel's autoplay appended the next and the window
#     moved straight on, a sitting gone in a postage stamp floating over
#     another app, or over a parent's PIN pad. showEndCard now asks
#     PlayerPip.atVideoEnd before anything is lined up - in the corner only
#     the child's own Up next steps on and the end of it closes the window -
#     and asks PlayerPip.mayAutoplay before the channel appends. The window
#     carries pause and close. Settings, the who's-watching picker and the
#     profile hub end a live window as they open (YieldPip). Kid dialogs do
#     not, deliberately - a child keeps watching small while opening a hold
#     menu - but every one is a KidDialog, so the shape, the poster and the
#     primary row cannot drift between them. A new kid file with a dialog
#     joins the list below.
$pl97 = "app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt"
$ui97 = "app/src/main/java/io/yosemitekids/app/ui"
if (-not (Test-Path $pl97)) { Fail-Guard "$pl97 is gone; guard 97 is blind." }
$pl97Lines = @(Get-Content $pl97 -Encoding UTF8)
# The body from the signature to the first line that closes at four spaces,
# as check.sh's awk takes it.
function Get-Body97([string]$sig) {
    $out = @()
    $on = $false
    foreach ($line in $pl97Lines) {
        if (-not $on -and $line.Contains($sig)) { $on = $true }
        if ($on) {
            $out += $line
            if ($line -match '^    }') { break }
        }
    }
    return ,$out
}
$end97 = Get-Body97 "private fun showEndCard()"
if ($end97.Count -eq 0) { Fail-Guard "showEndCard is gone from $pl97; guard 97 is blind." }
$ask97 = -1; $step97 = -1
for ($k = 0; $k -lt $end97.Count; $k++) {
    if ($ask97 -lt 0 -and $end97[$k].Contains("PlayerPip.atVideoEnd(inPip.value")) { $ask97 = $k }
    if ($step97 -lt 0 -and $end97[$k] -cmatch 'appendToQueue\(|channelCandidates\(|stepQueue\(') { $step97 = $k }
}
if ($ask97 -lt 0 -or ($step97 -ge 0 -and $ask97 -gt $step97)) { Fail-Guard "showEndCard no longer asks PlayerPip.atVideoEnd(inPip.value) before it lines up the next video. A window in the corner would move on through the channel with nobody watching." }
if (-not (($end97 -join "`n").Contains("PlayerPip.mayAutoplay(inPip.value)"))) { Fail-Guard "showEndCard no longer asks PlayerPip.mayAutoplay(inPip.value) before the channel appends its next video. A window that opens during the read would be handed one more." }
$pip97 = (Get-Body97 "private fun pipParams()") -join "`n"
if (-not $pip97.Contains("PlayerPip.actions(")) { Fail-Guard "pipParams no longer builds its actions from PlayerPip.actions: the window loses its pause or its close." }
$pl97Text = $pl97Lines -join "`n"
if (-not $pl97Text.Contains("PIP_EXTRA_CLOSE")) { Fail-Guard "the picture-in-picture window's close action is gone from $pl97." }
if (-not $pl97Text.Contains("fun finishLivePip(")) { Fail-Guard "PlayerActivity.finishLivePip is gone; nothing ends a live window when settings, the picker or the profile hub opens." }
if (-not ((Get-Content "$ui97/Components.kt" -Raw -Encoding UTF8).Contains("PlayerActivity.finishLivePip()"))) { Fail-Guard "YieldPip in Components.kt no longer calls PlayerActivity.finishLivePip(); every screen that yields would yield nothing." }
foreach ($f in @("ProfilePicker", "ProfileHub", "MainActivity")) {
    $code97 = @(Get-Content "$ui97/$f.kt" -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
    if (-not $code97.Contains("YieldPip()")) { Fail-Guard "$f.kt no longer calls YieldPip(): a corner window would ride over it and play on behind it." }
}
foreach ($f in @("HomeScreens", "ChannelShelves", "HomeShelves", "YouScreen", "Tiles", "YosemiteScreen", "PlaylistShelves")) {
    $raw97 = @(Select-String -Path "$ui97/$f.kt" -Encoding UTF8 -CaseSensitive -Pattern '(AlertDialog|ModalBottomSheet)\(' |
        Where-Object { $_.Line -notmatch '^\s*(//|\*)' } |
        ForEach-Object { "$($_.LineNumber):$($_.Line)" })
    if ($raw97.Count -gt 0) { Fail-Guard "$f.kt opens a dialog that is not a KidDialog:`n$($raw97 -join "`n")`nKidDialog carries the shape, the poster and the primary row; a bare AlertDialog has none of them." }
}
$grid97 = @(Get-Content "$ui97/VideoGrid.kt" -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*(//|\*)' -and $_ -cmatch 'AlertDialog\(' }).Count
if ($grid97 -ne 1) { Fail-Guard "VideoGrid.kt has $grid97 AlertDialog calls; only KidDialog's own may remain." }

# 98. A row you can drag is a row you can move without dragging.
#     The pin and home-row editors on both faces reorder by a drag handle,
#     which replaced pairs of arrows: six taps to take a row from sixth to
#     third. A drag is a gesture some parents cannot make - TalkBack, a switch
#     device, a keyboard, a tremor - and the arrows served every one of them.
#     So the handle keeps the moves that need no drag: Move to top, Move up
#     and Move down as accessibility actions on the phone and as the menu a
#     tap or a long press opens there, and on the console as the arrow keys
#     on a focused handle and the menu a click opens. Code lines only: a
#     comment that names a move offers nobody anything.
$ro98 = "app/src/main/java/io/yosemitekids/app/ui/Reorder.kt"
if (-not (Test-Path $ro98)) {
    Fail-Guard "guard 98: $ro98 is gone, so nothing says how the parent editors reorder. Tell the guard where the handle lives now."
} else {
    $ro98Code = @(Get-Content $ro98 -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
    foreach ($label98 in @("Move to top", "Move up", "Move down")) {
        if (-not $ro98Code.Contains("`"$label98`"")) { Fail-Guard "the phone's drag handle no longer offers `"$label98`", so a parent who cannot drag - on TalkBack, a switch device, or with an unsteady hand - cannot make that move." }
    }
    foreach ($need98 in @("CustomAccessibilityAction(", "DropdownMenu(", "onLongClick")) {
        if (-not $ro98Code.Contains($need98)) { Fail-Guard "Reorder.kt no longer builds ${need98}: the handle's moves reach a screen reader as actions and a sighted parent as the menu a tap or a long press opens, and one of those paths is gone." }
    }
}
foreach ($f98 in @("app/src/main/java/io/yosemitekids/app/ui/SettingsPins.kt", "app/src/main/java/io/yosemitekids/app/ui/SettingsHomeRows.kt")) {
    $f98Code = @(Get-Content $f98 -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
    if (-not $f98Code.Contains("ReorderableColumn(")) { Fail-Guard "$f98 no longer reorders through ReorderableColumn, so its rows have lost the drag or the moves that need none." }
}
$pg98 = @(Get-Content "hub/src/main/resources/web/index.html" -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' })
$pg98Text = $pg98 -join "`n"
foreach ($key98 in @("ArrowUp", "ArrowDown")) {
    if (-not $pg98Text.Contains("e.key === `"$key98`"")) { Fail-Guard "the console's drag handle no longer moves a row on $key98, so a parent at a keyboard cannot reorder a pin or a home row." }
}
foreach ($label98 in @("Move to top", "Move up", "Move down")) {
    if (-not $pg98Text.Contains("`"$label98`"")) { Fail-Guard "the console's drag handle no longer offers `"$label98`" in the menu a click opens, so a parent who cannot drag has lost that move." }
}
if (@($pg98 | Where-Object { $_.Contains("dragHandle(") }).Count -lt 3) { Fail-Guard "cardPins and cardRows no longer both build their handles with dragHandle(, so one editor has lost its keyboard and menu moves." }

# 99. A sentence two parent faces draw is built in one place.
#     The walk found one state worded per face, three times over. A kid
#     paused until a grown-up turns it back on read "Paused until midnight"
#     on the phone's own card and on every console page; Playback said
#     "quality auto" on one face and "TVs auto" on the other; the screening
#     tile and the row under it said "Off" twice. Each sentence was built
#     where it was drawn. SettingsLines in :core builds them now, HubWeb
#     ships them in /api/state's lines and words, and both faces draw. Code
#     lines only: a comment that names a call is not the call.
#     (a) SettingsLines declares the five. (b) HubWeb calls each. (c) The
#     phone's ui/*.kt calls each. (d) No ui/*.kt or index.html code line
#     spells a pause state of its own. (e) The console reads state.lines
#     and state.words. It reads hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt
#     and hub/src/main/resources/web/index.html besides.
$sl99 = "core/src/main/kotlin/io/yosemitekids/app/data/SettingsLines.kt"
if (-not (Test-Path $sl99)) {
    Fail-Guard "guard 99: $sl99 is gone, so nothing builds the sentences the phone and the console share. Tell the guard where they went before trusting it."
}
$sl99Code = @(Get-Content $sl99 -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
$hw99Code = @(Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt" -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
$ui99Files = @(Get-ChildItem "app/src/main/java/io/yosemitekids/app/ui" -Filter "*.kt" | ForEach-Object { $_.FullName })
$ui99Code = @($ui99Files | ForEach-Object { Get-Content $_ -Encoding UTF8 } | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
foreach ($fn99 in @("pauseState", "playback", "listing", "screening", "screeningTile")) {
    if (-not $sl99Code.Contains("fun $fn99(")) { Fail-Guard "SettingsLines no longer declares ${fn99}(. Both parent faces draw that sentence; if it moved, move guard 99 with it." }
    if (-not $hw99Code.Contains("SettingsLines.$fn99(")) { Fail-Guard "HubWeb no longer ships SettingsLines.${fn99}( in /api/state, so the console builds that sentence for itself again and the faces drift." }
    if (-not $ui99Code.Contains("SettingsLines.$fn99(")) { Fail-Guard "the phone no longer draws SettingsLines.${fn99}(, so it builds that sentence for itself again and the faces drift." }
}
$own99 = @(@($ui99Files + "hub/src/main/resources/web/index.html") |
    ForEach-Object { Select-String -Path $_ -Pattern '"Paused until' -SimpleMatch -CaseSensitive -Encoding UTF8 } |
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' } |
    ForEach-Object { "$($_.Path):$($_.LineNumber):$($_.Line)" })
if ($own99.Count -gt 0) { Fail-Guard "a parent face spells a pause state of its own:`n$($own99 -join "`n")`nAsk SettingsLines.pauseState; the console reads it from state.lines.pause. The phone's card once said midnight for a pause with no end, because it spelled its own." }
$pg99Code = @(Get-Content "hub/src/main/resources/web/index.html" -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
foreach ($read99 in @("state.lines", "state.words")) {
    if (-not $pg99Code.Contains($read99)) { Fail-Guard "the console no longer reads $read99, so it words the settings for itself again instead of drawing what the hub built from SettingsLines." }
}

# 100. The open-ended pause travels by name, on every route a browser can send it.
#     PAUSE_UNTIL_RESUMED is Long.MAX_VALUE. A browser holds it as
#     9223372036854776000, and org.json reads that back as a BigInteger whose
#     long value wraps to -9223372036854775616. So every console edit that
#     sent a kid's limits back - a rename, an age, a rule - lifted each
#     open-ended pause a phone had set, stamped the lift and pushed it to
#     every device. Now the console is handed pausedOpen instead of the
#     number, the patch path turns it back into the sentinel and keeps what
#     is stored for a number no Long can hold, and a pause is set through
#     /api/pause with {open: true}, the shape /api/devices already took.
#     Code lines only. (a) HubWeb names pausedOpen on the way out and the
#     way in. (b) HubServer reads open by name on both pause routes and
#     answers /api/pause. (c) The console posts /api/pause and reads or
#     writes no kid's or family's pausedUntil (a device's, read only, is
#     dev.pausedUntil). It reads hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt
#     and hub/src/main/resources/web/index.html besides.
$hw100 = @(Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt" -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' })
if (@($hw100 | Where-Object { $_.Contains('"pausedOpen"') }).Count -lt 2) { Fail-Guard "HubWeb no longer names pausedOpen both on the way out and on the way in, so the console is handed Long.MAX_VALUE as a number again and sends it back as one that wraps negative." }
$srv100 = @(Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt" -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' })
if (@($srv100 | Where-Object { $_.Contains('optBoolean("open"') }).Count -lt 2) { Fail-Guard "a pause route on the hub no longer reads open by name, and the open-ended pause cannot travel as a number." }
if (-not (($srv100 -join "`n").Contains('"/api/pause"'))) { Fail-Guard "HubServer no longer answers /api/pause, so the console cannot turn a kid's or the family's watching off until a grown-up turns it back on." }
$pg100 = @(Get-Content "hub/src/main/resources/web/index.html" -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' })
if (-not (($pg100 -join "`n").Contains('"/api/pause"'))) { Fail-Guard "the console no longer posts /api/pause, so its pause goes back through a patch of the limits and the open-ended one through a number." }
$echo100 = @(Select-String -Path "hub/src/main/resources/web/index.html" -Pattern 'pausedUntil' -SimpleMatch -CaseSensitive -Encoding UTF8 | Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' -and -not $_.Line.Contains('dev.pausedUntil') } | ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
if ($echo100.Count -gt 0) { Fail-Guard "the console reads or writes a kid's or the family's pausedUntil again:`n$($echo100 -join "`n")`nRead state.lines.pause and post /api/pause; the number cannot survive a browser." }

# 101. One icon set, and every face draws from it.
#     The tabs were a house, a television and a smiling face from the emoji
#     font on a tablet, and Material glyphs on the phone and the television
#     that the browser could not draw at all, so one tab bar was two pictures.
#     The shapes live in IconSet in :core now. YosemiteIcons builds every
#     vector from it, and kid-tokens.css carries each one as a --yk-icon-*
#     mask the page tints with its own text colour, as Compose's Icon tints.
#     (a) the set exists; (b) the stylesheet writes every name in it; (c)
#     Icons.kt states no path of its own; (d) no kid-facing screen (guard 36's
#     set) borrows a material-icons-core glyph - the parent's screens still
#     may, because no other face draws them; (e) the kid page draws no emoji
#     and no arrow as text, comments included, since an emoji is a different
#     picture in every font; (f) every icon the kid page or the console names
#     is in the set; (g) the console's row handle is IconSet's drag-handle,
#     the shape Reorder.kt draws, so a parent grips one shape on both faces.
#     It reads hub/src/main/resources/web/kid.html and
#     hub/src/main/resources/web/index.html besides.
$iconSet101 ="core/src/main/kotlin/io/yosemitekids/app/ui/IconSet.kt"
if (-not ((Test-Path $iconSet101) -and (Select-String -Path $iconSet101 -Pattern '^object IconSet' -CaseSensitive -Quiet))) {
    Fail-Guard "object IconSet is gone from $iconSet101; guard 101 is blind and each face is free to draw its own icons again."
}
$iconSetText101 = [IO.File]::ReadAllText((Resolve-Path $iconSet101).Path, [Text.Encoding]::UTF8)
if (-not ((Get-Content core/src/main/kotlin/io/yosemitekids/app/ui/KidTokensCss.kt -Raw -Encoding UTF8).Contains('for (name in IconSet.names)'))) {
    Fail-Guard "KidTokensCss no longer writes every IconSet name into kid-tokens.css; the browser would draw an empty square where the other faces draw an icon."
}
$own101 = @(Select-String -Path app/src/main/java/io/yosemitekids/app/ui/Icons.kt -Encoding UTF8 -Pattern '"[Mm][0-9.]' -CaseSensitive |
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' } | ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
if ($own101.Count -gt 0) {
    Fail-Guard "Icons.kt draws a shape of its own:`n$($own101 -join "`n")`nPut the path in IconSet (core) and bind it by name, or the browser cannot draw it."
}
$kidFiles101 = @(Get-ChildItem app/src/main/java/io/yosemitekids/app/ui/*.kt |
    Where-Object { $_.Name -notmatch '^(Theme|KidTokens|Icons|Settings[A-Za-z]*|KidsSettings|StatsScreen|SyncActivityScreen|DigestScreen)\.kt$' })
foreach ($f in $kidFiles101) {
    $mat101 = @(Select-String -Path $f.FullName -Encoding UTF8 -CaseSensitive -Pattern 'Icons[.](Filled|Default|Outlined|Rounded|Sharp|TwoTone|AutoMirrored)[.]' |
        Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' } | ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
    if ($mat101.Count -gt 0) {
        Fail-Guard "a Material icon on a kid-facing screen in app/src/main/java/io/yosemitekids/app/ui/$($f.Name):`n$($mat101 -join "`n")`nDraw it from YosemiteIcons (IconSet in :core), the set the browser draws too."
    }
}
$kidText101 = [IO.File]::ReadAllText((Resolve-Path $kidPage).Path, [Text.Encoding]::UTF8)
# The same ranges as the bash half's UTF-8 bytes: F0 9F is U+1F000-1FFFF (a
# surrogate pair here), E2 86-87 is U+2180-21FF, E2 98-9E is U+2600-27BF.
$pict101 = @(($kidText101 -split "`n") | Select-String -Pattern '[\uD83C-\uD83F][\uDC00-\uDFFF]|[\u2180-\u21FF\u2600-\u27BF]' |
    ForEach-Object { "$($_.LineNumber): $($_.Line.Trim())" })
if ($pict101.Count -gt 0) {
    Fail-Guard "the kid page draws an emoji or an arrow as text:`n$($pict101 -join "`n")`nChrome is an icon from IconSet: icon(`"name`") in script, or a span.icon with --i: var(--yk-icon-name) in markup."
}
$names101 = @([regex]::Matches($kidText101, 'icon\("([a-z-]+)"\)|--yk-icon-([a-z][a-z-]*)') |
    ForEach-Object { if ($_.Groups[1].Success) { $_.Groups[1].Value } else { $_.Groups[2].Value } } | Sort-Object -Unique)
foreach ($n in $names101) {
    if ($iconSetText101 -notmatch ('(?m)^\s*"' + [regex]::Escape($n) + '" to ')) {
        Fail-Guard "the kid page draws the icon `"$n`", which IconSet does not have; kid-tokens.css carries no --yk-icon-$n, so the page would draw an empty square."
    }
}
$hubText101 = [IO.File]::ReadAllText((Resolve-Path "hub/src/main/resources/web/index.html").Path, [Text.Encoding]::UTF8)
$consoleNames101 = @([regex]::Matches($hubText101, '--yk-icon-([a-z][a-z-]*)') | ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique)
foreach ($n in $consoleNames101) {
    if ($iconSetText101 -notmatch ('(?m)^\s*"' + [regex]::Escape($n) + '" to ')) {
        Fail-Guard "the console draws the icon `"$n`", which IconSet does not have; kid-tokens.css carries no --yk-icon-$n, so the console would draw a solid square where the phone draws the icon."
    }
}
$hubCode101 = (($hubText101 -split "`n") | Where-Object { $_ -notmatch '^\s*(//|\*|/\*)' }) -join "`n"
if (-not $hubCode101.Contains('mask: var(--yk-icon-drag-handle)')) {
    Fail-Guard "the console's row handle no longer draws IconSet's drag-handle (mask: var(--yk-icon-drag-handle)), so a parent grips one shape on the phone and another in the browser."
}

# 102. A kid's lists travel on one wire, and the hub is a peer on it.
#     A browser's favourites were hub-local: /watchstate was on the hub's
#     DEVICE_ONLY list, so a heart on a tablet never reached the television
#     and a television's never reached the tablet. The hub now answers the
#     route through the wire the devices already speak, and the danger is a
#     second spelling of it - a renamed key on one side is a heart that stops
#     travelling with no error anywhere - or a second merge.
#     (a) WatchStateWire in :crawl encodes and decodes; (b) the payload's own
#     keys are spelled nowhere in app or hub code; (c) WatchSync and
#     HubWatchState both go through it; (d) the hub's lists merge through
#     SavedListStore.merge, and Up next is never on the wire; (e) a
#     television trades with its hub on its own sweep, with no phone in the
#     room.
$wire102 = "crawl/src/main/kotlin/io/yosemitekids/app/data/WatchStateWire.kt"
if (-not ((Test-Path $wire102) -and (Select-String -Path $wire102 -SimpleMatch 'fun encode(' -CaseSensitive -Quiet) -and (Select-String -Path $wire102 -SimpleMatch 'fun decode(' -CaseSensitive -Quiet))) {
    Fail-Guard "WatchStateWire.kt no longer declares encode and decode; guard 102 is blind and each face is free to spell the watch-state payload its own way."
}
$keys102 = @(Get-ChildItem app/src/main, hub/src/main -Recurse -Filter *.kt |
    Select-String -Encoding UTF8 -CaseSensitive -Pattern '"(profilesState|watchLaterRemoved|channelsRemoved)"' |
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' } | ForEach-Object { "$($_.Path):$($_.LineNumber): $($_.Line.Trim())" })
if ($keys102.Count -gt 0) {
    Fail-Guard "the watch-state payload is spelled outside WatchStateWire:`n$($keys102 -join "`n")`nEncode and decode through WatchStateWire in :crawl, the one spelling a phone, a television and the hub share."
}
foreach ($f102 in @("app/src/main/java/io/yosemitekids/app/data/WatchSync.kt", "hub/src/main/kotlin/io/yosemitekids/hub/HubWatchState.kt")) {
    if (-not ((Test-Path $f102) -and (Select-String -Path $f102 -SimpleMatch 'WatchStateWire.encode(' -CaseSensitive -Quiet) -and (Select-String -Path $f102 -SimpleMatch 'WatchStateWire.decode(' -CaseSensitive -Quiet))) {
        Fail-Guard "$f102 does not encode and decode through WatchStateWire; a hand-written parser of the payload is how a heart silently stops travelling."
    }
}
if (-not (Select-String -Path hub/src/main/kotlin/io/yosemitekids/hub/HubSavedLists.kt -SimpleMatch '.merge(' -CaseSensitive -Quiet)) {
    Fail-Guard "HubSavedLists no longer merges a peer's list through SavedListStore.merge; a second merge is a removal that resurrects on a schedule nobody can reproduce."
}
$queue102 = @(Select-String -Path hub/src/main/kotlin/io/yosemitekids/hub/HubWatchState.kt, $wire102 -Encoding UTF8 -CaseSensitive -Pattern 'QUEUE|QueueStore' |
    Where-Object { $_.Line -notmatch '^\s*(//|\*|/\*)' } | ForEach-Object { "$($_.Path):$($_.LineNumber): $($_.Line.Trim())" })
if ($queue102.Count -gt 0) {
    Fail-Guard "Up next is on the watch-state wire:`n$($queue102 -join "`n")`nThe queue is tonight, on this screen; it stays with the face that made it."
}
if (-not (Select-String -Path app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt -SimpleMatch 'WatchSync.exchange(' -CaseSensitive -Quiet)) {
    Fail-Guard "ConfigSync no longer calls WatchSync.exchange: a television no longer trades watch state with its hub, so a browser's hearts reach it only when a phone is open in the room."
}

# 105. A device answers from one route table, and only the table's open routes come before the token.
#     (Same paragraph as check.sh: every route is a LanServer.Route that says
#     whether it is open; handle() frames and bounds a request and applies the
#     one gate between the open routes and the rest; serve() answers, and
#     LanRouteTest states the open set. (a) handle() looks the request up in
#     Route; (b) the one `path ==` left in LanServer.kt is the body cap; (c)
#     one gate, after the open routes and before the rest, and ex.serve
#     called exactly twice: under the exact open test, and after the gate;
#     (d) the test.)
# Case-sensitive throughout (.Contains, -cmatch), as grep is.
$lanSrvPath105 = "app/src/main/java/io/yosemitekids/app/data/LanServer.kt"
$lanSrv105 = @(if (Test-Path $lanSrvPath105) { Get-Content $lanSrvPath105 })
$h105s = -1; $h105e = -1
for ($i = 0; $i -lt $lanSrv105.Count; $i++) {
    if ($h105s -lt 0) { if ($lanSrv105[$i].StartsWith('    private fun handle(client: Socket)')) { $h105s = $i } }
    if ($h105s -ge 0 -and $lanSrv105[$i] -cmatch '^    \}\s*$') { $h105e = $i; break }
}
if ($h105s -lt 0 -or $h105e -lt 0) { Fail-Guard "guard 105 cannot find LanServer.handle in $lanSrvPath105; it is blind." }
$handle105 = @($lanSrv105[$h105s..$h105e])
#    (a)
if (-not (($handle105 -join "`n").Contains('Route.of(method, path)'))) {
    Fail-Guard "LanServer.handle no longer looks the request up in LanServer.Route. Every route is declared there with whether it answers before the token; a branch in handle() is a route nobody declared."
}
#    (b)
$stray105 = @($lanSrv105 | Where-Object { $_.Contains('path == "/') -and -not $_.Contains('val bodyCap = if (path == "/index")') -and $_ -cnotmatch '^\s*(//|\*|/\*)' })
if ($stray105.Count -gt 0) {
    Fail-Guard "LanServer.kt answers a path outside LanServer.Route: $(($stray105 | ForEach-Object { $_.Trim() }) -join '; '). Declare it as a Route entry - open = false unless it is the nudge or the pairing door - and give it an arm in serve(), behind the one token check."
}
#    (c)
$gate105 = -1; $open105 = -1; $rest105 = -1
for ($j = 0; $j -lt $handle105.Count; $j++) {
    if ($gate105 -lt 0 -and $handle105[$j].Contains('if (reqToken == null || !pairingStore.isApproved(reqToken))')) { $gate105 = $j }
    if ($open105 -lt 0 -and $handle105[$j].Contains('route.open')) { $open105 = $j }
    if ($rest105 -lt 0 -and $handle105[$j].Contains('else ex.serve(route)')) { $rest105 = $j }
}
$nGate105 = @($lanSrv105 | Where-Object { $_.Contains('!pairingStore.isApproved(reqToken)') }).Count
$exact105 = -1; $serves105 = @()
for ($j = 0; $j -lt $handle105.Count; $j++) {
    if ($exact105 -lt 0 -and $handle105[$j] -ceq '        if (route != null && route.open) {') { $exact105 = $j }
    if ($handle105[$j].Contains('ex.serve(') -and $handle105[$j] -cnotmatch '^\s*(//|\*|/\*)') { $serves105 += $j }
}
$servesOk105 = $exact105 -ge 0 -and $open105 -eq $exact105 -and $serves105.Count -eq 2 -and $serves105[0] -eq ($exact105 + 1) -and $serves105[1] -eq $rest105
if ($nGate105 -ne 1 -or $gate105 -lt 0 -or $open105 -lt 0 -or $rest105 -lt 0 -or $open105 -ge $gate105 -or $gate105 -ge $rest105 -or -not $servesOk105) {
    Fail-Guard "LanServer.handle must serve the Route.open routes (ex.serve on the line under if (route != null && route.open) {), then check the token on one line (if (reqToken == null || !pairingStore.isApproved(reqToken))), then serve the rest (else ex.serve(route)) - in that order, once each, and call ex.serve nowhere else. Any other order answers an authenticated route before the token, or leaves a second gate a reader will trust instead of the first."
}
#    (d)
$routeTest105 = "app/src/test/java/io/yosemitekids/app/LanRouteTest.kt"
if (-not (Test-Path $routeTest105) -or -not ((Get-Content $routeTest105 -Raw).Contains('Route.entries'))) {
    Fail-Guard "$routeTest105 is missing or no longer reads Route.entries. Which routes answer before the token is a value, and a test states it."
}

# 106. How often both faces check, and how long a resolved stream lives, are each written once.
#     (Same paragraph as check.sh: SyncCadence holds fifteen and five minutes,
#     PlaybackCache a stream's twenty, WarmPace's pull window is the extractor
#     memo's own constant, and nothing restates them. Code lines only.)
# Case-sensitive throughout (.Contains, -cmatch), as grep is.
$cmt106 = '^\s*(//|[*]|/[*])'
$cadMiss = @()
foreach ($f106 in @("app/src/main/java/io/yosemitekids/app/data/ConfigSyncWorker.kt", "app/src/main/java/io/yosemitekids/app/data/IndexCrawlWorker.kt", "hub/src/main/kotlin/io/yosemitekids/hub/HubCrawl.kt", "hub/src/main/kotlin/io/yosemitekids/hub/HubMaster.kt")) {
    $code106 = @(if (Test-Path $f106) { Get-Content $f106 | Where-Object { $_ -cnotmatch $cmt106 } })
    if ($code106.Count -eq 0) { $cadMiss += "guard 106 cannot read $f106; it is blind" }
    if (@($code106 | Where-Object { $_.Contains("SyncCadence.BACKSTOP_MS") }).Count -eq 0) { $cadMiss += "$f106 does not read SyncCadence.BACKSTOP_MS" }
    $own106 = @($code106 | Where-Object { $_ -cmatch '(^|[^0-9])15L? *[*] *60|[(]15L?, *TimeUnit|toMillis[(]15[)]|(^|[^0-9_])900_?000([^0-9_]|$)' })
    if ($own106.Count -gt 0) { $cadMiss += "$f106 spells fifteen minutes itself: $(($own106 | ForEach-Object { $_.Trim() }) -join ' | ')" }
}
$vm106 = @(Get-Content "app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt" | Where-Object { $_ -cnotmatch $cmt106 })
if (@($vm106 | Where-Object { $_.Contains("delay(SyncCadence.IN_APP_MS)") }).Count -eq 0) { $cadMiss += "MainViewModel.kt's in-app sweep does not wait SyncCadence.IN_APP_MS" }
$stream106 = @(Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubStream.kt" | Where-Object { $_ -cnotmatch $cmt106 })
if (@($stream106 | Where-Object { $_.Contains("URL_TTL_MS = PlaybackCache.TTL_MS") }).Count -eq 0) { $cadMiss += "HubStream.kt restates a stream's lifetime instead of reading PlaybackCache.TTL_MS" }
$ttl106 = @($stream106 | Where-Object { $_ -cmatch '(^|[^0-9])20L? *[*] *60' })
if ($ttl106.Count -gt 0) { $cadMiss += "HubStream.kt restates a stream's lifetime: $(($ttl106 | ForEach-Object { $_.Trim() }) -join ' | ')" }
$warm106 = @(Get-Content "crawl/src/main/kotlin/io/yosemitekids/app/data/WarmPace.kt" | Where-Object { $_ -cnotmatch $cmt106 })
if (@($warm106 | Where-Object { $_.Contains("PULL_FRESH_MS = YouTubeRepository.INFO_TTL_MS") }).Count -eq 0) { $cadMiss += "WarmPace.kt's pull window is not the extractor memo's own constant" }
if ($cadMiss.Count -gt 0) {
    Fail-Guard "a cadence is written twice: $($cadMiss -join '; '). SyncCadence.BACKSTOP_MS is the one fifteen minutes and SyncCadence.IN_APP_MS the one five; PlaybackCache.TTL_MS is the one stream lifetime. Read them; never restate them."
}

# 107. A document a store reads back is written whole one way: AtomicWrite.
#     (Same paragraph as check.sh: (a) AtomicWrite keeps its fsync and its
#     atomic move; (b) nothing else renames or moves a file - File.moveOver is
#     the move for a file already written whole; (c) nothing else names a .tmp
#     sibling; (d) nothing in :app, :crawl or :hub writes a file whole with
#     writeText but DataDir's write probe. Code lines only.)
# Case-sensitive throughout (.Contains, -CaseSensitive), as grep is.
$cmt107 = '^\s*(//|[*]|/[*])'
$aw107 = "crawl/src/main/kotlin/io/yosemitekids/app/data/AtomicWrite.kt"
$awMiss = @()
if (Test-Path $aw107) {
    $awCode = (Get-Content $aw107 | Where-Object { $_ -cnotmatch $cmt107 }) -join "`n"
    if (-not $awCode.Contains("fd.sync()")) { $awMiss += "$aw107 no longer syncs the bytes before the move" }
    if (-not $awCode.Contains("ATOMIC_MOVE")) { $awMiss += "$aw107 no longer asks for an atomic move" }
} else { $awMiss += "$aw107 is gone" }
$kt107 = @(Get-ChildItem app/src/main, core/src/main, crawl/src/main, hub/src/main/kotlin -Recurse -File -Filter *.kt | Where-Object { $_.Name -ne "AtomicWrite.kt" })
#    (b)
$moves107 = @($kt107 | Select-String -CaseSensitive -Pattern 'renameTo[(]|Files[.]move[(]|ATOMIC_MOVE' | Where-Object { $_.Line -cnotmatch $cmt107 })
if ($moves107.Count -gt 0) { $awMiss += "something renames a file outside AtomicWrite: $(($moves107 | ForEach-Object { "$($_.Path):$($_.LineNumber)" }) -join ', ')" }
#    (c)
$temps107 = @($kt107 | Select-String -CaseSensitive -Pattern '[.]tmp"' | Where-Object { $_.Line -cnotmatch $cmt107 })
if ($temps107.Count -gt 0) { $awMiss += "something names a temp file outside AtomicWrite: $(($temps107 | ForEach-Object { "$($_.Path):$($_.LineNumber)" }) -join ', ')" }
#    (d)
$whole107 = @(Get-ChildItem app/src/main, crawl/src/main, hub/src/main/kotlin -Recurse -File -Filter *.kt | Select-String -CaseSensitive -Pattern '[.]writeText[(]' | Where-Object { $_.Line -cnotmatch $cmt107 -and -not ($_.Path -like '*DataDir.kt' -and $_.Line -cmatch '^\s*probe[.]writeText[(]') })
if ($whole107.Count -gt 0) { $awMiss += "something writes a file whole outside AtomicWrite: $(($whole107 | ForEach-Object { "$($_.Path):$($_.LineNumber)" }) -join ', ')" }
if ($awMiss.Count -gt 0) {
    Fail-Guard "a file is written past AtomicWrite: $($awMiss -join '; '). Use File.writeAtomically, or File.moveOver for a file already written whole. A torn document reads as an empty family, never as an error."
}

# 108. config.json reaches disk through one core, on both faces.
#     (Same paragraph as check.sh: (a) ConfigFile strips the key in one
#     place, writes the file in one place, and keeps damaged bytes aside; (b)
#     ConfigStore and HubStore hold their file through ConfigFile and never
#     write, strip or merge it themselves; (c) nothing else in :app, :crawl or
#     :hub opens config.json, by its name or through DeviceStores.CONFIG. It
#     replaces the unnumbered writer count, whose
#     -SimpleMatch pattern held a backslash and so matched nothing. Code
#     lines only.)
# Case-sensitive throughout (.Contains, -cmatch, -CaseSensitive), as grep is.
$cmt108 = '^\s*(//|[*]|/[*])'
$cf108 = "crawl/src/main/kotlin/io/yosemitekids/app/data/ConfigFile.kt"
$cfMiss = @()
if (Test-Path $cf108) {
    $cfCode = @(Get-Content $cf108 | Where-Object { $_ -cnotmatch $cmt108 })
    if (@($cfCode | Where-Object { $_.Contains("ConfigJson.stripSecrets(") }).Count -ne 1) { $cfMiss += "$cf108 must strip the key in exactly one place" }
    if (@($cfCode | Where-Object { $_.Contains("file.writeAtomically(") }).Count -ne 1) { $cfMiss += "$cf108 must write config.json in exactly one place" }
    if (@($cfCode | Where-Object { $_.Contains("keepUnreadable") }).Count -eq 0) { $cfMiss += "$cf108 no longer keeps damaged bytes aside" }
} else { $cfMiss += "$cf108 is gone" }
#    (b)
foreach ($f108 in @("app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt", "hub/src/main/kotlin/io/yosemitekids/hub/HubStore.kt")) {
    $code108 = @(if (Test-Path $f108) { Get-Content $f108 | Where-Object { $_ -cnotmatch $cmt108 } })
    if ($code108.Count -eq 0) { $cfMiss += "guard 108 cannot read $f108; it is blind" }
    if (@($code108 | Where-Object { $_.Contains("ConfigFile(") }).Count -eq 0) { $cfMiss += "$f108 does not hold its file through ConfigFile" }
    $own108 = @($code108 | Where-Object { $_ -cmatch 'writeAtomically[(]|stripSecrets[(]|ConfigMerge[.]merge[(]' })
    if ($own108.Count -gt 0) { $cfMiss += "$f108 reaches config.json past ConfigFile: $(($own108 | ForEach-Object { $_.Trim() }) -join ' | ')" }
}
#    (c)
$opened108 = @(Get-ChildItem app/src/main, crawl/src/main, hub/src/main/kotlin -Recurse -File -Filter *.kt | Where-Object { $_.FullName.Replace("\", "/") -notlike "*/app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt" -and $_.FullName.Replace("\", "/") -notlike "*/hub/src/main/kotlin/io/yosemitekids/hub/HubStore.kt" } | Select-String -CaseSensitive -Pattern 'File[(].*"config[.]json' | Where-Object { $_.Line -cnotmatch $cmt108 })
if ($opened108.Count -gt 0) { $cfMiss += "something else opens config.json: $(($opened108 | ForEach-Object { "$($_.Path):$($_.LineNumber)" }) -join ', ')" }
$row108 = @(Get-ChildItem app/src/main -Recurse -File -Filter *.kt | Where-Object { $_.Name -ne 'DeviceStores.kt' -and $_.FullName.Replace("\", "/") -notlike "*/app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt" } | Select-String -CaseSensitive -Pattern 'DeviceStores[.]CONFIG\b' | Where-Object { $_.Line -cnotmatch $cmt108 })
if ($row108.Count -gt 0) { $cfMiss += "something else opens config.json through DeviceStores.CONFIG: $(($row108 | ForEach-Object { "$($_.Path):$($_.LineNumber)" }) -join ', ')" }
if ($cfMiss.Count -gt 0) {
    Fail-Guard "config.json is reached past its one core: $($cfMiss -join '; '). Every write goes through ConfigFile.commit: one strip, one atomic write, damaged bytes kept as config.json.unreadable."
}

# 103. A television draws inside its safe band, and a row arrives whole or not at all.
#     Five per cent of a panel on every side may be off the glass on a set
#     that overscans, and the family that owns it has no way to say so: on a
#     960 x 540 dp panel that is 48 dp across and 27 dp down - TV_SAFE_H and
#     TV_SAFE_V in FormFactor.kt, held to the arithmetic by ChannelsScreenTest.
#     The rule was written before as a 33 dp TV_SAFE_GUTTER (the handoff's
#     720p figure, 3.4 per cent) and the rail was drawn 10.5 dp from the left
#     edge regardless. A surface may run to the edge; marks, words and
#     anything the remote lands on may not. check.sh carries the long reason.
$tvFf = "app/src/main/java/io/yosemitekids/app/ui/FormFactor.kt"
$tvFfText = Get-Content $tvFf -Raw
foreach ($decl in @("val TV_SAFE_H", "val TV_SAFE_V")) {
    if (-not $tvFfText.Contains($decl)) { Fail-Guard "$tvFf no longer declares $decl; guard 103 is blind. The television's safe band is decided there, once." }
}
#     (a) THE PAGE HOST. Each inset names a TV_ constant on the television.
$tvHost = "app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt"
$tvHostLines = Get-Content $tvHost
foreach ($side in @("start", "end", "top", "bottom")) {
    $line = $tvHostLines | Where-Object { $_ -cmatch "^\s*$side = if \(phone\)" } | Select-Object -First 1
    if (-not $line) { Fail-Guard "guard 103 found no '$side = if (phone)' page inset in $tvHost; it is blind. The ten-foot page's margins are decided there." }
    $tvArm = $line.Substring($line.IndexOf("else ") + 5)
    if (($tvArm -cnotmatch "TV_[A-Z_]+") -or ($tvArm -match "[0-9]\.?[0-9]*\.dp")) {
        Fail-Guard "the television page's $side inset is spelled as a number in ${tvHost}:`n$line`nName it from FormFactor.kt (TV_PAGE_GUTTER, TV_BESIDE_RAIL, TV_SAFE_V) so the safe band is decided in one place."
    }
}
#     (b) THE RAIL.
$tvRailText = Get-Content "app/src/main/java/io/yosemitekids/app/ui/TvNavRail.kt" -Raw
foreach ($want in @("start = TV_SAFE_H", "top = TV_SAFE_V", "bottom = TV_SAFE_V")) {
    if (-not $tvRailText.Contains($want)) { Fail-Guard "TvNavRail.kt no longer insets the rail's contents with '$want'. On a set that overscans, a rail drawn closer than that has its mark and its stops off the glass." }
}
#     (c) THE PLAYER'S CHROME and (d) THE PICKER'S DOOR.
$tvPlayer = "app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt"
$tvPlayerText = Get-Content $tvPlayer -Raw
if ($tvPlayerText -cnotmatch "val edge = if \(isTv\) TV_SAFE_H") { Fail-Guard "the player's chrome no longer takes its side margin from TV_SAFE_H on a television (val edge in $tvPlayer)." }
if (([regex]::Matches($tvPlayerText, "vertical = if \(isTv\) TV_SAFE_V")).Count -lt 2) { Fail-Guard "the player's top and bottom chrome rows no longer take their vertical margin from TV_SAFE_V on a television ($tvPlayer)." }
if (($tvPlayerText -cnotmatch "end = if \(isTv\) TV_SAFE_H") -or ($tvPlayerText -cnotmatch "top = if \(isTv\) TV_SAFE_V")) { Fail-Guard "the player's countdown chip no longer sits inside the safe band on a television ($tvPlayer)." }
$tvPicker = "app/src/main/java/io/yosemitekids/app/ui/ProfilePicker.kt"
$tvPickerText = Get-Content $tvPicker -Raw
if (($tvPickerText -cnotmatch "end = if \(formFactor\.isTv\) TV_SAFE_H") -or ($tvPickerText -cnotmatch "top = if \(formFactor\.isTv\) TV_SAFE_V")) { Fail-Guard "the picker's door to parent settings no longer sits inside the safe band on a television ($tvPicker)." }
#     (e) A ROW ARRIVES WHOLE: every page a child browses on a television
#         settles a whole shelf at the lead line (TvScroll.kt).
$tvScroll = "app/src/main/java/io/yosemitekids/app/ui/TvScroll.kt"
if (-not (Test-Path $tvScroll)) { Fail-Guard "$tvScroll is gone; guard 103 is blind. How a television page settles a row lives there." }
$tvScrollText = Get-Content $tvScroll -Raw
foreach ($decl in @("fun shelfSnapDistance(", "class TvShelfSnap", "provides TvRowPivot")) {
    if (-not $tvScrollText.Contains($decl)) { Fail-Guard "$tvScroll no longer has '$decl'. The snap, its pure arithmetic and the row glide inside a shelf are one design." }
}
foreach ($f in @("HomeShelves", "ChannelShelves", "VideoGrid", "YouScreen", "PlaylistShelves")) {
    $p = "app/src/main/java/io/yosemitekids/app/ui/$f.kt"
    $code = @(Get-Content $p | Where-Object { $_.Trim() -notmatch '^(//|\*|/\*)' }) -join "`n"
    if (-not $code.Contains("TvSnapContainer(")) { Fail-Guard "$f.kt draws a television page that does not settle a row whole (no TvSnapContainer). Without it the row above the focus is left cut through its art (build/shots/tv-03)." }
}

# 104. Nothing a child reads moves on its own.
#     A focused title on the television scrolled sideways (basicMarquee), and
#     a five-year-old cannot pause a marquee: mid-scroll it read "ckiest
#     Animals | SciSho" (build/shots/tv-03). A name or a title that does not
#     fit ends in an ellipsis on every face, and the whole of it is on the
#     player's title line. Comment lines are skipped, so a comment may say why.
$marq = @(Get-ChildItem -Path app/src/main -Recurse -File -Filter *.kt | Select-String -CaseSensitive -Pattern 'basicMarquee|\.marquee\(' | Where-Object { $_.Line.Trim() -notmatch '^(//|\*|/\*)' })
if ($marq.Count -gt 0) {
    Fail-Guard "text that scrolls on its own. A child cannot pause a marquee, and mid-scroll it reads as half a word; end the line in an ellipsis through TileName in Tiles.kt. Found:`n$(($marq | ForEach-Object { "$($_.Path):$($_.LineNumber): $($_.Line.Trim())" }) -join "`n")"
}
$stillPage = "hub/src/main/resources/web/kid.html"
$stillCode = [regex]::Replace((Get-Content $stillPage -Raw), '(?s)/\*.*?\*/', '')
$stillCode = [regex]::Replace($stillCode, '(?s)<!--.*?-->', '')
$stillCode = (($stillCode -split "`n") | Where-Object { $_ -notmatch '^\s*//' }) -join "`n"
if (-not $stillCode.Trim()) { Fail-Guard "guard 104 read nothing out of $stillPage once its comments were taken out; it is blind." }
if ($stillCode -match '(?i)marquee') { Fail-Guard "kid.html scrolls text on its own (a marquee). The browser ends a long title in an ellipsis; keep it that way." }
$stillTiles = "app/src/main/java/io/yosemitekids/app/ui/Tiles.kt"
$tileName = [regex]::Match((Get-Content $stillTiles -Raw), '(?s)fun TileName\(.*?\r?\n\}\r?\n').Value
if (-not $tileName) { Fail-Guard "$stillTiles no longer declares TileName; guard 104 is blind. It is the one way a tile names its subject." }
if (-not $tileName.Contains("TextOverflow.Ellipsis")) { Fail-Guard "TileName in $stillTiles no longer ends a line that does not fit in an ellipsis." }

# 109. A door that counts attempts counts with one window.
#     (Same paragraph as check.sh: six throttles in three shapes became
#     RateWindow, with escalation and keys as options; GuessLock is the other
#     shape on purpose. The device's two arms are read out of LanServer's
#     route table to the next arm, as guard 89 reads the pairing arm.)
$cmt109 = '^[ \t]*(//|[*]|/[*])'
$rwMiss = @()
if (-not (Test-Path "core/src/main/kotlin/io/yosemitekids/app/data/RateWindow.kt")) { $rwMiss += "core/src/main/kotlin/io/yosemitekids/app/data/RateWindow.kt is gone" }
if (Test-Path "hub/src/main/kotlin/io/yosemitekids/hub/HubRate.kt") { $rwMiss += "HubRate.kt is back" }
$decks109 = @(Get-ChildItem app/src/main, core/src/main, crawl/src/main, hub/src/main/kotlin -Recurse -File -Filter *.kt | Where-Object { $_.Name -ne "RateWindow.kt" } | Select-String -CaseSensitive -SimpleMatch "ArrayDeque<Long>" | Where-Object { $_.Line -notmatch $cmt109 })
if ($decks109.Count -gt 0) { $rwMiss += "something hand-rolls a sliding window: $(($decks109 | ForEach-Object { "$($_.Path):$($_.LineNumber)" }) -join ', ')" }
$lan109 = @(Get-Content "app/src/main/java/io/yosemitekids/app/data/LanServer.kt")
function Get-Arm109([string]$start) {
    $s = -1; $e = -1
    for ($i = 0; $i -lt $lan109.Count; $i++) {
        if ($s -lt 0) { if ($lan109[$i].Contains($start)) { $s = $i }; continue }
        if ($lan109[$i] -cmatch '^            Route\.' -or $lan109[$i] -cmatch '^        \}') { $e = $i; break }
    }
    if ($s -lt 0 -or $e -lt 0) { return "" }
    return ($lan109[$s..($e - 1)] -join "`n")
}
$nudge109 = Get-Arm109 'Route.POST_SYNC_NOW ->'
$pair109 = Get-Arm109 'Route.POST_PAIR_REQUEST ->'
if (-not $nudge109 -or -not $pair109) { $rwMiss += "guard 109 cannot find the POST_SYNC_NOW or POST_PAIR_REQUEST arm in LanServer.kt; it is blind" }
else {
    if (-not $nudge109.Contains("syncNudges.allows(")) { $rwMiss += "the /sync-now arm no longer counts callers with its RateWindow (syncNudges.allows)" }
    if (-not $pair109.Contains("pairRequests.allows(")) { $rwMiss += "the /pair-request arm no longer counts callers with its RateWindow (pairRequests.allows)" }
}
$lanText109 = $lan109 -join "`n"
foreach ($w in @("RateWindow(1, SYNC_NUDGE_MIN_GAP_MS", "RateWindow(1, PAIR_REQUEST_MIN_GAP_MS")) { if (-not $lanText109.Contains($w)) { $rwMiss += "LanServer.kt has no '$w'" } }
if ($rwMiss.Count -gt 0) { Fail-Guard "a door counts attempts its own way: $($rwMiss -join '; '). Count with RateWindow (:core) - or GuessLock for wrong answers to a guessable secret." }

# 110. A short code is minted and redeemed by one machine.
#     (Same paragraph as check.sh: the enrolment code and the claim code are
#     one machine - mint, sweep, cap, redeem once, burn a try on every live
#     code - and CodeBook is it; the try count is the part a second copy
#     cannot avoid spelling.)
$cmt110 = '^[ \t]*(//|[*]|/[*])'
$cbMiss = @()
if (-not (Test-Path "hub/src/main/kotlin/io/yosemitekids/hub/CodeBook.kt")) { $cbMiss += "hub/src/main/kotlin/io/yosemitekids/hub/CodeBook.kt is gone" }
$tries110 = @(Get-ChildItem hub/src/main/kotlin -Recurse -File -Filter *.kt | Where-Object { $_.Name -ne "CodeBook.kt" } | Select-String -CaseSensitive -SimpleMatch '"tries"' | Where-Object { $_.Line -notmatch $cmt110 })
if ($tries110.Count -gt 0) { $cbMiss += "something spells the code machine's try count outside CodeBook: $(($tries110 | ForEach-Object { "$($_.Path):$($_.LineNumber)" }) -join ', ')" }
foreach ($f in @("hub/src/main/kotlin/io/yosemitekids/hub/HubTokens.kt", "hub/src/main/kotlin/io/yosemitekids/hub/HubBrowsers.kt")) {
    if (@(Get-Content $f | Where-Object { $_ -notmatch $cmt110 -and $_.Contains("CodeBook(") }).Count -eq 0) { $cbMiss += "$f no longer keeps its codes in a CodeBook" }
}
if ($cbMiss.Count -gt 0) { Fail-Guard "a short code is handled by hand: $($cbMiss -join '; '). Mint and redeem through CodeBook; a store says only what its codes are for (the payload key, the length, the cap)." }

# 111. A manifest is read, not just declared: its caps, its empty lines, its helpers.
#     KidSurface declared caps the phone kept second copies of (ROW_PREVIEW,
#     HISTORY_MAX, YOU_PAGE_MAX), empty lines the phone typed again in its own
#     words, and a television list (forTv) and a surface lookup check nobody
#     had wired. A declaration nobody reads is a promise with no keeper.
#     (a) every `val NAME = KidCap("NAME", n, ...)` in KidSurface.kt is read
#     as `KidSurface.NAME.value` by main code outside that file; (b) no other
#     file declares a constant of the same name with a bare number; (c) a
#     file that reads a cap does not also cut a list at that cap's bare number;
#     (d) :app reads an empty line, and no code line of app/src/main or
#     kid.html holds the gesture half of a declared emptyText; (e) every `fun`
#     in KidSurface.kt and SettingsSurface.kt has a caller; (f) every literal
#     id handed to `KidSurface.surface("id")` is a declared `id = "id",`.
#     The same corpus and clauses as check.sh; .NET regex is case-sensitive,
#     as grep is.
$ks111 = "core/src/main/kotlin/io/yosemitekids/app/ui/KidSurface.kt"
$ss111 = "core/src/main/kotlin/io/yosemitekids/app/data/SettingsSurface.kt"
$kp111 = "hub/src/main/resources/web/kid.html"
$cmt111 = '^\s*(//|\*|/\*|<!--)'
$root111 = (Get-Location).Path + "\"
$list111 = New-Object System.Collections.Generic.List[string]
foreach ($f in (Get-ChildItem -Path app/src/main, core/src/main, crawl/src/main, hub/src/main/kotlin -Recurse -File -Filter *.kt)) {
    $rel = $f.FullName.Replace($root111, "").Replace("\", "/")
    $n = 0
    foreach ($l in [System.IO.File]::ReadAllLines($f.FullName)) {
        $n++
        if ($l -notmatch $cmt111) { $list111.Add("${rel}:${n}:$l") }
    }
}
$corp111 = $list111.ToArray()
if ($corp111.Count -eq 0) { Fail-Guard "guard 111 read no main Kotlin; it is blind." }
# One line per element, "path:line:text", as grep -rn prints it; -cmatch over
# the array is grep without a process per question.
function Grep111([string]$pattern) { @($corp111 -cmatch $pattern) }
$m111 = ""
$ksRx = [regex]::Escape("${ks111}:")
#    (a) (b) (c)
$caps111 = @([System.IO.File]::ReadAllLines((Join-Path $root111 $ks111)) | Where-Object { $_ -cmatch '^\s*val [A-Z_]+ = KidCap\(' })
if ($caps111.Count -eq 0) { Fail-Guard "guard 111 found no KidCap declared on one line in $ks111; it is blind." }
foreach ($c in $caps111) {
    $cm = [regex]::Match($c, '^\s*val ([A-Z_]+) = KidCap\("([A-Z_]*)", *([0-9]+),')
    if (-not $cm.Success) {
        $cn = [regex]::Match($c, 'val ([A-Z_]+)').Groups[1].Value
        $m111 += "`n  $cn is not declared as val $cn = KidCap(`"$cn`", n, `"why`") on one line"
        continue
    }
    $cn = $cm.Groups[1].Value; $cq = $cm.Groups[2].Value; $cv = $cm.Groups[3].Value
    if ($cn -cne $cq) { $m111 += "`n  $cn is named `"$cq`" inside its KidCap" }
    $readers = @(Grep111 ("^(?!$ksRx)[^\n]*" + [regex]::Escape("KidSurface.$cn.value")) | ForEach-Object { $_.Substring(0, $_.IndexOf(':')) } | Sort-Object -Unique)
    if ($readers.Count -eq 0) { $m111 += "`n  KidSurface.$cn is declared and nothing reads it (KidSurface.$cn.value)" }
    $again = @(Grep111 "^(?!$ksRx)[^\n]*val $cn( *: *Int)? *= *[0-9]")
    if ($again.Count -gt 0) { $m111 += "`n  $cn is declared again outside KidSurface:`n$($again -join "`n")" }
    foreach ($rf in $readers) {
        $cut = @(Grep111 ("^" + [regex]::Escape("${rf}:") + "[0-9]+:[^\n]*\.take(Last)?\($cv\)"))
        if ($cut.Count -gt 0) { $m111 += "`n  $rf reads KidSurface.$cn and also cuts at its bare number ${cv}:`n$($cut -join "`n")" }
    }
}
#    (d)
if ((Grep111 '^app/src/main/[^:\n]+:[0-9]+:[^\n]*(\.emptyText|emptyLineFor\()').Count -eq 0) {
    $m111 += "`n  :app reads no KidSurface empty line (.emptyText or emptyLineFor)"
}
$lines111 = @([System.IO.File]::ReadAllLines((Join-Path $root111 $ks111)) | Where-Object { $_ -cmatch '^\s*emptyText = "[^"]*\. [^"]+",' } | ForEach-Object { [regex]::Match($_, 'emptyText = "([^"]*)",').Groups[1].Value })
if ($lines111.Count -eq 0) { Fail-Guard "guard 111 found no two-sentence emptyText in $ks111; it is blind." }
$appCorp111 = @(Grep111 '^app/src/main/')
$page111 = [System.IO.File]::ReadAllLines((Join-Path $root111 $kp111))
foreach ($l111 in $lines111) {
    $h111 = $l111.Substring($l111.IndexOf(". ") + 2)
    if (-not $h111) { continue }
    $typed = @($appCorp111 -cmatch [regex]::Escape($h111))
    for ($i = 0; $i -lt $page111.Count; $i++) {
        if ($page111[$i].Contains($h111) -and $page111[$i] -notmatch $cmt111) { $typed += "${kp111}:$($i + 1):$($page111[$i])" }
    }
    if ($typed.Count -gt 0) { $m111 += "`n  types a sentence of a KidSurface empty line (`"$h111`") instead of reading it:`n$($typed -join "`n")" }
}
#    (e)
foreach ($pair in @(@("KidSurface", $ks111), @("SettingsSurface", $ss111))) {
    $obj = $pair[0]; $src = $pair[1]
    $fns = @([System.IO.File]::ReadAllLines((Join-Path $root111 $src)) | Where-Object { $_ -notmatch $cmt111 } |
        ForEach-Object { [regex]::Matches($_, '(^|\s)fun +([a-zA-Z_][a-zA-Z0-9_]*)\(') | ForEach-Object { $_.Groups[2].Value } } | Sort-Object -Unique)
    if ($fns.Count -eq 0) { $m111 += "`n  guard 111 found no fun in $src; it is blind" }
    $own = @(Grep111 ("^" + [regex]::Escape("${src}:")))
    foreach ($fn in $fns) {
        if ((Grep111 "$obj(\.$fn\(|::$fn([^a-zA-Z0-9_]|$))").Count -gt 0) { continue }
        if (@($own | Where-Object { $_ -cnotmatch "fun +$fn\(" -and $_ -cmatch "(^|[^a-zA-Z0-9_.])$fn\(" }).Count -gt 0) { continue }
        $m111 += "`n  $obj.$fn is declared and nothing calls it"
    }
}
#    (f)
$ids111 = @(Grep111 'KidSurface\.surface\("' | ForEach-Object { [regex]::Matches($_, 'KidSurface\.surface\("([^"]+)"\)') | ForEach-Object { $_.Groups[1].Value } } | Sort-Object -Unique)
if ($ids111.Count -eq 0) { $m111 += "`n  guard 111 found no literal KidSurface.surface(`"id`") call; it is blind" }
$ksText111 = [System.IO.File]::ReadAllText((Join-Path $root111 $ks111))
foreach ($sid in $ids111) {
    if (-not [regex]::IsMatch($ksText111, "(?m)^\s*id = `"$([regex]::Escape($sid))`",")) { $m111 += "`n  KidSurface.surface(`"$sid`") names no declared surface" }
}
if ($m111) {
    Fail-Guard "a manifest is declared and not read:$m111`nRead KidSurface's caps as KidSurface.NAME.value, its empty lines through emptyLineFor or .emptyText, and delete a helper nothing calls."
}

# 112. A KDoc sits on the declaration it describes.
#     Dokka and the IDE attach a KDoc to the next declaration, so one stacked
#     on another KDoc, left before a closing brace, or left at the end of a
#     file describes nothing, and the next reader takes it for the doc of
#     whatever follows. Moves left 29 of them behind: two KDocs on one
#     function, file headers written as KDocs, and a doc whose function had
#     gone. In app/src/main, core/src/main, crawl/src/main and
#     hub/src/main/kotlin, a KDoc whose closing */ ends its line must be
#     followed, across blank and // lines only, by something other than
#     another /** (not /**/), a line starting with } or ), or the end of the
#     file. A KDoc with code after its */ on the same line is attached. A file
#     or section header is a /* */ comment.
$kdocRe112 = [regex]'(?ms)^[ \t]*/\*\*(?!/)(?:(?!\*/).)*\*/[ \t]*\n(?=(?:[ \t]*(?://[^\n]*)?\n)*[ \t]*(?:/\*\*(?!/)|[})]|\z))'
$kdocOpen112 = [regex]'(?m)^[ \t]*/\*\*(?!/)'
$read112 = 0
$hits112 = @()
foreach ($f in (Get-ChildItem -Recurse -File -Filter *.kt -Path app/src/main, core/src/main, crawl/src/main, hub/src/main/kotlin | Sort-Object FullName)) {
    $text = ([System.IO.File]::ReadAllText($f.FullName) -replace "`r", '') + "`n"
    $read112 += $kdocOpen112.Matches($text).Count
    foreach ($m in $kdocRe112.Matches($text)) {
        $line = ($text.Substring(0, $m.Index).Split("`n")).Count
        $rel = (Resolve-Path -Relative $f.FullName).Replace([char]92, [char]47) -replace '^\./', ''
        $hits112 += "${rel}:$line"
    }
}
if ($read112 -eq 0) {
    Fail-Guard "guard 112 read no KDoc in app, core, crawl or hub; it is blind."
}
if ($hits112.Count -gt 0) {
    Fail-Guard "these KDocs sit on no declaration:
$($hits112 -join "`n")
A KDoc is followed by another KDoc, a closing brace, or the end of the file. Merge two on one declaration, move an orphan onto what it describes (or delete it when that is gone), and write a file or section header as /* */."
}

# 113. A screen nobody can see does no work.
#     (Same paragraph as check.sh: Compose goes on recomposing a stopped
#     activity, and a page fade that cannot finish then never stops. (a) every
#     activity goes through setScreenContent; (b) a ui loop that waits with
#     delay() waits with screenTick, or holds on awaitInUse or
#     awaitForeground; (c) UI_MODE_SERVICE through the application's context.)
$onScreen113 = "app/src/main/java/io/yosemitekids/app/ui/OnScreen.kt"
$cmt113 = '^\s*(//|\*|/\*)'
$code113 = ""
if (Test-Path $onScreen113) { $code113 = (Get-Content $onScreen113 | Where-Object { $_ -notmatch $cmt113 }) -join "`n" }
foreach ($need in @("fun ComponentActivity.setScreenContent(", "framesWhileStarted(checkNotNull(", "ON_STOP -> clock.pause()", "suspend fun screenTick(")) {
    if (-not $code113.Contains($need)) { Fail-Guard "$onScreen113 no longer has '$need'; guard 113 is blind, or a hidden screen recomposes again." }
}
$raw113 = @(); $loop113 = @(); $ctx113 = @(); $read113 = 0
foreach ($f in (Get-ChildItem -Recurse -File -Filter *.kt -Path app/src/main | Sort-Object FullName)) {
    $rel = (Resolve-Path -Relative $f.FullName).Replace([char]92, [char]47) -replace '^\./', ''
    $open = $false; $waits = $false; $held = $false; $depth = 0; $at = ""
    $no = 0
    foreach ($line in [System.IO.File]::ReadAllLines($f.FullName)) {
        $no++
        if ($line -match $cmt113) { continue }
        if ($rel -ne $onScreen113 -and $line -cmatch '(^|[^A-Za-z])setContent\s*[({]') { $raw113 += "${rel}:${no}: $($line.Trim())" }
        if ($line -cmatch 'getSystemService\(.*UI_MODE_SERVICE' -and -not $line.Contains("applicationContext")) { $ctx113 += "${rel}:${no}: $($line.Trim())" }
        $ind = $line.Length - $line.TrimStart(' ').Length
        if ($open -and $ind -le $depth -and $line.Trim()) {
            if ($waits -and -not $held) { $loop113 += $at }
            $open = $false
        }
        if (-not $open -and $rel.Contains("/app/ui/") -and $line -cmatch '^ *while \(.*\{ *$') {
            $open = $true; $depth = $ind; $waits = $false; $held = $false; $read113++
            $at = "${rel}:${no}: $($line.Trim())"
            continue
        }
        if ($open -and $line -cmatch '(^|[^A-Za-z])delay\(') { $waits = $true }
        if ($open -and $line -cmatch '(awaitInUse|awaitForeground)\(') { $held = $true }
    }
    if ($open -and $waits -and -not $held) { $loop113 += $at }
}
if ($read113 -eq 0) { Fail-Guard "guard 113 read no loop in the ui package; it is blind." }
if ($raw113.Count -gt 0) { Fail-Guard "an activity sets its content directly:`n$($raw113 -join "`n")`nUse setScreenContent: a stopped activity goes on recomposing, and a page fade that cannot finish then runs for ever." }
if ($loop113.Count -gt 0) { Fail-Guard "a loop that waits with delay() and never asks whether anyone is looking:`n$($loop113 -join "`n")`nIn a composable wait with screenTick. In a scope, call awaitInUse (the player) or AppVisibility.awaitForeground first." }
if ($ctx113.Count -gt 0) { Fail-Guard "UI_MODE_SERVICE asked for through a context that may be an activity:`n$($ctx113 -join "`n")`nUiModeManager keeps it for the life of the process, so every closed screen stays in memory. Use context.applicationContext." }

# 114. A button a remote has to reach is not inside another button.
#     (Same paragraph as check.sh: arrows look outside whatever has the focus,
#     so in QueueList the play press sits on the picture and words alone,
#     beside the buttons, which share the row by weight(1f).)
$grid114 = "app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt"
$on114 = $false; $saw114 = $false; $w114 = -99; $n114 = 0; $good114 = 0; $no114 = 0
if (Test-Path $grid114) {
    foreach ($line in [System.IO.File]::ReadAllLines((Resolve-Path $grid114).Path)) {
        $no114++
        if ($line.StartsWith("internal fun QueueList(")) { $on114 = $true }
        if (-not $on114) { continue }
        if ($line.Contains("onRemove(item)")) { $saw114 = $true }
        if ($line.Contains(".weight(1f)")) { $w114 = $no114 }
        if ($line.Contains(".clickable { onPlayFrom(i) }")) { $n114++; if ($no114 - $w114 -le 4) { $good114++ } }
        if ($line.StartsWith("}")) { break }
    }
}
if (-not $saw114) { Fail-Guard "guard 114 cannot find QueueList's buttons in $grid114; it is blind." }
if ($n114 -ne 1 -or $good114 -ne 1) { Fail-Guard "an Up next row is one big play button again. Put onPlayFrom on the picture and words (weight(1f)), beside the buttons: a remote cannot reach a button inside a focused one." }


# 115. version.json never offers a build this tree does not make.
#     (Same paragraph as check.sh: version.json is what every installed app
#     polls and pointing it is a release's last, manual step, so it may be
#     behind the build - printed on every run - but never ahead of it, never
#     one versionCode under two names or one name on two codes, and its
#     apkUrl is always the constant releases/latest/download asset.)
$vjson115 = "version.json"
$gradle115 = "app/build.gradle.kts"
$url115 = "https://github.com/mrain1p/yosemite-kids/releases/latest/download/yosemite-kids.apk"
$jtext115 = if (Test-Path $vjson115) { Get-Content $vjson115 -Raw } else { "" }
$gtext115 = Get-Content $gradle115 -Raw
$jcode115 = ([regex]::Match($jtext115, '"versionCode": *([0-9]+)')).Groups[1].Value
$jname115 = ([regex]::Match($jtext115, '"versionName": *"([^"]+)"')).Groups[1].Value
$jurl115 = ([regex]::Match($jtext115, '"apkUrl": *"([^"]+)"')).Groups[1].Value
$acode115 = ([regex]::Match($gtext115, '(?m)^ *versionCode = ([0-9]+)')).Groups[1].Value
$aname115 = ([regex]::Match($gtext115, '(?m)^ *versionName = "([^"]+)"')).Groups[1].Value
if (-not $jcode115 -or -not $jname115 -or -not $jurl115) {
    Fail-Guard "cannot read versionCode, versionName and apkUrl out of $vjson115; guard 115 is blind. That file is what every installed app polls for an update."
}
if (-not $acode115 -or -not $aname115) {
    Fail-Guard "cannot read versionCode and versionName out of $gradle115; guard 115 is blind."
}
if ($jurl115 -cne $url115) {
    Fail-Guard "$vjson115 points apkUrl at $jurl115. It is always $url115 - the constant asset name is what keeps the Downloader code and every old manifest from going stale."
}
if ([int]$jcode115 -gt [int]$acode115) {
    Fail-Guard "$vjson115 is ahead of the build: it offers versionCode $jcode115 and $gradle115 builds $acode115. Every device would be offered an update no APK carries. Bump the app, or put $vjson115 back."
}
if ([int]$jcode115 -eq [int]$acode115 -and $jname115 -cne $aname115) {
    Fail-Guard "versionCode $acode115 has two names: $vjson115 calls it $jname115 and $gradle115 calls it $aname115. Make them one."
}
if ([int]$jcode115 -lt [int]$acode115 -and $jname115 -ceq $aname115) {
    Fail-Guard "versionName $aname115 has two codes: $vjson115 says $jcode115 and $gradle115 says $acode115. One name is one build."
}
if ([int]$jcode115 -ne [int]$acode115) {
    Write-Host "   version.json still offers $jname115 ($jcode115); this tree builds $aname115 ($acode115). Right until the release is published, then point it."
}


# 116. The parent's palette is one table, bound by the app and generated for the console.
#     (Same paragraph as check.sh: ParentTokens.kt in :core is the table,
#     Theme.kt binds it, and /parent-tokens.css is written from it.)
$ptok116 = "core/src/main/kotlin/io/yosemitekids/app/ui/ParentTokens.kt"
$theme116 = "app/src/main/java/io/yosemitekids/app/ui/Theme.kt"
$page116 = "hub/src/main/resources/web/index.html"
if (-not (Test-Path $ptok116)) { Fail-Guard "$ptok116 is gone; guard 116 is blind. The one parent palette lives there." }
$ptext116 = Get-Content $ptok116 -Raw -Encoding UTF8
$ttext116 = Get-Content $theme116 -Raw -Encoding UTF8
$htext116 = Get-Content $page116 -Raw -Encoding UTF8
$btext116 = Get-Content "hub/build.gradle.kts" -Raw
$stext116 = Get-Content "hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt" -Raw
#     (a) The app's binding states no colour.
$admin116 = [regex]::Match($ttext116, '(?m)^val AdminDarkColors = [\s\S]*?^\)').Value
if (-not $admin116) { Fail-Guard "guard 116 cannot find AdminDarkColors in $theme116; it is blind." }
$lit116 = @(($admin116 -split "`n") + @([regex]::Matches($ttext116, '(?m)^val (Settings|WarningAmber|Chip)[A-Za-z]* = .*$') | ForEach-Object { $_.Value }) |
    Where-Object { $_ -match 'Color\(0x' })
if ($lit116.Count -gt 0) {
    Fail-Guard "a parent colour is stated in $theme116. Name it in ParentPalette ($ptok116) and bind it, or the console will not have it. Found: $($lit116 -join '; ')"
}
#     (b) Nor does the console, the theme-color tags aside.
$hex116 = @(($htext116 -replace '(?s)<!--.*?-->', '') -split "`n" |
    Where-Object { $_ -notmatch '<meta name="theme-color"' -and $_ -match '(:|, ?|\()\s*#[0-9a-fA-F]{3,8}[;, )]' })
if ($hex116.Count -gt 0) {
    Fail-Guard "a colour is stated in $page116. The console's palette is $ptok116, served as /parent-tokens.css. Found: $($hex116 -join '; ')"
}
$card116 = ([regex]::Match($ptext116, '(?m)^    val CARD = 0xFF([0-9A-F]{6})')).Groups[1].Value.ToLowerInvariant()
if (-not $card116) { Fail-Guard "guard 116 cannot read CARD out of $ptok116; it is blind." }
if (-not $htext116.Contains("(prefers-color-scheme: dark)`" content=`"#$card116`"")) {
    Fail-Guard "the dark theme-color in $page116 is not #$card116, the card's colour, so the status bar no longer matches the header under it."
}
#     (c) The sheet is generated, packaged, served and linked.
foreach ($want116 in @("resources.srcDir(parentTokensCssDir)", "dependsOn(generateParentTokensCss)")) {
    if (-not $btext116.Contains($want116)) { Fail-Guard "hub/build.gradle.kts no longer has $want116, so the console's palette is never packaged." }
}
if (-not $stext116.Contains('"/parent-tokens.css"')) {
    Fail-Guard "HubServer serves no /parent-tokens.css. `"/`" would answer it with the page's own HTML and a 200, and the console would have no colours."
}
if (-not $htext116.Contains('href="/parent-tokens.css"')) { Fail-Guard "$page116 no longer links /parent-tokens.css, so it has no colours." }
#     (d) Every role of the look reaches the sheet.
$look116 = [regex]::Match($ptext116, '(?m)^data class ParentLook\([\s\S]*?^\)').Value
$fields116 = ([regex]::Matches($look116, '(?m)^    val [a-zA-Z]+: Int')).Count
$rlist116 = [regex]::Match($ptext116, '(?m)^    fun roles\(\): List<Pair<String, Int>> = listOf\([\s\S]*?^    \)').Value
$roles116 = ([regex]::Matches($rlist116, '" to ')).Count
if ($fields116 -eq 0 -or $fields116 -ne $roles116) {
    Fail-Guard "ParentLook declares $fields116 roles and roles() names $roles116. A role not listed is not in the stylesheet."
}

if ($Guards) { Write-Host "source invariants OK" -ForegroundColor Green; exit 0 }



Write-Host "== 1/6 compile (assembleDebug, and every test source set)" -ForegroundColor Cyan
# The tests are COMPILED here and not only in the steps that run them, so
# -Quick means what it says. A test that no longer compiles — a renamed
# parameter, a moved constructor — was invisible to quick mode, which is the
# mode used while iterating, which is exactly when a test stops compiling.
& .\gradlew.bat --no-daemon -q assembleDebug compileDebugUnitTestKotlin `
    :core:compileTestKotlin :crawl:compileTestKotlin :hub:compileTestKotlin
if ($LASTEXITCODE -ne 0) { Write-Host "compile FAILED" -ForegroundColor Red; exit 1 }

if ($Quick) { Write-Host "compile OK (quick mode)" -ForegroundColor Green; exit 0 }

Write-Host "== 2/6 core tests (no Android — the hub runs this exact code)" -ForegroundColor Cyan
& .\gradlew.bat --no-daemon -q :core:test
if ($LASTEXITCODE -ne 0) { Write-Host "core tests FAILED" -ForegroundColor Red; exit 1 }

Write-Host "== 3/6 crawl tests (plain JVM — the hub runs this crawler too)" -ForegroundColor Cyan
& .\gradlew.bat --no-daemon -q :crawl:test
if ($LASTEXITCODE -ne 0) { Write-Host "crawl tests FAILED" -ForegroundColor Red; exit 1 }

Write-Host "== 4/6 hub tests" -ForegroundColor Cyan
& .\gradlew.bat --no-daemon -q :hub:test
if ($LASTEXITCODE -ne 0) { Write-Host "hub tests FAILED" -ForegroundColor Red; exit 1 }

Write-Host "== 5/6 app unit tests (offline)" -ForegroundColor Cyan
# Every test class except the live-YouTube canaries. Gradle's --tests takes
# patterns, not exclusions, so the list is built from the source tree.
# SingleChannelProbeTest calls ChannelInfo.getInfo with no runCatching and no
# Assume, so a bot wall fails this gate for reasons unrelated to the change
# being checked — the same reason ExtractorSmokeTest has always been out.
# Recursive, and the package comes from the PATH. The listing used to be one
# directory deep and the class name was pasted onto a fixed package, so a test
# in a subpackage would have been listed under the wrong package and silently
# not run - which is the one failure a test list must not have.
#
# The live-YouTube exclusion is DERIVED from a marker in the files themselves,
# not from a list of class names: the same two names were spelled out here, in
# check.sh and in build.yml. Guard 77.
$live = @(Get-ChildItem -Recurse -File app\src\test\java -Filter *.kt |
    Select-String -CaseSensitive -Pattern 'LIVE-YOUTUBE' | ForEach-Object { $_.Path } | Sort-Object -Unique)
$testRoot = (Resolve-Path "app\src\test\java").Path
$tests = Get-ChildItem -Recurse -File app\src\test\java -Filter *Test.kt |
    Where-Object { $live -notcontains $_.FullName } |
    ForEach-Object {
        $pkg = (Split-Path $_.FullName -Parent).Substring($testRoot.Length).Trim('\').Replace('\', '.')
        "--tests"; "$pkg.$($_.BaseName)"
    }
& .\gradlew.bat --no-daemon -q :app:testDebugUnitTest @tests
if ($LASTEXITCODE -ne 0) { Write-Host "unit tests FAILED — see app\build\reports\tests\testDebugUnitTest\index.html" -ForegroundColor Red; exit 1 }

Write-Host "== 6/6 worker tests" -ForegroundColor Cyan
if (Get-Command node -ErrorAction SilentlyContinue) {
    & node --test (Get-ChildItem "worker\test\*.test.mjs" | ForEach-Object { $_.FullName })
    if ($LASTEXITCODE -ne 0) { Write-Host "worker tests FAILED" -ForegroundColor Red; exit 1 }
} else {
    Write-Host "node not found — skipping worker tests" -ForegroundColor Yellow
}

Write-Host "all green" -ForegroundColor Green
