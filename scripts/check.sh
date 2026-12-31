#!/usr/bin/env bash
# Yosemite Kids pre-commit check: compile, offline unit tests, worker tests.
# Usage: scripts/check.sh [--quick|--guards]
#
#   --quick   step 0 + compile
#   --guards  step 0 only. No SDK, no Gradle, no local.properties — the guards
#             read source and nothing else, which is what lets CI run them on a
#             clean checkout. That matters: these are the checks most likely to
#             stop working silently, and until CI ran them they were enforced
#             only when a human remembered to type the command.
set -euo pipefail
cd "$(dirname "$0")/.."

# Only the paths that actually invoke Gradle need an SDK.
if [ "${1:-}" != "--guards" ]; then
  [ -f local.properties ] || { echo "local.properties is missing — create it with sdk.dir=<Android SDK path>" >&2; exit 1; }
fi

# --- 0/4 invariants a test cannot state ------------------------------------
# Each is a property that holds across a whole file, so no assertion can pin
# it. See docs/archive/PLAN-sync.md.
echo "== 0/6 source invariants"
guard_fail() { echo "guard FAILED: $1" >&2; exit 1; }

# A literal double quote, for the guards that have to look for one inside a
# pattern. Written once here because escaping it inline in this file has been
# got wrong more than once.
q='"'

# The merge must read no clock: that is what makes idempotence and
# associativity structural rather than test artifacts.
#
# Budget joined the list the day it grew Budget.today(): its own KDoc has
# claimed to be "deliberately clockless" since it was written, and nothing
# checked. A System.currentTimeMillis() in there is a rule that answers
# differently on a phone in one zone and a container with none, silently, on
# all three faces at once. The master election
# is held to the same rule: a "day later" has to be a number a test passes
# in, not a moment the machine running the test happens to be at.
# UsageLedger joins them because its join is a merge in exactly the same
# sense - and see guard 44, which counts merge()'s parameters, because a
# `today: String` argument would sail straight past the grep below while
# being precisely the clock this rule exists to keep out.
# ScreenTime joins them because it decides for a device and for a container
# with no zone of its own, so the instant and the week arrive as parameters.
# SyncCadence joins them because every face reads its periods (guard 106):
# it is numbers, and a clock in it would be a period that differs by machine.
# RateWindow joins them because every door counts with it (guard 109): the
# time is a parameter, so a test drives the window and its doubling.
for clockless in Budget ConfigMerge MasterElection UsageLedger ScreenTime SyncCadence RateWindow; do
  if grep -qE "currentTimeMillis|Instant\.now|System\.nanoTime" \
      "core/src/main/kotlin/io/yosemitekids/app/data/$clockless.kt"; then
    guard_fail "$clockless.kt reads a clock. Take the time as a parameter (see ConfigStamp.stamped)."
  fi
done

# Every config write goes through one commit, which strips the API key. That
# is guard 108 now; it replaced the writer count that stood here.

# buildCurrentConfig must copy the baseline: a positional constructor silently
# defaults out any field the form does not name, erasing the sync blob from
# every save and every push. The shaping lives in SettingsForm.toConfig now,
# so both files are held to it.
for f in app/src/main/java/io/yosemitekids/app/ui/Settings.kt app/src/main/java/io/yosemitekids/app/ui/SettingsForm.kt; do
  if grep -q "return Whitelist(" "$f"; then
    guard_fail "$f constructs a Whitelist. Use baseline.copy(...) so new fields are inherited."
  fi
done

# :core and :crawl are the code the Android app and the Docker hub both run.
# The moment either imports Android, the hub stops building — and the failure
# would surface in the hub's build, a long way from the edit that caused it.
androidInCore=$(grep -rlE "^import (android|androidx)\." core/src/main/kotlin crawl/src/main/kotlin || true)
if [ -n "$androidInCore" ]; then
  guard_fail "a shared module imports Android ($androidInCore). :core and :crawl must stay plain JVM so the hub can use them."
fi

# The same rule, one level up: the Android plugin in :core would let the above
# slip in without tripping the import check.
if grep -qE "com\.android|kotlin-android|libs\.plugins\.android" core/build.gradle.kts crawl/build.gradle.kts; then
  guard_fail ":core or :crawl applies an Android plugin. Both must stay plain JVM modules."
fi

# The merge's tests must live in :core, not :app. In :app they still pass, but
# they prove the merge works *on Android* — and the hub, which is the other
# consumer, would be running that logic with nothing covering it.
for t in ConfigMergeTest ConfigStampTest ConfigSyncFormatTest SyncDecisionTest; do
  [ -f "core/src/test/kotlin/io/yosemitekids/app/$t.kt" ] || \
    guard_fail "$t.kt must live in core/src/test — there it covers the hub too, in :app it does not."
done

# The hub must not depend on :app. :app is Android, and the whole reason the
# hub can share this logic is that the shared half was lifted into :core. A
# dependency here would drag the Android SDK into a container build.
if grep -qE "project\(\":app\"\)" hub/build.gradle.kts crawl/build.gradle.kts; then
  guard_fail ":hub or :crawl depends on :app. Anything they need belongs in :core or :crawl."
fi
# And the layering inside the shared code: :crawl (network, disk, clock)
# builds on :core (the pure rules), never the reverse. A rule that needed the
# crawler would drag the extractor into the merge.
if grep -qE "project\(\":crawl\"\)" core/build.gradle.kts; then
  guard_fail ":core depends on :crawl. The rules must not depend on the crawler; move the shared piece down into :core."
fi

# The hub answers /status with the keys LanClient.fullStatus parses. The hub
# cannot depend on :app to check that, so the contract lives in a test — and
# this makes sure the test is still there to check it.
if [ ! -f hub/src/test/kotlin/io/yosemitekids/hub/HubServerTest.kt ]; then
  guard_fail "HubServerTest.kt is missing — it pins the /status wire contract with :app."
fi

# This script must not stop early on its own success.
#
# `grep` exits 1 when it matches nothing, and under `set -euo pipefail` that
# ends the script — inside a command substitution, silently, with the shell
# reporting failure from a guard that actually PASSED. Every guard below the
# offending line then never runs. That is not hypothetical: it happened here,
# and the whole back half of this file was dead for as long as the tree was
# clean. Neither CI nor check.ps1 runs this script, so nothing noticed.
trap_lines=$(grep -nE "=\\\$\\(.*grep" "$0" | grep -v "|| true" | cut -d: -f1 | tr "\n" " " || true)
if [ -n "$trap_lines" ]; then
  guard_fail "check.sh line(s) $trap_lines capture grep without '|| true'. No match exits 1 and pipefail ends the gate on the clean case."
fi

# And it must not stop early on a BROKEN PIPE, which is the same failure
# wearing different clothes and cost three releases before anyone saw it.
#
# `printf "%s" "$big" | grep -q pattern` looks harmless. It is not: `grep -q`
# exits the instant it matches, which closes the pipe, and if the string is
# larger than the pipe buffer `printf` is still writing — so printf dies of
# EPIPE, `pipefail` fails the whole pipeline, and the `|| guard_fail` after it
# fires on a guard that MATCHED. The louder the evidence, the more certainly it
# fails.
#
# It is data-dependent, which is why it hid: small strings fit in the 64 KB
# buffer and printf finishes first, and MSYS on Windows does not reproduce it
# at all. So it passed on the maintainer's machine and failed in CI, where
# "Source invariants" is the first step — meaning no compile, no tests and no
# guard past the offending line ran for 1.2.0, 1.3.0 or 1.4.0.
#
# A here-string has no second process and therefore no pipe: `grep -q p <<<"$x"`.
# Any other writer (a grep -v over a file, a tr) dies the same way, so it goes
# through a process substitution, whose exit nobody reads: `grep -q p < <(cmd)`.
# This rule named printf alone until 1.16.0, and guard 96 failed on Linux for it.
# Only the -q forms, and not this file's own prose about them. `grep -c`, `-o`
# and a bare grep all read to EOF, so printf finishes and there is no pipe to
# break; it is the early exit that does the damage.
pipe_lines=$(grep -nE '[^|]\| *grep -[a-zA-Z]*q' "$0" | grep -vE "^[0-9]+: *#" | cut -d: -f1 | tr "\n" " " || true)
if [ -n "$pipe_lines" ]; then
  guard_fail "check.sh line(s) $pipe_lines pipe into grep -q. When it matches it exits, the writer gets EPIPE, and pipefail turns a PASSING guard into a failing gate — silently, and only on Linux. Use a here-string: grep -q pattern <<<\"\$var\", or grep -q pattern < <(command)."
fi
# And it must not RUN its own advice. A backtick inside double quotes is a
# command: the message below that says not to reach for a hard reset had the
# command in backticks, so the day that guard failed the gate would have run
# it, on the uncommitted work it was warning about. Quote a command in a
# message with single quotes. Code lines only; an escaped backtick is text.
tick_lines=$(grep -nE '(^|[^\\])[`]' "$0" | grep -vE '^[0-9]+: *#' | grep -vF "'(^|[^" | cut -d: -f1 | tr "\n" " " || true)
if [ -n "$tick_lines" ]; then
  guard_fail "check.sh line(s) $tick_lines hold an unescaped backtick, which bash runs as a command even inside a message. Use single quotes."
fi
# Every text file in the working tree ends its lines with LF, and only `.bat`
# is allowed not to.
#
# Two failures, and the second is the one that hid.
#
# A CRLF shell script has a shebang ending in a carriage return, which the
# kernel cannot resolve, and the error it produces is "not found" for a file
# that is plainly present. That cost half an hour on gradlew during the hub's
# first container build.
#
# The second: THIS SCRIPT READS THOSE FILES. `* text=auto` left 334 of the
# 451 tracked text files CRLF in a Windows checkout (527 tracked in all, the
# rest declared binary), and a guard's pattern - a `$` anchor, an awk range
# ending `^}$`, a `case` on a `"…"\n` fragment - matches a line that now ends
# in a character it was never written to expect. A guard that greps one
# reports clean on a tree it cannot see into, and a gate cannot notice that
# about itself, so it is checked here before any guard runs.
#
# git reports the working-tree ending directly, so this needs no escapes of
# its own to look for. `.bat` is excluded because cmd.exe genuinely wants
# CRLF; everything else is held to LF by .gitattributes, and this is what
# says so out loud when a checkout disagrees.
crlf=$(git ls-files --eol | grep -E 'w/(crlf|mixed)' | grep -vE '[.]bat$' | awk -F'	' '{printf "%s ", $NF}' || true)
if [ -n "$crlf" ]; then
  guard_fail "CRLF line endings in: $crlf
A container cannot run a CRLF script, and this gate cannot READ a CRLF file the
way its patterns expect - a guard that greps one reports clean on a tree it
cannot see into. Check .gitattributes says eol=lf, then renormalise the index in place:
  git add --renormalize .
NOT 'git reset --hard': this gate runs before a commit, which is exactly when
there is uncommitted work for it to destroy."
fi

# The hub's container must be able to take ownership of its bind-mounted
# /data. A USER instruction would start it unprivileged, that chown would be
# impossible, and the container would crash-loop on its first write with a
# permission error and no admin token anywhere in the log. Privilege is
# dropped in docker-entrypoint.sh instead, once the volume has been repaired.
if grep -qE '^USER ' hub/Dockerfile; then
  guard_fail "hub/Dockerfile has a USER line. Drop privileges in docker-entrypoint.sh, after chowning /data."
fi
if ! grep -q 'docker-entrypoint.sh' hub/Dockerfile; then
  guard_fail "hub/Dockerfile no longer installs docker-entrypoint.sh — nothing would fix /data ownership or drop root."
fi

# The entrypoint must prove the volume is writable, not infer it. Its first
# version chowned and exec'd, assuming a successful chown meant a writable
# directory — on a NAS share of mode 000 with an ACL, it does not, and the
# hub died on its first write in a restart loop. can_write() actually
# creates a file; nothing else is an answer.
if ! grep -q 'can_write' hub/docker-entrypoint.sh; then
  guard_fail "hub/docker-entrypoint.sh no longer tests writability. A chown that succeeds does not mean the volume is writable."
fi

# A doc path named in source is a promise. Renaming the doc leaves the
# pointer behind, and the place it is read is a container log at 3am.
# --exclude-dir: scripts/smoke installs Playwright under node_modules, whose
# own docs and error strings are not this repo's promises.
for d in $(grep -rhoE --exclude-dir=node_modules 'docs/[A-Za-z0-9_.-]+[.]md' app/src core/src crawl/src hub/src scripts 2>/dev/null | sort -u); do
  [ -f "$d" ] || guard_fail "source points at $d, which does not exist."
done

# includeSecrets must default to true. The settings form autosaves on a
# fingerprint change and nothing else, so a key edit that stopped moving the
# default fingerprint would never be saved at all — the key lost on the phone
# itself, not merely unpropagated.
if ! grep -q 'includeSecrets: Boolean = true' core/src/main/kotlin/io/yosemitekids/app/data/ConfigJson.kt; then
  guard_fail "ConfigJson.fingerprint must keep includeSecrets defaulting to true. Only a secretless peer passes false."
fi

# The word `secretless` is the phone's own vocabulary and must not appear in
# :hub at all. A hub says whether it holds a key (`holdsKey` on /status) — a
# fact about its own storage, which it is the only party that knows — and the
# phone decides what that means for its checks. Spelling the phone's flag on
# the hub is how a peer starts asserting the phone's conclusions.
if grep -rq 'secretless' hub/src/main; then
  guard_fail ":hub must not advertise secretless. A hub reports holdsKey about itself; what that means for a fingerprint is the phone's conclusion."
fi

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
keyless_readers=$(grep -rl '[A-Za-z_)]\.secretless' app/src/main | grep -vE '/(PairedDevice|PairingStore|LanClient|ConfigSync|SettingsDevices)\.kt$' || true)
if [ -n "$keyless_readers" ]; then
  guard_fail "$keyless_readers reads PairedDevice.secretless. That flag only picks a fingerprint; to ask whether a peer is the hub, read isHub."
fi

# One comparison rule, in matches(). A hand-rolled copy in the push-result
# message was missed when the secretless case was added, so the tile said
# "in sync" while the note underneath blamed an old version.
if grep -qE '[.]hash == local' app/src/main/java/io/yosemitekids/app/ui/SettingsDevices.kt; then
  guard_fail "SettingsDevices.kt compares a peer hash outside matches(). Route it through matches(expectedHash(...), ...)."
fi

# The hub's name is load-bearing twice over: the settings screen finds the
# hub by it, and pre-flag entries are migrated by it. Two copies drift.
hubname=$(grep -rc '"Yosemite Kids hub"' app/src/main/java core/src/main/kotlin 2>/dev/null | grep -v ":0$" | wc -l || true)
if [ "$hubname" -ne 1 ]; then
  guard_fail "the literal \"Yosemite Kids hub\" must appear only in PairedDevice.HUB_NAME (found in $hubname files)."
fi

# And nothing decides "is this the hub" by that name. A parent can rename the
# hub (its card, its device page), and a name check then reads it as a TV:
# rediscovery would sweep the subnet for it, the hub form would offer to join
# a second one. The flag is PairedDevice.secretless; the migration in
# parsePaired is the one place the name may still stand in for it.
hub_by_name=$(grep -rnE "[A-Za-z_]\.name == PairedDevice\.HUB_NAME" app/src/main/java core/src/main/kotlin 2>/dev/null || true)
if [ -n "$hub_by_name" ]; then
  guard_fail "a hub is recognised by name ($hub_by_name). Test PairedDevice.isHub instead; the name is editable."
fi

# --- phone/hub settings parity ---------------------------------------------
#
# SettingsSurface is the single list of settings groups, and these read it in
# both directions so the two faces cannot drift apart silently.
#
# Keyed on FIELDS, not composables. The first version of this guard counted
# "...Section(" functions and was blind to two whole categories: the Playback
# page has no section composable at all, and neither does the "Kid's shelves"
# card. An entire page was invisible to it. Every field buildCurrentConfig
# writes has to appear in the manifest, which no amount of inlining hides.
manifest=core/src/main/kotlin/io/yosemitekids/app/data/SettingsSurface.kt
settings=app/src/main/java/io/yosemitekids/app/ui/Settings.kt
hubweb=hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt

# 1. Every field the settings form writes is claimed by some group.
for f in $(awk "/fun buildCurrentConfig/,/^    }$/" "$settings" | grep -oE "^ *[a-zA-Z]+ = " | sed -E "s/ *//; s/ = //" | sort -u); do
  grep -q "$q$f$q" "$manifest" || guard_fail "Settings writes $f and no SettingsSurface group claims it. Add it to a group and say whether the hub gets it."
done

# 2. Every settings composable is declared. Both spellings, every file in the
#    ui package — KidsSection is a bare `fun` in KidsSettings.kt and was
#    missed by an earlier glob that only looked at Settings*.kt.
for fn in $(grep -hoE "fun [A-Za-z]+Section[(]" app/src/main/java/io/yosemitekids/app/ui/*.kt | sed -E "s/fun //; s/[(]//" | sort -u); do
  grep -q "$q$fn$q" "$manifest" || guard_fail "$fn is not in SettingsSurface. Add it and say whether it belongs on the hub."
done

# 3. The hub serves exactly the pages the phone navigates. Page ids are the
#    Page enum lowercased, so a page invented on one side and not the other
#    fails here rather than being noticed by a parent.
for id in $(grep -hoE "HubPage[(]$q[^$q]+$q" "$hubweb" | sed -E "s/HubPage[(]$q//; s/$q//" | sort -u); do
  upper=$(printf "%s" "$id" | tr "[:lower:]" "[:upper:]")
  grep -qE "^    $upper[(]" "$manifest" || guard_fail "the hub serves a page called $id, which is not a Page in SettingsSurface."
done
for upper in $(grep -oE "^    [A-Z]+[(]" "$manifest" | tr -d " ([" ); do
  lower=$(printf "%s" "$upper" | tr "[:upper:]" "[:lower:]")
  grep -q "HubPage[(]$q$lower$q" "$hubweb" || guard_fail "the phone has a $upper settings page and the hub serves none."
done

# Named, not counted: what is still missing should be readable. The id is the
# last SettingsSection("id" at or above the Where.BOTH, false line. A parser
# that names fewer groups than the raw count has gone blind, and fails.
todo=$(grep -oE "Where[.]BOTH, false" "$manifest" | wc -l || true)
todo_ids=$(awk '
  /^[[:space:]]*(\/\/|\*|\/\*)/ { next }
  match($0, /SettingsSection\("[a-z-]+"/) { last = substr($0, RSTART + 17, RLENGTH - 18) }
  /Where[.]BOTH, false/ && last != "" { print last }
' "$manifest")
todo_named=$(printf "%s" "$todo_ids" | grep -c . || true)
todo_names=$(printf "%s" "$todo_ids" | paste -sd, - | sed "s/,/, /g")
[ "$todo_named" -ge "$todo" ] ||
  guard_fail "guard 3 counts $todo settings groups still to reach the hub and can name only $todo_named; its parser no longer reads SettingsSection(\"id\" in $manifest."
[ "$todo" -eq 0 ] || echo "   settings groups still to reach the hub: $todo_names"

# 4. The reconcile stays runnable without a UI.
#    It was lifted out of MainViewModel so a background worker could run it;
#    reaching back into ViewModel state would quietly re-strand it there and
#    nothing would fail until a TV stopped syncing while closed.
sync=app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt
if grep -qE "androidx[.]lifecycle|viewModelScope|_state[.]value" "$sync"; then
  guard_fail "ConfigSync.kt reaches into the ViewModel. Take a callback instead (see onSweeping)."
fi

# 5. One copy of what happens when a config arrives.
#    Three paths land a config now — an inbound push, this device's own
#    sweep, and the background worker. These bodies lived in MainActivity
#    under a comment reading "one lambda, both callers, so they cannot
#    drift"; a third caller is exactly when that stops being true.
arrival_owner() {   # $1 = extended-regex, $2 = what to call instead
  # One line on purpose: the lint at the top of this file reads a single
  # line at a time, so an `|| true` wrapped onto the next one looks missing.
  hits=$(grep -rlE "$1" app/src/main/java --include=*.kt | grep -vE "/(ConfigSync|ProfileLooks)[.]kt$" | tr "\n" " " || true)
  [ -z "$hits" ] || guard_fail "$1 is called outside ConfigSync.kt (in $hits). Call $2 so the arrival paths cannot drift."
}
arrival_owner "ProfileLooks[(][^)]*[)][.]ack[(]" "ConfigSync.applyArrived"
arrival_owner "KidNotices[.]configChange[(]" "ConfigSync.applyArrived"
arrival_owner "ProfileLooks[.]mergeInto[(]" "ConfigSync.adoptLooks"

# 7. The hub may reach exactly two things: YouTube, for the crawl, and the
#    devices' /sync-now, for the nudge. It holds no credential on a device and
#    must not acquire one: it is the box on the NAS, the one meant to face the
#    internet eventually. So the nudge carries no data and the device pulls
#    and authenticates as it always does, and the crawl goes through the
#    shared client with its host allow-list armed. Four clauses, because a
#    substring scan for "HttpClient" cannot tell the crawler's one client from
#    a second, unarmed one.
#    (a) hub/src opens no connection of its own outside HubNudge.kt.
outbound=$(grep -rlE "openConnection|HttpClient|Socket[(]" hub/src/main/kotlin | grep -v "/HubNudge[.]kt$" | tr "\n" " " || true)
if [ -n "$outbound" ]; then
  guard_fail "the hub makes an outbound call outside HubNudge.kt (in $outbound). The hub crawls through :crawl's Http and nudges through HubNudge; nothing else."
fi
nudge_url=$(grep -c "sync-now" hub/src/main/kotlin/io/yosemitekids/hub/HubNudge.kt || true)
[ "$nudge_url" -ge 1 ] || guard_fail "HubNudge no longer posts to /sync-now. That route is the whole contract."
#    (b) :crawl builds exactly one client, in Http.kt, and opens no raw socket.
clients=$(grep -rlE "OkHttpClient[.]Builder[(]|OkHttpClient[(]" crawl/src/main/kotlin | grep -v "/Http[.]kt$" | tr "\n" " " || true)
if [ -n "$clients" ]; then
  guard_fail ":crawl builds an OkHttpClient outside Http.kt (in $clients). One client, so the hub's allow-list covers every fetch."
fi
rawnet=$(grep -rlE "openConnection|Socket[(]" crawl/src/main/kotlin | tr "\n" " " || true)
if [ -n "$rawnet" ]; then
  guard_fail ":crawl opens a connection around the shared client (in $rawnet). Everything goes through Http.client."
fi
#    (c) the hub arms the allow-list before anything fetches.
if ! grep -q "Http.restrictTo(io.yosemitekids.app.data.Http.HUB_HOSTS)" hub/src/main/kotlin/io/yosemitekids/hub/Main.kt; then
  guard_fail "hub Main.kt does not arm Http.restrictTo(Http.HUB_HOSTS) at startup. Without it the crawler could reach any host."
fi
#    (d) the allow-list names YouTube's hosts and nothing else.
hosts=$(grep -A3 "val HUB_HOSTS" crawl/src/main/kotlin/io/yosemitekids/app/data/Http.kt | grep -oE "$q[a-z0-9.-]+$q" | tr -d "$q" | tr "\n" " " || true)
[ -n "$hosts" ] || guard_fail "Http.HUB_HOSTS is empty or unreadable; the hub's allow-list must name YouTube's hosts."
for h in $hosts; do
  case "$h" in
    youtube.com|youtu.be|googlevideo.com|ytimg.com|ggpht.com|googleusercontent.com|youtubei.googleapis.com) ;;
    *) guard_fail "Http.HUB_HOSTS names $h, which is not one of YouTube's hosts. The hub reaches YouTube and nothing else." ;;
  esac
done
#    (g) every hop of a call is checked, not only the first. OkHttp follows
#    a redirect below the interceptors a call passes through once, so with
#    HostAllowList registered only there a 3xx from an allowed host was
#    followed to any host at all. A fifth clause, lettered (g) because (e)
#    and (f) are held for the one AI host ROADMAP 10.5 leaves to its owner.
#    A code line, not a mention: a comment naming the call would satisfy a
#    plain substring match.
grep -qE "^[[:space:]]*[.]addNetworkInterceptor[(]HostAllowList[)]" crawl/src/main/kotlin/io/yosemitekids/app/data/Http.kt ||
  guard_fail "Http's allow-list checks only the first hop: a redirect from an allowed host would carry the hub anywhere. Register HostAllowList as a network interceptor too."
# 6. A worker that nothing schedules is dead code that reads as shipped.
for w in IndexCrawlWorker ConfigSyncWorker ContentWarmWorker; do
  grep -q "$w.schedule(" app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt ||
    guard_fail "$w is never scheduled from MainActivity, so it never runs."
done
# 8. The roadmap must not outlive the code it points at.
#    docs/ROADMAP.md ends in an Anchors table: each row names code an item
#    depends on. When an anchor stops resolving, that item was almost
#    certainly finished and nobody deleted it — which is precisely how the
#    old roadmap came to claim the hub had three settings pages after six
#    had shipped. Prose cannot be guarded; a reference to real code can.
roadmap=docs/ROADMAP.md
if [ -f "$roadmap" ]; then
  # Rows look like: | §2A reachability | `symbol or path` | code |
  while IFS="|" read -r _ item anchor kind _; do
    # Backticks only, then trim the ends. Stripping every space would mangle
    # an anchor like "val address: String?" into something that never matches.
    a=$(printf "%s" "$anchor" | tr -d "\140" | sed "s/^ *//; s/ *$//")
    k=$(printf "%s" "$kind" | tr -d " ")
    [ -n "$a" ] || continue
    case "$k" in
      path) [ -e "$a" ] || ls "$a" >/dev/null 2>&1 ||
        guard_fail "ROADMAP.md item$item cites $a, which no longer exists. Is that item done? Delete it and its anchor row." ;;
      code) grep -rqF --exclude-dir=node_modules "$a" app/src core/src crawl/src hub/src scripts 2>/dev/null ||
        guard_fail "ROADMAP.md item$item cites \`$a\`, which is gone from the codebase. Is that item done? Delete it and its anchor row." ;;
    esac
  done < <(grep -E "^\| §" "$roadmap" || true)
fi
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
#    read joined. (e) Nothing outside DeviceStores.kt opens a prefs file or a
#    path under filesDir. (f) Every per-kid prefs row rides, since the grammar
#    cannot leave one kid's file out, and every per-kid file at the files root
#    does not, since no rule can name it. (g) backup_rules.xml and
#    <cloud-backup> hold exactly the rules the rows' backedUp derives, and
#    <device-transfer> exactly what travels derives, each element in the one
#    shape so none is read past. (h) The manifest points at both files and
#    names no backup agent, under which the files would stop being the
#    decision while still gating what a restore keeps.
stores=app/src/main/java/io/yosemitekids/app/data/DeviceStores.kt
backup_xml=app/src/main/res/xml/backup_rules.xml
extract_xml=app/src/main/res/xml/data_extraction_rules.xml
secretstore=app/src/main/java/io/yosemitekids/app/data/SecretStore.kt
app_manifest=app/src/main/AndroidManifest.xml
# (a)
[ -f "$stores" ] ||
  guard_fail "$stores is gone. It is the registry of every store this device keeps and what a backup does with each; guard 9 reads its rows."
row_re="^ *val [A-Z_]+ = store[(]${q}([^${q}]+)${q}, Domain[.](PREFS|FILE|DIR), perKid = (true|false), backedUp = (true|false), travels = (true|false),"
rows=$(tr -d '\r' < "$stores" | grep -E "$row_re" | sed -E "s/${row_re}.*/\1|\2|\3|\4|\5/" || true)
n_rows=$(grep -c . <<<"$rows" || true)
n_calls=$(tr -d '\r' < "$stores" | grep -cE "= store[(]" || true)
[ "$n_rows" -ge 20 ] ||
  guard_fail "guard 9 read only $n_rows DeviceStores rows, so it is blind: every prefs file and filesDir path the app opens is a row there."
[ "$n_rows" -eq "$n_calls" ] ||
  guard_fail "a DeviceStores row is not written on one line in the row shape (name, Domain, perKid, backedUp, travels, then why), so guard 9 cannot read its decisions: $n_rows rows read, $n_calls store( calls."
# Store.file() is File(filesDir, name) for a FILE row and a DIR row alike, so
# those two are one namespace; only a prefs file may share a name with a path
# ("downloads", the quality prefs and the folder of videos).
dup=$(awk -F'|' '{ print $1 "|" ($2 == "PREFS" ? "prefs" : "path") }' <<<"$rows" | LC_ALL=C sort | uniq -d || true)
[ -z "$dup" ] ||
  guard_fail "DeviceStores names a store twice: $dup. Two rows for one file are two backup decisions for one file."
# (b)
for c in secrets secrets_plain; do
  grep -qx "$c|PREFS|false|false|false" <<<"$rows" ||
    guard_fail "DeviceStores must hold $q$c$q as a prefs store, one per device, that is neither backed up nor carried by a transfer. It holds the AI API key, a credential with a balance, and it stays on the install it was typed into."
done
# (c) Code lines only: the KDoc names both rows, and would keep this green
# after the code stopped opening them.
secret_code=$(grep -vE '^[[:space:]]*(//|[*]|/[*])' "$secretstore" || true)
if ! grep -q 'DeviceStores[.]SECRETS[^_]' <<<"$secret_code" || ! grep -q 'DeviceStores[.]SECRETS_PLAIN' <<<"$secret_code"; then
  guard_fail "SecretStore no longer opens DeviceStores.SECRETS and DeviceStores.SECRETS_PLAIN, so guard 9's credential rows guard names the AI key is not kept under. Open the key's store through those rows."
fi
other_rows=$(grep -oE 'DeviceStores[.][A-Z][A-Z0-9_]*\b' <<<"$secret_code" | grep -vxE 'DeviceStores[.]SECRETS(_PLAIN)?' | LC_ALL=C sort -u | tr '\n' ' ' || true)
[ -z "$other_rows" ] ||
  guard_fail "SecretStore opens ${other_rows}besides DeviceStores.SECRETS and DeviceStores.SECRETS_PLAIN. The AI key is kept in those two rows and no other: they are the two that no backup and no transfer carries."
# (d) Joined, as the PowerShell mirror reads it: an include wrapped across
# two lines is still an include.
for f in "$backup_xml" "$extract_xml"; do
  if grep -qE "<include[^>]*path=${q}secrets(_plain)?([.]xml)?${q}" < <(tr '\n' ' ' < "$f"); then
    guard_fail "$f backs up the AI API key store. Only its exclude keeps that credential on the device - remove the line."
  fi
done
# (e)
door_all=$(grep -rnE "getSharedPreferences[(]|EncryptedSharedPreferences[.]create[(]|\bfilesDir\b|openFileOutput[(]" app/src/main --include='*.kt' || true)
door=$(grep -v '/DeviceStores.kt:' <<<"$door_all" | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])' || true)
[ -z "$door" ] ||
  guard_fail "a store is opened outside DeviceStores. Every prefs file and every path under filesDir is a row there, with its backup decision; open it through the row (or add one): $door"
grep -q 'getSharedPreferences(' "$stores" ||
  guard_fail "DeviceStores.kt no longer calls getSharedPreferences itself, so guard 9's door check is blind: it cannot tell the one door from no door."
# (f)
bad=$(awk -F'|' '$2 == "PREFS" && $3 == "true" && ($4 != "true" || $5 != "true") { printf "%s ", $1 }' <<<"$rows")
[ -z "$bad" ] ||
  guard_fail "per-kid prefs store ${bad}cannot be left out: the backup grammar reaches a sibling's prefs file only through the whole prefs domain, so every kid's prefs ride. Make the row backedUp = true, travels = true, or keep the data somewhere else."
bad=$(awk -F'|' '$2 == "FILE" && $3 == "true" && ($4 != "false" || $5 != "false") { printf "%s ", $1 }' <<<"$rows")
[ -z "$bad" ] ||
  guard_fail "per-kid file ${bad}sits at the files root, where no rule can name a kid's file, so it cannot ride. Give it a folder row (as lists) to carry it."
# (g) The derived set and the read set, each sorted bytewise and joined by
# spaces, so both mirrors print the same strings.
derive9() {
  awk -F'|' -v c="$1" 'BEGIN { print "include|sharedpref|." }
    $2 == "PREFS" && $3 == "false" && $c == "false" { print "exclude|sharedpref|" $1 ".xml" }
    ($2 == "FILE" || $2 == "DIR") && $c == "true" { print "include|file|" $1 }' <<<"$rows" | LC_ALL=C sort -u | tr '\n' ' '
}
shape9="<(include|exclude) domain=${q}([^${q}]+)${q} path=${q}([^${q}]+)${q} />"
b_txt=$(tr -d '\r' < "$backup_xml")
c_txt=$(tr -d '\r' < "$extract_xml" | sed -n '/<cloud-backup>/,/<\/cloud-backup>/p')
t_txt=$(tr -d '\r' < "$extract_xml" | sed -n '/<device-transfer>/,/<\/device-transfer>/p')
check_block9() {
  local label="$1" text="$2" col="$3" n_el n_shaped found want
  n_el=$(grep -oE '<(include|exclude)\b' <<<"$text" | grep -c . || true)
  n_shaped=$(grep -oE "$shape9" <<<"$text" | grep -c . || true)
  [ "$n_el" -eq "$n_shaped" ] ||
    guard_fail "$label holds a rule that is not written in the one shape (<include domain=${q}..${q} path=${q}..${q} />, on one line), so guard 9 cannot read it: $n_el elements, $n_shaped read."
  found=$(grep -oE "$shape9" <<<"$text" | sed -E "s#${shape9}#\1|\2|\3#" | LC_ALL=C sort -u | tr '\n' ' ' || true)
  want=$(derive9 "$col")
  [ "$found" = "$want" ] ||
    guard_fail "$label does not say what DeviceStores decides. Write it from the rows (DeviceStores.rules). Expected: $want Found: $found"
}
check_block9 "backup_rules.xml" "$b_txt" 4
check_block9 "data_extraction_rules.xml <cloud-backup>" "$c_txt" 4
check_block9 "data_extraction_rules.xml <device-transfer>" "$t_txt" 5
# (h)
if ! grep -qF 'android:fullBackupContent="@xml/backup_rules"' "$app_manifest" ||
   ! grep -qF 'android:dataExtractionRules="@xml/data_extraction_rules"' "$app_manifest"; then
  guard_fail "AndroidManifest.xml no longer points android:fullBackupContent at @xml/backup_rules and android:dataExtractionRules at @xml/data_extraction_rules, so the rules guard 9 holds to DeviceStores are not the rules Android reads."
fi
! grep -qF 'android:backupAgent' "$app_manifest" ||
  guard_fail "AndroidManifest.xml names a custom backup agent. Under one the rule files stop being the decision while they still gate what a restore keeps; DeviceStores and the two rule files are the backup."
# 10. The two gate scripts must declare the same guards.
#     They are mirrors by convention and nothing checked it, so they had
#     already drifted once. CI runs only the bash one — which makes the
#     PowerShell mirror the half that can rot unnoticed, and it is the half
#     the author of this project actually runs before committing.
#
#     Compares the numbered headings, not the logic: two languages cannot be
#     diffed, but "a guard was added to one file and not the other" is the
#     failure that actually happens, and a heading is enough to catch it.
sh_guards=$(grep -oE "^# [0-9]+[.]" scripts/check.sh | tr -d " #." | sort -n | tr "\n" " " || true)
ps_guards=$(grep -oE "^# [0-9]+[.]" scripts/check.ps1 | tr -d " #." | sort -n | tr "\n" " " || true)
if [ "$sh_guards" != "$ps_guards" ]; then
  guard_fail "check.sh declares guards [$sh_guards] and check.ps1 declares [$ps_guards]. They are mirrors; add it to both."
fi
# 11. Every page the hub serves must have something to render.
#     index.html dispatches through a PAGES map and falls back to Kids for
#     an unknown id, so a page added to HubWeb.pages without a renderer
#     shows a tab with the WRONG PAGE UNDER IT rather than an error. Guard 3
#     only proves the page exists on both sides; this proves it was built.
hubhtml=hub/src/main/resources/web/index.html
for id in $(grep -hoE "HubPage[(]$q[^$q]+$q" "$hubweb" | sed -E "s/HubPage[(]$q//; s/$q//" | sort -u); do
  grep -qE "(^|[ ,{])$id: page" "$hubhtml" ||
    guard_fail "the hub serves a page called $id with no renderer in index.html ROUTES — it would silently show the root."
done
#     And every hash route the page links to, which is the same failure from
#     the other end. The GUI navigates by location.hash now, because it is
#     installed and the system Back button is the only navigation an installed
#     page has; an unknown route falls through to the root, so a parent taps a
#     row and lands back where they started with nothing to read. The root is
#     a key of its own, or the page cannot answer its own front door.
grep -qF "$q$q: page" "$hubhtml" ||
  guard_fail "index.html has no ROUTES entry for the root (a $q$q key). Every unknown route falls back to it, including #/."
for seg in $(grep -ohE "$q#/[a-z]+" "$hubhtml" | sed "s|.*#/||" | sort -u); do
  grep -qE "(^|[ ,{])$seg: page" "$hubhtml" ||
    guard_fail "index.html links to #/$seg and ROUTES has no renderer for it. The route falls back to the root, so the row appears to do nothing."
done
# The gate globs *Test.kt here, in check.ps1 and in CI. Anything else is
# skipped by all three and looks green.
misnamed=$(find app/src/test/java/io/yosemitekids/app core/src/test/kotlin/io/yosemitekids/app crawl/src/test/kotlin/io/yosemitekids/app -maxdepth 1 -type f ! -name '*Test.kt' | tr '\n' ' ')
if [ -n "$misnamed" ]; then
  guard_fail "these test files will never run: $misnamed — rename to *Test.kt"
fi

# 12. MainViewModel's working init block sits below every property.
#     It launches work that reads those properties from other threads, and
#     Kotlin runs property initialisers and init blocks in textual order: a
#     declaration below the init re-runs after it (the kid's chip choices
#     init had just loaded reset to null, every time), and a property the IO
#     thread reads before its initialiser has run is null (orderChannels got
#     sort = null and the app died at launch). Move the block, never the
#     property.
vm=app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt
last_init=$(grep -n '^    init {' "$vm" | tail -1 | cut -d: -f1 || true)
last_prop=$(grep -nE '^    (private |internal |public )?(override )?(lateinit )?(var|val) ' "$vm" | tail -1 | cut -d: -f1 || true)
if [ -z "$last_init" ] || [ -z "$last_prop" ] || [ "$last_init" -le "$last_prop" ]; then
  guard_fail "MainViewModel.kt: the init block (line ${last_init:-none}) must come after the last property declaration (line ${last_prop:-none}) — it starts work that reads them from other threads."
fi

# 13. The hub's build context is an allow-list. The image is built from the
#     repo root (CI, or a docker build on the NAS), which on the NAS also holds data/ — the family's
#     config and tokens, owned by the hub's uid and unreadable by the user
#     running the build: the build died on it before compiling anything.
#     .dockerignore must start by excluding everything and let in only what
#     the Dockerfile copies, one line per COPY source.
first=$(grep -vE '^\s*(#|$)' .dockerignore 2>/dev/null | head -1 || true)
if [ "$first" != "*" ]; then
  guard_fail ".dockerignore must begin with a bare '*' (exclude everything) — the hub build context would otherwise include data/ and .git."
fi
for src in $(grep -E '^COPY ' hub/Dockerfile | grep -v -- '--from=' | sed -E 's/^COPY +//' | awk '{NF--; print}' | tr ' ' '\n' | sort -u); do
  grep -qxF "!${src%/}" .dockerignore || grep -qxF "!${src%/}/" .dockerignore ||
    guard_fail "hub/Dockerfile copies '$src' but .dockerignore does not allow it (add '!$src') — the image build would fail with 'not found'."
done

# 14. Every route LanServer answers has a row in docs/LAN-API.md.
#     The table is where the phone side, the hub and a parent with curl learn
#     what a device does; a route added to LanServer.handle and not to the
#     table exists for nobody but its author. /join-hub and /leave-hub had
#     been missing for a whole round before this guard existed.
#     Routes are read out of LanServer.kt in both spellings a route has had,
#     a `path == "/x"` test and a `"GET", "/x"` LanServer.Route entry, and a
#     read that finds none fails: a for-loop over an empty list says nothing,
#     so when Pairing.kt was split (ROADMAP 10.8) a stale path would have
#     left this guard passing over no routes at all.
lansrv=app/src/main/java/io/yosemitekids/app/data/LanServer.kt
lan_routes14=$(grep -oE '(path == |"(GET|POST)", )"/[a-z0-9._-]+"' "$lansrv" | grep -oE '/[a-z0-9._-]+' | sort -u || true)
[ -n "$lan_routes14" ] || guard_fail "guard 14 read no routes out of $lansrv; it is blind."
for r in $lan_routes14; do
  grep -qE "(GET|POST) $r[^a-z-]" docs/LAN-API.md ||
    guard_fail "LanServer answers $r and docs/LAN-API.md has no row for it. Add it to the route table."
done

# 15. The settings form adopts the whole of what it saved.
#     A save returns the STAMPED document, which is not the form: it carries
#     units a co-parent's push landed under the open form and keeps the
#     disk's copy of sections the editor left alone. Adopt that as the
#     baseline while the form keeps its own lists, and the next save shows
#     the stamper a unit in `base` and not in `next` — a deletion. A
#     co-parent's channel was tombstoned by this phone's second tap, and
#     every tap re-minted the AI unit. So `baseline` is assigned in exactly
#     one place, adopt(), which moves the form's fields in the same snapshot.
#     SettingsFormSaveTest proves the path is idempotent; this proves the
#     screen still goes through it.
settings=app/src/main/java/io/yosemitekids/app/ui/Settings.kt
baseline_writes=$(grep -cE '^\s*baseline = ' "$settings" || true)
if [ "$baseline_writes" -ne 1 ] || ! grep -q 'fun adopt(result: FormSave)' "$settings"; then
  guard_fail "Settings.kt assigns baseline in $baseline_writes places (must be exactly one, inside adopt(result: FormSave)). Route every save through saveForm() and adopt(), so the form takes the carried units too."
fi
if grep -qE 'configStore\.save\(' "$settings" && [ "$(grep -cE 'configStore\.save\(' "$settings" || true)" -ne 1 ]; then
  guard_fail "Settings.kt calls configStore.save() directly more than once (the kid migration before the form exists is the one allowed). The form's saves go through saveForm() so the stamped result is adopted."
fi

# 16. Today's bonus minutes come from two stores, each read in exactly one
#     place. The legacy LAN grant lands in prefs "bonusMs"; the config's
#     grants are taken by id into prefs "grants". SessionGuard.bonusMs() is
#     the one sum. A second reader of either store would add the two up its
#     own way, and the settings root, the stats screen and the enforcement
#     path could then disagree about how much time a kid has today.
guardsrc=app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt
for pair in 'getLong("bonusMs"' 'getString("grants"'; do
  reads=$(grep -cF "$pair" "$guardsrc" || true)
  if [ "$reads" -ne 1 ]; then
    guard_fail "SessionGuard.kt reads $pair in $reads places (must be exactly one). Sum the two stores in bonusMs() and read that."
  fi
done

# 17. One crawler, one version stamp. The crawl loop lives in :crawl
#     (IndexCrawlRun) so the hub and the phone run the same batch; a second
#     copy of the loop in the app is the drift CLAUDE.md warns about. And the
#     cursor stamp is the generated ExtractorVersion: a BuildConfig field for
#     it would let the app and the hub stamp cursors differently while
#     believing they agree, and a cursor is readable only by its own stamp.
if grep -q "EXTRACTOR_VERSION" app/build.gradle.kts; then
  guard_fail "app/build.gradle.kts defines EXTRACTOR_VERSION again. The stamp is :crawl's generated ExtractorVersion.VALUE; there is one."
fi
if grep -rq "PAGES_PER_RUN\s*=" app/src/main/java; then
  guard_fail "the app defines its own PAGES_PER_RUN. The crawl loop is IndexCrawlRun in :crawl; the worker only calls it."
fi

# 18. The mirror must at least parse. Guard 10 compares the two scripts'
#     headings, not their syntax, and the PowerShell one sat unparseable for
#     a whole round (guard 14's foreach never closed) while the bash one, the
#     only one CI runs, stayed green. So each script syntax-checks the other
#     when the other's interpreter is on this machine. On a Linux runner with
#     no PowerShell this is a no-op, which is exactly why the author's own
#     machine has to run the gate before a commit.
ps=$(command -v pwsh || command -v powershell || true)
if [ -n "$ps" ]; then
  perr=$("$ps" -NoProfile -ExecutionPolicy Bypass -Command '$e=$null; [void][System.Management.Automation.Language.Parser]::ParseFile("scripts/check.ps1", [ref]$null, [ref]$e); $e | ForEach-Object { "{0}: {1}" -f $_.Extent.StartLineNumber, $_.Message }' 2>&1 || true)
  [ -z "$perr" ] || guard_fail "scripts/check.ps1 does not parse: $perr"
fi

# 19. The hub's service worker caches the shell and never the family.
#     This origin serves a family's whole configuration behind a session
#     cookie, and anything a worker caches lands in Cache Storage, which
#     outlives the session, the sign-out and the tab. SHELL is therefore an
#     allow-list of static assets, and every other request is passed through
#     untouched — /api included. A one-line edit here would silently write
#     kids, rules and device names to disk in every browser that ever opened
#     the page.
sw=hub/src/main/resources/web/sw.js
shell_paths=$(sed -n "/^var SHELL/,/\]/p" "$sw" | grep -oE "$q/[A-Za-z0-9./-]*$q" | tr -d "$q" || true)
[ -n "$shell_paths" ] || guard_fail "cannot read SHELL out of $sw; guard 19 is blind."
for p in $shell_paths; do
  case "$p" in
    /|/manifest.webmanifest|/parent-tokens.css|/icon-*.png) ;;
    *) guard_fail "the hub's service worker caches $p. SHELL is a static-asset allow-list — caching anything else puts family data in Cache Storage." ;;
  esac
done
grep -q "SHELL.indexOf(url.pathname) === -1" "$sw" ||
  guard_fail "the hub's service worker no longer skips paths outside SHELL, so every request would pass through its cache."

# 20. Every asset the GUI names is actually served.
#     "/" answers anything with no route of its own, so a renamed icon does
#     not 404 — it returns the page's HTML with a 200, and the manifest is
#     merely ignored. The app then stops being installable and nothing says
#     why.
srv=hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt
named=$( { grep -oE "${q}src${q}: ${q}/[A-Za-z0-9.-]+${q}" hub/src/main/resources/web/manifest.webmanifest || true;
           grep -oE "href=${q}/[A-Za-z0-9.-]+${q}" hub/src/main/resources/web/index.html || true; } |
         grep -oE "/[A-Za-z0-9.-]+" | sort -u || true)
[ -n "$named" ] || guard_fail "neither the manifest nor index.html names a single asset; guard 20 is blind."
for a in $named; do
  grep -q "${q}$a${q}" "$srv" ||
    guard_fail "the hub GUI references $a and HubServer serves no such route — the catch-all would answer it with the page HTML, and the icon or manifest would fail silently."
done

# 21. A grant that arrives in the config has to be applied by the device
#     that receives it.
#     Grants were moved into the merged config so a television asleep when a
#     parent tapped "Add time" would find the minutes when it woke. Nothing
#     read them: Whitelist.grantsFor had no caller anywhere, and every path
#     that computes a budget takes grants as a defaulted empty list, so only
#     the granting phone and the LAN fast path ever applied one. The feature
#     was shipped, documented and dead. Nothing failed, because a function
#     with no caller breaks no test.
if ! grep -q "applyGrants(" app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt; then
  guard_fail "ConfigSync no longer applies the config's grants on arrival — a device that was asleep when the parent granted time silently never gets it."
fi
if ! grep -rq "grantsFor(" app/src/main/java; then
  guard_fail "nothing in the app reads Whitelist.grantsFor, so config-carried grants reach every device and are applied by none."
fi

# 22. The hub answers a device's routes, or refuses them by name. Never with
#     the page.
#     HubServer registers "/" last so an unknown path lands on the admin GUI
#     rather than a 404 a parent has to interpret. For a human that is right;
#     for a device it is a lie. A phone sweeps /watchstate, /verdicts and
#     /stats across EVERY paired peer including the hub: all three answered
#     200 with HTML, the two mergers parsed it to nothing, and StatsCache
#     wrote index.html into files/stats_cache/ on every sweep for ever.
#     Nothing failed, because a 200 is a success.
hubsrv=hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt
device_only=$(sed -n '/val DEVICE_ONLY = setOf(/,/)$/p' "$hubsrv")
[ -n "$device_only" ] || guard_fail "HubServer.kt declares no DEVICE_ONLY set; guard 22 is blind."
# The device's routes, read as guard 14 reads them.
lansrv=app/src/main/java/io/yosemitekids/app/data/LanServer.kt
lan_routes22=$(grep -oE '(path == |"(GET|POST)", )"/[a-z0-9._-]+"' "$lansrv" | grep -oE '/[a-z0-9._-]+' | sort -u || true)
[ -n "$lan_routes22" ] || guard_fail "guard 22 read no routes out of $lansrv; it is blind."
for r in $lan_routes22; do
  if grep -qF "createContext(${q}$r${q})" "$hubsrv"; then continue; fi
  grep -qF "${q}$r${q}" <<<"$device_only" ||
    guard_fail "LanServer answers $r and the hub neither implements it nor names it in HubServer.DEVICE_ONLY — its catch-all would hand a device the admin page with a 200."
done

# 23. The browser mints no identifiers.
#     A kid id is a merge key — `kid|<id>`, and the key of every per-kid
#     overlay, grant, verdict and device assignment filed under that child.
#     The GUI minted them from the clock (the low eight hex of Date.now()),
#     which is sequential, guessable and identical for two kids added in the
#     same millisecond on two faces of one household. A collision does not
#     fail; it merges two children into one profile with one set of rules.
#     Reading a clock in the browser is still fine and will be needed (the
#     hub takes a grant's local date from the parent's browser on purpose,
#     PLAN-hub-parity D22) — minting an id from one is not.
huihtml=hub/src/main/resources/web/index.html
for mint in 'toString(16)' 'Math.random' 'randomUUID'; do
  if grep -qF "$mint" "$huihtml"; then
    guard_fail "$huihtml mints an id with $mint. Ids are merge keys: leave the id off and let HubWeb mint it with Profile.newId(), or two faces of one household collide and two children become one profile."
  fi
done
grep -q "Profile.newId(" hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt ||
  guard_fail "HubWeb no longer mints kid ids with Profile.newId(). Something has to: the browser deliberately sends a kid with no id at all."

# 24. A device tells the hub who it is, and the hub reads the same header.
#     The hub authenticates a device by a token IT minted at enrolment, which
#     no device has ever heard of; every device resolves
#     config.deviceProfiles by its own pairing token. X-Device-Id is the only
#     bridge between the two, and it spans two modules with nothing tying the
#     spelling together — rename it on one side and everything still
#     compiles, every test still passes, and "this device is for Emma" goes
#     back to doing nothing at all, silently, because a map lookup that
#     misses is indistinguishable from a device nobody assigned.
for f in app/src/main/java/io/yosemitekids/app/data/LanClient.kt \
         hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt; do
  grep -qF "${q}X-Device-Id${q}" "$f" ||
    guard_fail "$f no longer names ${q}X-Device-Id${q}. Both ends must spell it the same, or the hub cannot key a device→kid assignment by anything the device will ever read."
done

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
#     cost of guessing — and a second route that verified the secret its own
#     way would restore both holes without failing a single test.
hubmain=hub/src/main/kotlin
#    (a) One header name, named once. A second spelling is a second gate.
admin_hdr=$(grep -rhoF "${q}X-Admin-Token${q}" $hubmain | wc -l || true)
if [ "$admin_hdr" -ne 1 ]; then
  guard_fail "${q}X-Admin-Token${q} appears $admin_hdr times in $hubmain (must be exactly once, in adminGate). Every presentation of the admin secret goes through that one gate."
fi
#    (b) The throttle is consulted in exactly one place, and that place is the
#        gate. A route that asked mayAttempt() itself would be a route that
#        could forget to.
stray_attempt=$(grep -rlF "mayAttempt()" $hubmain | grep -vE "/(HubSessions|HubServer)[.]kt$" | tr "\n" " " || true)
if [ -n "$stray_attempt" ]; then
  guard_fail "mayAttempt() is called in $stray_attempt. Only adminGate() may ask; everything else goes through it."
fi
attempts=$(grep -cF "mayAttempt()" "$hubsrv" || true)
if [ "$attempts" -ne 1 ]; then
  guard_fail "HubServer.kt calls mayAttempt() $attempts times (must be exactly one, inside adminGate)."
fi
gate_owner=$(awk '/ fun /{last=$0} /mayAttempt\(\)/{print last; exit}' "$hubsrv" || true)
case "$gate_owner" in
  *"adminGate("*) ;;
  *) guard_fail "mayAttempt() is called from '${gate_owner:-nothing}', not from adminGate(. The throttle must run before any derivation, in the one gate." ;;
esac
#    (c) Nothing prints a credential. The boot line may name the regime — "a
#        password is set" — but a VALUE reaches a println only by interpolation
#        or concatenation, and a container log is a broadcast: docker logs
#        replays it from the beginning, Container Manager shows it in a web UI,
#        and a log driver ships it to a file whose permissions have nothing to
#        do with /data.
printed=$(grep -rniE "println|print\(|System[.]err" $hubmain | grep -iE "password|secret" | grep -E '[$+]' || true)
if [ -n "$printed" ]; then
  guard_fail "the hub prints something on a line naming a password or secret: $printed — name the regime, never the value."
fi
#    (d) Recovery is a token you already hold, not a route. A reset endpoint on
#        a box whose stated future is facing the internet is a second front
#        door, and every one of these names is what that door gets called.
for door in "/forgot" "/reset" "/recover"; do
  if grep -rqF "createContext(${q}${door}${q})" $hubmain; then
    guard_fail "the hub serves $door. Recovery is the token from the log, deliberately not a route — a reset endpoint is a second front door on a box meant to face the internet."
  fi
done

# 26. Parity per CONTROL, not per group.
#     Guards 1-3 hold the two faces to the same GROUPS, and a group is too
#     coarse to be a promise: hubReady is permanent, so a control added inside
#     a group the hub already renders slips through with nothing to notice.
#     That is not hypothetical. It had happened twice and both were live:
#     screen-time-rules claimed the hub while the hub drew four of a kid's
#     rules — no minVideoMinutes, no pause — and blocked-times claimed the hub
#     with no windows editor at all. Four clauses, because "the two faces
#     agree" is four separate properties and each fails on its own.
wl=core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt
mtext=$(cat "$manifest")
#    (a) Every config leaf is claimed by exactly one control, or exempted by
#        name WITH a reason. A field with nothing to set it is a field a parent
#        cannot reach on either face, and it fails here on the day it is added
#        rather than in a message from a family six months later.
#        Whitelist, Limits and AiConfig only: the classes nested inside them
#        (WhitelistEntry, Profile, TimeWindow, Grant, Pin) are not walked, so
#        a leaf like Pin.rank is covered only by whatever claims its
#        container. Extend the list below, and its twin in check.ps1, if that
#        ever stops being enough.
class_props() {   # $1 = data class name; prints its declared properties
  # One line, because the lint at the top of this file reads a line at a time.
  awk -v head="data class $1(" 'index($0, head) == 1 { inside = 1; next } inside && /^\)/ { exit } inside' "$wl" | grep -oE "^    val [A-Za-z]+" | awk '{ print $2 }' || true
}
for cls in "Whitelist:" "Limits:limits." "AiConfig:ai."; do
  props=$(class_props "${cls%%:*}")
  [ -n "$props" ] || guard_fail "guard 26 cannot read ${cls%%:*}'s properties out of $wl; it is blind."
  for p in $props; do
    path="${cls#*:}$p"
    claimed=0; exempt=0
    case "$mtext" in *"writes = $q$path$q"*) claimed=1 ;; esac
    case "$mtext" in *"$q$path$q to "*) exempt=1 ;; esac
    [ $((claimed + exempt)) -eq 1 ] ||
      guard_fail "$path is claimed by $claimed control and exempted $exempt times in SettingsSurface — want exactly one. Give it a SettingsControl with writes = $q$path$q, or add it to NOT_A_CONTROL with the reason there is nothing to set it."
  done
done
#    (e) Every kind the manifest can declare has a branch in the generic
#        renderer. Clause (b) asks only CUSTOM controls to prove themselves,
#        because everything else is supposed to be drawn from the declaration —
#        so a kind added to the enum and not to renderControl() falls through
#        to null and the control is absent from a page that still passes every
#        other check here.
kinds=$(awk -F'[{}]' '/^enum class ControlKind/ { print $2 }' "$manifest" | tr -d " " | tr "," " " || true)
[ -n "$kinds" ] || guard_fail "guard 26 cannot read ControlKind out of $manifest; it is blind."
for k in $kinds; do
  if [ "$k" != "CUSTOM" ]; then
    grep -qF "c.kind === $q$k$q" "$hubhtml" ||
      guard_fail "ControlKind.$k has no branch in renderControl() in $hubhtml, so a control of that kind draws nothing at all. Give it one — the manifest must not be able to declare something the hub silently drops."
  fi
done
#    (b)-(d), per control, read in file order: a control belongs to the section
#        declared above it, which is what lets the section's own where/hubReady
#        decide whether the hub owes it anything.
#        From the list down, so the `data class SettingsControl(` declaration
#        above it is not read as a control of its own.
records=$(sed -n "/val sections: List<SettingsSection> = listOf(/,\$p" "$manifest" | tr "\n" " " | sed -E "s/SettingsSection[(]/\n@S /g; s/SettingsControl[(]/\n@C /g")
ready=0
declared=""
while IFS= read -r rec; do
  case "$rec" in
    "@S "*)
      ready=0
      case "$rec" in *"Where.BOTH, true,"*|*"Where.HUB, true,"*) ready=1 ;; esac
      continue ;;
    "@C "*) ;;
    *) continue ;;
  esac
  rest=${rec#*$q}
  id=${rest%%$q*}
  case "$id" in
    *[!a-z0-9-]*|"") guard_fail "guard 26 cannot read a control id out of $manifest; it is blind." ;;
  esac
  declared="$declared $id"
  case "$rec" in *"kind = ControlKind.CUSTOM"*) kind=CUSTOM ;; *) kind=PLAIN ;; esac
  case "$rec" in
    *"where = Where.PHONE"*) face=PHONE ;;
    *"where = Where.HUB"*) face=HUB ;;
    *) face=BOTH ;;
  esac
  # Empty first, so `why = ""` does not read as a reason.
  case "$rec" in *"why = $q$q"*) haswhy=0 ;; *"why = $q"*) haswhy=1 ;; *) haswhy=0 ;; esac
  #  (b) A control the hub is expected to have is either drawn generically from
  #      the manifest or hand-written and marked. Nothing may be merely claimed.
  if [ "$face" != PHONE ] && [ "$ready" = 1 ] && [ "$kind" = CUSTOM ]; then
    grep -qE "data(-|set[.])control ?= ?$q$id$q" "$hubhtml" ||
      guard_fail "the control $q$id$q is on the hub's list and index.html does not build it. A CUSTOM control is hand-written, so mark its card data-control=$q$id$q; anything a generic renderer could draw should not be CUSTOM."
  fi
  #  (c) A control the phone is expected to have is asked for by id. The
  #      manifest owns the words, so the reference is load-bearing rather than
  #      ceremonial — without it there is no label to render. CUSTOM controls
  #      are exempt on purpose: their words are their own, which is what CUSTOM
  #      means, so a reference there would prove nothing.
  if [ "$face" != HUB ] && [ "$kind" != CUSTOM ]; then
    grep -rqF "ctl($q$id$q)" app/src/main/java/io/yosemitekids/app/ui ||
      guard_fail "the control $q$id$q is declared for the phone and no ui/*.kt asks for it. Render it with ctl($q$id$q), or move it to Where.HUB and say why."
  fi
  #  (d) "Specific to each" is a decision, and one with no recorded reason is
  #      re-argued every round by someone who cannot tell it from an omission.
  if [ "$face" != BOTH ] && [ "$haswhy" = 0 ]; then
    guard_fail "the control $q$id$q is ${face}-only with a blank why. Say what the other face cannot do, where the next session will meet it."
  fi
done <<RECORDS
$records
RECORDS
[ -n "$declared" ] || guard_fail "guard 26 read no controls out of $manifest; it is blind."
#        And the other direction, which (c) alone does not cover: an id the
#        phone asks for and the manifest does not declare. control() throws,
#        and it throws at render time on a screen a parent just opened.
for asked in $(grep -rhoE "ctl[(]$q[a-z0-9-]+$q[)]" app/src/main/java/io/yosemitekids/app/ui | sed -E "s/ctl[(]$q//; s/$q[)]//" | sort -u || true); do
  case " $declared " in
    *" $asked "*) ;;
    *) guard_fail "the phone asks for a settings control called $q$asked$q, which SettingsSurface does not declare. SettingsSurface.control() throws — on the screen, in front of a parent." ;;
  esac
done

# 27. The hub reads the family's calendar, and never its own.
#     A container runs UTC and the family does not. A hub in UTC and a family
#     in Auckland disagree for thirteen hours of every day, so the symptom of
#     getting this wrong is bonus minutes that stop working in the evening,
#     for some households, some of the time. Nothing throws; the container is
#     right about its own clock and wrong about the family's.
#
#     This guard used to say "the hub reads no calendar" and ban four names.
#     The prose was already ahead of the code — a ZoneId.of(cfg.homeZone) call
#     would have passed it while the comment claimed it could not — and the
#     watch ledger has since made that path a real one: HubUsage windows the
#     family's minutes by the family's own day, taken from Whitelist.homeZone.
#     So the rule is now stated as what it actually is, in two clauses.
#
#     (a) The container's OWN calendar stays unreachable. Every local day and
#         local midnight the hub *stores* still arrives from the parent's
#         browser, bounded and never computed: HubWeb.PAUSE_MAX_AHEAD_MS for a
#         pause, GRANT_MAX_DAYS_AWAY for the day a grant names. Same rule
#         ConfigStamp.stamped(today = null) encodes, and the reason
#         HubStore.edit passes null — a day that ends hours early on the NAS
#         tombstones a grant at teatime and takes a kid's minutes away.
for cal in "LocalDate" "LocalDateTime" "Calendar" "SimpleDateFormat" "ZoneId.systemDefault" "TimeZone.getDefault"; do
  dated=$(grep -rlF "$cal" hub/src | tr "\n" " " || true)
  [ -z "$dated" ] || guard_fail "$dated names $cal. The container's clock is UTC and the family's is not — that is why HubStore.edit passes today = null. A day or a midnight arrives from the parent's browser and the hub only checks how far away it is (HubWeb.PAUSE_MAX_AHEAD_MS, HubWeb.GRANT_MAX_DAYS_AWAY); a day the hub needs for itself comes from Whitelist.homeZone through FamilyDay.zoneOrNull, which answers null rather than guessing."
done
#     (b) A zone reaches this box from the family's config or not at all.
#         Nothing above would stop the next person writing ZoneId.of("UTC") or
#         reading one out of an environment variable — both of which look
#         local and correct and are the same bug in a different hat. A
#         YOSEMITE_KIDS_TZ env var was considered and rejected for exactly
#         that reason: one more thing to get wrong on the NAS, and silently
#         wrong the week a family travels.
zoned=$(grep -rn "ZoneId\|ZoneOffset\|atZone(" hub/src/main | grep -v "homeZone" || true)
[ -z "$zoned" ] || guard_fail "the hub names a time zone that did not come from the family's config:
$zoned
A zone on this box is Whitelist.homeZone or it is nothing. Route it through FamilyDay.zoneOrNull(cfg.homeZone), which answers null when the family has named none — a container that guessed would trim a household in Auckland a day early, every day, with nothing to show for it."

# 28. One backup envelope, because two faces write it and two faces read it.
#     The phone exports through Backup and the hub serves GET /api/backup, and
#     the whole point of taking a file off the NAS is the day the NAS is gone
#     and a phone is all that is left. Two copies of `kind` and `schema` drift
#     in one release and the file silently stops crossing — with the symptom
#     arriving on the worst day it could. So the envelope is declared once, in
#     :core, and every other file reads the constants from there.
envelope=core/src/main/kotlin/io/yosemitekids/app/data/BackupFile.kt
for word in "yosemite-kids-backup" "pickwick-backup"; do
  homes=$(grep -rlF "$q$word$q" app/src/main core/src/main crawl/src/main hub/src/main || true)
  if [ "$homes" != "$envelope" ]; then
    guard_fail "the backup envelope's $q$word$q is spelled out in [${homes:-nothing}]. It belongs in $envelope alone — a phone must be able to open a file the hub wrote, and the reverse."
  fi
done


# 29. A device route the hub answers is authenticated, every time.
#     Guard 22 holds the hub to answering a device's routes or refusing them
#     by name; this is the other half of the same decision. The moment a route
#     moves off DEVICE_ONLY it stops being a 404 to the whole LAN and starts
#     serving a body, and `/verdicts` is the first one whose body is about the
#     family's *viewing* rather than their settings — a verdict carries the
#     title, channel and thumbnail of something a child watched or was stopped
#     from watching. Forgetting `authorised(ex)` in a new handler compiles,
#     passes every other check here, and is invisible from outside unless
#     someone thinks to call the route with no token.
hubsrv=hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt
# The device's routes, read as guard 14 reads them.
lansrv=app/src/main/java/io/yosemitekids/app/data/LanServer.kt
lan_routes29=$(grep -oE '(path == |"(GET|POST)", )"/[a-z0-9._-]+"' "$lansrv" | grep -oE '/[a-z0-9._-]+' | sort -u || true)
[ -n "$lan_routes29" ] || guard_fail "guard 29 read no routes out of $lansrv; it is blind."
for r in $lan_routes29; do
  reg=$(grep -F "createContext(${q}$r${q})" "$hubsrv" || true)
  [ -n "$reg" ] || continue
  fn=$(printf "%s" "$reg" | sed -nE "s/.*guarded\(ex\) \{ ([a-zA-Z]+)\(ex\).*/\1/p")
  [ -n "$fn" ] || guard_fail "the hub registers $r in a shape guard 29 cannot read. Keep it as createContext(${q}$r${q}) { ex -> guarded(ex) { <handler>(ex) } } so the handler can be found."
  body=$(awk -v f="    private fun $fn(ex: HttpExchange)" 'index($0, f) == 1 { inside = 1 } inside { print; if (inside && /^    }$/) exit }' "$hubsrv")
  [ -n "$body" ] || guard_fail "guard 29 cannot find $fn(ex: HttpExchange) in $hubsrv; it is blind."
  grep -q "authorised(ex)" <<<"$body" ||
    guard_fail "the hub answers $r in $fn() without calling authorised(ex). That route is open to every peer on the LAN — take it back to DEVICE_ONLY or gate it on an enrolled token."
done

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
#     device row that happens to share its path — /status, /config and
#     /verdicts all appear in both tables and mean different things.
hubsrv=hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt
#
#     Table ROWS only, not the whole section: /status, /config and /verdicts
#     are all named in the paragraph introducing the table, so a section-wide
#     grep would count the sentence that says a route exists as documentation
#     of what it answers, which is the thing this guard is for.
hubdoc=$(awk '/^## The hub.s routes/ { f = 1 } f && /^[|] / { print }' docs/LAN-API.md)
[ -n "$hubdoc" ] ||
  guard_fail "docs/LAN-API.md has no \"## The hub's routes\" heading with a route table under it; guard 30 is blind."
# Digits and dots included: /kid-tokens.css, /sw.js and the icon routes are
# registered too, and the old class saw none of them - 18 of ~24 routes.
hub_routes=$(grep -oE "createContext\(${q}/[a-z0-9._/-]*${q}" "$hubsrv" | grep -oE "/[a-z0-9._/-]*" | sort -u || true)
[ -n "$hub_routes" ] ||
  guard_fail "guard 30 read no createContext(${q}/…${q}) routes out of $hubsrv; it is blind."
for r in $hub_routes; do
  # A /kid path registered on this listener is guard 57's violation, not a
  # missing doc row: the kid's routes are documented in their own section and
  # are registered by HubKidServer. "Add it to the route table" would be the
  # wrong instruction, and it would fire ahead of the guard that has the right
  # one. (Before route patterns learned about digits, this was skipped here by
  # accident rather than on purpose.)
  case "$r" in /kid|/kid/*) continue ;; esac
  # A prefix context ("/api/") is documented by the routes underneath it, so
  # match on the stem. "/" is the page and the catch-all, and has a row of its
  # own saying exactly that.
  [ "$r" = "/" ] || r=${r%/}
  grep -qE "(GET|POST) $r[^a-z-]" <<<"$hubdoc" ||
    guard_fail "the hub registers $r and docs/LAN-API.md's hub section has no row for it. Add it to the route table — that table is the only place the hub's wire is written down."
done
# 31. The form factor is decided in exactly one place.
#     The same two-line UiModeManager check was inlined in four files and the
#     answer travelled onward under four different names (cards, rounded,
#     greet, voice), so no call site could tell whether two screens were
#     making the same decision or two different ones. FormFactor.kt is now the
#     only place that asks, and DeviceKind.kt is the deliberate exception: it
#     looks identical but answers "what kind of device is this on the LAN",
#     which decides whether a device auto-assumes the KID role. Folding them
#     together would couple pairing behaviour to a layout concern.
ffhits=$(grep -rl "UI_MODE_TYPE_TELEVISION" --include=*.kt app/src/main | sort || true)
ffwant="app/src/main/java/io/yosemitekids/app/data/DeviceKind.kt
app/src/main/java/io/yosemitekids/app/ui/FormFactor.kt"
[ "$ffhits" = "$ffwant" ] ||
  guard_fail "the form factor is detected somewhere new. Call formFactorOf() (or read LocalFormFactor in a container) instead of asking UiModeManager again. Found in:
$ffhits"

# 32. Containers read LocalFormFactor; leaves take a parameter.
#     This is the rule that keeps every @Preview and Compose test able to
#     render the other shape. Break it and nothing fails - the app compiles,
#     runs on a device, and quietly becomes impossible to check in the shape
#     you are not holding. That silence is exactly why it is a guard and not a
#     comment. A leaf wanting the form factor takes it as a parameter whose
#     default is LocalFormFactor.current, so the caller can always override.
#     Screen hosts are the sanctioned readers, named here so that adding one
#     is a visible decision in a diff rather than a habit.
ffread=$(grep -rn "LocalFormFactor.current" --include=*.kt app/src/main | grep -vE ": *FormFactor *= *LocalFormFactor\.current" | grep -vE "/(FormFactor|YosemiteScreen)\.kt:" || true)
[ -z "$ffread" ] ||
  guard_fail "LocalFormFactor.current is read outside a default-parameter expression. Containers may read it; a leaf takes 'formFactor: FormFactor = LocalFormFactor.current' so a preview or test can pass the other one:
$ffread"

# 33. Every shelf the home screen names is a shelf the home can draw.
#     The home is one list of shelves now, ordered by string id, and the walk
#     that draws it is a `when` on that id. Name a shelf in HomeShelf and
#     forget either half - the catalogue it must appear in, or the branch that
#     renders it - and nothing fails: the id is a legal thing to save, the
#     parent's future editor will offer to move it, and it draws nothing at
#     all, silently, on both form factors. The compiler cannot help: `when`
#     over a String has no exhaustiveness, which is the price of ids that
#     survive a build inserting a shelf in the middle.
shelf_src=core/src/main/kotlin/io/yosemitekids/app/ui/HomeSections.kt
shelves_src=app/src/main/java/io/yosemitekids/app/ui/HomeShelves.kt
shelf_ids=$(sed -n '/object HomeShelf {/,/^}/p' "$shelf_src" | grep -oE 'const val [A-Z_]+' | awk '{print $3}' || true)
[ -n "$shelf_ids" ] || guard_fail "no ids found in object HomeShelf; guard 33 is blind."
shelf_catalogue=$(sed -n '/val HOME_SHELVES/,/^)/p' "$shelf_src")
for id in $shelf_ids; do
  grep -q "HomeShelf\.$id\b" <<<"$shelf_catalogue" ||
    guard_fail "HomeShelf.$id is not in HOME_SHELVES, so no home ever draws it. Add it to the catalogue, or delete the id."
  grep -q "HomeShelf\.$id ->" "$shelves_src" ||
    guard_fail "HomeShelf.$id has no branch in HomeShelves.kt. A shelf a parent can order and the home cannot draw fails silently, on both form factors."
done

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
tl_src=app/src/main/java/io/yosemitekids/app/ui/TimeLeft.kt
[ -f "$tl_src" ] ||
  guard_fail "$tl_src is gone; guard 34 is blind. The chrome's live time-left value lives there."
tl_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' "$tl_src" || true)
tl_bad=$(echo "$tl_code" | grep -nE "SessionGuard|sessionGuard" || true)
[ -z "$tl_bad" ] ||
  guard_fail "TimeLeft.kt reads SessionGuard. The 1 Hz value must be interpolated from the last authoritative read (interpolateRemainingMs), not re-read - remainingAll() writes to prefs through rolloverIfNewDay(). Found: $tl_bad"
grep -qE "interpolateRemaining(Ms)?\(" <<<"$tl_code" ||
  guard_fail "TimeLeft.kt no longer calls interpolateRemaining. Whatever now produces the chrome's time-left must be a pure function with a test, or the value goes stale again."

# 35. A focus modifier only sees what comes AFTER it in the chain.
#     Two of them, and both fail in total silence.
#
#     onFocusChanged reports on the focus targets that FOLLOW it, so a
#     container watching its own subtree writes `.onFocusChanged { }
#     .focusGroup()`. Written the other way round it observes its ancestor
#     instead, the callback never fires for anything inside, and the feature
#     built on it - the TV nav rail collapsing when the remote leaves it -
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
#     after it to observe, and the rail never collapses - same silence.
#
#     Whitespace is stripped first, so a chain broken over four lines - which
#     is every chain in this codebase - reads as one string.
for f in $(find app/src/main -name '*.kt'); do
  flat=$(tr -d '[:space:]' < "$f")
  case "$flat" in
    *"focusGroup().onFocusChanged"*)
      guard_fail "$(basename "$f") writes .focusGroup().onFocusChanged. onFocusChanged only observes focus targets that FOLLOW it, so that order watches the ancestor and never fires for the group's own children. Write .onFocusChanged { }.focusGroup()." ;;
  esac
  # `|| true` inside each pipeline, not after it: with `set -o pipefail` a
  # grep that matches nothing — the case for almost every file — would
  # otherwise end the whole gate on its own success.
  all=$( { echo "$flat" | grep -oE '\.focusRestorer\([^)]*\)' || true; } | wc -l | tr -d ' ')
  ok=$( { echo "$flat" | grep -oE '\.focusRestorer\([^)]*\)\.(focusGroup|focusTarget|focusProperties)\(' || true; } | wc -l | tr -d ' ')
  [ "$all" = "$ok" ] ||
    guard_fail "$(basename "$f") applies .focusRestorer() with no focus target after it. It restores into the NEXT focus target in the chain; on its own it does nothing at all. Write .focusRestorer().focusGroup()."
  [ "$all" = "0" ] || [ "$(basename "$f")" != "YosemiteScreen.kt" ] ||
    guard_fail "YosemiteScreen.kt applies .focusRestorer(). On the page beside the TV nav rail its exit hook ate the LEFT press into the rail, and the focus loss it was meant to cure was measured on the emulator and does not happen. Leave the page a plain focusGroup; the content Box there says what was pressed."
done
rail_flat=$(tr -d '[:space:]' < app/src/main/java/io/yosemitekids/app/ui/TvNavRail.kt)
grep -qE '\.onFocusChanged\{[^}]*\}\.focusGroup\(\)' <<<"$rail_flat" ||
  guard_fail "TvNavRail.kt no longer has .onFocusChanged { }.focusGroup() on the rail's Column. That pair is how the host learns the remote has left the rail; without it the rail never collapses and nothing says so."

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
#     colour_temp (colourTemp in check.ps1) is the TEMPORARY exemption list,
#     empty since YosemiteScreen.kt and HomeScreens.kt were migrated. A file
#     put on it is NAMED on every run rather than hidden in the pattern, and
#     the guard fails the moment an exempt file is clean, so an exemption
#     cannot outlive its reason.
colour_files=$(ls app/src/main/java/io/yosemitekids/app/ui/*.kt | grep -vE '/(Theme|KidTokens|Icons|Settings[A-Za-z]*|KidsSettings|StatsScreen|SyncActivityScreen|DigestScreen)\.kt$' || true)
colour_temp=""
colour_pat='Color\(0x|Color\.White|Color\.Black'
for f in $colour_files; do
  base=$(basename "$f")
  hits=$(grep -nE "$colour_pat" "$f" | grep -vE '^[0-9]+:[[:space:]]*(//|\*|/\*)' || true)
  case " $colour_temp " in
    *" $base "*)
      [ -n "$hits" ] ||
        guard_fail "$base is clean now: remove it from guard 36's temporary exemption (colour_temp in check.sh, colourTemp in check.ps1)."
      echo "   guard 36: $base still carries colour literals - TEMPORARY exemption, remove at merge ($(echo "$hits" | wc -l | tr -d ' ') line(s))"
      ;;
    *)
      [ -z "$hits" ] ||
        guard_fail "colour literal on a kid-facing screen in $base. Use MaterialTheme.colorScheme, or kidTokens: artworkScrim/onArtwork over a picture or a scrim, timeWarning for time running out, action for the one thing to press. Found:
$hits"
      ;;
  esac
done

# 37. The player has no focusables.
#     Every key on the TV player goes through PlayerActivity.onKeyDown: one
#     integer cursor walks the toolbar slots, the two-button cards and the
#     track sheet. A focus modifier anywhere under the player's setContent
#     takes the d-pad away from that path - OK stops toggling playback - and
#     no screenshot catches it, because the controls still draw.
#     docs/SCREENS.md states the rule; this enforces it over every Player*.kt
#     file, comment lines excluded.
focus_bad=$(grep -nHE 'focusable\(|[fF]ocusRequester|onFocusChanged|tvFocusHighlight\(|focusTarget|focusProperties|focusGroup' app/src/main/java/io/yosemitekids/app/ui/Player*.kt | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|\*|/\*)' || true)
[ -z "$focus_bad" ] ||
  guard_fail "a focus modifier in the player. Its keys are the single onKeyDown cursor (TvToolbarSlot, handleTwoButtonKey); give the new control a cursor slot instead. Found:
$focus_bad"

# 38. Every unit ConfigStamp can mint is a unit ConfigMerge.merge decides.
#     A field can be added to Whitelist, toJson and fromJson, stamped in
#     ConfigStamp, claimed or exempted in SettingsSurface, and pass guard
#     26(a) and every test — and still never merge. The merge is a set of
#     hand-written loops, one per namespace, and a namespace with no loop is
#     rebuilt from the local document and never read from the peer. Nothing
#     throws: a co-parent's edit in that namespace is dropped by the first
#     device that merges it, silently, forever — which is exactly how per-kid
#     blocks and device assignments were once lost (the stamper's "Per-kid
#     overlays" comment records it). So every key ConfigStamp mints — a
#     `fun x(...) = "ns|..."` or a `const val X = "ns"` — must be named below
#     `fun merge(` in ConfigMerge.kt: as ConfigStamp.x, ConfigStamp::x, or the
#     bare "ns" literal the overlay loops take. Only the namespace is checked;
#     whether the loop is RIGHT is what core/src/test is for.
stamp_src=core/src/main/kotlin/io/yosemitekids/app/data/ConfigStamp.kt
merge_src=core/src/main/kotlin/io/yosemitekids/app/data/ConfigMerge.kt
merge_body=$(sed -n '/fun merge(/,$p' "$merge_src")
[ -n "$merge_body" ] || guard_fail "guard 38 cannot find fun merge( in ConfigMerge.kt; it is blind."
# One "name ns" per line: the Kotlin member and the namespace it mints.
stamp_units=$(grep -E '^    (fun [a-zA-Z]+\([^)]*\) *= *"[a-z.]+\||const val [A-Z_]+ *= *"[a-z.]+")' "$stamp_src" | sed -E 's/^    (fun|const val) ([A-Za-z_]+).*= *"([a-z.]+).*$/\2 \3/' || true)
unit_count=$(printf "%s\n" "$stamp_units" | grep -c . || true)
[ "$unit_count" -ge 10 ] || guard_fail "guard 38 read only $unit_count unit keys out of ConfigStamp.kt; it is blind."
while read -r name ns; do
  [ -n "$name" ] || continue
  grep -qE "ConfigStamp(\.|::)$name\b" <<<"$merge_body" ||
    grep -qF "\"$ns\"" <<<"$merge_body" ||
    guard_fail "ConfigStamp mints the unit \"$ns\" (ConfigStamp.$name) and nothing in ConfigMerge.merge decides it, so a co-parent's edit there is dropped by the first peer that merges it. Give the namespace a loop in merge() — the grants or pinned-hero block is the shape — and prove it in core/src/test."
done <<EOF
$stamp_units
EOF

# 39. The hub advertises the project's version, not one of its own.
#     The hub is a relay and never an authority, but HubStore.edit round-trips
#     the document through ConfigJson.toJson on every admin save — so an image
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
hub_gradle=hub/build.gradle.kts
hub_version=$(sed -nE 's/^val hubVersion = "([^"]+)".*/\1/p' "$hub_gradle" || true)
app_version=$(sed -nE 's/^ *versionName = "([^"]+)".*/\1/p' app/build.gradle.kts | head -1 || true)
[ -n "$hub_version" ] ||
  guard_fail "cannot read 'val hubVersion = \"…\"' out of $hub_gradle; guard 39 is blind. That literal is what GET /health advertises."
[ -n "$app_version" ] ||
  guard_fail "cannot read versionName out of app/build.gradle.kts; guard 39 is blind."
[ "$hub_version" = "$app_version" ] ||
  guard_fail "the hub says it is $hub_version and this release is $app_version. Set hubVersion in $hub_gradle to $app_version — a hub that reports the wrong version is worse than one that reports none, because the two-release config gate is checked against it."

# 40. The hub's service worker evicts only the caches it owns.
#     Cache Storage is per ORIGIN, not per worker. The activate handler used
#     to delete every key that was not its own, which is fine while this is
#     the only app here and a mutual wipe on every activation the moment it is
#     not — and a second app on this origin is the plan (the kid-facing web
#     player). The symptom would be two apps that are mysteriously never
#     available offline, in a file nobody looks at.
sw=hub/src/main/resources/web/sw.js
sw_prefix=$(sed -nE 's/^var PREFIX = "([^"]+)".*/\1/p' "$sw" || true)
[ -n "$sw_prefix" ] ||
  guard_fail "cannot read 'var PREFIX = \"…\"' out of $sw; guard 40 is blind. The worker names what it owns there."
grep -q "var CACHE = PREFIX +" "$sw" ||
  guard_fail "$sw builds CACHE without PREFIX, so what it owns and what it deletes are no longer the same thing."
sw_activate=$(awk '/addEventListener\("activate"/ { f = 1 } f { print; if (/^\}\);$/) exit }' "$sw" || true)
[ -n "$sw_activate" ] ||
  guard_fail "guard 40 cannot find the activate handler in $sw; it is blind."
grep -q "caches.delete(" <<<"$sw_activate" ||
  guard_fail "the activate handler in $sw evicts nothing; guard 40 is blind."
grep -q "indexOf(PREFIX) === 0" <<<"$sw_activate" ||
  guard_fail "the hub's service worker deletes caches it does not own. Cache Storage is per origin — filter on PREFIX before caches.delete, or the next app served from this hub and this one wipe each other's shells for ever."

# 41. Every response the hub makes carries the baseline security headers.
#     They were on the admin page alone, which is backwards: the page is the
#     one reply that is plainly ours, while a JSON error a browser was steered
#     into fetching is the one a sniffed content type or a frame has something
#     to work with. There is one funnel (respond) plus the page and the
#     assets, and each calls securityHeaders(ex) — so a fourth response path
#     added without it shows up here as a count that no longer matches.
#     HubServerTest.everyResponseCarriesTheBaselineSecurityHeaders proves the
#     three that exist actually send them; this is what notices a new one.
hubsrv=hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt
sends=$(grep -cF "ex.sendResponseHeaders(" "$hubsrv" || true)
headed=$(grep -cF "securityHeaders(ex)" "$hubsrv" || true)
[ "$sends" -ge 1 ] ||
  guard_fail "guard 41 found no ex.sendResponseHeaders( in $hubsrv; it is blind."
[ "$sends" = "$headed" ] ||
  guard_fail "$hubsrv writes $sends responses and only $headed of them call securityHeaders(ex). Every reply this server makes carries X-Content-Type-Options, X-Frame-Options and Referrer-Policy — route the new one through respond(), or call securityHeaders(ex) before sending its headers."


# 42. One place mints a pinned card, and one number is the row's ceiling.
#     Two faces edit the pinned hero — the phone's settings form and the
#     hub's browser — and the row's rules are arithmetic: ranks spaced by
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
pin_new=$(grep -rnE "[^A-Za-z]Pin\(" --include=*.kt app/src/main hub/src/main 2>/dev/null || true)
[ -z "$pin_new" ] ||
  guard_fail "a pinned card is built outside :core. The cap, the RANK_STEP spacing and the fail-closed filter live in Pins.withRow, and a card minted anywhere else has none of them. Found:
$pin_new"
#     (b) The renderer's ceiling and the editor's cap are one number. Two
#         would mean a card that saves, syncs and is never drawn.
grep -qE "^const val HOME_PINS_MAX = Pins[.]MAX$" core/src/main/kotlin/io/yosemitekids/app/ui/HomeSections.kt ||
  guard_fail "HOME_PINS_MAX must be Pins.MAX. A second 3 is a cap the home screen and the editor can disagree about, and the editor is the one a parent watches."
#     (c) The hub mints the ranks a browser sends it. index.html sends ids in
#         the parent's order and nothing else; HubWeb.applyPatch runs them
#         through Pins.withRow. Without that the page becomes the second
#         authority this guard exists to prevent.
grep -qF "Pins.withRow" hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt ||
  guard_fail "HubWeb no longer runs an incoming home patch through Pins.withRow, so whatever ranks a browser sent are what the family gets. See HubWeb.normalisedPins."
grep -qF "pins = normalisedPins(current, next)" hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt ||
  guard_fail "HubWeb's home patch no longer stores normalisedPins(current, next): the cards land as the browser sent them instead of being re-minted through Pins.withRow. Having the function in the file is not the same as calling it on the patch."

# 43. One spelling of a family day.
#     A day is a bucket key, and a value put in one bucket and read out of
#     another is not an error anybody sees — it is a budget that resets at the
#     wrong hour, or a grant that stops counting at teatime, for some
#     households, some of the time. Four things now bucket by day (a grant's
#     date, SessionGuard's tally, the digest's channel totals, UsageLedger's
#     cells) and until FamilyDay they each spelled it themselves.
#     (a) FamilyDay is the only file in :core that formats or parses one.
#         TimeWindows keeps java.util.Calendar deliberately and is not in the
#         pattern: a window is a stretch of CLOCK on a day of the WEEK, and it
#         buckets nothing.
famday=core/src/main/kotlin/io/yosemitekids/app/data/FamilyDay.kt
[ -f "$famday" ] || guard_fail "$famday is gone; guard 43 is blind. The family day is minted in one place or it is minted in four."
for cal in "LocalDate" "SimpleDateFormat"; do
  homes=$(grep -rlF "$cal" core/src/main | sort | tr "\n" " " || true)
  homes=${homes% }
  [ -z "$homes" ] || [ "$homes" = "$famday" ] ||
    guard_fail "$cal is spelled out in [$homes]. In :core it belongs in $famday alone — a second spelling of a day splits buckets with no visible symptom."
done
#     (b) The two stores that bucket a kid's minutes take their day from
#         FamilyDay, never from a format string of their own. The display-only
#         formatters in DigestScreen, KidStats, StatsScreen and
#         SettingsImportExport are deliberately left alone: if those disagree
#         by a day the symptom is a chart, not a lockout.
for f in app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt \
         app/src/main/java/io/yosemitekids/app/data/Stats.kt; do
  if grep -qF "${q}yyyyMMdd${q}" "$f"; then
    guard_fail "$f spells a day out for itself. Take it from FamilyDay.compact(FamilyDay.of(...)) — this file decides whether a child may watch, and it must bucket the same way everything else does."
  fi
done

# 44. The watch ledger is a counter, and a counter is not curation.
#     Prohibition 12 in .claude/skills/yosemite-kids-sync is the argument and
#     this is the enforcement. A `use|<kid>|<day>` unit would look exactly
#     like `grant|<id>`, slot into the unit table without anything looking
#     odd, and cost the family a status-fetch-merge-push between every pair of
#     peers plus a hub nudge to every enrolled device, once a minute, for as
#     long as anyone is watching — while a usage line a minute wiped their
#     30-line change log in half an hour.
#     (a) The merge, the stamper, the serializer and the model do not know
#         this type exists.
for f in ConfigMerge ConfigStamp ConfigJson Whitelist SyncDecision; do
  named=$(grep -lF "UsageLedger" "core/src/main/kotlin/io/yosemitekids/app/data/$f.kt" || true)
  [ -z "$named" ] || guard_fail "$f.kt names UsageLedger. A counter has no winner, it has a join — put it back in its own document, its own file and its own lock, and read prohibition 12 in the sync skill before arguing otherwise."
done
#     (b) merge() takes exactly two ledgers and nothing else. A `today`
#         parameter would sail straight past the clockless grep at the top of
#         this file while being precisely the clock that grep exists to keep
#         out — and the laws only hold for a FIXED today, which is never the
#         case across two devices whose windows differ. The window is trim(),
#         and it is local.
grep -qE "^    fun merge\(a: Ledger, b: Ledger\): Ledger( \{)?\$" \
  core/src/main/kotlin/io/yosemitekids/app/data/UsageLedger.kt ||
  guard_fail "UsageLedger.merge is no longer 'fun merge(a: Ledger, b: Ledger): Ledger'. Two ledgers, no clock, no window: a third parameter is a tombstone TTL in disguise, and two devices pruning different sets push at each other for ever."
#     (c) The hub's config store knows nothing about watch traffic. Config
#         commits, the fingerprint, sync.log and the five-slot version ring
#         must be unmoved by a minute of viewing.
for word in "UsageLedger" "HubUsage" "usage.json"; do
  named=$(grep -lF "$word" hub/src/main/kotlin/io/yosemitekids/hub/HubStore.kt || true)
  [ -z "$named" ] || guard_fail "HubStore.kt names $word. The ledger has its own file and its own lock for a reason: watch traffic must not move a fingerprint, rotate a restore slot, or push a family's change history out of a 30-line log."
done

# 45. One reader of the daily tally.
#     Copied from guard 16's shape, which holds the two bonus stores to one
#     reader each for exactly this reason. There are seven enforcement sites
#     in SessionGuard and half a dozen screens that show a number derived from
#     them; the moment one of them reads the raw counter while the rest read
#     spentTodayMs(), a home screen promises forty minutes in front of a
#     player that stops at ten. Nothing throws, and the parent cannot explain
#     it.
tally=$(grep -cF "getLong(${q}dailyWatchedMs${q}" app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt || true)
[ "$tally" = "1" ] ||
  guard_fail "SessionGuard.kt reads dailyWatchedMs in $tally places; there is exactly one (ownWatchedMs). Anything asking what a kid has spent goes through spentTodayMs(), so the enforcer and every screen work from one number."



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
scr_pred=crawl/src/main/kotlin/io/yosemitekids/app/data/Screening.kt
[ -f "$scr_pred" ] ||
  guard_fail "$scr_pred is gone; guard 46 is blind. The visibility predicate lives there so the app and the hub run the same one."
for pred in isVisible needsScreening; do
  grep -q "fun $pred(" "$scr_pred" ||
    guard_fail "$scr_pred no longer declares fun $pred. That is the one place deciding what a child may see; :app's Screener and the hub both call it."
done
scr_app=$(grep -rn "fun isVisible(\|fun needsScreening(" --include=*.kt app/src/main | grep -v "= Screening[.]" || true)
[ -z "$scr_app" ] ||
  guard_fail "a visibility predicate in :app that is not a one-line delegation to Screening in :crawl. Two copies of this rule do not throw - they let a video the television hides appear on a tablet. Found:
$scr_app"
#     (b) And every row asks it through ONE door. Blocks, the minimum length
#         and screening were spelled out seventeen times in MainViewModel and
#         once more in the hub, and the player's two rows tested the blocks
#         alone - so a video the title screen had BLOCKED could autoplay
#         whenever the provider was down and the deep check failed open.
#         KidFilter in :crawl is that door: every shelf, both player rows,
#         the home rows, search and the hub's catalogue.
kid_filter=crawl/src/main/kotlin/io/yosemitekids/app/data/KidFilter.kt
[ -f "$kid_filter" ] ||
  guard_fail "$kid_filter is gone; guard 46(b) is blind. Every row a child is shown is judged there."
for decl in "fun passes(" "fun refusal(" "Screening.isVisible("; do
  grep -qF "$decl" "$kid_filter" ||
    guard_fail "$kid_filter no longer has '$decl'. KidFilter is blocks, the length rule AND screening; a filter without the third is the autoplay defect this guard was extended for."
done
#     (c) Nothing outside it spells a row rule. A membership test against
#         the block list, a length test or a per-kid fold of blockedFor in
#         :app, :crawl or the hub is a second KidFilter, and the copy is the
#         one that drifts. An edit of the list is a set difference, never a
#         membership test.
row_rules=$(grep -rnE "(^|[^A-Za-z0-9_])!?in [A-Za-z0-9_.?]*blockedVideoIds([^A-Za-z0-9_]|$)|blockedVideoIds\.contains\(|tooShort\(|durationSeconds !?in 1 until|blockedFor\.(any|filter|filterValues|get)\b|blockedFor\[" --include=*.kt app/src/main crawl/src/main hub/src/main/kotlin | grep -v "data/KidFilter\.kt:" | grep -vE "^[^:]+:[0-9]+:[[:space:]]*(//|\*)" || true)
[ -z "$row_rules" ] ||
  guard_fail "a row rule spelled outside KidFilter. Blocks, the minimum length and screening are one decision with one home, or the shelf and the player disagree about what a child may see. Found:
$row_rules"
#     (d) And nothing judges a kid's row with half of it. isBlockedFor is the
#         config's own question and stays in :core, but a kid-facing filter
#         built on it instead of KidFilter is exactly what the player's two
#         rows were. The one caller allowed is MainActivity's cast handler,
#         and only that one: a parent sending a video lifts screening by
#         sending it, and the player's deep check still runs at the press.
half_filter=$(grep -rn "isBlockedFor(" --include=*.kt app/src/main crawl/src/main hub/src/main/kotlin | grep -v "ui/MainActivity\.kt:" | grep -vE "^[^:]+:[0-9]+:[[:space:]]*(//|\*)" || true)
[ -z "$half_filter" ] ||
  guard_fail "decides what a kid sees without KidFilter: isBlockedFor answers only the block half, and a row filtered by it alone skips the length rule and screening. Use KidFilter.passes. Found:
$half_filter"
#         The exemption is one call, not one file: MainActivity is the kid's
#         own home activity, and a second filter there - a deep link, a
#         notification row - is the same half-filter with an alibi.
cast_file=app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt
cast_calls=$(grep -vE "^[[:space:]]*(//|\*)" "$cast_file" | grep -c "isBlockedFor(" || true)
[ "${cast_calls:-0}" -le 1 ] ||
  guard_fail "$cast_file has $cast_calls isBlockedFor calls; 46(d) exempts only the cast handler's one. Any other kid-facing filter there uses KidFilter.passes."
#     (e) The three files that judge rows still go through it. A file that
#         stops naming KidFilter has stopped filtering, or filters by hand -
#         and an import left behind names it without filtering anything, so
#         import lines count no more than comments do.
#         Counted with -c, never grep -q behind a pipe (EPIPE, see above).
for judge in app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt hub/src/main/kotlin/io/yosemitekids/hub/HubPolicy.kt; do
  named=$(grep -vE "^[[:space:]]*(//|\*|import[[:space:]])" "$judge" | grep -cF "KidFilter" || true)
  [ "${named:-0}" -gt 0 ] ||
    guard_fail "$judge no longer names KidFilter. It draws or answers rows a child sees, and KidFilter is the one filter they all run."
done

# 47. One home, one shelf model.
#     The shelves, the saved order, the pinned hero and the opening focus are
#     data, not drawing, and they moved to :core so a browser renders from the
#     same list the phone does. Add a shelf and both faces get it; keep a copy
#     in :app and the web home is a second implementation that is right until
#     the day somebody edits one of them. Only homeShelfCounts stayed behind,
#     because it reads UiState.
home_src=core/src/main/kotlin/io/yosemitekids/app/ui/HomeSections.kt
[ -f "$home_src" ] ||
  guard_fail "$home_src is gone; guard 47 is blind. The shared shelf model lives there."
for decl in "object HomeShelf" "val HOME_SHELVES" "resolvePins(" "fun homeSections(" "fun firstFocusableShelf("; do
  grep -q "$decl" "$home_src" ||
    guard_fail "$home_src no longer declares '$decl'. Moving a piece of the shelf model back into :app makes the browser's home a second implementation of it."
done
home_app=$(grep -rn "object HomeShelf\|val HOME_SHELVES\|fun homeSections(\|fun resolvePins(\|fun pinMeta(\|fun firstFocusableShelf(\|data class HomeSection\|data class PinnedItem" --include=*.kt app/src/main || true)
[ -z "$home_app" ] ||
  guard_fail "the shelf model is being declared in :app as well as :core. It belongs to :core so the phone, the television and the browser draw one list. Found:
$home_app"
#     And no file may be named the same in both halves of that package. Two
#     files called HomeSections.kt, one in :core and one in :app, both compile
#     to io.yosemitekids.app.ui.HomeSectionsKt - and whichever loses the
#     classpath race takes its functions with it. The build is clean; the
#     failure is a NoSuchMethodError at runtime, in a test that had nothing to
#     do with the edit. That happened while this guard was being written.
shadowed=""
for f in core/src/main/kotlin/io/yosemitekids/app/ui/*.kt; do
  b=$(basename "$f")
  if [ -f "app/src/main/java/io/yosemitekids/app/ui/$b" ]; then shadowed="$shadowed $b"; fi
done
[ -z "$shadowed" ] ||
  guard_fail "$shadowed exists in both core/.../ui and app/.../ui. Same package, same file name, same JVM class - one shadows the other on the classpath and nothing says so. Rename one for what is actually in it."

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
tok=core/src/main/kotlin/io/yosemitekids/app/ui/DesignTokens.kt
[ -f "$tok" ] ||
  guard_fail "$tok is gone; guard 48 is blind. The one palette lives there."
#     (a) Nothing hand-written may be served as a stylesheet.
css_checked=$(find hub/src -name "*.css" || true)
[ -z "$css_checked" ] ||
  guard_fail "a stylesheet is checked in under hub/src ($css_checked). The kid palette is generated from $tok into build/ - a copy here is a second palette that agrees until somebody changes a colour."
#     (b) The generator is wired to the resources, and what it writes is served.
hubbuild=hub/build.gradle.kts
grep -q "generateKidTokensCss" "$hubbuild" ||
  guard_fail "$hubbuild no longer registers generateKidTokensCss. Without it the hub serves no tokens at all and every colour on the kid's page is the browser default."
grep -q "resources.srcDir(kidTokensCssDir)" "$hubbuild" ||
  guard_fail "$hubbuild no longer puts the generated stylesheet on the hub's resources. It would be written and then never packaged."
grep -qF "dependsOn(generateKidTokensCss)" "$hubbuild" ||
  guard_fail "processResources no longer depends on generateKidTokensCss in $hubbuild, so a clean build packages whatever was there last time - or nothing."
grep -qF '"/kid-tokens.css"' hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt ||
  guard_fail "HubServer serves no /kid-tokens.css. \"/\" answers anything without a route of its own with the admin page's HTML and a 200, so the stylesheet would arrive as HTML and every colour would silently be the browser default."
#     (c) The Android binding states no colour and no size of its own.
kidtok=app/src/main/java/io/yosemitekids/app/ui/KidTokens.kt
kid_lit=$(grep -nE "Color\(0x" "$kidtok" || true)
[ -z "$kid_lit" ] ||
  guard_fail "a colour literal in $kidtok. The hues live in :core's KidHues so the browser gets the same ones; a hex here is the second table. Found:
$kid_lit"
theme=app/src/main/java/io/yosemitekids/app/ui/Theme.kt
for block in YosemiteDarkColors YosemiteLightColors YosemiteTypography; do
  blk_lit=$(sed -n "/^val $block = /,/^)/p" "$theme" | grep -nE "Color\(0x|TextUnit\(" || true)
  [ -z "$blk_lit" ] ||
    guard_fail "$block in $theme states its own values. The kid-facing palette and type scale are :core's KID_DARK, KID_LIGHT and KidType, so the generated stylesheet and the app cannot disagree. Found:
$blk_lit"
done
#     (d) Every field of the table actually reaches the browser. A role added
#         to KidScheme and forgotten in roles() is not an error: it is a
#         var(--yk-...) that falls back to nothing, a card drawn on
#         transparent, and a page that looks almost right.
tok_fields=$(sed -n '/^data class KidScheme(/,/^)/p' "$tok" | grep -cE "^    val [a-zA-Z]+: Int" || true)
tok_roles=$(sed -n '/fun roles(): List<Pair<String, Int>> = listOfNotNull(/,/^    )/p' "$tok" | grep -cF '" to ' || true)
[ "$tok_fields" = "$tok_roles" ] ||
  guard_fail "KidScheme declares $tok_fields roles and roles() names $tok_roles. Every role has to be listed, or it simply is not in the stylesheet."
tok_styles=$(grep -cE "^    val [a-zA-Z]+ = TypeStyle\(" "$tok" || true)
tok_listed=$(sed -n '/val all: List<TypeStyle> = listOf(/,/^    )/p' "$tok" | tr ',' '\n' | grep -cE "^[[:space:]]*[a-z][a-zA-Z]+[[:space:]]*$" || true)
[ "$tok_styles" = "$tok_listed" ] ||
  guard_fail "KidType declares $tok_styles type styles and KidType.all lists $tok_listed. A step missing from the list is a step the browser does not have."

# 49. One answer to "does this kid share a budget", and the ledger never
#     authors the shared number.
#     Limits.budgetScope is a STRING so a mode a later build invents falls back
#     to today's behaviour on the televisions that predate it. That only holds
#     while every reader asks Limits.sharesBudget: a second `== "shared"`
#     written somewhere else is how a build that meets a scope it does not know
#     starts answering two different ways in the same house — strict on the
#     television and lenient on the tablet, with nothing to say which was
#     right. Assignment is fine; the settings switch has to write the constant.
wl=core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt
grep -q "val sharesBudget: Boolean" "$wl" ||
  guard_fail "$wl no longer declares Limits.sharesBudget; guard 49 is blind. Unknown scopes fall back to per-device in ONE place or in as many places as there are readers."
src_main="app/src/main core/src/main crawl/src/main hub/src/main"
scope_cmp=$(grep -rnE "[!=]=[[:space:]]*BUDGET_SCOPE_SHARED|BUDGET_SCOPE_SHARED[[:space:]]*[!=]=" $src_main | grep -v "^$wl:" || true)
[ -z "$scope_cmp" ] ||
  guard_fail "a budget scope is compared against BUDGET_SCOPE_SHARED outside $wl. Ask Limits.sharesBudget — it is where a scope this build does not recognise is decided to mean per-device, and a second test of it is a second answer. Found:
$scope_cmp"
scope_lit=$(grep -rnE "budgetScope[[:space:]]*[!=]=[[:space:]]*$q" $src_main || true)
[ -z "$scope_lit" ] ||
  guard_fail "a budget scope is compared against a string literal:
$scope_lit
That is the same rule spelled a second time, and it will not be the one that gets updated. Use Limits.sharesBudget."
#     (b) The scope reaches the enforcer by construction now: SessionGuard's
#         mirror is the wire's own limits object, and guard 79 proves
#         budgetScope - like every scalar - is written and read through it.
#     (c) A device's own ledger cell is authored from its OWN minutes.
#         watchedTodayMin() is own + peers; recordOwn writes what other devices
#         then read back and add to their own live counters. Feeding one to the
#         other is a budget that consumes itself in an afternoon, with every
#         number on every screen agreeing with every other. It has no symptom
#         short of a child being stopped at ten minutes.
for f in $(grep -rl "recordOwn(" app/src/main || true); do
  bad=$(grep -n "\.watchedTodayMin(" "$f" || true)
  [ -z "$bad" ] ||
    guard_fail "$f authors a watch-ledger cell and also reads the SHARED total:
$bad
A cell carries this device's own minutes — SessionGuard.ownWatchedTodayMin(). The shared figure is what peers add their own minutes to."
done

# 50. The day's allowance is computed in exactly one place.
#     `Budget` in :core answers three questions - how long today is, what the
#     bonus adds up to, and whether today is a weekend - and the hub, the
#     phone and the television all have to reach the same numbers, because a
#     child told forty minutes on the home screen and stopped at ten is the
#     failure the whole screen-time chain exists to avoid. SessionGuard kept
#     its own copies of all three for a season; Budget.kt and HubPolicy.kt
#     both cited "guard 50" while no such guard existed, which is what a
#     claimed invariant looks like when nothing enforces it.
budget=core/src/main/kotlin/io/yosemitekids/app/data/Budget.kt
[ -f "$budget" ] ||
  guard_fail "$budget is gone; guard 50 is blind. The day's allowance lives there so three faces cannot disagree about it."
for want in "fun dayMs(" "fun bonusMs(" "fun isWeekend("; do
  grep -qF "$want" "$budget" ||
    guard_fail "$budget no longer declares $want; guard 50 is blind, and whatever replaced it is now free to be copied."
done
#     The three shapes, each distinctive enough that a second implementation
#     cannot avoid them: picking the weekday or weekend sitting count, summing
#     a grant's minutes into a bonus, and naming the two weekend days.
budget_copies=$(grep -rn "weekendSessions else\|Calendar.SATURDAY" app/src/main core/src/main crawl/src/main hub/src/main --include=*.kt | grep -vF "$budget" || true)
[ -z "$budget_copies" ] ||
  guard_fail "the day's allowance is computed outside Budget.kt:
$budget_copies
Call Budget.dayMs / Budget.bonusMs / Budget.isWeekend. Two implementations of this arithmetic is a home screen promising minutes a player will not honour."

# 51. A child meets one vocabulary, not one per face.
#     KidWords in :core says what a refusal sounds like to a five-year-old,
#     and its whole KDoc is that the television, the phone and the tablet say
#     the same thing about the same rule. Only the hub called it. SessionGuard
#     - which is what the phone and the television actually refuse with - kept
#     its own sentences, so a child paused at teatime read "A parent paused
#     screen time" on the TV and "A grown-up paused watching" on the tablet,
#     about one rule, in one afternoon. A child cannot tell that those are the
#     same thing; they can only tell that one of the two devices is lying.
guardsrc=app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt
[ -f "$guardsrc" ] ||
  guard_fail "$guardsrc is gone; guard 51 is blind. It is what the phone and the television refuse with."
grep -qF "KidWords." "$guardsrc" ||
  guard_fail "$guardsrc no longer renders any refusal through KidWords; guard 51 is blind, and the phone is free to invent its own words again."
#     The tell is a sentence rather than a call: kid-facing copy is a quoted
#     string that starts with a capital - after `return`, `=`, `else`, or the
#     `)` that closes an `if` - and runs on. The debug lines are not that.
#     The last two shapes are new: SessionGuard.windowMessage spelled bedtime
#     as `return if (...) "It's ..." else "It's ..."` for a season, and a
#     pattern that knew only `return "` and `= "` read straight past it.
#     ScreenTime decides and never speaks, so it is held to the same rule.
for words_src in "$guardsrc" core/src/main/kotlin/io/yosemitekids/app/data/ScreenTime.kt; do
  own_words=$(grep -nE '(return|=|else|\)) "[A-Z][^"]{14,}"' "$words_src" | grep -vE "KidWords|Log\.|Diag\.|println" || true)
  [ -z "$own_words" ] ||
    guard_fail "$words_src writes its own kid-facing sentences:
$own_words
Put the words in KidWords (core/.../ui/KidWords.kt) and call it. One rule, one sentence, three faces - which is what that file's KDoc already promises and what nothing was holding it to."
done
#     (c) One clock vocabulary. How much time is left, and on which clock,
#         is KidWords.timeLeft on every face. The walk found the pill saying
#         "15m", the picker "45 min left today" and the browser "30 minutes
#         left" - three spellings, two clocks, one child. Theme.kt's
#         remainingShort and remainingLabel are gone; no kid face spells
#         time left again. Parent screens may (they are the parent's words:
#         the settings, a kid's page and its stats, the digest).
gone51=$(grep -rnE "fun remaining(Short|Label)\(" --include=*.kt app/src/main core/src/main hub/src/main || true)
[ -z "$gone51" ] ||
  guard_fail "a second spelling of time left is back:
$gone51
KidWords.timeLeft(seconds, kind) is the one: it names the clock (today, this sitting, till bedtime) on every face."
clock_files=$(ls app/src/main/java/io/yosemitekids/app/ui/*.kt | grep -vE '/(Settings[A-Za-z]*|KidsSettings|KidPage|KidStats|StatsScreen|SyncActivityScreen|DigestScreen)\.kt$' || true)
[ -n "$clock_files" ] ||
  guard_fail "guard 51(c) found no kid-facing ui files; it is blind."
clock_files="$clock_files app/src/main/java/io/yosemitekids/app/data/KidNotices.kt hub/src/main/resources/web/kid.html"
clock_words=$(grep -nE '"[^"]*(min left|minutes? left|seconds? left|left today|this sitting|<1m)[^"]*"|\}m"|\}h \$\{' $clock_files | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|\*|/\*|<!--)' || true)
[ -z "$clock_words" ] ||
  guard_fail "a kid face spells time left itself:
$clock_words
Say it with KidWords.timeLeft(seconds, kind) - the amount and the clock it is on - so the pill, the picker, the player and the browser cannot drift apart again."

# 52. A channel's own words reach a child with every way out already gone.
#     A YouTube channel description is a paragraph followed by a list of
#     places to go: a shop, a Discord, a second channel, an e-mail address.
#     This app's promise is that what a child can reach is what a parent
#     allowed, so the links, bare domains, @handles and e-mail addresses come
#     out — and they come out at the BOUNDARY, in Source.about, not at the
#     point of drawing. That is the whole reason this is a guard: stripping
#     at the draw site is one `Text(source.description)` away from being
#     bypassed by a screen written next year, and nothing would fail. Strip
#     it where it enters and there is no raw description in the model to
#     render by accident. SafeTextTest covers what the stripper removes;
#     this covers that nothing skips it.
about_decl=crawl/src/main/kotlin/io/yosemitekids/app/data/YouTubeRepository.kt
grep -qF 'val about: String?' "$about_decl" ||
  guard_fail "Source no longer declares 'val about: String?' in $about_decl; guard 52 is blind. If the kid-facing blurb was renamed, rename it in guard 52 in check.sh AND check.ps1."
about_raw=$(grep -rnE "about[[:space:]]*=" --include=*.kt app/src/main crawl/src/main | grep -v SafeText | grep -vE ":[[:space:]]*(//|\*)" || true)
[ -z "$about_raw" ] ||
  guard_fail "a Source is given a description that has not been through SafeText.forKids. A kid-facing surface must carry no tappable (or readable-aloud) route out of the app. Found:
$about_raw"
about_stripped=$(grep -rcE "about[[:space:]]*=[[:space:]]*SafeText" --include=*.kt app/src/main crawl/src/main | awk -F: '{ n += $2 } END { print n + 0 }' || true)
[ "$about_stripped" -ge 2 ] ||
  guard_fail "guard 52 found $about_stripped stripped description site(s); the extractor and the source cache are both meant to be there. It is blind."

# 53. One key derivation in the product, at one cost.
#     Pbkdf2 in :core derives the hub's admin password, a kid's web password
#     and - since 1.12.x - the parent PIN. HubPassword's KDoc has always said
#     "there is one KDF in the product rather than a hub copy and a phone copy
#     that drift apart in cost"; there were two, and they had drifted: the PIN
#     guarding every setting in the house ran at 120,000 iterations beside the
#     shared 210,000. A second derivation is not a second implementation of a
#     harmless helper. It is a second answer to "how expensive is guessing".
kdf=core/src/main/kotlin/io/yosemitekids/app/data/PasswordRecord.kt
[ -f "$kdf" ] ||
  guard_fail "$kdf is gone; guard 53 is blind. The one derivation lives there."
grep -qF "const val ITERATIONS" "$kdf" ||
  guard_fail "$kdf no longer states an iteration count; guard 53 is blind, and the cost of guessing is no longer written anywhere."
#     SettingsStore is the one file allowed to name the primitive besides
#     Pbkdf2 itself, and only to READ the two formats it used to write - a
#     family whose PIN predates the move must still be able to open their own
#     settings screen. Nothing may WRITE one: that is what `stored()` is for.
new_kdf=$(grep -rn "SecretKeyFactory.getInstance" app/src/main core/src/main crawl/src/main hub/src/main --include=*.kt | grep -vF "$kdf" | grep -v "app/src/main/java/io/yosemitekids/app/data/SettingsStore.kt" || true)
[ -z "$new_kdf" ] ||
  guard_fail "a key derivation outside Pbkdf2:
$new_kdf
Call Pbkdf2.record / Pbkdf2.verify (core/.../data/PasswordRecord.kt). Two derivations is two answers to how expensive guessing a family's password is, and the weaker one is the one an attacker uses."
legacy_writes=$(grep -n "putString(\"pin\"" app/src/main/java/io/yosemitekids/app/data/SettingsStore.kt | grep -v "stored(" || true)
[ -z "$legacy_writes" ] ||
  guard_fail "SettingsStore writes a PIN by a path other than stored():
$legacy_writes
The legacy derivations in that file are read-only, for families whose PIN predates the shared one. Everything written goes through Pbkdf2."

# 55. Every way into the little window asks pipEligible() first, and the
#     gesture that opens it can be argued with on a laptop.
#     There are two ways in now — the ⤢ button and the swipe down the finger
#     makes on the picture — and there will be a third. That is the shape of
#     this: enterPictureInPictureMode() is a system call that cannot be taken
#     back, and fired over a blocked card, the pre-play check or a time-up
#     screen it hands a child a floating window of something the rules had
#     just said no to. Nothing throws and nothing on screen says so.
#     enterPip() is the one door, and it asks first.
player_src=app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt
[ -f "$player_src" ] ||
  guard_fail "$player_src is gone; guard 55 is blind. The player's one door into picture-in-picture lives there."
pip_calls=$(grep -c "enterPictureInPictureMode(" "$player_src" || true)
[ "$pip_calls" = "1" ] ||
  guard_fail "$player_src calls enterPictureInPictureMode() on $pip_calls lines. It is called once, inside enterPip(), which asks pipEligible() first. Route the new gesture, button or key through enterPip() and read its false."
pip_door=$(sed -n '/private fun enterPip()/,/^    }/p' "$player_src" || true)
grep -q "pipEligible()" <<<"$pip_door" ||
  guard_fail "enterPip() in $player_src no longer asks pipEligible(). That check is the only thing standing between a blocked card and a floating window of the video it blocked."
#     And the half of the swipe that is arithmetic stays arithmetic. Touch
#     handling needs a finger; the threshold, the flick velocity and how big
#     the picture is on the way down do not, and those are the numbers that
#     get nudged. One androidx import in there and the test needs a device.
gesture_src=app/src/main/java/io/yosemitekids/app/ui/PlayerGestures.kt
[ -f "$gesture_src" ] ||
  guard_fail "$gesture_src is gone; guard 55 is blind. The swipe-to-shrink policy lives there so a JVM test can state it."
grep -q "object PlayerDismiss" "$gesture_src" ||
  guard_fail "$gesture_src no longer declares 'object PlayerDismiss'. Inlining the threshold back into PlayerActivity puts it where nothing can assert on it."
gesture_android=$(grep -nE "^import (androidx|android)\." "$gesture_src" || true)
[ -z "$gesture_android" ] ||
  guard_fail "$gesture_src imports Android. It is reached from a plain JVM unit test; a Compose or framework type in there turns the one testable half of the gesture into another thing only a device can check. Found:
$gesture_android"
grep -q "PlayerDismiss" app/src/test/java/io/yosemitekids/app/PlayerDismissTest.kt 2>/dev/null ||
  guard_fail "PlayerDismissTest is gone or no longer exercises PlayerDismiss. The gesture's numbers are only pinned while something reads them."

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
chunker=crawl/src/main/kotlin/io/yosemitekids/app/data/StreamChunker.kt
[ -f "$chunker" ] ||
  guard_fail "$chunker is gone; guard 56 is blind. The shared range arithmetic lives there so :app and :hub run one copy of it."
chunker_decls=$(grep -rn "object StreamChunker" --include=*.kt app/src/main core/src/main crawl/src/main hub/src/main | cut -d: -f1 | sort | tr "\n" " " || true)
[ "$chunker_decls" = "$chunker " ] ||
  guard_fail "guard 56 wanted exactly one 'object StreamChunker', in $chunker, and found: ${chunker_decls:-none}. The television and the hub translate a position into a URL the same way or they do not; move it back and let both import it."
#     (b) Nothing else builds a range= query by hand.
chunker_copy=$(grep -rnE "[\"?&]range=" --include=*.kt app/src/main core/src/main crawl/src/main hub/src/main | grep -v "^$chunker:" || true)
[ -z "$chunker_copy" ] ||
  guard_fail "a range= query is built outside $chunker:
$chunker_copy
Call StreamChunker.chunkUrl(). The rn numbering and the inclusive end are part of the form googlevideo serves fast, and a second spelling of them is the drift this guard exists for."
#     (c) The hub never forwards a Range HEADER upstream. Header in, query
#         out: sending both asks one question in two languages, and the
#         language that answers is the slow one. (:app's DownloadService does
#         set one, deliberately and against a different concern, which is why
#         this clause is scoped to the hub.)
chunker_fwd=$(grep -rnE "(addHeader|header)\(\"Range\"" --include=*.kt hub/src/main || true)
[ -z "$chunker_fwd" ] ||
  guard_fail "the hub sets a Range request header:
$chunker_fwd
That is the throttled form. Translate the browser's header into StreamChunker.chunkUrl() and send the query instead."
#     (d) The arithmetic keeps its tests, beside the code and not beside the
#         module it used to live in.
[ -f crawl/src/test/kotlin/io/yosemitekids/app/StreamChunkerTest.kt ] ||
  guard_fail "crawl/src/test/.../StreamChunkerTest.kt is gone. The range maths moved to :crawl and its coverage moves with it - :app's test task no longer runs it."

# 57. The kid app lives under /kid on the hub's one origin, and nothing else answers there.
#     The web player used to be a second listener on a second port, so that
#     the two were two browser origins. The danger that design answered is
#     still the danger: a page a child opened, on the same origin as the
#     console, can fetch("/api/config", {method:"POST"}) - and if the
#     parent's session were an ambient cookie the browser would attach it,
#     because cookie Path is matched against the REQUEST and SameSite=Strict
#     is satisfied on one site. On one origin the wall is built from
#     credentials instead (guard 59 holds that half): the parents' session
#     is a header the console attaches, the kid cookie is scoped to /kid/.
#     This guard holds the other half - that the kid's routes are exactly
#     the ones somebody has thought about, all under one prefix, and that
#     the console registers none of them.
hubsrv=hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt
kidsrv=hub/src/main/kotlin/io/yosemitekids/hub/HubKidServer.kt
[ -f "$kidsrv" ] ||
  guard_fail "$kidsrv is gone; guard 57 is blind. The kid's routes live there, registered on the hub's one listener under /kid."
#     (a) HubKidServer registers EXACTLY these paths, every one under /kid.
#         Not a floor: a route added here is a route somebody has to have
#         thought about, because everything under /kid faces a child's
#         browser. Digits included in the class, so a path with a number in
#         it cannot slip past unmatched (that happened; the guard failed OPEN).
kid_routes=$(grep -oE "createContext\((KID_PATH|${q}/[a-z0-9/.-]*${q})" "$kidsrv" | sed "s/createContext(//; s/KID_PATH/\/kid/; s/${q}//g" | sort -u | tr "\n" " " || true)
[ "$kid_routes" = "/kid /kid/channel /kid/channels /kid/claim /kid/dash /kid/dash.js /kid/home /kid/icon /kid/kids /kid/list /kid/manifest.webmanifest /kid/media /kid/playlist /kid/playlists /kid/progress /kid/report /kid/search /kid/surprise /kid/thumb /kid/whoami /kid/you " ] ||
  guard_fail "HubKidServer registers [$kid_routes] and guard 57 expects [/kid /kid/channel /kid/channels /kid/claim /kid/dash /kid/dash.js /kid/home /kid/icon /kid/kids /kid/list /kid/manifest.webmanifest /kid/media /kid/playlist /kid/playlists /kid/progress /kid/report /kid/search /kid/surprise /kid/thumb /kid/whoami /kid/you ]. Adding one is a decision: it must fail closed to the sign-in screen (guard 60), get a row in docs/LAN-API.md's kid section, and be named here."
for r in $kid_routes; do
  case "$r" in
    /kid|/kid/*) ;;
    *) guard_fail "HubKidServer registers $r, which is not under /kid. Every kid route lives under the one prefix the kid cookie is scoped to; a kid route outside it is a route the cookie never reaches, or one the console's catch-all was answering." ;;
  esac
done
#     (b) The console registers no kid path. A kid route registered from
#         HubServer is one that never went through watching(ex), and a path
#         under /kid on the console's side is the kid cookie arriving where
#         nothing expects it.
console_kid=$(grep -n "createContext(${q}/kid" "$hubsrv" || true)
[ -z "$console_kid" ] ||
  guard_fail "a /kid path is registered from HubServer:
$console_kid
Every kid route is registered by HubKidServer.register, under /kid, behind watching(ex). The console registers none."
#     (c) Every kid route has a row in its own section of docs/LAN-API.md.
#         Guard 30 does this for the console by reading HubServer; the kid's
#         half is a separate table because the auth and the reasoning differ.
kiddoc=$(awk "/^## The kid.s routes/ { f = 1 } f && /^[|] / { print }" docs/LAN-API.md)
[ -n "$kiddoc" ] ||
  guard_fail "docs/LAN-API.md has no \"## The kid's routes\" heading with a route table under it; guard 57 is blind."
for r in $kid_routes; do
  grep -qE "(GET|POST) $r[^a-z-]" <<<"$kiddoc" ||
    guard_fail "HubKidServer serves $r and docs/LAN-API.md's kid section has no row for it. That table is the only place the kid app's wire is written down."
done
#     (d) One port, and one variable for it. The second port is gone: a
#         compose file, a Dockerfile or Main.kt that still names it is a
#         family publishing a port nothing listens on, and a doc that names
#         it is an address a parent types and gets nothing from.
second_port=$(grep -rn "YOSEMITE_KIDS_KID_PORT\|8766" hub/Dockerfile hub/docker-compose.yml hub/src/main/kotlin docs/HUB.md docs/SETUP.md 2>/dev/null || true)
[ -z "$second_port" ] ||
  guard_fail "something still names the retired kid port:
$second_port
The kid app is /kid on the one port. Publish 8765 and nothing else."
grep -q 'YOSEMITE_KIDS_PORT:-8765}:${YOSEMITE_KIDS_PORT:-8765}' hub/docker-compose.yml ||
  guard_fail "hub/docker-compose.yml does not publish the port through YOSEMITE_KIDS_PORT on both sides of the ports line. The two halves read one variable or they drift."
#     (e) One code alphabet. A device's enrolment code and a kid's claim code
#         are both read off a screen (or a QR) and typed by hand, so both drop
#         the vowels and the look-alikes - and a second string with "the
#         confusable ones taken out" is how an O comes back into one of them.
alphabet=$(grep -rl "ABCDEFGHJKMNPQRSTUVWXYZ23456789" hub/src/main | sort | tr "\n" " " || true)
[ "$alphabet" = "hub/src/main/kotlin/io/yosemitekids/hub/CodeBook.kt " ] ||
  guard_fail "the code alphabet is declared in [$alphabet]; it belongs once, in CodeBook.ALPHABET, where the one code minter reads it."

# 58. Neither origin ever tells a browser it may read the other.
#     The second listener is only half the defence. The other half is that a
#     cross-origin request which is NOT refused still cannot be read: with no
#     CORS header the browser withholds the body from the calling page. One
#     Access-Control-Allow-Origin added in good faith - to make some future
#     fetch "work" - takes that down without failing a single test, and the
#     symptom is nothing at all until somebody looks.
#     Comment lines are skipped, so the KDoc in HubKidServer may go on saying
#     which header it is that must never appear.
cors=$(grep -rn "Access-Control-" hub/src/main | grep -vE ":[0-9]+:[[:space:]]*(//|\*|/\*|<!--)" || true)
[ -z "$cors" ] ||
  guard_fail "the hub sets a CORS header:
$cors
The kid origin and the admin origin exist precisely so they cannot read each other. If something needs data across them, move the data, not the wall."

# 59. No credential is ambient across the wall, and a child's wrong password cannot lock their parent out.
#     Three rules, one origin. The parents' session is a HEADER the console
#     attaches on purpose - never a cookie, because a cookie is attached by
#     the browser to any request for the host, page or no page, and a page a
#     child opened would then spend it against /api/config. The kid's cookie
#     is scoped to /kid/ so the browser never presents it on the console's
#     side, and the console never reads it. And the kid's throttle is its
#     own object: with one shared counter, a six-year-old mistyping their
#     password locks the console for fifteen minutes, then thirty, then an
#     hour - a throttle causing the exact failure it exists to prevent.
#     Matched on the CLAIM bucket specifically. A second RateWindow in this file
#     — the poster meter — would satisfy a bare "RateWindow(" and leave this clause
#     answering a question nobody asked. The canary caught it on the push that
#     added the second one, which is exactly what that harness is for.
#     The per-kid password lock is :core's GuessLock (the one the device
#     picker counts with too; guard 83), matched on the kidLock instance for
#     the same reason: a second GuessLock in this file must not satisfy it.
grep -q "RateWindow(MAX_CLAIMS_PER_WINDOW" "$kidsrv" ||
  guard_fail "$kidsrv has no RateWindow of its own. /kid/claim is unauthenticated and must be throttled - in ITS OWN bucket, never on HubSessions' counter, which is what a parent signs in against."
grep -q "val kidLock = GuessLock(" "$kidsrv" ||
  guard_fail "$kidsrv has no per-kid GuessLock (val kidLock = GuessLock). A password is guessable in a way a one-shot code is not; the per-kid lock is what bounds that, and it must never be HubSessions."
#     Comment lines are skipped here, so the KDoc may go on explaining which
#     object it is that this file must never reach.
kid_sessions=$(grep -n "HubSessions" "$kidsrv" | grep -vE "^[0-9]+:[[:space:]]*(//|\*|/\*)" || true)
[ -z "$kid_sessions" ] ||
  guard_fail "$kidsrv names HubSessions:
$kid_sessions
That object is the admin lockout and the admin session. A kid route that can reach it is a kid route that can lock a parent out - or worse, one a parent's credential satisfies."
#     The parents' session: a header, and no cookie anywhere in HubServer.
session_header=$(grep -oE "const val SESSION_HEADER = ${q}[A-Za-z-]+${q}" "$hubsrv" || true)
[ -n "$session_header" ] ||
  guard_fail "guard 59 cannot read SESSION_HEADER in $hubsrv; it is blind. The parents' session travels in that header and in nothing else."
hub_cookies=$(grep -n "Set-Cookie\|getFirst(${q}Cookie${q})" "$hubsrv" | grep -vE "^[0-9]+:[[:space:]]*(//|\*|/\*)" || true)
[ -z "$hub_cookies" ] ||
  guard_fail "$hubsrv sets or reads a cookie:
$hub_cookies
The kid app shares this origin. A cookie the console sets is one the browser attaches to a request a child's page makes; the parents' session is the X-Session header and nothing ambient."
#     The kid's cookie: named, scoped to /kid/, never read by the console.
kid_cookie=$(grep -oE "const val CLAIM_COOKIE = ${q}[a-z_]+${q}" "$kidsrv" | grep -oE "${q}[a-z_]+${q}" || true)
[ -n "$kid_cookie" ] ||
  guard_fail "guard 59 cannot read CLAIM_COOKIE in $kidsrv; it is blind."
grep -qF 'Path=$KID_PATH/; Max-Age=' "$kidsrv" ||
  guard_fail "the kid cookie in $kidsrv is not scoped to Path=\$KID_PATH/. Without the path scope the browser attaches it to /api and the page at /, and a kid credential arrives where nothing should see one - the wall coming down from the other side."
if grep -qF "$kid_cookie" "$hubsrv"; then
  guard_fail "$hubsrv reads $kid_cookie, the kid's claim cookie. A kid credential must never satisfy an admin route."
fi

# 60. A kid route fails closed, and the child it plays as comes from the
#     credential.
#     Two halves of one rule. Forgetting the gate in a new handler compiles,
#     passes every other check here, and is invisible from outside unless
#     someone thinks to call the route with no cookie - which is guard 29's
#     lesson, one origin along. And reading the kid from the QUERY, as this
#     route did while it was a placeholder on the admin origin, lets a child
#     name their older sibling and watch on their bedtime, their budget and
#     their block list.
for fn in whoami media home channel search progress thumb report list you playlists playlist dash; do
  body=$(awk -v f="    private fun $fn(ex: HttpExchange)" 'index($0, f) == 1 { inside = 1 } inside { print; if (inside && /^    }$/) exit }' "$kidsrv")
  [ -n "$body" ] ||
    guard_fail "guard 60 cannot find $fn(ex: HttpExchange) in $kidsrv; it is blind."
  grep -q "watching(ex)" <<<"$body" ||
    guard_fail "$fn() in $kidsrv does not call watching(ex). Every kid route that says anything about the family resolves the kid cookie first and fails closed to the sign-in screen."
done
kid_from_query=$(grep -rnE "kidIn\(|[?&]kid=" hub/src/main --include=*.kt || true)
[ -z "$kid_from_query" ] ||
  guard_fail "the kid is parsed out of a request:
$kid_from_query
Whose rules apply is a property of the credential, bound when the parent minted the claim code (HubBrowsers). A parameter naming the kid is a sibling's budget one URL edit away."
#     And every reply this listener makes carries the same three headers every
#     hub reply does. Guard 41 counts them in HubServer; this is the same
#     count for the origin a child's browser actually talks to.
kid_sends=$(grep -cF "ex.sendResponseHeaders(" "$kidsrv" || true)
kid_headed=$(grep -cF "securityHeaders(ex)" "$kidsrv" || true)
[ "$kid_sends" -ge 1 ] ||
  guard_fail "guard 60 found no ex.sendResponseHeaders( in $kidsrv; it is blind."
[ "$kid_sends" = "$kid_headed" ] ||
  guard_fail "$kidsrv writes $kid_sends responses and only $kid_headed of them call securityHeaders(ex). Every reply on the kid origin carries X-Content-Type-Options, X-Frame-Options and Referrer-Policy - route the new one through respond(), or call securityHeaders(ex) before sending its headers."


# 61. The kid page draws; it does not decide.
#     Everything a child sees is chosen by shared code - homeSections() and
#     resolvePins() in :core, KidHome and SearchRank in :crawl, catalogueFor()
#     in HubPolicy - and shipped to the page as an answer. A rule implemented
#     in the page instead would be a rule with two implementations, and the
#     one a child's browser runs is the one nobody can inspect: it does not
#     throw, it does not log, and the symptom is a tablet showing a video the
#     television hides.
kidpage=hub/src/main/resources/web/kid.html
[ -f "$kidpage" ] ||
  guard_fail "$kidpage is gone; guard 61 is blind. The kid page is the one thing on that origin a child looks at."
#     (a) No filter, no sort, no cap. These are the JavaScript spellings of a
#         rule. A page that trims a shelf to what fits is a page that has
#         started deciding what a child may see.
page_rules=$(grep -nE "\.(filter|sort|slice|splice|reverse)\(" "$kidpage" || true)
[ -z "$page_rules" ] ||
  guard_fail "the kid page filters, sorts or caps something:
$page_rules
Those belong in :core or :crawl, where the phone and the television read the same answer. The page renders what the hub hands it."
#     (b) No colour of its own. The two brand looks are generated from :core
#         (guard 48) and the kid's own tinted ground arrives per-request from
#         kidTinted(); a literal here would be the second palette this project
#         has already had once, and it would agree with the first until
#         somebody changed a colour.
page_colours=$(grep -nE "#[0-9a-fA-F]{3}\b|#[0-9a-fA-F]{6}\b|#[0-9a-fA-F]{8}\b|rgba?\(|hsla?\(" "$kidpage" || true)
[ -z "$page_colours" ] ||
  guard_fail "the kid page names a colour:
$page_colours
Every hue is a --yk-* custom property, from /kid-tokens.css or from /home's theme. Add the role to DesignTokens.kt if the page needs one it has not got."
#     (c) Every shelf the shared catalogue knows, the page can draw. A shelf
#         added to HOME_SHELVES that this file has no branch for would simply
#         not appear in a browser - no error, no test failure, and nobody
#         looking at a tablet would know a row was missing.
shelves=hub/src/main/kotlin/io/yosemitekids/hub/HubKidHome.kt
[ -f "$shelves" ] ||
  guard_fail "$shelves is gone; guard 61 is blind."
#         NAME:id pairs, and a `for` rather than a `while read` on a pipe: a
#         pipeline's loop body runs in a subshell, where guard_fail's exit ends
#         the subshell and the gate carries on green. That is the shape of the
#         bug in "bash gate died on its own success", read the other way round.
shelf_decls=$(grep -oE "const val [A-Z_]+ = \"[a-z-]+\"" core/src/main/kotlin/io/yosemitekids/app/ui/HomeSections.kt || true)
shelf_pairs=$(printf "%s\n" "$shelf_decls" | sed -E "s/const val ([A-Z_]+) = \"([a-z-]+)\"/\1:\2/")
[ -n "$shelf_pairs" ] ||
  guard_fail "guard 61 found no shelf ids in HomeSections.kt; it is blind."
for pair in $shelf_pairs; do
  name=${pair%%:*}
  shelf=${pair#*:}
  #         The page is JavaScript and has no constant to import, so it is held
  #         to the literal. The hub is Kotlin and must use the constant: a bare
  #         "keep-watching" in Kotlin would satisfy a literal check and still be
  #         the second spelling of an id whose whole KDoc is about not having
  #         one.
  grep -qF "\"$shelf\"" "$kidpage" ||
    guard_fail "HomeShelf names the shelf \"$shelf\" and the kid page has no branch for it, so a browser draws every shelf but that one - silently. Add it to renderHome(), or take it out of the shared catalogue."
  #         The title itself is homeShelfTitle in :core - one spelling for
  #         every face - so that is where a shelf must be named.
  grep -qF "HomeShelf.$name" core/src/main/kotlin/io/yosemitekids/app/ui/HomeSections.kt ||
    guard_fail "HomeShelf.$name (\"$shelf\") is a shelf homeShelfTitle in HomeSections.kt never names, so every face would draw it untitled. Give it a title there."
done
#     (d) The page beats at the hub's cadence. How often a playing page says
#         "still watching" is HubKidServer.BEAT_SECONDS, which /kid/home sends
#         as beatMs. The page used to carry its own 20000 while BEAT_SECONDS
#         was read by nothing: two copies of one number, and the one the
#         meter's arithmetic assumes was the one nobody saw.
beat_timers=$(grep -nE "setInterval\(.*beat\(" "$kidpage" || true)
[ -n "$beat_timers" ] ||
  guard_fail "guard 61(d) finds no beat timer in $kidpage; it is blind."
own_cadence=$(grep -vF "beatMs()" <<<"$beat_timers" || true)
[ -z "$own_cadence" ] ||
  guard_fail "the kid page beats at a cadence of its own:
$own_cadence
How often a playing page says still watching is HubKidServer.BEAT_SECONDS, sent on /kid/home as beatMs. Time the beat with beatMs()."
grep -qF "state.home.beatMs" "$kidpage" ||
  guard_fail "the kid page's beatMs() no longer reads beatMs from /kid/home, so its beat is a number of its own again."
grep -qE '"beatMs", *HubKidServer\.BEAT_SECONDS' "$shelves" ||
  guard_fail "HubKidHome no longer sends beatMs from HubKidServer.BEAT_SECONDS on /kid/home; the page's beat has nothing to read."


# 62. Every kid-facing surface is declared, and the browser's gaps are named.
#     The web player shipped with four of the app's fourteen screens and
#     NOTHING complained - not a test, not a guard, not a review. There was no
#     list of what a kid-facing product is made of, so "the browser has no
#     History screen" was indistinguishable from "the browser is finished".
#     This is SettingsSurface's mechanism one product surface along: a manifest
#     in :core that both faces read, checked from both ends, with what is still
#     missing NAMED on every run rather than counted.
kidmanifest=core/src/main/kotlin/io/yosemitekids/app/ui/KidSurface.kt
kidhome=app/src/main/java/io/yosemitekids/app/ui/HomeState.kt
[ -f "$kidmanifest" ] ||
  guard_fail "$kidmanifest is gone; guard 62 is blind. It is the only list of what a kid-facing product is made of, and without it a face can silently lack a screen."
#     (a) EVERY Screen IS CLAIMED, EXACTLY ONCE - by a surface or by an
#         exemption with a reason. This is the clause that makes adding a
#         fifteenth screen the moment the "does the browser get this?" decision
#         gets made, instead of six months later when somebody asks.
screens=$(sed -n "/^sealed interface Screen/,/^}/p" "$kidhome" | grep -oE "(data object|data class) [A-Za-z]+" | awk "{print \$3}" || true)
[ -n "$screens" ] ||
  guard_fail "guard 62 found no Screen subtypes in $kidhome; it is blind."
for s in $screens; do
  claimed=$(grep -cF "screen = ${q}$s${q}" "$kidmanifest" || true)
  exempt=$(grep -cE "^        ${q}$s${q} to" "$kidmanifest" || true)
  total=$((claimed + exempt))
  [ "$total" -eq 1 ] ||
    guard_fail "Screen.$s is claimed by $claimed surfaces and exempted $exempt times in $kidmanifest; it must be exactly one. Declare it as a KidSurfaceDef, or put it in NOT_A_SURFACE with the reason there is no browser equivalent."
done
#     (b) A SURFACE THAT SAYS IT IS DRAWN IS DRAWN. The page is JavaScript and
#         has no constant to import, so it is held to the literal id - the same
#         asymmetry guard 61(c) already uses for the home shelves - and only
#         OUTSIDE a comment. A comment that names an id is a note about a view,
#         not a view: "time-today" and "channel-hold-menu" passed this clause
#         for a season on comments alone (the page drew both under other names;
#         each now carries data-surface). sed -z reads the page as one string,
#         so a block or HTML comment that spans lines goes in one bite, and a
#         line that starts with // goes after it.
kidpage=hub/src/main/resources/web/kid.html
kidpage_code=$(sed -zE 's#/\*([^*]|\*+[^*/])*\*+/##g; s#<!--([^-]|-[^-]|--[^>])*-->##g' "$kidpage" | grep -vE '^[[:space:]]*//' || true)
[ -n "$kidpage_code" ] ||
  guard_fail "guard 62 read nothing out of $kidpage once its comments were taken out; it is blind."
for id in $(grep -oE "id = ${q}[a-z-]+${q}," "$kidmanifest" | sed -E "s/id = ${q}//; s/${q},//" || true); do
  ready=$(awk -v want="id = ${q}$id${q}," '
    index($0, want) { found = 1 }
    found && /webReady = / { print; exit }
  ' "$kidmanifest")
  case "$ready" in
    *"webReady = true"*)
      grep -qF "${q}$id${q}" <<<"$kidpage_code" ||
        guard_fail "KidSurface says \"$id\" is drawn in a browser and $kidpage never mentions it outside a comment. Either the page lost a view or the manifest is claiming one it does not have - the second is worse, because the gate then reports no work left."
      ;;
  esac
done
#     (c) A NON-BOTH OR NOT-YET-READY SURFACE HAS A REASON. Verbatim guard
#         26(d)'s rule: a decision with no recorded reason is re-litigated every
#         round by someone who cannot tell it from an omission.
missing_why=$(awk '
  /KidSurfaceDef\(/ { inside = 1; body = ""; }
  inside { body = body $0 }
  inside && /^        \),?$/ {
    inside = 0
    needs = (body ~ /webReady = false/) || (body ~ /face = KidFace\.APP/) || (body ~ /face = KidFace\.WEB/)
    if (needs && body !~ /why = /) {
      match(body, /id = "[a-z-]+"/)
      print substr(body, RSTART + 6, RLENGTH - 7)
    }
  }
' "$kidmanifest" | tr "\n" " " || true)
[ -z "$missing_why" ] ||
  guard_fail "these kid surfaces are not on both faces, or not yet in the browser, and say nothing about why: $missing_why
A reason is what stops the next session re-deciding it, and what tells the owner whether it is work or a policy."
#     (d) A DRAWN SURFACE'S RULES ARE SHARED. Every name in a `rules` list is
#         a function or constant the surface's contents are decided by, and for
#         a surface the BROWSER draws it must live in :core or :crawl - that is
#         the whole claim the manifest makes, and the hub cannot call anything
#         in :app. A surface not yet in a browser is allowed to name a rule
#         still stranded there, and (f) below reports those.
#
#         This clause used to grep for each name and throw the result away -
#         twenty-four recursive searches asserting nothing, reading in the file
#         as a check. It was deliberate scaffolding for the day a surface flips
#         to webReady, and the day arrived without anyone noticing: all sixteen
#         surfaces are webReady today and none is `webReady = false`. So this
#         clause covers the whole manifest, and clause (f) below - the one that
#         NAMES what has not reached the browser - reports on an empty set and
#         will until a surface is added that the browser does not draw.
for id in $(grep -oE "id = ${q}[a-z-]+${q}," "$kidmanifest" | sed -E "s/id = ${q}//; s/${q},//" || true); do
  block=$(awk -v want="id = ${q}$id${q}," '
    index($0, want) { found = 1 }
    found { print; if (/^        \),?$/) exit }
  ' "$kidmanifest")
  case "$block" in
    *"webReady = true"*) ;;
    *) continue ;;
  esac
  # Flattened first. A `rules = listOf(...)` that wraps across lines - which is
  # what a long one looks like - matched nothing at all through a line-based
  # grep, so the clause silently checked an empty list and passed. The
  # PowerShell half reads the block whole and always did.
  rules=$(printf '%s\n' "$block" | tr '\n' ' ' | grep -oE "rules = listOf\([^)]*\)" | grep -oE "${q}[A-Za-z][A-Za-z0-9_.]*${q}" | tr -d "$q" || true)
  for fn in $rules; do
    leaf=${fn##*.}
    # Every shape a rule can take. The generic arm matters - `fun <S :
    # PinnableSource> resolvePins(` puts a type parameter between the keyword
    # and the name - and so does `object`: a rule may name a whole module of
    # them (RecentSearches, SearchRank), and the old clause skipped every
    # capitalised name rather than look for one. And it is found by its
    # DECLARATION line - modifiers, then the keyword, an optional type
    # parameter and receiver, then the name - so a KDoc or a commented-out
    # line that spells "fun forKids" declares nothing.
    grep -rqE "^[[:space:]]*([A-Za-z@]+[[:space:]]+)*(fun|val|var|object|class|interface)[[:space:]]+(<[^>]+>[[:space:]]+)?([A-Za-z0-9_]+\.)?$leaf\b" core/src/main crawl/src/main 2>/dev/null ||
      guard_fail "KidSurface says \"$id\" is drawn in a browser and decided by $fn, and no fun/val called $leaf exists in :core or :crawl. The hub cannot call anything in :app, so either that rule has not moved yet - in which case the surface is not webReady - or the name is wrong and the manifest is describing a rule nobody runs."
  done
done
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
app_reads_manifest=$(grep -rnF "KidSurface.YOU_SHELVES" app/src/main --include=*.kt | grep -vE "^[^:]+:[0-9]+:[[:space:]]*(//|\*|/\*)" || true)
[ -n "$app_reads_manifest" ] ||
  guard_fail "nothing in app/src/main reads KidSurface.YOU_SHELVES. The manifest says which faces draw a surface and what it is called; a face that does not read it is a face free to disagree with it, silently. HubKidHome builds the You tab from KidSurface.YOU_SHELVES - :app does the same."

#     (f) Named, not counted. A number tells you there is work; a list tells you
#         WHICH child-facing thing is missing on the iPad this week.
todo=$(awk '
  /KidSurfaceDef\(/ { inside = 1; body = "" }
  inside { body = body $0 }
  inside && /^        \),?$/ {
    inside = 0
    if (body ~ /webReady = false/ && body !~ /face = KidFace\.APP/ && body !~ /face = KidFace\.WEB/) {
      match(body, /id = "[a-z-]+"/)
      print substr(body, RSTART + 6, RLENGTH - 7)
    }
  }
' "$kidmanifest" | sort | tr "\n" " " || true)
[ -z "$todo" ] || echo "   kid surfaces still to reach the browser: $todo"

#     (g) THE TELEVISION IS A FACE TOO, AND A SURFACE IT SKIPS SAYS WHY. The
#         phone and the television are one APK, and for years "the app" meant
#         both - which is exactly how a difference between them went
#         unrecorded. A surface the TV does not draw (onTv = false) carries
#         tvWhy, and one it draws differently may carry it; the gate prints
#         what the television skips, beside what the browser lacks.
tv_missing_why=$(awk '
  /KidSurfaceDef\(/ { inside = 1; body = ""; }
  inside { body = body $0 }
  inside && /^        \),?$/ {
    inside = 0
    if (body ~ /onTv = false/ && body !~ /tvWhy = /) {
      match(body, /id = "[a-z-]+"/)
      print substr(body, RSTART + 6, RLENGTH - 7)
    }
  }
' "$kidmanifest" | tr "\n" " " || true)
[ -z "$tv_missing_why" ] ||
  guard_fail "these kid surfaces are not drawn on the television and say nothing about why: $tv_missing_why
The television is a face of its own. A gap with no reason beside it cannot be told from an oversight."
tv_skips=$(awk '
  /KidSurfaceDef\(/ { inside = 1; body = "" }
  inside { body = body $0 }
  inside && /^        \),?$/ {
    inside = 0
    if (body ~ /onTv = false/) {
      match(body, /id = "[a-z-]+"/)
      print substr(body, RSTART + 6, RLENGTH - 7)
    }
  }
' "$kidmanifest" | sort | tr "\n" " " || true)
[ -z "$tv_skips" ] || echo "   kid surfaces the television skips (each with a reason): $tv_skips"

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
tokens=core/src/main/kotlin/io/yosemitekids/app/ui/DesignTokens.kt
tiles=app/src/main/java/io/yosemitekids/app/ui/Tiles.kt
grep -q "object KidGeometry" "$tokens" ||
  guard_fail "KidGeometry is gone from $tokens; guard 63 is blind and the two faces are free to draw different cards again."
#     (a) The generator ships it. A table :core holds and the stylesheet does
#         not carry is a table only one face can read.
gen=core/src/main/kotlin/io/yosemitekids/app/ui/KidTokensCss.kt
grep -q "KidGeometry.roles()" "$gen" ||
  guard_fail "$gen does not emit KidGeometry.roles(), so the browser cannot read the geometry and will go back to inventing it."
grep -q "watched-track" "$gen" ||
  guard_fail "$gen no longer emits the watched-track colour. Without it the page reaches for artwork-scrim, and the same progress bar is pale on a television and dark on a tablet."
grep -q "FEED_ONE_UP_BELOW" "$gen" ||
  guard_fail "$gen no longer writes the feed's breakpoint from KidGeometry.FEED_ONE_UP_BELOW, so the browser's home feed has no rule for one card a row on a phone."
#     (b) NO BARE LENGTH in the card code on either face. The card, its poster,
#         the badge, the rail, the grid and the progress bar are the objects
#         both faces draw, so their numbers come from KidGeometry or they will
#         drift again - silently, and legally. The chrome around the card is
#         held the same way since 10.11: the header bar, the mark, the time
#         pill, the header circles, the kid's face, the channel tiles and the
#         who's-watching row, each drawn on the phone from KidGeometry too.
#         A one-pixel hairline (` 1px solid`) is a line, not a shape.
#         A new top-level rule closes the previous one, and not only a lone
#         brace: a one-liner like `.hero { ... }` never produces a `^  }` of its
#         own, so a range keyed on that alone stays open and reports the rest of
#         the stylesheet as card code. That is the guard crying wolf, which ends
#         with someone widening its exceptions until it sees nothing.
web_lengths=$(awk '
  /^  [.#@a-zA-Z]/ && /\{/ { inside = ($0 ~ /^  \.(card|badge|rail|grid|progress|hero|chan|bar|mark|pill|icon-btn|face|who-grid|who-tile|who-face)[ .,:{]/) }
  /^  \}/ { inside = 0 }
  inside && /[0-9]+px/ && !/var\(--yk-/ && !/999px/ && !/ 1px solid/ { print FILENAME ":" FNR ": " $0 }
' "$kidpage" || true)
[ -z "$web_lengths" ] ||
  guard_fail "the kid page writes a bare length in card geometry:
$web_lengths
Those numbers are KidGeometry in :core, emitted into kid-tokens.css. A literal here is the second copy, and the app has the first."
#     (d) NO BREAKPOINT of the page's own. Where the layout changes is a
#         KidGeometry number too (FEED_ONE_UP_BELOW is the phone's own
#         PhoneHomeGrid), and a media query cannot read a custom property, so
#         the generator writes the rule into kid-tokens.css. A 700px block here
#         had already overridden KidGeometry with literals of its own.
web_breaks=$(grep -nE '@media[^{]*[0-9]+px' "$kidpage" || true)
[ -z "$web_breaks" ] ||
  guard_fail "the kid page sets a breakpoint of its own:
$web_breaks
Breakpoints are KidGeometry numbers, written into kid-tokens.css by KidTokensCss (see --yk-feed-columns)."
app_lengths=$(awk '
  /fun VideoCard\(/ { inside = 1 }
  inside && /^}/ { inside = 0 }
  inside && /RoundedCornerShape\([0-9]/ { print FILENAME ":" FNR ": " $0 }
' "$tiles" || true)
[ -z "$app_lengths" ] ||
  guard_fail "VideoCard writes a bare corner radius:
$app_lengths
It belongs in KidGeometry, where the browser can read it too."
#     (c) One threshold for "finished". It was written in EIGHT places - :app
#         twice as a property and four times as a literal, the hub's history
#         store, and the browser's own JavaScript. Eight copies do not throw
#         when one moves; they make a television and a tablet disagree about
#         whether a child has seen something, which reads as the app losing
#         their place.
#         Comment lines are skipped, so the KDoc that explains what the eight
#         copies cost may go on saying the number out loud. Guard 58 does the
#         same for the CORS header it forbids, and for the same reason: a guard
#         that cannot be written about is a guard nobody documents.
finished_copies=$(grep -rn "0\.98" --include=*.kt --include=*.html app/src/main hub/src/main crawl/src/main core/src/main | grep -vE ":[0-9]+:[[:space:]]*(//|\*|/\*|<!--)" | grep -v "const val FINISHED_FRACTION = 0.98f" || true)
[ -z "$finished_copies" ] ||
  guard_fail "the finished threshold is spelled outside KidHome.FINISHED_FRACTION:
$finished_copies
One number decides Keep watching, the feed, the dim, the resume and a channel's watched screen. Read the constant."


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
grep -q "val APP_ONLY_ROLES" "$tokens" ||
  guard_fail "APP_ONLY_ROLES is gone from $tokens; guard 63(e) cannot tell a role only the app draws from one the page forgot."
role_pairs=$(awk '
  /^fun kidTokenRoles\(/ { colour = 1 }
  colour && /^\)/ { colour = 0 }
  colour && match($0, /^    "[a-z-]+" to/) { r = substr($0, 6); sub(/".*/, "", r); print r " -" }
  /^object KidGeometry/ { geo = 1 }
  geo && /fun roles\(\)/ { inroles = 1 }
  inroles && /^    \)/ { inroles = 0; geo = 0 }
  inroles && match($0, /"[a-z-]+" to [A-Z_]+/) { s = substr($0, RSTART + 1, RLENGTH - 1); split(s, a, "\" to "); print a[1] " " a[2] }
' "$tokens")
app_only=$(awk '
  /val APP_ONLY_ROLES/ { inside = 1; next }
  inside && /^\)/ { inside = 0 }
  inside && match($0, /^    "[a-z-]+" to/) { r = substr($0, 6); sub(/".*/, "", r); print r }
' "$tokens")
[ "$(printf "%s\n" "$role_pairs" | grep -c ' [A-Z_]*$' || true)" -gt 10 ] ||
  guard_fail "guard 63(e) read no roles from kidTokenRoles() and KidGeometry.roles() in $tokens; it is blind."
role_findings=""
role_names=""
while read -r role const; do
  [ -n "$role" ] || continue
  role_names="$role_names $role "
  drawn=0
  grep -qE "var\(--yk-$role[,)]" "$kidpage" && drawn=1
  [ "$const" != "-" ] && grep -q "KidGeometry[.]$const\b" "$gen" && drawn=1
  exempt=0
  case "
$app_only
" in *"
$role
"*) exempt=1 ;; esac
  if [ "$drawn" -eq 0 ] && [ "$exempt" -eq 0 ]; then
    role_findings="$role_findings
   --yk-$role: the page never draws it, and APP_ONLY_ROLES does not say why"
  elif [ "$drawn" -eq 1 ] && [ "$exempt" -eq 1 ]; then
    role_findings="$role_findings
   --yk-$role: the page draws it now, so its APP_ONLY_ROLES entry is stale"
  fi
done <<ROLES
$role_pairs
ROLES
for r in $app_only; do
  case "$role_names" in *" $r "*) ;; *) role_findings="$role_findings
   $r: an APP_ONLY_ROLES key the stylesheet does not carry" ;; esac
done
[ -z "$role_findings" ] ||
  guard_fail "a stylesheet role and the page disagree:$role_findings
Draw it in kid.html, or record in DesignTokens.APP_ONLY_ROLES why only the app draws it."
#     (f) ONE FINISHED DIM. A finished card sits back by
#         KidGeometry.WATCHED_DIM_PERCENT through cardDim, and nowhere by a
#         number of its own: two tiles once dimmed by a literal 0.48f each,
#         right only until the shared number moved.
finished_dims=$(grep -rnE --include=*.kt "finished[^)]*\) *0[.][0-9]+f" app/src/main | grep -vE ":[0-9]+:[[:space:]]*(//|\*|/\*)" || true)
[ -z "$finished_dims" ] ||
  guard_fail "a finished card is dimmed by a number of its own:
$finished_dims
Read cardDim (KidGeometry.WATCHED_DIM_PERCENT), the one the browser's --yk-watched-dim is written from."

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
vm=app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt
grid=app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt
[ -f "$vm" ] && [ -f "$grid" ] ||
  guard_fail "MainViewModel.kt or VideoGrid.kt is gone; guard 64 is blind."
#     (a) THE CHIPS DO NOT SCROLL. setChannelFilter, setSearchOrder and
#         setChannelSort change an order, never a position. The comments saying
#         so have been there since the first fix and enforced nothing.
for fn in setChannelFilter setSearchOrder setHomeFilter; do
  body=$(awk "/fun $fn\(/ { f = 1 } f { print } f && /^    }$/ { exit }" "$vm")
  [ -n "$body" ] || continue
  grep -q "scrollTo = 0" <<<"$body" &&
    guard_fail "$fn sets scrollTo = 0. A sort applies to the list BELOW the chips, so the chips must not move out from under the finger that just tapped them - that is the bug the family reported, twice."
done
#     (b) A LATE ROW DOES NOT YANK A SCROLLED CHILD. The grid must hold the
#         drag flag and both jump paths must consult it. Keyed on
#         DragInteraction and not on the scroll position, because a
#         programmatic scrollToItem moves the position and emits no drag - a
#         position-watcher would set the flag on the very snap it suppresses.
grep -q "DragInteraction.Start" "$grid" ||
  guard_fail "VideoGrid no longer watches DragInteraction.Start, so it cannot tell the child scrolling from its own snap. Without that a playlist row arriving late throws a reading child back to the header."
grep -q "childScrolled" "$grid" ||
  guard_fail "VideoGrid lost childScrolled. Both jump paths - UiState.scrollTo and the header snap - have to consult it or the page moves under the kid again."
snap_guarded=$(awk '/LaunchedEffect\(hasHeader\)/ { f = 1 } f { print } f && /^    }$/ { exit }' "$grid")
grep -q "childScrolled" <<<"$snap_guarded" ||
  guard_fail "the header snap in VideoGrid does not check childScrolled. It is the SECOND path to the same jump: fixing only the ViewModel's scrollTo leaves this one behind."

# 65. A guard is not finished until something proves it can fail.
#     Each guard was negative-tested once, by hand, by its author, and then
#     never again - and three had gone blind before anyone looked (a route
#     regex with no digits, an awk range that never closed, a catalogue read
#     that missed every You-tab shelf). scripts/guard-canary.sh breaks the
#     tree on purpose, one mutation at a time, and asserts the gate notices.
#     This is the clause that makes a case there mandatory rather than a
#     convention: every guard has one, and CI runs them. It began at 56,
#     where the canary started; roadmap 10.16 wrote cases for the 44 older
#     guards that had none and took the floor to 1.
canary_script=scripts/guard-canary.sh
[ -f "$canary_script" ] ||
  guard_fail "scripts/guard-canary.sh is gone. It is the only thing that proves a guard can still fail; put it back before adding to the gate."
for n in $(grep -oE "^# [0-9]+[.]" scripts/check.sh | tr -d " #."); do
  grep -qE "^canary(_new)? $n " "$canary_script" ||
    guard_fail "guard $n has no case in scripts/guard-canary.sh. A guard nobody has watched fail is indistinguishable from one that cannot fail; add a mutation there that makes it fire (every guard has one)."
done
# 66. Finished plans live in docs/archive, and docs/ holds only what is live.
#     Eight PLAN-*.md files - a third of the documentation by weight - sat
#     beside the live documents long after CLAUDE.md called them finished
#     history, and every session that listed docs/ paid for them. A plan that
#     has shipped is a record and moves to docs/archive/; a plan that has not
#     shipped is a section of docs/ROADMAP.md, the one forward-looking file,
#     and never a file of its own.
stale_plans=$(ls docs/PLAN-*.md 2>/dev/null || true)
[ -z "$stale_plans" ] ||
  guard_fail "$stale_plans sits in docs/ beside the live documents. A plan that shipped moves to docs/archive/; one that has not is a section of docs/ROADMAP.md, the only forward-looking document."
# 67. The guard index is generated, and it is current.
#     docs/GUARDS.md is one table - number, rule, the files each guard reads,
#     whether the canary covers it - so "which guard covers X?" costs one page
#     instead of these two scripts. A hand-kept index would be the first thing
#     here to rot, so scripts/guard-index.sh writes it from the headings, and
#     this compares the checked-in copy against a fresh run.
guard_index=docs/GUARDS.md
[ -f "$guard_index" ] ||
  guard_fail "docs/GUARDS.md is missing. Generate it: bash scripts/guard-index.sh > docs/GUARDS.md"
if ! diff -q <(bash scripts/guard-index.sh) <(tr -d "\r" < "$guard_index") >/dev/null 2>&1; then
  guard_fail "docs/GUARDS.md is behind the guards. Regenerate it: bash scripts/guard-index.sh > docs/GUARDS.md"
fi

# 68. What goes wrong on a device reaches the hub, and nothing goes wrong silently.
#     Every warning and error the app logs goes through Diag, which keeps a
#     ring the next hub contact drains into POST /report: that is the whole
#     of client diagnostics, and a raw Log.w or Log.e is a failure the hub
#     never hears about. The crash handler is installed first thing in the
#     Application, and the sweep is where the ring is drained - a timer of
#     its own would be telemetry, and a device that cannot reach the hub has
#     nobody to tell until it can.
diag_src=app/src/main/java/io/yosemitekids/app/data/Diag.kt
[ -f "$diag_src" ] ||
  guard_fail "$diag_src is gone; guard 68 is blind. The device's diagnostic ring lives there."
raw_logs=$(grep -rnE "(android[.]util[.])?\bLog[.](w|e)\(" app/src/main/java --include=*.kt | grep -v "/Diag.kt:" || true)
[ -z "$raw_logs" ] ||
  guard_fail "the app logs a warning or an error past the diagnostic ring:
$raw_logs
Use Diag.w / Diag.e (app/.../data/Diag.kt). A raw Log.w is a failure the hub is never told about, and the whole point of the ring is that a television failing all afternoon says so the next time its sweep reaches the box."
grep -q "Diag.install(this)" app/src/main/java/io/yosemitekids/app/YosemiteKidsApp.kt ||
  guard_fail "YosemiteKidsApp no longer calls Diag.install(this). Without it the ring has no file and the crash handler is never in front of the default one."
grep -q "Diag.pendingReport(" app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt ||
  guard_fail "ConfigSync no longer drains the diagnostic ring (Diag.pendingReport). The sweep is the one path that already talks to the hub; a ring nobody drains is a log nobody reads."
grep -q "createContext(${q}/report${q})" hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt ||
  guard_fail "HubServer no longer answers POST /report. A device draining its ring at a hub without it gets a page in reply and keeps the ring forever."
grep -q "println(${q}report " hub/src/main/kotlin/io/yosemitekids/hub/HubReports.kt ||
  guard_fail "HubReports no longer prints each report to stdout. The container log is the half of this that survives a restart, and the half a parent without the console can reach."

#     AND THE RING IS READ ON THE DEVICE ITSELF. It drains to a hub, and the
#     documented default is a family without one - so for those families
#     everything above wrote to a file nobody could open. Diag.entries() had
#     no caller anywhere in :app: the ring existed, filled, capped itself and
#     was never shown to the person it was recorded for.
grep -rq "Diag.entries()" app/src/main/java/io/yosemitekids/app/ui --include=*.kt ||
  guard_fail "nothing in app/.../ui reads Diag.entries(). The ring drains to a hub, and a family without one - which is the default - then has no way to see what went wrong short of adb logcat. The Devices page shows the last few."

# 69. Every setting says which kid faces obey it, and the browser obeys what it says.
#     SettingsSurface.where says who can SET a control; honouredBy says which
#     kid faces OBEY it, and that half went unwatched twice. First "Videos
#     before Show more", "Channel page layout" and "Channel row order" were
#     set on the phone, obeyed by the phone and the television and ignored by
#     the browser, with nothing saying so. Then the fix was opt-in: this guard
#     read only the controls that declared honouredBy, so "More like what you
#     watch" and "Autoplay the next video" were ignored by the browser, and Skip
#     sponsors, both quality ceilings, the listening rate and every screen-time
#     rule were never classified at all. honouredBy now has no default (a
#     control without it does not compile), and this reads every control:
#     (a) it declares KID_FACES, a listOf the FACE_ constants, or PARENT_ONLY -
#         the spelling is the decision, so emptyList() is refused;
#     (b) a PARENT_ONLY control says why, and the hub's kid path does not read
#         its field - if a child's browser reads it, it is not parent-only;
#     (c) one some kid face ignores says why;
#     (d) one the browser obeys is read on the hub's kid path, directly or
#         through each shared rule its honouredVia names - called there, and
#         declared in :core or :crawl, where the phone runs the same one. An
#         object's or a companion's rule must be called as Object.fn( - a bare
#         of( or decide( is half the codebase, and KidWords.refusal( would
#         pass for a rule nobody calls. Only an instance method, which has no
#         qualified call to find, is found by its name after a dot;
#     and the gate prints every kid-facing setting the browser does not obey,
#     each beside the first string of its reason.
#     Comment lines go first, on both sides: a comment that says "honouredBy ="
#     is not a declaration, and a hub comment naming a field is not a read.
#     Names are gathered once into space-padded sets and tested with case,
#     because a grep per control is half a minute on a Windows bash.
settings_manifest=core/src/main/kotlin/io/yosemitekids/app/data/SettingsSurface.kt
kid_path_src="hub/src/main/kotlin/io/yosemitekids/hub/HubKidHome.kt hub/src/main/kotlin/io/yosemitekids/hub/HubKidServer.kt hub/src/main/kotlin/io/yosemitekids/hub/HubPolicy.kt hub/src/main/kotlin/io/yosemitekids/hub/HubDash.kt hub/src/main/kotlin/io/yosemitekids/hub/HubWatchMeter.kt"
for f in $settings_manifest $kid_path_src; do
  [ -f "$f" ] || guard_fail "guard 69 reads $f and it is gone; it is blind to what the browser obeys."
done
kid_path_code=$(cat $kid_path_src | grep -vE '^[[:space:]]*(//|\*|/\*)' || true)
kid_reads=" $(printf '%s\n' "$kid_path_code" | grep -oE '\.[A-Za-z_][A-Za-z0-9_]*' | sort -u | tr '\n' ' ' || true) "
kid_calls=" $(printf '%s\n' "$kid_path_code" | grep -oE '[A-Za-z_][A-Za-z0-9_]*\(' | sort -u | tr '\n' ' ' || true) "
kid_qcalls=" $(printf '%s\n' "$kid_path_code" | grep -oE '[A-Za-z0-9_]+\.[A-Za-z_][A-Za-z0-9_]*\(' | sort -u | tr '\n' ' ' || true) "
shared_src=$(find core/src/main crawl/src/main -name '*.kt' | sort)
shared_decls=" $(grep -hoE '^[[:space:]]*([A-Za-z@]+[[:space:]]+)*(fun|val|var|object|class|interface)[[:space:]]+(<[^>]+>[[:space:]]+)?([A-Za-z0-9_]+\.)?[A-Za-z0-9_]+' $shared_src | grep -oE '[A-Za-z0-9_]+$' | sort -u | tr '\n' ' ' || true) "
#     Which names are called through their object: every object, and every
#     class that owns a companion object - the class declared one level out
#     from the companion, by indentation, because a nested enum declared
#     above the companion would otherwise take its place.
static_owners=" $(awk '
  FNR == 1 { split("", owner) }
  { match($0, /^[ \t]*/); ind = RLENGTH }
  /^[ \t]*([A-Za-z@]+[ \t]+)*object[ \t]+[A-Z]/ {
    n = $0; sub(/^[ \t]*([A-Za-z@]+[ \t]+)*object[ \t]+/, "", n); sub(/[^A-Za-z0-9_].*$/, "", n); print n
  }
  /^[ \t]*([A-Za-z@]+[ \t]+)*(class|interface)[ \t]+[A-Z]/ {
    n = $0; sub(/^[ \t]*([A-Za-z@]+[ \t]+)*(class|interface)[ \t]+/, "", n); sub(/[^A-Za-z0-9_].*$/, "", n); owner[ind] = n
  }
  /^[ \t]*companion[ \t]+object/ { if ((ind - 4) in owner) print owner[ind - 4] }
' $shared_src | sort -u | tr '\n' ' ' || true) "
[ "${#kid_calls}" -gt 100 ] && [ "${#kid_qcalls}" -gt 100 ] && [ "${#shared_decls}" -gt 100 ] && [ "${#static_owners}" -gt 20 ] ||
  guard_fail "guard 69 gathered nothing from the hub's kid path or from :core and :crawl; it is blind."
honour_records=$(grep -vE '^[[:space:]]*(//|\*|/\*)' "$settings_manifest" | sed -n "/val sections: List<SettingsSection> = listOf(/,/val NOT_A_CONTROL/p" | tr "\n" " " | sed -E "s/SettingsSection[(]/\n@S /g; s/SettingsControl[(]/\n@C /g" | grep "^@C " || true)
[ -n "$honour_records" ] || guard_fail "guard 69 read no controls out of $settings_manifest; it is blind."
#     The whole value, up to the next , or ) - not its leading name alone,
#     or `KID_FACES - FACE_WEB` read as KID_FACES (every face, no gap) and
#     never reached the refusal below.
re_by='honouredBy = ([A-Za-z_]+(\([^)]*\))?)([^,)]*)'
re_why='honourWhy = "([^"]*)"'
re_writes='writes = "([A-Za-z.]+)"'
re_via='honouredVia = listOf\(([^)]*)\)'
not_on_web=""
while IFS= read -r rec; do
  [ -n "$rec" ] || continue
  rest=${rec#*$q}; id=${rest%%$q*}
  [[ $rec =~ $re_by ]] ||
    guard_fail "the control $q$id$q declares no honouredBy. Every control says which kid faces obey it - KID_FACES, a listOf the FACE_ constants - or that none does (PARENT_ONLY). An opt-in declaration is how two switches the browser ignored went unseen."
  spelled="${BASH_REMATCH[1]}${BASH_REMATCH[3]}"; spelled=${spelled%"${spelled##*[![:space:]]}"}
  web=0; gap=1; parent=0
  case "$spelled" in
    KID_FACES) web=1; gap=0 ;;
    PARENT_ONLY) parent=1 ;;
    listOf\(*FACE_*\))
      case "$spelled" in *FACE_WEB*) web=1 ;; esac
      case "$spelled" in *FACE_PHONE*) case "$spelled" in *FACE_TV*) [ "$web" = 0 ] || gap=0 ;; esac ;; esac ;;
    *) guard_fail "the control $q$id$q spells honouredBy as $spelled. Write KID_FACES, a listOf the FACE_ constants, or PARENT_ONLY: an empty list reads as an oversight, and the spelling is the decision." ;;
  esac
  why=""; [[ $rec =~ $re_why ]] && why=${BASH_REMATCH[1]%"${BASH_REMATCH[1]##*[! ]}"}
  writes=""; [[ $rec =~ $re_writes ]] && writes=${BASH_REMATCH[1]}
  leaf=${writes##*.}
  hub_reads=0
  if [ -n "$leaf" ]; then
    case "$kid_reads" in *" .$leaf "*) hub_reads=1 ;; esac
    case "$kid_calls" in *" ${leaf}For( "*) hub_reads=1 ;; esac
  fi
  if [ "$parent" = 1 ]; then
    [ -n "$why" ] ||
      guard_fail "the control $q$id$q is PARENT_ONLY with no honourWhy. Say what it changes instead of a child's screen; a parent-only control with no reason cannot be told from a kid-facing one nobody classified."
    [ "$hub_reads" = 0 ] ||
      guard_fail "the control $q$id$q is declared PARENT_ONLY, and the hub's kid path reads .$leaf - a child's browser obeys it. Declare the kid faces that obey it."
    continue
  fi
  [ "$gap" = 0 ] || [ -n "$why" ] ||
    guard_fail "the control $q$id$q is obeyed by some kid faces and not others ($spelled), and says nothing about why. A gap with no reason beside it cannot be told from an oversight; put the reason in honourWhy."
  if [ "$web" = 1 ]; then
    if [[ $rec =~ $re_via ]]; then
      vias=${BASH_REMATCH[1]//[$q,]/ }
      [ -n "${vias// /}" ] || guard_fail "the control $q$id$q names an empty honouredVia."
      for fn in $vias; do
        vobj=${fn%%.*}; vleaf=${fn##*.}
        case "$static_owners" in
          *" $vobj "*) call="$vobj.$vleaf("; called=" $call " ;;
          *) call=".$vleaf("; called="$call " ;;
        esac
        case "$kid_qcalls" in *"$called"*) ;; *)
          guard_fail "the control $q$id$q says the browser obeys it through $fn, and nothing on the hub's kid path calls $call. Call the shared rule there, or take web out of honouredBy and say why." ;;
        esac
        case "$shared_decls" in *" $vobj "*) ;; *)
          guard_fail "the control $q$id$q says the browser obeys it through $fn, and no class or object called $vobj is declared in :core or :crawl. The rule the browser obeys is the one the phone runs, in a module both can reach." ;;
        esac
        case "$shared_decls" in *" $vleaf "*) ;; *)
          guard_fail "the control $q$id$q says the browser obeys it through $fn, and no fun/val called $vleaf is declared in :core or :crawl. The rule the browser obeys is the one the phone runs, in a module both can reach." ;;
        esac
      done
    else
      [ -n "$leaf" ] ||
        guard_fail "the control $q$id$q says the browser obeys it, writes no config field and names no honouredVia, so nothing can show the browser obeying it. Name the shared rule the hub calls for it in honouredVia."
      [ "$hub_reads" = 1 ] ||
        guard_fail "the control $q$id$q says the browser obeys $q$writes$q, and nothing on the hub's kid path (HubKidHome, HubKidServer, HubPolicy, HubDash, HubWatchMeter) reads .$leaf. Read it there - through the phone's own function, named in honouredVia, never a second rule - or take web out of honouredBy and say why in honourWhy."
    fi
  else
    not_on_web="$not_on_web
     $id: $why"
  fi
done <<RECORDS
$honour_records
RECORDS
[ -z "$not_on_web" ] || echo "   kid-facing settings the browser does not honour, and why:$not_on_web"

# 70. One place arranges a home screen's rows, and every face draws the one list.
#     The pinned hero's rule (guard 42), one field along. Two faces edit the
#     rows - the phone's settings form and the hub's browser - and the
#     arithmetic is the part that goes wrong quietly: ranks spaced so a move
#     touches only the rows that moved, unknown shelves dropped, and "the
#     default, everything on" stored as no rows at all so a reset leaves a
#     family's document as one that never touched the editor. A second copy
#     would not throw; it would mint ranks the other face never spaces, and
#     the symptom is a home whose order differs between the television and
#     the NAS.
rows_src=core/src/main/kotlin/io/yosemitekids/app/data/HomeRows.kt
[ -f "$rows_src" ] ||
  guard_fail "$rows_src is gone; guard 70 is blind. The home's rows live there, in :core, for every face."
#     (a) Nothing outside :core builds a HomeRow. Every edit goes through
#         HomeRows.withOrder.
row_new=$(grep -rnE "[^A-Za-z]HomeRow\(" --include=*.kt app/src/main hub/src/main 2>/dev/null || true)
[ -z "$row_new" ] ||
  guard_fail "a home row is built outside :core. The rank spacing, the catalogue check and the reset-to-nothing live in HomeRows.withOrder, and a row minted anywhere else has none of them. Found:
$row_new"
#     (b) The hub mints the ranks a browser sends it, and both faces read the
#         same list: the hub's kid page and the phone through homeRowsFor.
grep -qF "HomeRows.withOrder" hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt ||
  guard_fail "HubWeb no longer runs an incoming home patch through HomeRows.withOrder, so whatever ranks a browser sent are what the family gets. See HubWeb.normalisedRows."
grep -qF "homeRows = normalisedRows(current, next)" hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt ||
  guard_fail "HubWeb's home patch no longer stores normalisedRows(current, next): the rows land as the browser sent them, ranks and all, instead of being re-minted through HomeRows.withOrder. Having the function in the file is not the same as calling it on the patch."
grep -qF "homeRowsFor(" hub/src/main/kotlin/io/yosemitekids/hub/HubKidHome.kt ||
  guard_fail "HubKidHome no longer reads the parent's arrangement (Whitelist.homeRowsFor). The browser would draw the default while the television draws what the parent saved."
grep -qF "homeRowsFor(" app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt ||
  guard_fail "MainViewModel no longer reads the parent's arrangement (Whitelist.homeRowsFor). The phone and the television would draw the default while the browser draws what the parent saved."
#     (c) One spelling of a shelf's name. The kid page and the console's
#         editor both take it from homeShelfTitle in :core.
grep -qF "homeShelfTitle" hub/src/main/kotlin/io/yosemitekids/hub/HubKidHome.kt ||
  guard_fail "HubKidHome titles a shelf with words of its own. homeShelfTitle in :core is the one spelling; a second is a shelf called two things on two faces."
#     (d) A parent-added row resolves through one fail-closed join on both
#         faces: MainViewModel.customRows and HubKidHome.customRowsJson each
#         call HomeRows.rowSource inside their own bodies. The phone used to
#         fall back to a title of "Playlist" and fetch from YouTube for a ref
#         no visible channel listed, while the hub skipped it.
vm_rows=$(awk '/private fun customRows[(]/,/^    }/' app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt)
[ -n "$vm_rows" ] || guard_fail "MainViewModel.customRows is gone; guard 70(d) is blind."
grep -qF "HomeRows.rowSource(" <<<"$vm_rows" ||
  guard_fail "MainViewModel's customRows no longer resolves a parent's row through HomeRows.rowSource, so a row can draw - and fetch - a source this kid cannot see."
hub_rows=$(awk '/private fun customRowsJson[(]/,/^    }/' hub/src/main/kotlin/io/yosemitekids/hub/HubKidHome.kt)
[ -n "$hub_rows" ] || guard_fail "HubKidHome.customRowsJson is gone; guard 70(d) is blind."
grep -qF "HomeRows.rowSource(" <<<"$hub_rows" ||
  guard_fail "HubKidHome's customRowsJson no longer resolves a parent's row through HomeRows.rowSource, so the browser and the television can disagree about what a row may show."


# 71. The channel page's rails hold their slot.
#     Reported by the family as "something is missing": New for you appeared
#     only with three or more new videos and the playlist strip only once it
#     had loaded, so a channel with two new videos looked half-built and the
#     strip pushed the grid down a second after the page painted. The rule
#     (roadmap 8C.2): a rail's placeholder occupies the slot AND the keys the
#     real row will take, so nothing below moves when it lands.
rails=app/src/main/java/io/yosemitekids/app/ui/PlaylistShelves.kt
railpage=app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt
[ -f "$rails" ] && [ -f "$railpage" ] ||
  guard_fail "PlaylistShelves.kt or YosemiteScreen.kt is gone; guard 71 is blind."
#     (a) The pending strip uses the real strip's key. Heading and row are one
#         item since a television settles a shelf whole (guard 103), so one key
#         carries both.
for k in "pl:row"; do
  n=$(grep -cF "key = \"$k\"" "$rails" || true)
  [ "$n" = 2 ] ||
    guard_fail "guard 71 wanted key \"$k\" twice in $rails (the real playlist strip and its pending placeholder) and found $n. A placeholder in different keys pushes the grid down when the real row lands."
done
#     (b) New for you never returns early on an empty list: the slot is drawn.
nfy=$(awk '/fun LazyGridScope.newForYouRow\(/ { f = 1 } f { print } f && /^}$/ { exit }' "$rails")
[ -n "$nfy" ] ||
  guard_fail "newForYouRow is gone from $rails; guard 71 is blind."
grep -q "isEmpty()) return" <<<"$nfy" &&
  guard_fail "newForYouRow returns early on an empty list. The slot is always drawn - a short row, a line saying there is nothing new, or a skeleton - because a rail that comes and goes reads as breakage."
#     (c) The page does not gate the rail on a count, and draws the pending strip.
grep -qE "if \(fresh\.size (>=|>) [0-9]" "$railpage" &&
  guard_fail "YosemiteScreen gates New for you on a count of new videos again. Two new videos are a short row, not a missing rail."
grep -q "playlistRowPending(" "$railpage" ||
  guard_fail "YosemiteScreen no longer draws playlistRowPending while the strip loads, so the strip lands a second after the paint in a slot that was not there."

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
crawl_loops="crawl/src/main/kotlin/io/yosemitekids/app/data/IndexCrawlRun.kt crawl/src/main/kotlin/io/yosemitekids/app/data/PlaylistCrawlRun.kt crawl/src/main/kotlin/io/yosemitekids/app/data/WarmPace.kt crawl/src/main/kotlin/io/yosemitekids/app/data/RefreshRun.kt"
warm_paths="app/src/main/java/io/yosemitekids/app/data/ContentWarm.kt app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt"
for f in $crawl_loops $warm_paths crawl/src/test/kotlin/io/yosemitekids/app/CrawlPacingTest.kt; do
  [ -f "$f" ] || guard_fail "$f is gone; guard 72 is blind."
done
pace_overrides=$(grep -rnE "(pacingMs|delayMs|pagesPerRun|fetchesPerRun|perRun)\s*=" --include=*.kt hub/src/main app/src/main | grep -v "hub/src/main/kotlin/io/yosemitekids/hub/HubCrawl.kt" || true)
[ -z "$pace_overrides" ] ||
  guard_fail "a crawl caller sets its own pace:
$pace_overrides
Only the loops in :crawl and HubCrawl (forwarding its own constructor value) may name delayMs, pagesPerRun, fetchesPerRun, perRun or pacingMs. Take the defaults - CRAWL_DELAY_MS, PAGES_PER_RUN and WarmPace's numbers are the mitigation against the family's address being walled, and CrawlPacingTest holds their values."
# Captured, then matched: a grep -q at the end of a pipe can close it early,
# and under pipefail the writer's SIGPIPE would read as "no call found". The
# body runs from the signature to the first line that is a member's closing
# brace (four spaces and a brace), as guard 81 slices its functions.
for spec in "app/src/main/java/io/yosemitekids/app/data/ContentWarm.kt|suspend fun run(" "app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt|private suspend fun warmCaches("; do
  f=${spec%%|*}
  fn=${spec#*|}
  warm_code=$(awk -v f="$fn" 'index($0, f) { i = 1 } i { print; if (/^    }$/) exit }' "$f" | grep -vE '^[[:space:]]*(//|\*)' || true)
  [ -n "$warm_code" ] ||
    guard_fail "guard 72 cannot find '$fn' in $f, so it is blind to that warm. If it was renamed, rename it in guard 72 in check.sh AND check.ps1."
  case "$warm_code" in
    *"WarmPace.pick("*) ;;
    *) guard_fail "'$fn' in $f no longer picks through WarmPace.pick. Both warm paths choose with it - PER_RUN at most, nothing younger than FRESH_MS - or the warm is back to every channel after every refresh." ;;
  esac
  case "$warm_code" in
    *"WarmPace.walk("*) ;;
    *) guard_fail "'$fn' in $f warms page 1 without WarmPace.walk. Both warm paths go through the paced loop - DELAY_MS between channels - or the warm is back to back." ;;
  esac
done
#     HubCrawl.real() is the production constructor; it must not pass a pace.
real_pace=$(awk '/fun real\(/ { f = 1 } f { print } f && /^        }$/ { exit }' hub/src/main/kotlin/io/yosemitekids/hub/HubCrawl.kt | grep -E "pacingMs\s*=" || true)
[ -z "$real_pace" ] ||
  guard_fail "HubCrawl.real() passes a pacingMs of its own:
$real_pace
The production hub crawls at CRAWL_DELAY_MS, full stop; the parameter exists for tests."
hubcrawl_code=$(grep -vE '^[[:space:]]*(//|\*)' hub/src/main/kotlin/io/yosemitekids/hub/HubCrawl.kt || true)
case "$hubcrawl_code" in
  *"RefreshRun.run("*) ;;
  *) guard_fail "HubCrawl no longer refreshes the index: nothing calls RefreshRun.run(. A channel the crawl finished never gains another upload in the browser's catalogue without it." ;;
esac
#     real() hands RefreshRun the extractor itself, a lambda or a function
#     reference: `refreshOnce = null` compiles, matched a bare assignment,
#     and is the production hub built without the refresh. Code lines only.
real_body=$(awk '/fun real\(/ { f = 1 } f { print } f && /^        }$/ { exit }' hub/src/main/kotlin/io/yosemitekids/hub/HubCrawl.kt | grep -vE '^[[:space:]]*(//|\*)' || true)
grep -qE "refreshOnce\s*=\s*(\{|crawler::)" <<<"$real_body" ||
  guard_fail "HubCrawl.real() does not wire refreshOnce, so the production hub never asks for page 1 of a finished source."

# 73. A heart pressed on the You tab redraws the You tab, on every face.
#     The lists persist and every visit re-reads them, which hid the gap: a
#     toggle from the hold menu on one of the You tab's OWN shelves updated
#     the store and the badge but not the shelves, so a video removed from
#     Favourites stayed on the Favourites shelf until the kid left and came
#     back. Found on both faces on the same day, which is the signal.
vm_you=app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt
kid_you=hub/src/main/resources/web/kid.html
[ -f "$vm_you" ] && [ -f "$kid_you" ] ||
  guard_fail "MainViewModel.kt or kid.html is gone; guard 73 is blind."
for fn in toggleSaved toggleQueue; do
  body=$(awk -v f="fun $fn(" 'index($0, f) { inside = 1 } inside { print; if (inside && /^    }$/) exit }' "$vm_you")
  [ -n "$body" ] ||
    guard_fail "guard 73 cannot find $fn in $vm_you; it is blind."
  grep -q "reloadYou()" <<<"$body" ||
    guard_fail "$fn in MainViewModel no longer reloads the You shelves. A heart pressed on a You shelf must redraw that shelf now, not when the kid next comes back to the tab."
done
list_toggle=$(awk '/post\("\/kid\/list", \{ list: row\.list/ { f = 1 } f { print } f && /^        \}\);$/ { exit }' "$kid_you")
[ -n "$list_toggle" ] ||
  guard_fail "guard 73 cannot find the hold menu's /kid/list toggle in $kid_you; it is blind."
grep -q 'showTab("you")' <<<"$list_toggle" ||
  guard_fail "the kid page's list toggle no longer redraws the You tab when it is the page on screen. Removing a video from Favourites on the Favourites shelf must take it off the shelf now."


# 74. Both pages a family touches declare the same floor under a tap target.
#     The kid page has said `min-height: 44px` since it was written, with the
#     reason beside it: a five-year-old hits the thing they meant to hit.
#     The parent console never did, and every control on it was between 25
#     and 39px tall - on the page a parent uses one-handed, standing up,
#     while a child waits for the answer. A missed tap there is a rule not
#     changed, a pause not lifted, a bonus not granted.
#
#     Held to the literal number on both sides rather than to a shared token,
#     and deliberately: KidGeometry's own KDoc says 44 is not a number the
#     two faces share, it is a number two platforms happen to agree on
#     (Android's dp guideline and iOS's 44pt), so it is a floor each page
#     declares rather than a value :core hands down. What this checks is that
#     neither page quietly stops declaring it.
for page in hub/src/main/resources/web/kid.html hub/src/main/resources/web/index.html; do
  grep -q "min-height: 44px" "$page" ||
    guard_fail "$(basename "$page") no longer declares a 44px floor under its tap targets. Both pages are used by a hand in a hurry - a child's on a tablet, a parent's on a phone - and 44 is the one figure Android and iOS agree on. If a control genuinely cannot be that tall, say so beside it rather than dropping the rule for the page."
done


# 75. A reply from somewhere else is read with a limit on it.
#     `ResponseBody.string()` reads whatever arrives. The LAN server,
#     LanServer.kt, has bounded every read since it was written - request
#     line, header count, body, discard - with a comment saying why, because
#     it faces the whole LAN before any token is checked. The client,
#     LanClient.kt, faced the same LAN and read without a limit at fifteen
#     call sites, and the hub enrolment at two more: a peer that answers with
#     an endless body takes the phone down with it, and the phone is where a
#     parent goes to fix things.
#
#     `peekBody(cap)` is the bound, and it is one call.
#
#     The exemptions are the clients that talk to the internet rather than to
#     the house, and they are NAMED here rather than pattern-matched away, so
#     the gate prints them on every run and the list can only shrink on
#     purpose. Each still deserves a cap; none of them is a device a QR code
#     once pointed at.
bodyreads=$(grep -rn "body?\.string()\|body!!\.string()" --include=*.kt app/src/main crawl/src/main core/src/main hub/src/main || true)
body_exempt="Captions.kt Directory.kt DirectorySubmitter.kt SponsorBlock.kt Updater.kt AiScreener.kt OkHttpDownloader.kt YouTubeRepository.kt"
body_seen=""
while IFS= read -r hit; do
  [ -n "$hit" ] || continue
  base=$(basename "${hit%%:*}")
  case " $body_exempt " in
    *" $base "*) case " $body_seen " in *" $base "*) ;; *) body_seen="$body_seen $base" ;; esac ;;
    *) guard_fail "unbounded body read in $base: $hit
A reply from a device on the LAN is read into memory whole by body.string(), and
what answered is whatever was on the port a QR once named. Use peekBody(cap) with
a cap the other end would not have exceeded - LanClient.REPLY_CAP is the pattern.
If this client talks to the internet rather than to the house, add it to
body_exempt in both gates and say so." ;;
  esac
done <<< "$bodyreads"
for base in $body_exempt; do
  case " $body_seen " in
    *" $base "*) ;;
    *) guard_fail "$base no longer reads a body unbounded: take it out of guard 75's body_exempt in check.sh and check.ps1. An exemption that outlives its reason is how the list stops meaning anything." ;;
  esac
done
[ -z "$body_seen" ] ||
  echo "   guard 75: still reading a reply unbounded (internet clients, each wants a cap):$body_seen"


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
#     Which is worse than a gap: a map that is missing a road reads exactly
#     like a map of a place with no road there. Every one of those files
#     landed in 1.9.0 or later, so a session with only CLAUDE.md and the map
#     skill could find the entry point for almost nothing added in three
#     releases - and would then write a second one beside it.
#
#     The basename is enough. A line may group several files with slashes,
#     the way the tree already does, and a one-line entry that says what the
#     file is for is the whole ask.
# Whole names, not substrings. `KidHome.kt` is inside `HubKidHome.kt` and
# `Pins.kt` is inside `SettingsPins.kt`, so both passed for free while being
# absent from the map - the guard reporting it complete on a tree where two
# entry points a session most needs were missing, which is the exact failure it
# was written for. Every character that cannot be part of a filename becomes a
# space, so a name is a whole token or it is not there.
arch_map=" $(tr -c 'A-Za-z0-9_.' ' ' < docs/ARCHITECTURE.md | tr -s ' ') "
unmapped=""
for f in $(find app/src/main core/src/main crawl/src/main hub/src/main -name '*.kt'); do
  b=${f##*/}
  case "$arch_map" in
    *" $b "*) ;;
    *) unmapped="$unmapped $b" ;;
  esac
done
[ -z "$unmapped" ] ||
  guard_fail "docs/ARCHITECTURE.md does not name:$unmapped
That file is how a session finds where to make a change, and a map missing a road
reads exactly like a map of a place with no road there - so the next person writes
a second copy of what is already here. Add a line to the right module's tree
saying what the file is for; grouping several on one line with slashes is fine."


# 77. A test that reaches real YouTube says so in its own first lines.
#     Some tests here reach live YouTube, and both gates and the PR build
#     exclude them: a bot wall must not fail a check for something the
#     change being tested did not do.
#
#     That exclusion used to be two class names spelled out in check.sh, in
#     check.ps1 and in build.yml. Three copies of one list is three chances
#     for one of them to be a rename behind - and the consequence is not a
#     failing gate but an intermittently failing one, blamed on the change in
#     front of whoever is looking.
#
#     So the marker lives in the file that needs it and all three derive from
#     it. This is the other end: the marker cannot be forgotten on a test that
#     imports the extractor, which is the tell for reaching YouTube at all.
for f in $(grep -rl "org.schabi.newpipe.extractor" app/src/test/java || true); do
  grep -q "LIVE-YOUTUBE" "$f" ||
    guard_fail "${f##*/} imports the extractor and carries no LIVE-YOUTUBE marker, so both gates and the PR build will run it against real YouTube. A bot wall would then fail a check for something the change being tested did not do. Put the marker in its first lines, beside ExtractorSmokeTest's."
done
live_marked=$({ grep -rl "LIVE-YOUTUBE" app/src/test/java || true; } | wc -l | tr -d ' ')
[ "$live_marked" -gt 0 ] ||
  guard_fail "no test carries a LIVE-YOUTUBE marker any more, so the exclusion every gate derives from it now excludes nothing. If the live tests are gone, take the derivation out too rather than leaving a mechanism that reads as working."


# 78. Neither page works out a day for itself.
#     Guard 50 holds the hub to :core's Budget and greps `--include=*.kt`, so
#     it never looked at the two files a family actually reads. And guard 61
#     inspects kid.html alone, so the parent console was unpoliced entirely.
#
#     Both gaps were already being used. index.html had `bonusToday()`, a
#     JavaScript re-implementation of Grants.forKid plus Budget.bonusMs,
#     bucketed by `new Date()` - the PARENT's clock, in whatever zone that
#     phone happens to be in, where every other face buckets by the family's
#     homeZone. The file contains no mention of homeZone at all. A parent
#     travelling, or opening the console either side of local midnight, read a
#     bonus for a different day than the one the hub was enforcing, with
#     nothing on the page to say so.
#
#     So: a page may DISPLAY a number the hub sent and may stamp a grant with
#     the parent's own day (the hub refuses one nowhere near its own), but it
#     may not read the grant list, and it may not multiply a session length by
#     a session count. Both of those are Budget's, and Budget is in :core so
#     that three faces cannot each have their own answer.
for page in hub/src/main/resources/web/kid.html hub/src/main/resources/web/index.html; do
  base=${page##*/}
  reads_grants=$(grep -nE "(cfg\(\)|config|state)\.grants|\"grants\"|'grants'" "$page" | grep -v "^[0-9]*: *[*/]" || true)
  [ -z "$reads_grants" ] ||
    guard_fail "$base reads the grant list:
$reads_grants
Summing grants is Budget.bonusMs, and which grants are today's is Grants.forKid
- both in :core, both keyed on the family's homeZone, neither of which a browser
knows. Read the hub's answer instead (/api/state's \`today\` block, or the kid
page's time block), which is built by the same Budget.today the countdown is."
  multiplies=$(grep -nE "(weekdaySessions|weekendSessions|sessionMinutes)[^)]*\*|\*[^;]*(weekdaySessions|weekendSessions)" "$page" | grep -v "^[0-9]*: *[*/]" || true)
  [ -z "$multiplies" ] ||
    guard_fail "$base multiplies a session length by a session count:
$multiplies
That is Budget.dayMs, which also decides that BOTH halves are required and that
a missing one means no rule rather than a limit of zero. A page that guessed the
missing half would invent a limit a parent never set."
done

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
cj=core/src/main/kotlin/io/yosemitekids/app/data/ConfigJson.kt
cs=core/src/main/kotlin/io/yosemitekids/app/data/ConfigStamp.kt
lim_src=core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt
lim_fields=$(sed -n '/^data class Limits(/,/^) {/p' "$lim_src" |
  grep -oE '^    val [a-zA-Z]+' | awk '{print $2}')
[ -n "$lim_fields" ] || guard_fail "could not read the fields of Limits from $lim_src.
The sed range (data class Limits( .. ) {) no longer matches, so this guard was
checking nothing at all. Fix the range rather than deleting the guard."
# Range ends tolerate a trailing CR: on a CRLF checkout an end that never
# matches runs the range to the end of the file, and a section that holds the
# whole file holds every name this loop looks for.
lim_tojson=$(sed -n '/private fun limitsToJson/,/^        }[[:space:]]*$/p' "$cj")
lim_fromjson=$(sed -n '/private fun limitsFromJson/,/^        }[[:space:]]*$/p' "$cj")
lim_canon=$(sed -n '/private fun limitsCanon/,/^        }[[:space:]]*$/p' "$cj")
lim_same=$(sed -n '/private fun sameRules/,/^[[:space:]]*$/p' "$cs")
[ -n "$lim_tojson" ] && [ -n "$lim_fromjson" ] && [ -n "$lim_canon" ] && [ -n "$lim_same" ] ||
  guard_fail "guard 79 could not find one of limitsToJson / limitsFromJson / limitsCanon / sameRules. A renamed or reformatted function makes this guard pass vacuously, which is worse than it failing."
lim_sg=app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt
lim_save=$(sed -n '/fun saveLimits(/,/^    }[[:space:]]*$/p' "$lim_sg" | grep -v '^[[:space:]]*//' || true)
lim_read=$(sed -n '/    private fun limits()/,/^    }[[:space:]]*$/p' "$lim_sg" | grep -v '^[[:space:]]*//' || true)
lim_mirror=$(sed -n '/        fun limitsMirror(/,/^[[:space:]]*$/p' "$cj")
lim_unmirror=$(sed -n '/        fun limitsFromMirror(/,/^[[:space:]]*$/p' "$cj")
[ -n "$lim_save" ] && [ -n "$lim_read" ] && [ -n "$lim_mirror" ] && [ -n "$lim_unmirror" ] ||
  guard_fail "guard 79 could not find SessionGuard.saveLimits, SessionGuard.limits(), ConfigJson.limitsMirror or ConfigJson.limitsFromMirror.
A rename makes this guard pass vacuously, which is worse than failing: the
prefs mirror is the only copy of the rules the player actually enforces."
case "$lim_mirror" in *"limitsToJson("*) ;; *) guard_fail "ConfigJson.limitsMirror no longer writes through limitsToJson.
The mirror is complete only because it is the wire's own object; a second
serialiser is a second list for the next rule to be left out of." ;; esac
case "$lim_unmirror" in *"limitsFromJson("*) ;; *) guard_fail "ConfigJson.limitsFromMirror no longer reads through limitsFromJson.
A second parser is a second list for the next rule to be left out of." ;; esac
case "$lim_save" in *"ConfigJson.limitsMirror("*) ;; *) guard_fail "SessionGuard.saveLimits no longer writes the mirror through ConfigJson.limitsMirror.
Every enforcement path rebuilds its rules from that mirror, so a hand-written
list there is a rule a parent sets, watches sync, and watches do nothing." ;; esac
case "$lim_read" in *"ConfigJson.limitsFromMirror("*) ;; *) guard_fail "SessionGuard.limits() no longer reads the mirror through ConfigJson.limitsFromMirror.
A rule written and never read back is the same silence as not storing it." ;; esac
for f in $lim_fields; do
  # The pause is hashed at the Whitelist level, in one term over every kid,
  # so limitsCanon does not name it. And neither the pause nor the break
  # pass nor the window list is a recurring RULE: sameRules must not see
  # them, or an ordinary pause would stamp lim.rules and read to every peer
  # as a parent rewriting the schedule.
  skip_canon=""; skip_same=""
  case "$f" in
    pausedUntilMillis) skip_canon=1; skip_same=1 ;;
    breakPassUntilMillis|windows) skip_same=1 ;;
  esac
  case "$lim_tojson" in
    *"l.$f"*) ;;
    *) guard_fail "Limits.$f is not written by ConfigJson.limitsToJson.
The value never leaves the device: no peer, no backup and no hub ever sees it.
Write it omitted at its default, as every other scalar there is." ;;
  esac
  case "$lim_fromjson" in
    *"$f = "*) ;;
    *) guard_fail "Limits.$f is not read back by ConfigJson.limitsFromJson.
It round-trips to null, so the parent's NEXT save erases the rule they set a
minute ago - and ConfigStore.save round-trips on every save." ;;
  esac
  if [ -z "$skip_canon" ]; then
    case "$lim_canon" in
      *"l.$f"*) ;;
      *) guard_fail "Limits.$f is not in ConfigJson.limitsCanon.
The fingerprint does not move when it changes, and SyncDecision only re-pushes
on a mismatch - so a television that slept through the push enforces the old
rule forever. Append it at the tail, only when set (rule 6 of the sync skill)." ;;
    esac
  fi
  if [ -z "$skip_same" ]; then
    case "$lim_same" in
      *"a.$f"*) ;;
      *) guard_fail "Limits.$f is not compared by ConfigStamp.sameRules.
The save mints no stamp, so the merge has nothing to resolve by: a co-parent's
phone carrying the OLD value wins the next sweep and silently undoes the edit." ;;
    esac
  fi
done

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
# One line, and that is not style: the guard above this one is line-based, so a
# pipeline whose `|| true` sits on a later line reads as a capture without one.
# This was shipped wrong once: the canary caught it, not the gate, because the
# full gate had been run with check.ps1 - which has no such guard - while CI runs
# THIS script. That is the hole the guard above describes in its own comment, and
# walking into it is what wrapping this pipeline for readability costs.
dev_rules=$(grep -rn "limitsFor(" app/src/main --include=*.kt | grep -v "deviceToken()" | grep -v "data/UsageSync.kt" || true)
[ -z "$dev_rules" ] ||
  guard_fail ":app resolves rules without saying which device it is:
$dev_rules
limitsFor's deviceId defaults to null for the hub's sake, and on a device that
default means "no screen is turned off" however many are. Use
Whitelist.limitsHere(context, kid) or SessionGuard.rulesFor(config, kid)."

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
cs81=app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt
sg81=app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt
vm81=app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt
arrived=$(sed -n '/    fun applyArrived(/,/^    }[[:space:]]*$/p' "$cs81" | grep -v '^[[:space:]]*//' || true)
writer=$(sed -n '/    fun mirrorEveryKid(/,/^    }[[:space:]]*$/p' "$sg81" | grep -v '^[[:space:]]*//' || true)
refreshed=$(sed -n '/    fun refresh(userInitiated/,/^    }[[:space:]]*$/p' "$vm81" | grep -v '^[[:space:]]*//' || true)
[ -n "$arrived" ] && [ -n "$writer" ] && [ -n "$refreshed" ] ||
  guard_fail "guard 81 could not find ConfigSync.applyArrived, SessionGuard.mirrorEveryKid or MainViewModel.refresh. A rename makes this guard pass vacuously - rename it here and in check.ps1."
case "$arrived" in *"mirrorEveryKid()"*) ;; *) guard_fail "ConfigSync.applyArrived no longer rewrites the enforcer's mirror (SessionGuard.mirrorEveryKid).
Every arrival runs applyArrived - a phone's push, the hub's nudge, the worker -
and two may have no screen to refresh. Without it a rule lands on disk, the
child is told it changed, and the player enforces the old one." ;; esac
case "$refreshed" in *"mirrorEveryKid()"*) ;; *) guard_fail "MainViewModel.refresh no longer rewrites the enforcer's mirror (SessionGuard.mirrorEveryKid).
A rule saved on this device arrives by no merge, so refresh is the only thing
that tells the player." ;; esac
# Anchored at the declaration's own indent, so a comment that spells it cannot
# stand in for it.
grep -qE "^    private fun saveLimits[(]" "$sg81" ||
  guard_fail "SessionGuard.saveLimits is no longer private.
mirrorEveryKid is the mirror's one writer: fresh read, one lock, every kid,
never from a config that did not parse. A second caller writes around all four."
case "$writer" in *"saveLimits("*) ;; *) guard_fail "SessionGuard.mirrorEveryKid no longer writes the mirror (saveLimits)." ;; esac
case "$writer" in *"degraded"*) ;; *) guard_fail "SessionGuard.mirrorEveryKid no longer refuses a config that did not parse (store.degraded).
An empty read written over the mirror is no rules on the box that does the
stopping." ;; esac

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
#     Line-based, like the rest of this file: a literal holding a nested
#     literal (a template with a quoted default) is read in pieces, which can
#     only make the guard see less, never invent a finding. Its canary strips
#     one value from a single-line Diag.w and one from a continuation line.
blank_diag_files=$(grep -rlE --include=*.kt "(Diag[.][iwe]|println|Log[.][iwedv])[(]" app/src/main core/src/main crawl/src/main hub/src/main/kotlin | tr "\n" " " || true)
[ -n "$blank_diag_files" ] ||
  guard_fail "guard 82 found no log call in any module, so it is checking nothing. The way this codebase logs has changed; teach the guard the new call before trusting the gate."
blank_diag=$(awk '
  FNR == 1 { depth = 0; left = 0 }
  function look(text,   n, f, i, line) {
    gsub(/\\"/, "", text)
    n = split(text, f, "\"")
    for (i = 2; i < n; i += 2) {
      if (f[i] ~ /[^ ]  +[^ ]/ || (f[i] ~ / $/ && f[i + 1] ~ /^ *[),]/) || (f[i] ~ /^ / && f[i - 1] ~ /[(,] *$/)) {
        line = $0; sub(/^[ \t]+/, "", line)
        print FILENAME ":" FNR ": " line
        return
      }
    }
  }
  left > 0 {
    look($0)
    depth += gsub(/[(]/, "(") - gsub(/[)]/, ")")
    left--
    if (depth <= 0) left = 0
    next
  }
  match($0, /(Diag[.][iwe]|println|Log[.][iwedv])[(]/) {
    rest = substr($0, RSTART)
    look(rest)
    depth = gsub(/[(]/, "(", rest) - gsub(/[)]/, ")", rest)
    left = (depth > 0) ? 4 : 0
  }
' $blank_diag_files || true)
[ -z "$blank_diag" ] ||
  guard_fail "a log line has lost an interpolation:
$blank_diag
Two spaces in a row, or a space against the quote that opens or closes a message, is the gap a value leaves when a shell expanded it to nothing on its way into the file - a PowerShell double-quoted string or an unquoted heredoc. Put the value back, and write Kotlin with an editor rather than through a shell string. A gap that is meant is written some other way: one space, or a separator."

# 83. A wrong guess at a credential is counted, on every face that takes one.
#     Three doors take something a sibling can guess: the hub's /kid/claim (a
#     kid's password), the device's who's-watching picker (the four-arrow PIN,
#     or that same password typed) and the device's parent PIN gate. Until
#     this guard only the first counted anything: the picker took the arrows -
#     625 combinations - as fast as a thumb could press them, and the parent
#     PIN its ten thousand with no pause at all, while the hub closed the
#     identical password's door after five. A throttle on one door of a pair
#     is a throttle on neither.
#
#     So the line that verifies one of these is the line that counts it:
#     GuessLock.attempt asks whether the door is open, checks, and counts, in
#     the one order that is right. Code lines only - a KDoc naming the call is
#     not the call. And the direction PIN goes through directionPinMatches,
#     never == or !=: it is the one credential this product keeps as text, so
#     it must not be the one place that compares text. The first two checks
#     are the anchors; without them the third passes on a tree with nothing
#     left to count. They anchor the lock and the direction PIN only, so a
#     floor follows the scan: every door's call - the parent PIN's checkPin,
#     the picker's KidPassword.verify and directionPinMatches, the hub's
#     KidPassword.verify - must still be found on a code line. An IDE rename
#     of SettingsStore.checkPin takes its call site with it, and the scan
#     then passed while blind to the parent PIN.
guess_lock=core/src/main/kotlin/io/yosemitekids/app/data/GuessLock.kt
grep -q "^class GuessLock(" "$guess_lock" 2>/dev/null ||
  guard_fail "$guess_lock no longer declares class GuessLock; guard 83 is blind. It is the one lock every face counts a wrong guess with."
grep -q "^fun directionPinMatches(" core/src/main/kotlin/io/yosemitekids/app/data/Profile.kt ||
  guard_fail "directionPinMatches is gone from core/src/main/kotlin/io/yosemitekids/app/data/Profile.kt; guard 83 is blind to the picker's PIN. If it was renamed, rename it in guard 83 in check.sh AND check.ps1."
credential_checks="KidPassword[.]verify[(]|[.]checkPin[(]|directionPinMatches[(]"
uncounted=$(grep -rnE --include=*.kt "$credential_checks" app/src/main hub/src/main | grep -vE "^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])" | grep -vF ".attempt(" || true)
[ -z "$uncounted" ] ||
  guard_fail "a credential is checked without counting the guess:
$uncounted
Check it inside GuessLock.attempt(key) { ... } on the same line - DeviceLocks.kids or DeviceLocks.parent on a device, the per-kid GuessLock in HubKidServer. A door that does not count is a door a sibling can try all afternoon."
picker=app/src/main/java/io/yosemitekids/app/ui/ProfilePicker.kt
pin_compare="(==|!=)[[:space:]]*[A-Za-z_.]*[.]pin\b|[.]pin[[:space:]]*(==|!=)[[:space:]]*([^n[:space:]]|n[^u])"
pin_text=$(grep -nE "$pin_compare" "$picker" | grep -vE "^[0-9]+:[[:space:]]*(//|[*]|/[*])" || true)
[ -z "$pin_text" ] ||
  guard_fail "$picker compares a direction PIN with == or !=:
$pin_text
Use directionPinMatches(stored, entered), which compares in constant time."
# The floor, last: a PIN compared with == has also lost its
# directionPinMatches call, and the sentence that says which is the one
# above. Matched from a here-string, never a pipe into grep -q (the SIGPIPE
# note at guard 72).
credential_hits=$(grep -rnE --include=*.kt "$credential_checks" app/src/main hub/src/main | grep -vE "^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])" || true)
for door in "app:[.]checkPin[(]" "app:KidPassword[.]verify[(]" "app:directionPinMatches[(]" "hub:KidPassword[.]verify[(]"; do
  face=${door%%:*}
  call=${door#*:}
  grep -qE "^$face/src/main/.*$call" <<<"$credential_hits" ||
    guard_fail "guard 83 finds no code-line call matching $call in $face/src/main, so that door is not being checked by it. Renamed? Update guard 83 in check.sh AND check.ps1."
done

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
st84=core/src/main/kotlin/io/yosemitekids/app/data/ScreenTime.kt
sg84=app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt
hp84=hub/src/main/kotlin/io/yosemitekids/hub/HubPolicy.kt
wm84=hub/src/main/kotlin/io/yosemitekids/hub/HubWatchMeter.kt
for f in "$st84" "$sg84" "$hp84" "$wm84"; do
  [ -f "$f" ] || guard_fail "$f is gone; guard 84 is blind. The screen-time engine and its three callers live there."
done
#     (a) The rules' arithmetic is called from the engine and nowhere else.
#         Budget.kt and TimeWindows.kt define it. SettingsScreenTime may SHOW a
#         parent how long a weekday is under the rules being edited
#         (Budget.dayMs, no bonus): a sentence about a rule, not a decision.
engine_calls=$(grep -rnE "Budget\.dayMs\(|TimeWindows\.(activeAt|blockedForMin)\(" app/src/main core/src/main crawl/src/main hub/src/main --include=*.kt | grep -vE "/(ScreenTime|Budget|TimeWindows)\.kt:" | grep -vE "/SettingsScreenTime\.kt:[0-9]+:.*Budget\.dayMs\(" | grep -vE "^[^:]+:[0-9]+:[[:space:]]*(//|\*|/\*)" || true)
[ -z "$engine_calls" ] ||
  guard_fail "a screen-time rule is evaluated outside ScreenTime:
$engine_calls
Ask ScreenTime.decide, ScreenTime.remaining or ScreenTime.activeWindow. A window or a day's length worked out beside the engine is the browser's old subset in a new place."
#     (b) Both enforcers run it - on code lines, because a comment naming the
#         call is not the call - and the device declares no rule of its own.
sg84_code=$(grep -vE "^[[:space:]]*(//|\*|/\*)" "$sg84" || true)
for want in "ScreenTime.decide(" "ScreenTime.afterTick(" "ScreenTime.remaining("; do
  grep -qF "$want" <<<"$sg84_code" ||
    guard_fail "SessionGuard no longer calls $want. The device is ScreenTime's state holder: prefs in, prefs out, the rules decided in :core where the hub decides them too."
done
sg84_rules=$(grep -nE "fun (liveWindows|activeWindow|breakPassActive|startFreshSittingAfterGap|msUntilWindow)\(" "$sg84" || true)
[ -z "$sg84_rules" ] ||
  guard_fail "SessionGuard declares a screen-time rule of its own again:
$sg84_rules
That is ScreenTime's, in :core, where the browser's enforcer can reach it."
hp84_code=$(grep -vE "^[[:space:]]*(//|\*|/\*)" "$hp84" || true)
grep -qF "ScreenTime.decide(" <<<"$hp84_code" ||
  guard_fail "HubPolicy no longer decides the clock half through ScreenTime.decide. A browser judged by a second engine plays through whatever that engine forgot."
wm84_code=$(grep -vE "^[[:space:]]*(//|\*|/\*)" "$wm84" || true)
grep -qF "ScreenTime.afterTick(" <<<"$wm84_code" ||
  guard_fail "HubWatchMeter no longer measures a browser's sitting through ScreenTime.afterTick. Without it a browser never takes a break."
#     (c) A browser has no sound-only mode, so the hub never asks as if it had:
#         a window marked Allow listening blocks it outright, as it blocks a
#         television.
if grep -qE "listening[[:space:]]*=[[:space:]]*true" <<<"$hp84_code"; then
  guard_fail "HubPolicy asks ScreenTime as if a browser were listening with the screen off. It cannot, so an Allow-listening window must block it outright."
fi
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
kr_model=core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt
kr_merge=core/src/main/kotlin/io/yosemitekids/app/data/ConfigMerge.kt
kr_stamp=core/src/main/kotlin/io/yosemitekids/app/data/ConfigStamp.kt
grep -q "^object KidRefs" "$kr_model" || guard_fail "guard 85 cannot find object KidRefs in $kr_model; it is blind."
kr_decl=$(grep -rl --include=*.kt "const val PROFILE_NONE" app/src/main core/src/main crawl/src/main hub/src/main || true)
[ "$kr_decl" = "$kr_model" ] || guard_fail "the PROFILE_NONE sentinel must be declared exactly once, in KidRefs ($kr_model). Declared in: ${kr_decl:-nowhere}"
#     On code lines, because a comment naming the call is not the call.
kr_scrub=$(sed -n '/fun scrubReferences(/,/^    }/p' "$kr_merge" | grep -vE "^[[:space:]]*(//|\*|/\*)" || true)
[ -n "$kr_scrub" ] || guard_fail "guard 85 cannot find fun scrubReferences( in $kr_merge; it is blind."
grep -qF "KidRefs.scrub(" <<<"$kr_scrub" || guard_fail "ConfigMerge.scrubReferences resolves a kid list without KidRefs.scrub, so the merge and the stamper can disagree about a deleted kid again."
kr_stamp_code=$(grep -vE "^[[:space:]]*(//|\*|/\*)" "$kr_stamp" || true)
grep -qF "withKidRefsTo(" <<<"$kr_stamp_code" || guard_fail "ConfigStamp.stamped resolves a kid list without KidRefs (no withKidRefsTo call), so a save on one face can widen a deleted kid's channel to everyone."
kr_hand=$(grep -rnE --include=*.kt "profileIds[^=]*[.]intersect[(]|[.]intersect[(]valid" app/src/main core/src/main hub/src/main | grep -v "/data/Whitelist.kt:" || true)
[ -z "$kr_hand" ] ||
  guard_fail "a main source resolves a kid list without KidRefs:
$kr_hand
An intersect with the kids who are left turns a list that lost its last kid into
an empty one, and empty means everyone. Use KidRefs.scrub (what a document stores)
or KidRefs.live (what a chip row draws)."

# 86. A channel enters the list through one door, and the door asks who it is for.
#     Six places appended to the family's list - the phone's YouTube search
#     and pasted link, Suggested channels, Discover with AI and an imported
#     file, and the console's paste box - and four of them asked nobody, so a
#     bulk add of fifty channels landed on every kid, kids added later
#     included. SourceDoor in core is now the one append and the one rule for
#     what the parent's answer becomes; the phone's rememberSourceAdder and
#     the hub's addChannels are its two callers, and the console sends the
#     answer. Read on code lines, because a comment naming the call is not
#     the call.
#     (a) No code line in app/src/main or hub/src/main/kotlin appends to the
#         list by hand.
door_hits=$(grep -rnE '(^|[^A-Za-z0-9_])(entries|sources) *([+]=|[+] *[A-Za-z(])' --include=*.kt app/src/main hub/src/main/kotlin 2>/dev/null | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])' || true)
[ -z "$door_hits" ] ||
  guard_fail "a source is appended to the list outside SourceDoor.withAdded, so it lands for every kid without anyone being asked. Go through rememberSourceAdder on the phone or HubWeb.addChannels on the hub. Found:
$door_hits"
#     (b) Both doors add through SourceDoor.withAdded.
adder_body=$(awk '/fun rememberSourceAdder[(]/,/^}/' app/src/main/java/io/yosemitekids/app/ui/SettingsChannels.kt | grep -vE '^[[:space:]]*(//|[*]|/[*])' || true)
[ -n "$adder_body" ] || guard_fail "rememberSourceAdder is gone from SettingsChannels.kt; guard 86 is blind."
grep -qF "SourceDoor.withAdded(" <<<"$adder_body" ||
  guard_fail "rememberSourceAdder no longer adds through SourceDoor.withAdded: the phone's door has its own idea of what a new channel's audience is."
hub_add=$(awk '/fun addChannels[(]/,/^    }/' hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt | grep -vE '^[[:space:]]*(//|[*]|/[*])' || true)
[ -n "$hub_add" ] || guard_fail "HubWeb.addChannels is gone; guard 86 is blind."
grep -qF "SourceDoor.withAdded(" <<<"$hub_add" ||
  guard_fail "HubWeb.addChannels no longer adds through SourceDoor.withAdded: the console's paste lands channels outside SourceDoor."
#     (c) The console's add call sends the answer.
grep -qF 'api("/api/channels", { add: v, kids: addFor })' hub/src/main/resources/web/index.html ||
  guard_fail "the console's Add channels card no longer sends who the channels are for (kids: addFor), so a paste lands for every kid."

# 87. A ruling on one video is decided in one place, on every face.
#     The phone wrote allowedFor + (id to kids) by hand, so an allow for one
#     kid sat behind a family block that isBlockedFor reads first and never
#     took effect, and a second ruling silently replaced the first. The
#     console toggled its own copy of the maps with the same dead allow and
#     patched them back whole, which lifts a co-parent's block from a page a
#     moment behind. VideoRulings in core is now the one rule: the phone's
#     review queue calls it, and the console posts its answer to /api/rule,
#     where HubWeb runs it under the store lock. Read on code lines, because
#     a comment naming the call is not the call.
#     (a) No code line in app/src/main or hub/src/main/kotlin rewrites a
#         per-kid ruling map from itself.
rule_hits=$(grep -rnE '(^|[^A-Za-z0-9_])(allowedFor|blockedFor) *= *(allowedFor|blockedFor) *[-+]' --include=*.kt app/src/main hub/src/main/kotlin 2>/dev/null | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])' || true)
[ -z "$rule_hits" ] ||
  guard_fail "a per-kid ruling is rewritten by hand outside VideoRulings, which is how an allow for one kid stayed behind a family block and a second ruling silently replaced the first. Found:
$rule_hits"
#     (b) Both faces rule through VideoRulings.
vr_settings=$(grep -vE '^[[:space:]]*(//|[*]|/[*])' app/src/main/java/io/yosemitekids/app/ui/Settings.kt || true)
grep -qF "VideoRulings.allow(" <<<"$vr_settings" && grep -qF "VideoRulings.block(" <<<"$vr_settings" ||
  guard_fail "the phone's review queue no longer rules through VideoRulings.allow and VideoRulings.block."
vr_hub=$(grep -vE '^[[:space:]]*(//|[*]|/[*])' hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt || true)
grep -qF "VideoRulings." <<<"$vr_hub" ||
  guard_fail "HubWeb no longer rules through VideoRulings: /api/rule and the review items would decide a ruling of their own."
#     (c) The console decides no ruling: it names no ruling map in code, and
#         it posts its answer to /api/rule.
console_rule=$(grep -nE 'allowedFor|blockedFor' hub/src/main/resources/web/index.html | grep -vE '^[0-9]+:[[:space:]]*(//|[*]|/[*])' || true)
[ -z "$console_rule" ] ||
  guard_fail "the console names allowedFor/blockedFor in code again, so it is deciding a ruling the hub's /api/rule decides. Draw allowFor/blockFor from /api/state instead. Found:
$console_rule"
grep -qF 'api("/api/rule", body)' hub/src/main/resources/web/index.html ||
  guard_fail "the console no longer rules through /api/rule."
# 88. Three identities are three types, and every seam where two of them meet keeps them apart.
#     A device's pairing token, a hub enrolment token and the hub's self token
#     are all 32 characters. For a season the hub filed "this device is for
#     Emma" under the enrolment token it had minted - a key no device reads -
#     and nothing failed: a map lookup that misses looks exactly like a device
#     nobody assigned. Since ROADMAP 10.3 they are PairingToken, EnrolmentToken
#     and HubSelfToken (:core Identities.kt) and the seams take them by type,
#     so that mix-up is a compile error. A compile error lasts only while the
#     types do, so this holds: (a) the three value classes; (b) the seam
#     declarations - Whitelist's two device maps and limitsFor, HubTokens'
#     device row and noteSeen, PairingStore.deviceToken; (c) the hub reads
#     X-Token and X-Device-Id once each, through the parser; (d) no main source
#     wraps one identity in another to quiet the compiler. The bytes on the
#     wire are IdentityWireTest's job, not this guard's.
#     (d) reads a bare `token` as well as `x.token`: the hub's enrolment
#     token is most often a local named token (authorised(), noteSeen), and
#     only the dotted form was caught. And a HubSelfToken's `me.value` is not
#     an enrolment.
#     noteSeen's seam is a prefix with no closing paren on purpose: a later
#     parameter may be appended to that line and the seam is still typed.
# Here-strings, never printf | grep -q: under pipefail an early-exiting grep
# kills the writer and reads as a miss.
ids_file=core/src/main/kotlin/io/yosemitekids/app/data/Identities.kt
ids_miss=""
if [ -f "$ids_file" ]; then
  for t in PairingToken EnrolmentToken HubSelfToken; do
    grep -qE "^value class $t\(val value: String\)" "$ids_file" ||
      ids_miss="$ids_miss
  $ids_file: no 'value class $t(val value: String)'"
  done
  [ "$(grep -c '^@JvmInline' "$ids_file" || true)" -ge 3 ] ||
    ids_miss="$ids_miss
  $ids_file: each identity must be @JvmInline"
else
  ids_miss="$ids_miss
  $ids_file is gone"
fi
while IFS='|' read -r f decl; do
  [ -n "$f" ] || continue
  code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' "$f" 2>/dev/null || true)
  grep -qF "$decl" <<<"$code" ||
    ids_miss="$ids_miss
  $f: no '$decl' - a seam between two identities is a String again"
done <<'SEAMS'
core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt|val deviceProfiles: Map<PairingToken, String>
core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt|val devicePaused: Map<PairingToken, Long>
core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt|fun limitsFor(profileId: String?, deviceId: PairingToken?
hub/src/main/kotlin/io/yosemitekids/hub/HubTokens.kt|val token: EnrolmentToken,
hub/src/main/kotlin/io/yosemitekids/hub/HubTokens.kt|val deviceId: PairingToken? = null,
hub/src/main/kotlin/io/yosemitekids/hub/HubTokens.kt|fun noteSeen(token: EnrolmentToken, host: String?, port: Int, deviceId: PairingToken?, now: Long
app/src/main/java/io/yosemitekids/app/data/PairingStore.kt|fun deviceToken(): PairingToken
SEAMS
for hdr in "X-Token|EnrolmentToken.parse(" "X-Device-Id|PairingToken.parse("; do
  h=${hdr%%|*}; via=${hdr#*|}
  reads=$(grep -rnF --include=*.kt "getFirst(\"$h\")" hub/src/main/kotlin | grep -vE '^[^:]*:[0-9]+:[[:space:]]*(//|\*|/\*)' || true)
  n=$(grep -c . <<<"$reads" || true)
  if [ "$n" -ne 1 ] || ! grep -qF "$via" <<<"$reads"; then
    ids_miss="$ids_miss
  $h must be read once, through $via - found $n read(s):
$reads"
  fi
done
wrapped=$(grep -rnE --include=*.kt '(PairingToken|HubSelfToken)(\.parse)?\([^()]*\btoken(\.value)?\)|EnrolmentToken(\.parse)?\([^()]*(deviceId|deviceToken|selfToken|\bme\.value)' app/src/main core/src/main hub/src/main/kotlin | grep -vE '^[^:]*:[0-9]+:[[:space:]]*(//|\*|/\*)' || true)
[ -z "$wrapped" ] || ids_miss="$ids_miss
  one identity is wrapped in another:
$wrapped"
[ -z "$ids_miss" ] ||
  guard_fail "identities are mixed at a seam:$ids_miss
A pairing token names a screen (deviceProfiles, devicePaused, X-Device-Id); an
enrolment token is a hub credential (X-Token at the hub); the self token names
the hub in masterDeviceToken. Keep the seam typed: when the compiler refuses,
the code is about to file something under a key nothing reads."

# 89. The one door that grants admin with no credential is decided in one tested place.
#     POST /pair-request on a device no phone manages yet makes the first
#     well-formed requester its admin while the device's QR is on screen. It
#     is the only path in the product that grants a credential to a caller
#     holding none, and for a season it was eight lines inside
#     LanServer.handle - which needs a ConfigStore, and so Android - with no
#     test at all. LanServer.pairVerdict is the decision, pure, and
#     PairBootstrapTest states it. Three ways back, each silent: the branch
#     deciding inline again, a second reader of the window (a second door),
#     and a third caller of approvePhone (a grant nobody decided). The window
#     is read on the same line as the verdict on purpose: that is how this
#     line-based check knows the one is the other's argument.
lansrv=app/src/main/java/io/yosemitekids/app/data/LanServer.kt
# The slice is the POST_PAIR_REQUEST arm of LanServer.serve: from its
# `Route.POST_PAIR_REQUEST ->` up to the next arm, or the close of the
# `when`, whichever comes first. It is printed only once that end is seen:
# without it awk ran to the end of the file, took in pairVerdict's own
# declaration and answered for (a) whatever the route did, while the
# PowerShell half failed as blind.
pr_branch=$(awk 'index($0, "Route.POST_PAIR_REQUEST ->") { f = 1; s = $0 "\n"; next } f && (/^            Route[.]/ || /^        }/) { e = 1; exit } f { s = s $0 "\n" } END { if (e) printf "%s", s }' "$lansrv")
[ -n "$pr_branch" ] || guard_fail "guard 89 cannot find the /pair-request arm (Route.POST_PAIR_REQUEST) in $lansrv; it is blind."
grep -qF "pairVerdict(" <<<"$pr_branch" ||
  guard_fail "the /pair-request branch no longer asks LanServer.pairVerdict. The first-admin bootstrap is the one grant made to a caller holding nothing: decide it in the pure function PairBootstrapTest pins, never inline in the route."
window_reads=$(grep -rnF --include=*.kt "PairingWindow.isOpen(" app/src/main | grep -vE "^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])" || true)
n_window=$(grep -cF "PairingWindow.isOpen(" <<<"$window_reads" || true)
n_window_arg=$(grep -F "pairVerdict(" <<<"$window_reads" | grep -cF "PairingWindow.isOpen(" || true)
[ "$n_window" -eq 1 ] && [ "$n_window_arg" -eq 1 ] ||
  guard_fail "PairingWindow.isOpen( is read $n_window time(s) in app/src/main and must be read exactly once, as pairVerdict's argument on the same line:
$window_reads
A second reader of the window is a second door to the admin slot."
approvers=$(grep -rnF --include=*.kt "approvePhone(" app/src/main | grep -vF "fun approvePhone(" | grep -vE "^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])" || true)
n_approvers=$(grep -cF "approvePhone(" <<<"$approvers" || true)
[ "$n_approvers" -eq 2 ] ||
  guard_fail "approvePhone( is called $n_approvers time(s) in app/src/main; want 2 - pairVerdict's BOOTSTRAP arm and POST /pair-approve, where an admin approves:
$approvers
Any other approval is a grant nobody decided."
boot_test=app/src/test/java/io/yosemitekids/app/PairBootstrapTest.kt
[ -f "$boot_test" ] && grep -qF "pairVerdict(" "$boot_test" ||
  guard_fail "$boot_test is missing or no longer calls pairVerdict(. The one grant made to a caller holding nothing is stated by a test, not only by the route."

# 90. Every credential has an unmaking half, and every half has a caller.
#     Minting was exercised every time anyone developed; unmaking is what a
#     family needs when a phone is lost, and it was built as halves with no
#     other half. The phone's Disconnect posted /admin-leave, which the hub
#     answers 404, so the PARENT enrolment kept being served the API key;
#     clearHub had no caller, so removing a hub left every TV pointed at it;
#     a revoked phone read as asleep; and the console's Approve minted a
#     token no device ever collected. Each compiled and passed every test it
#     had. Five clauses: (a) the hub forgets the one who asks and nobody
#     else; (b) the phone says the right word to each kind of peer; (c) both
#     callers of clearHub; (d) a refusal is read on both paths that ask;
#     (e) no console control mints a credential nobody collects.
hubsrv=hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt
lansrv=app/src/main/java/io/yosemitekids/app/data/LanServer.kt
lancli=app/src/main/java/io/yosemitekids/app/data/LanClient.kt
code_only() { grep -vE "^[[:space:]]*(//|[*]|/[*])" "$1" || true; }
#    (a) Registered in guard 29's one-line shape, so the handler can be found.
unenrol_reg=$(grep -F "createContext(${q}/unenrol${q})" "$hubsrv" || true)
[ -n "$unenrol_reg" ] ||
  guard_fail "the hub no longer registers /unenrol. Without it a phone's Disconnect revokes nothing, and its PARENT enrolment keeps being served the API key."
unenrol_fn=$(sed -nE "s/.*guarded\(ex\) \{ ([a-zA-Z]+)\(ex\).*/\1/p" <<<"$unenrol_reg")
unenrol_body=$(awk -v f="    private fun ${unenrol_fn:-none}(ex: HttpExchange)" 'index($0, f) == 1 { inside = 1 } inside { print; if (inside && /^    }$/) exit }' "$hubsrv")
[ -n "$unenrol_body" ] || guard_fail "guard 90 cannot find the /unenrol handler in $hubsrv; it is blind."
grep -qF "authorised(ex)" <<<"$unenrol_body" &&
  grep -qF "tokens.revokeSelf(enrolmentOf(ex))" <<<"$unenrol_body" ||
  guard_fail "/unenrol must call authorised(ex) and revoke exactly the token it authenticated, on one line: tokens.revokeSelf(enrolmentOf(ex)). A token from anywhere else lets one device end another's access."
self_callers=$(grep -rnF --include=*.kt "revokeSelf(" hub/src/main/kotlin | grep -vF "fun revokeSelf(" | grep -vE "^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])" || true)
n_self=$(grep -cF "revokeSelf(" <<<"$self_callers" || true)
[ "$n_self" -eq 1 ] ||
  guard_fail "revokeSelf( is called $n_self time(s) under hub/src/main/kotlin (want 1, in the /unenrol handler):
$self_callers
Removing somebody else is the console's Remove, behind a session."
#    (b) /unenrol to a hub, /admin-leave to a television.
leave_body=$(awk 'index($0, "    suspend fun leave(") == 1 { f = 1 } f { print; if (/^    }$/) exit }' "$lancli")
[ -n "$leave_body" ] || guard_fail "guard 90 cannot find LanClient.leave in $lancli; it is blind."
for w in "${q}/unenrol${q}" "${q}/admin-leave${q}" "isHub"; do
  grep -qF "$w" <<<"$leave_body" ||
    guard_fail "LanClient.leave no longer names $w. It sends /unenrol to a hub and /admin-leave to a device; a hub answers /admin-leave with a 404 and revokes nothing."
done
# Counted across both halves of what was one file: the route is in
# LanServer.kt and the one sender in LanClient.kt.
n_admin_leave=$( { code_only "$lansrv"; code_only "$lancli"; } | grep -cF "${q}/admin-leave${q}" || true)
[ "$n_admin_leave" -eq 2 ] ||
  guard_fail "${q}/admin-leave${q} appears on $n_admin_leave code lines of $lansrv and $lancli (want 2: the device's route and LanClient.leave). Anything else sending it is a Disconnect that might be pointed at a hub."
#    (c) The disconnect tells the devices, and the sweep tells the ones that were off.
for f in app/src/main/java/io/yosemitekids/app/data/HubEnrolment.kt app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt; do
  grep -qF "LanClient.clearHub(" <<<"$(code_only "$f")" ||
    guard_fail "$f no longer calls LanClient.clearHub(. HubEnrolment.leave tells every device this phone manages to leave the hub, and ConfigSync tells the ones that were off; without either, removing a hub leaves TVs pointed at it."
done
#    (d) A refusal is not silence.
for f in app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt app/src/main/java/io/yosemitekids/app/ui/SettingsDevices.kt; do
  grep -qF "StatusAnswer.Refused" <<<"$(code_only "$f")" ||
    guard_fail "$f no longer reads StatusAnswer.Refused. A device that answers and refuses this phone is not asleep: the row says so, and the sweep stops scanning the /24 for it."
done
#    (e) A code is approved by the phone that is joining, never from the console.
if grep -qF "has(${q}approve${q})" "$hubsrv"; then
  guard_fail "/api/devices accepts {approve} again. A code is approved where the admin secret is typed, by the phone that is joining; a token minted from the console is handed to no device."
fi
if grep -qE "[{,] *approve *:" hub/src/main/resources/web/index.html; then
  guard_fail "the console posts an approval again. A code is approved by the joining phone; the console's pending list is read-only."
fi

# 91. The hub's catalogue is screened from one queue, by a screener a parent turned on, and the console says how much is still hidden.
#     With screening on, the browser draws from the index and fails closed on
#     a missing verdict, and the hub mints none: a catalogue nobody screens is
#     an empty page, and a queue that loops spends the parent's money every
#     quarter hour. A parent's phone that opted in leases rows from GET
#     /index-unscreened and posts the verdicts back through /verdicts.
#     (a) One queue, on the one row rule: CatalogueQueue.waiting builds its
#     filters with KidFilter.of and asks KidFilter.awaits, and nothing on the
#     hub decides "still needs screening" for itself, or the console's count
#     and the screeners disagree. (b) Only a parent's enrolment is handed
#     rows: the route is registered, its handler calls authorised(ex), and it
#     refuses any other kind - guards 22 and 29 walk only routes a device also
#     answers, so this hub-only route is nobody else's. (c) A phone spends
#     only where a parent turned it on, at most once per
#     CatalogueQueue.MIN_GAP_MS: CatalogueSweep.before decides both,
#     CatalogueSweep.run asks it first, and nothing else in :app asks the hub
#     for its rows. (d) The count reaches the console.
cq_src=crawl/src/main/kotlin/io/yosemitekids/app/data/CatalogueQueue.kt
hubsrv91=hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt
[ -f "$cq_src" ] || guard_fail "$cq_src is gone; guard 91 is blind. The hub's catalogue queue lives there."
#    (a)
cq_body=$(awk 'index($0, "    fun waiting(") == 1 { f = 1 } f { print } f && /^    }/ { exit }' "$cq_src" | grep -vE "^[[:space:]]*(//|[*])" || true)
[ -n "$cq_body" ] || guard_fail "guard 91 cannot find CatalogueQueue.waiting( in $cq_src; it is blind."
grep -qF "KidFilter.of(" <<<"$cq_body" ||
  guard_fail "CatalogueQueue.waiting no longer builds its filters with KidFilter.of(. A second spelling of who may see a row lets the queue and the browser disagree, and the parent pays to screen videos no child is shown."
grep -qF ".awaits(" <<<"$cq_body" ||
  guard_fail "CatalogueQueue.waiting no longer asks KidFilter.awaits(. What still needs a verdict is decided where what may be shown is decided."
cq_twice=$(grep -rlF "Screening.needsScreening(" hub/src/main/kotlin | tr "\n" " " || true)
[ -z "$cq_twice" ] ||
  guard_fail "the hub decides what still needs screening outside CatalogueQueue (in $cq_twice). One queue, or the console's count and the screeners disagree."
#    (b)
grep -qF "createContext(${q}/index-unscreened${q}) { ex -> guarded(ex) { indexUnscreened(ex) } }" "$hubsrv91" ||
  guard_fail "the hub no longer registers /index-unscreened to indexUnscreened(ex). Without it a parent's phone that opted in has nothing to screen, and the browser's catalogue stays hidden."
iu_body=$(awk 'index($0, "    private fun indexUnscreened(ex: HttpExchange)") == 1 { f = 1 } f { print } f && /^    }/ { exit }' "$hubsrv91" | grep -vE "^[[:space:]]*(//|[*])" || true)
[ -n "$iu_body" ] || guard_fail "guard 91 cannot find indexUnscreened(ex: HttpExchange) in $hubsrv91; it is blind."
grep -qF "authorised(ex)" <<<"$iu_body" ||
  guard_fail "the hub answers /index-unscreened without calling authorised(ex). Guard 29 covers only routes a device also answers; this one is the hub's own."
grep -qF "!= HubTokens.Kind.PARENT) return respond(ex, 403" <<<"$iu_body" ||
  guard_fail "/index-unscreened no longer refuses a caller that is not a parent's phone. Only a parent's phone is handed the key to screen with; a television that leased rows would sit on them unscreened."
#    (c)
sweep_src=app/src/main/java/io/yosemitekids/app/data/CatalogueSweep.kt
[ -f "$sweep_src" ] || guard_fail "$sweep_src is gone; guard 91 is blind. A phone's share of the catalogue lives there."
cq_asks=$(grep -rlF "LanClient.indexUnscreened(" app/src/main/java | grep -v "/CatalogueSweep[.]kt$" | tr "\n" " " || true)
[ -z "$cq_asks" ] ||
  guard_fail "something other than CatalogueSweep asks the hub for its unscreened rows (in $cq_asks). One door, so the opt-in and the gap cannot be walked around."
cq_gate=$(awk 'index($0, "        internal fun before(") == 1 { f = 1 } f { print } f && /^        }/ { exit }' "$sweep_src" | grep -vE "^[[:space:]]*(//|[*])" || true)
[ -n "$cq_gate" ] || guard_fail "guard 91 cannot find CatalogueSweep.before( in $sweep_src; it is blind."
grep -qF "!optedIn -> Outcome.OFF" <<<"$cq_gate" ||
  guard_fail "CatalogueSweep no longer refuses to run without the parent's opt-in. Screening the hub's catalogue spends the parent's API balance, so it runs only on a phone where a parent turned it on."
grep -qF "CatalogueQueue.MIN_GAP_MS" <<<"$cq_gate" ||
  guard_fail "CatalogueSweep no longer waits CatalogueQueue.MIN_GAP_MS between batches. One call a quarter hour is the ceiling the AI page promises."
cq_run=$(awk 'index($0, "        suspend fun run(") == 1 { f = 1 } f { print } f && /^        }/ { exit }' "$sweep_src" | grep -vE "^[[:space:]]*(//|[*])" || true)
grep -qF "before(sweep.optedIn" <<<"$cq_run" ||
  guard_fail "CatalogueSweep.run no longer asks before(sweep.optedIn, ...) first; the opt-in and the gap are decided there."
#    (d)
grep -qF ".put(${q}catalogue${q}" hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt ||
  guard_fail "GET /api/state no longer carries the catalogue block. The console is where a household learns how many of the hub's videos are hidden for want of a verdict."
grep -qF "state.catalogue" hub/src/main/resources/web/index.html ||
  guard_fail "index.html no longer reads state.catalogue, so the hidden count reaches nobody."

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
hub_wf=.github/workflows/hub-image.yml
build_wf=.github/workflows/build.yml
if [ ! -f "$hub_wf" ] || [ ! -f "$build_wf" ]; then
  guard_fail "guard 92 is blind: $hub_wf or $build_wf is missing."
else
  hub_wf_text=$(tr -d '\r' < "$hub_wf")
  build_wf_text=$(tr -d '\r' < "$build_wf")
  build_name=$(sed -nE 's/^name: *"?([^"]*[^" ])"? *$/\1/p' <<<"$build_wf_text" | head -1 || true)
  [ -n "$build_name" ] ||
    guard_fail "guard 92 cannot read build.yml's name: line, so it cannot check what hub-image.yml waits for."
  grep -qE '^  push:' <<<"$build_wf_text" ||
    guard_fail "build.yml no longer runs on a push, so hub-image.yml, which waits for it, would never publish."
  grep -qE '^  workflow_run:' <<<"$hub_wf_text" ||
    guard_fail "hub-image.yml is not triggered by workflow_run: nothing makes the image wait for the gate."
  grep -qE "^    workflows: \[ *\"?${build_name}\"? *\]" <<<"$hub_wf_text" ||
    guard_fail "hub-image.yml waits on a workflow that is not called '$build_name' (build.yml's name), so it would never run."
  grep -qE '^    types: \[ *completed *\]' <<<"$hub_wf_text" ||
    guard_fail "hub-image.yml's workflow_run is not limited to types: [completed]."
  grep -qE '^    branches: \[ *main *\]' <<<"$hub_wf_text" ||
    guard_fail "hub-image.yml's workflow_run is not limited to branches: [main]."
  grep -qE '^  workflow_dispatch:' <<<"$hub_wf_text" ||
    guard_fail "hub-image.yml lost workflow_dispatch, the way to force a rebuild without an empty commit."
  own=$(grep -oE '^  (push|pull_request|pull_request_target|schedule|release):' <<<"$hub_wf_text" | tr -d ' :' | tr '\n' ' ' || true)
  [ -z "$own" ] ||
    guard_fail "hub-image.yml publishes on its own trigger again ($own). An image built beside the gate can publish from a commit whose guards or tests failed; trigger it from Build's workflow_run only."
  for clause in "github.event.workflow_run.conclusion == 'success'" \
                "github.event.workflow_run.event == 'push'" \
                "github.event.workflow_run.head_repository.full_name == github.repository"; do
    grep -qF "$clause" <<<"$hub_wf_text" ||
      guard_fail "hub-image.yml's job no longer requires $clause, so :latest could publish from a red gate or from someone else's code."
  done
  if ! grep -qF 'github.event.workflow_run.head_sha' <<<"$hub_wf_text" ||
     ! grep -qE '^ +ref: \$\{\{ *env\.SHA *\}\}' <<<"$hub_wf_text"; then
    guard_fail "hub-image.yml does not check out workflow_run.head_sha. On a workflow_run github.sha is main's tip when the job starts, a commit the gate may never have tested."
  fi
  if grep -qE '^ +\$\{\{ *steps\.name\.outputs\.image *\}\}:latest *$' <<<"$hub_wf_text"; then
    guard_fail "hub-image.yml tags :latest unconditionally. It may move only to main's tip, and only when Build passed there (steps.plan.outputs.latest)."
  fi
  hashed=" $(tr '\n' ' ' <<<"$hub_wf_text" | sed -nE 's/.*git ls-tree -r "\$SHA" -- (.*)\| *sha256sum.*/\1/p' | tr -d '\\') "
  if [ -z "$(tr -d ' ' <<<"$hashed")" ]; then
    guard_fail "guard 92 cannot find the git ls-tree list in hub-image.yml's Decide step."
  else
    for allowed in $(tr -d '\r' < .dockerignore | sed -nE 's/^!([^ ]+).*/\1/p'); do
      top=${allowed%%/*}
      case "$hashed" in
        *" $top "*) ;;
        *) guard_fail "hub-image.yml's Decide step does not hash '$top', which .dockerignore lets into the image: a change there would never rebuild it." ;;
      esac
    done
  fi
fi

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
hub_df=hub/Dockerfile
hub_wf=.github/workflows/hub-image.yml
hub_df_text=$(tr -d '\r' < "$hub_df")
froms=$(grep -E '^FROM ' <<<"$hub_df_text" || true)
if [ -z "$froms" ]; then
  guard_fail "guard 93 finds no FROM line in $hub_df."
else
  grep -qE -- '--platform=\$\{?BUILDPLATFORM' <<<"$(head -1 <<<"$froms")" ||
    guard_fail "hub/Dockerfile's first stage (the one that runs Gradle) is not pinned to --platform=\$BUILDPLATFORM, so a multi-platform build compiles the jar again under emulation for every platform."
  if grep -q -- '--platform' < <(tail -n +2 <<<"$froms"); then
    guard_fail "hub/Dockerfile pins a later stage's --platform. The runtime stage must follow the target platform, or every image in the manifest is the builder's architecture."
  fi
fi
platforms=$(tr -d '\r' < "$hub_wf" | grep -E '^ +platforms: .*linux/' | head -1 || true)
for p in linux/amd64 linux/arm64; do
  grep -qF "$p" <<<"$platforms" ||
    guard_fail "hub-image.yml's platforms do not include $p. An x86 NAS (amd64) and a Pi or ARM NAS (arm64) are both what docs/HUB.md tells a family to run this on."
done
if grep -qF 'linux/arm' <<<"$platforms" && ! grep -qF 'docker/setup-qemu-action' "$hub_wf"; then
  guard_fail "hub-image.yml builds an ARM image without docker/setup-qemu-action: the runtime stage's RUN lines cannot execute on the amd64 runner."
fi
grep -qE '^RUN .*command -v setpriv' <<<"$hub_df_text" ||
  guard_fail "hub/Dockerfile no longer asserts setpriv at build time; the entrypoint drops root with it."
if grep -qF 'CMD ["/bin/bash"' <<<"$hub_df_text" && ! grep -qE '^RUN .*test -x /bin/bash' <<<"$hub_df_text"; then
  guard_fail "hub/Dockerfile's HEALTHCHECK runs /bin/bash and nothing asserts it at build time. A base image without it marks a working hub unhealthy for ever."
fi
if grep -qF 'a Pi' docs/HUB.md app/src/main/java/io/yosemitekids/app/ui/SettingsHub.kt &&
   ! grep -qF 'linux/arm64' <<<"$platforms"; then
  guard_fail "docs/HUB.md or the phone's hub card invites a Pi, and hub-image.yml does not build linux/arm64 for it."
fi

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
hz_manifest_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' core/src/main/kotlin/io/yosemitekids/app/data/SettingsSurface.kt || true)
hz_web_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt || true)
hz_page_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' hub/src/main/resources/web/index.html || true)
hz_phone=$(grep -rhF 'ctl("home-zone")' app/src/main/java/io/yosemitekids/app/ui | grep -vE '^[[:space:]]*//' || true)
[ -n "$hz_manifest_code" ] && [ -n "$hz_web_code" ] && [ -n "$hz_page_code" ] ||
  guard_fail "guard 94 could not read SettingsSurface.kt, HubWeb.kt or index.html; it is blind."
case "$hz_manifest_code" in *'writes = "homeZone"'*) ;; *) guard_fail "SettingsSurface declares no control that writes homeZone. The family's clock decides every bedtime and every daily limit on all three kid faces; a field no face offers is the dead end a console-only family walks into." ;; esac
case "$hz_manifest_code" in *'"homeZone" to '*) guard_fail "SettingsSurface exempts homeZone in NOT_A_CONTROL again. It has an editor on both parent faces (the home-zone control); the exemption is the excuse that kept it unreachable." ;; esac
[ -n "$hz_phone" ] ||
  guard_fail "no phone screen asks for the home-zone control (ctl(\"home-zone\")). It is CUSTOM, so guard 26(c) does not ask; the phone must still show the zone it named and let a parent change it."
case "$hz_web_code" in *'"homeZone"'*) ;; *) guard_fail "HubWeb no longer patches homeZone, so the console cannot name the family's clock and a console-only family has no way out of a refused browser." ;; esac
case "$hz_web_code" in *'FamilyDay.zoneOrNull('*) ;; *) guard_fail "HubWeb stores homeZone and refuses no zone it cannot read (FamilyDay.zoneOrNull). Every reader resolves it that way; a name that resolves to nothing is a family with no clock on this box." ;; esac
for k in needsHomeZone homeZoneNeeded; do
  case "$hz_web_code" in *"\"$k\""*) ;; *) guard_fail "HubWeb no longer sends $k, so the console cannot say a kid needs a home zone - todayJson used to skip them and draw no bar at all." ;; esac
  case "$hz_page_code" in *"$k"*) ;; *) guard_fail "the console never reads $k. The hub refuses every browser play for a kid with a bedtime or a daily limit until a zone is named; the page has to say so where the parent is looking." ;; esac
done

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
cs95=app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt
ls95=app/src/main/java/io/yosemitekids/app/ui/LanServers.kt
rec95=$(sed -n '/    suspend fun reconcile(/,/^    }[[:space:]]*$/p' "$cs95" | grep -v '^[[:space:]]*//' || true)
[ -n "$rec95" ] ||
  guard_fail "guard 95 could not find ConfigSync.reconcile. A rename makes this guard pass vacuously - rename it here and in check.ps1."
case "$rec95" in *"gate.claim("*) ;; *) guard_fail "ConfigSync.reconcile no longer claims the sweep through SweepGate (gate.claim). A nudge that finds a sweep running must leave word for it, or it is dropped until the next tick." ;; esac
case "$rec95" in *"gate.again()"*) ;; *) guard_fail "ConfigSync.reconcile no longer goes round for a nudge left owed (gate.again). The word is left and nobody reads it - the old drop, with extra steps." ;; esac
case "$rec95" in *"compareAndSet("*) guard_fail "ConfigSync.reconcile claims the sweep with a compareAndSet of its own again. SweepGate is the one claim; a second one is how a nudge mid-sweep was dropped." ;; esac
nudge95=$(grep -v '^[[:space:]]*//' "$ls95" | grep -F "nudged = true" || true)
[ -n "$nudge95" ] ||
  guard_fail "the nudge path no longer says it is a nudge (nudged = true in LanServers' onSyncRequested). Without it a nudge that lands mid-sweep is dropped, exactly as before."

# 96. A resting page is one state, from :core, drawn by every face.
#     A break left the home fully lit, ▶ and all, under a banner in the app's
#     "go" colour, and the banner (and the player's card) found its glyph by
#     matching emoji in the sentence. KidState in :core is the one answer -
#     watching, or resting and why - built by KidState.of from the same
#     refusal code on the device and on the hub, and each face draws it: the
#     neutral banner with an icon from the set, the dimmed videos, the hidden
#     ▶. The icon set ships to the browser as --yk-icon-* masks, so the shape
#     beside a break is one shape on three faces.
ks96=core/src/main/kotlin/io/yosemitekids/app/ui/KidState.kt
[ -f "$ks96" ] || guard_fail "$ks96 is gone; guard 96 is blind."
grep -qF "fun of(" "$ks96" || guard_fail "KidState.of is gone from $ks96; guard 96 is blind."
for f in app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt hub/src/main/kotlin/io/yosemitekids/hub/HubKidHome.kt; do
  grep -qF "KidState.of(" < <(grep -vE "^[[:space:]]*(//|\*|/\*)" "$f") ||
    guard_fail "$f no longer computes the page's state through KidState.of. A face that works out 'resting' for itself rests on a different rule from the other face."
done
sniff96=$(grep -rnE 'listOf\("(🌙|⏰|🌟|🎉|💛)"' --include=*.kt app/src/main || true)
[ -z "$sniff96" ] || guard_fail "a face picks a glyph out of a child's sentence:
$sniff96
Draw KidState.icon (a name in IconSet) beside the sentence, whole."
grep -qE "fun RestBanner\(state: KidState" app/src/main/java/io/yosemitekids/app/ui/Tiles.kt ||
  guard_fail "RestBanner no longer takes a KidState; the banner would be back to reading a sentence."
grep -qF 'classList.toggle("rest"' hub/src/main/resources/web/kid.html ||
  guard_fail "the kid page no longer rests its home from the hub's block; a tablet on a break would stay fully lit."
grep -qF "IconSet.cssUrl(" core/src/main/kotlin/io/yosemitekids/app/ui/KidTokensCss.kt ||
  guard_fail "kid-tokens.css no longer carries the icon set (IconSet.cssUrl in KidTokensCss.kt); the browser's banner would draw an empty square where the other faces draw the icon."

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
pl97=app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt
ui97=app/src/main/java/io/yosemitekids/app/ui
[ -f "$pl97" ] || guard_fail "$pl97 is gone; guard 97 is blind."
end97=$(awk '/private fun showEndCard\(\)/{on=1} on{print} on && /^    }/{exit}' "$pl97")
[ -n "$end97" ] || guard_fail "showEndCard is gone from $pl97; guard 97 is blind."
ask97=$(grep -nF "PlayerPip.atVideoEnd(inPip.value" <<<"$end97" | head -1 | cut -d: -f1 || true)
step97=$(grep -nE "appendToQueue\(|channelCandidates\(|stepQueue\(" <<<"$end97" | head -1 | cut -d: -f1 || true)
if [ -z "$ask97" ] || { [ -n "$step97" ] && [ "$ask97" -gt "$step97" ]; }; then
  guard_fail "showEndCard no longer asks PlayerPip.atVideoEnd(inPip.value) before it lines up the next video. A window in the corner would move on through the channel with nobody watching."
fi
grep -qF "PlayerPip.mayAutoplay(inPip.value)" <<<"$end97" ||
  guard_fail "showEndCard no longer asks PlayerPip.mayAutoplay(inPip.value) before the channel appends its next video. A window that opens during the read would be handed one more."
pip97=$(awk '/private fun pipParams\(\)/{on=1} on{print} on && /^    }/{exit}' "$pl97")
grep -qF "PlayerPip.actions(" <<<"$pip97" ||
  guard_fail "pipParams no longer builds its actions from PlayerPip.actions: the window loses its pause or its close."
grep -qF "PIP_EXTRA_CLOSE" "$pl97" || guard_fail "the picture-in-picture window's close action is gone from $pl97."
grep -qF "fun finishLivePip(" "$pl97" ||
  guard_fail "PlayerActivity.finishLivePip is gone; nothing ends a live window when settings, the picker or the profile hub opens."
grep -qF "PlayerActivity.finishLivePip()" "$ui97/Components.kt" ||
  guard_fail "YieldPip in Components.kt no longer calls PlayerActivity.finishLivePip(); every screen that yields would yield nothing."
for f in ProfilePicker ProfileHub MainActivity; do
  code97=$(grep -vE "^[[:space:]]*(//|\*|/\*)" "$ui97/$f.kt" || true)
  grep -qF "YieldPip()" <<<"$code97" ||
    guard_fail "$f.kt no longer calls YieldPip(): a corner window would ride over it and play on behind it."
done
for f in HomeScreens ChannelShelves HomeShelves YouScreen Tiles YosemiteScreen PlaylistShelves; do
  raw97=$(grep -nE "(AlertDialog|ModalBottomSheet)\(" "$ui97/$f.kt" | grep -vE "^[0-9]+:[[:space:]]*(//|\*)" || true)
  [ -z "$raw97" ] || guard_fail "$f.kt opens a dialog that is not a KidDialog:
$raw97
KidDialog carries the shape, the poster and the primary row; a bare AlertDialog has none of them."
done
grid97=$(grep -vE "^[[:space:]]*(//|\*)" "$ui97/VideoGrid.kt" | grep -cE "AlertDialog\(" || true)
[ "$grid97" = "1" ] || guard_fail "VideoGrid.kt has $grid97 AlertDialog calls; only KidDialog's own may remain."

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
ro98=app/src/main/java/io/yosemitekids/app/ui/Reorder.kt
[ -f "$ro98" ] || guard_fail "guard 98: $ro98 is gone, so nothing says how the parent editors reorder. Tell the guard where the handle lives now."
ro98_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' "$ro98" 2>/dev/null || true)
for label98 in "Move to top" "Move up" "Move down"; do
  case "$ro98_code" in *"$q$label98$q"*) ;; *) guard_fail "the phone's drag handle no longer offers $q$label98$q, so a parent who cannot drag - on TalkBack, a switch device, or with an unsteady hand - cannot make that move." ;; esac
done
for need98 in "CustomAccessibilityAction(" "DropdownMenu(" "onLongClick"; do
  case "$ro98_code" in *"$need98"*) ;; *) guard_fail "Reorder.kt no longer builds $need98: the handle's moves reach a screen reader as actions and a sighted parent as the menu a tap or a long press opens, and one of those paths is gone." ;; esac
done
for f98 in app/src/main/java/io/yosemitekids/app/ui/SettingsPins.kt app/src/main/java/io/yosemitekids/app/ui/SettingsHomeRows.kt; do
  f98_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' "$f98" 2>/dev/null || true)
  case "$f98_code" in *"ReorderableColumn("*) ;; *) guard_fail "$f98 no longer reorders through ReorderableColumn, so its rows have lost the drag or the moves that need none." ;; esac
done
pg98_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' "$hubhtml" || true)
for key98 in ArrowUp ArrowDown; do
  case "$pg98_code" in *"e.key === $q$key98$q"*) ;; *) guard_fail "the console's drag handle no longer moves a row on $key98, so a parent at a keyboard cannot reorder a pin or a home row." ;; esac
done
for label98 in "Move to top" "Move up" "Move down"; do
  case "$pg98_code" in *"$q$label98$q"*) ;; *) guard_fail "the console's drag handle no longer offers $q$label98$q in the menu a click opens, so a parent who cannot drag has lost that move." ;; esac
done
n98=$(printf '%s\n' "$pg98_code" | grep -cF "dragHandle(" || true)
[ "${n98:-0}" -ge 3 ] || guard_fail "cardPins and cardRows no longer both build their handles with dragHandle(, so one editor has lost its keyboard and menu moves."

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
sl99=core/src/main/kotlin/io/yosemitekids/app/data/SettingsLines.kt
[ -f "$sl99" ] || guard_fail "guard 99: $sl99 is gone, so nothing builds the sentences the phone and the console share. Tell the guard where they went before trusting it."
sl99_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' "$sl99" 2>/dev/null || true)
hw99_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' "$hubweb" || true)
ui99_code=$(cat app/src/main/java/io/yosemitekids/app/ui/*.kt | grep -vE '^[[:space:]]*(//|\*|/\*)' || true)
for fn99 in pauseState playback listing screening screeningTile; do
  case "$sl99_code" in *"fun $fn99("*) ;; *) guard_fail "SettingsLines no longer declares $fn99(. Both parent faces draw that sentence; if it moved, move guard 99 with it." ;; esac
  case "$hw99_code" in *"SettingsLines.$fn99("*) ;; *) guard_fail "HubWeb no longer ships SettingsLines.$fn99( in /api/state, so the console builds that sentence for itself again and the faces drift." ;; esac
  case "$ui99_code" in *"SettingsLines.$fn99("*) ;; *) guard_fail "the phone no longer draws SettingsLines.$fn99(, so it builds that sentence for itself again and the faces drift." ;; esac
done
own99=$(grep -nF "${q}Paused until" app/src/main/java/io/yosemitekids/app/ui/*.kt "$hubhtml" | grep -vE '^([A-Za-z]:)?[^:]+:[0-9]+:[[:space:]]*(//|\*|/\*)' || true)
[ -z "$own99" ] || guard_fail "a parent face spells a pause state of its own:
$own99
Ask SettingsLines.pauseState; the console reads it from state.lines.pause. The phone's card once said midnight for a pause with no end, because it spelled its own."
pg99_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' "$hubhtml" || true)
for read99 in state.lines state.words; do
  case "$pg99_code" in *"$read99"*) ;; *) guard_fail "the console no longer reads $read99, so it words the settings for itself again instead of drawing what the hub built from SettingsLines." ;; esac
done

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
hw100_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' "$hubweb" || true)
n100=$(printf '%s\n' "$hw100_code" | grep -cF "${q}pausedOpen${q}" || true)
[ "${n100:-0}" -ge 2 ] || guard_fail "HubWeb no longer names pausedOpen both on the way out and on the way in, so the console is handed Long.MAX_VALUE as a number again and sends it back as one that wraps negative."
srv100_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt || true)
o100=$(printf '%s\n' "$srv100_code" | grep -cF "optBoolean(${q}open${q}" || true)
[ "${o100:-0}" -ge 2 ] || guard_fail "a pause route on the hub no longer reads open by name, and the open-ended pause cannot travel as a number."
case "$srv100_code" in *"$q/api/pause$q"*) ;; *) guard_fail "HubServer no longer answers /api/pause, so the console cannot turn a kid's or the family's watching off until a grown-up turns it back on." ;; esac
pg100_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' "$hubhtml" || true)
case "$pg100_code" in *"$q/api/pause$q"*) ;; *) guard_fail "the console no longer posts /api/pause, so its pause goes back through a patch of the limits and the open-ended one through a number." ;; esac
echo100=$(grep -nF "pausedUntil" "$hubhtml" | grep -vE '^[0-9]+:[[:space:]]*(//|\*|/\*)' | grep -vF "dev.pausedUntil" || true)
[ -z "$echo100" ] || guard_fail "the console reads or writes a kid's or the family's pausedUntil again:
$echo100
Read state.lines.pause and post /api/pause; the number cannot survive a browser."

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
iconset101=core/src/main/kotlin/io/yosemitekids/app/ui/IconSet.kt
{ [ -f "$iconset101" ] && grep -q '^object IconSet' "$iconset101"; } ||
  guard_fail "object IconSet is gone from $iconset101; guard 101 is blind and each face is free to draw its own icons again."
grep -qF 'for (name in IconSet.names)' core/src/main/kotlin/io/yosemitekids/app/ui/KidTokensCss.kt ||
  guard_fail "KidTokensCss no longer writes every IconSet name into kid-tokens.css; the browser would draw an empty square where the other faces draw an icon."
own101=$(grep -nE "\"[Mm][0-9.]" app/src/main/java/io/yosemitekids/app/ui/Icons.kt | grep -vE '^[0-9]+:[[:space:]]*(//|\*|/\*)' || true)
[ -z "$own101" ] || guard_fail "Icons.kt draws a shape of its own:
$own101
Put the path in IconSet (core) and bind it by name, or the browser cannot draw it."
for f in $(ls app/src/main/java/io/yosemitekids/app/ui/*.kt | grep -vE '/(Theme|KidTokens|Icons|Settings[A-Za-z]*|KidsSettings|StatsScreen|SyncActivityScreen|DigestScreen)\.kt$'); do
  mat101=$(grep -nE 'Icons[.](Filled|Default|Outlined|Rounded|Sharp|TwoTone|AutoMirrored)[.]' "$f" | grep -vE '^[0-9]+:[[:space:]]*(//|\*|/\*)' || true)
  [ -z "$mat101" ] || guard_fail "a Material icon on a kid-facing screen in $f:
$mat101
Draw it from YosemiteIcons (IconSet in :core), the set the browser draws too."
done
pict101=$(LC_ALL=C grep -nE "$(printf '\360\237')|$(printf '\342')[$(printf '\206\207\230-\236')]" "$kidpage" || true)
[ -z "$pict101" ] || guard_fail "the kid page draws an emoji or an arrow as text:
$pict101
Chrome is an icon from IconSet: icon(\"name\") in script, or a span.icon with --i: var(--yk-icon-name) in markup."
names101=$(grep -oE 'icon\("[a-z-]+"\)|--yk-icon-[a-z][a-z-]*' "$kidpage" | sed -E 's/^icon\("//; s/"\)$//; s/^--yk-icon-//' | sort -u || true)
for n in $names101; do
  grep -qE "^[[:space:]]*\"$n\" to " "$iconset101" ||
    guard_fail "the kid page draws the icon \"$n\", which IconSet does not have; kid-tokens.css carries no --yk-icon-$n, so the page would draw an empty square."
done
cnames101=$(grep -oE -e '--yk-icon-[a-z][a-z-]*' "$hubhtml" | sed -E 's/^--yk-icon-//' | sort -u || true)
for n in $cnames101; do
  grep -qE "^[[:space:]]*\"$n\" to " "$iconset101" ||
    guard_fail "the console draws the icon \"$n\", which IconSet does not have; kid-tokens.css carries no --yk-icon-$n, so the console would draw a solid square where the phone draws the icon."
done
pg101_code=$(grep -vE '^[[:space:]]*(//|\*|/\*)' "$hubhtml" || true)
case "$pg101_code" in *"mask: var(--yk-icon-drag-handle)"*) ;; *) guard_fail "the console's row handle no longer draws IconSet's drag-handle (mask: var(--yk-icon-drag-handle)), so a parent grips one shape on the phone and another in the browser." ;; esac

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
wire102=crawl/src/main/kotlin/io/yosemitekids/app/data/WatchStateWire.kt
{ [ -f "$wire102" ] && grep -qF 'fun encode(' "$wire102" && grep -qF 'fun decode(' "$wire102"; } ||
  guard_fail "WatchStateWire.kt no longer declares encode and decode; guard 102 is blind and each face is free to spell the watch-state payload its own way."
keys102=$(grep -rnE '"(profilesState|watchLaterRemoved|channelsRemoved)"' app/src/main hub/src/main --include=*.kt | grep -vE ':[0-9]+:[[:space:]]*(//|[*]|/[*])' || true)
[ -z "$keys102" ] || guard_fail "the watch-state payload is spelled outside WatchStateWire:
$keys102
Encode and decode through WatchStateWire in :crawl, the one spelling a phone, a television and the hub share."
for f102 in app/src/main/java/io/yosemitekids/app/data/WatchSync.kt hub/src/main/kotlin/io/yosemitekids/hub/HubWatchState.kt; do
  { [ -f "$f102" ] && grep -qF 'WatchStateWire.encode(' "$f102" && grep -qF 'WatchStateWire.decode(' "$f102"; } ||
    guard_fail "$f102 does not encode and decode through WatchStateWire; a hand-written parser of the payload is how a heart silently stops travelling."
done
grep -qF '.merge(' hub/src/main/kotlin/io/yosemitekids/hub/HubSavedLists.kt ||
  guard_fail "HubSavedLists no longer merges a peer's list through SavedListStore.merge; a second merge is a removal that resurrects on a schedule nobody can reproduce."
queue102=$(grep -nE 'QUEUE|QueueStore' hub/src/main/kotlin/io/yosemitekids/hub/HubWatchState.kt "$wire102" | grep -vE ':[0-9]+:[[:space:]]*(//|[*]|/[*])' || true)
[ -z "$queue102" ] || guard_fail "Up next is on the watch-state wire:
$queue102
The queue is tonight, on this screen; it stays with the face that made it."
grep -qF 'WatchSync.exchange(' app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt ||
  guard_fail "ConfigSync no longer calls WatchSync.exchange: a television no longer trades watch state with its hub, so a browser's hearts reach it only when a phone is open in the room."

# 105. A device answers from one route table, and only the table's open routes come before the token.
#     LanServer.handle answered twenty-nine routes from one long `when`, and
#     three of them were open to every device on the LAN only because they sat
#     above the token check in the file. Nothing said which three: a branch
#     added a few lines too high was an unauthenticated route that read like
#     any other. Since ROADMAP 10.8 every route is a LanServer.Route that says
#     whether it is open; handle() frames and bounds a request and applies the
#     one gate, and serve() answers. LanRouteTest states which three are open,
#     and the compiler holds every Route to an arm in serve(). This holds the
#     shape around them: (a) handle() looks the request up in Route; (b)
#     nothing is answered outside it - the one `path ==` left in LanServer.kt
#     is the body cap, a bound and not a route; (c) the token is checked on
#     one line, after the open routes are served and before the rest are, and
#     ex.serve is called exactly twice: on the line under the exact open test,
#     and after the gate - a third call above the gate kept the order of the
#     first lines and answered an authenticated route before the token; (d)
#     the test exists.
lansrv=app/src/main/java/io/yosemitekids/app/data/LanServer.kt
handle105=$(awk 'index($0, "    private fun handle(client: Socket)") == 1 { f = 1 } f { print } f && /^    }[[:space:]]*$/ { exit }' "$lansrv" 2>/dev/null || true)
[ -n "$handle105" ] || guard_fail "guard 105 cannot find LanServer.handle in $lansrv; it is blind."
#    (a)
grep -qF "Route.of(method, path)" <<<"$handle105" ||
  guard_fail "LanServer.handle no longer looks the request up in LanServer.Route. Every route is declared there with whether it answers before the token; a branch in handle() is a route nobody declared."
#    (b)
stray105=$(grep -nF "path == ${q}/" "$lansrv" | grep -vF "val bodyCap = if (path == ${q}/index${q})" | grep -vE "^[0-9]+:[[:space:]]*(//|[*]|/[*])" || true)
[ -z "$stray105" ] ||
  guard_fail "LanServer.kt answers a path outside LanServer.Route:
$stray105
Declare it as a Route entry - open = false unless it is the nudge or the pairing door - and give it an arm in serve(), behind the one token check."
#    (c)
gate105=$(grep -nF "if (reqToken == null || !pairingStore.isApproved(reqToken))" <<<"$handle105" | cut -d: -f1 | head -1 || true)
open105=$(grep -nF "route.open" <<<"$handle105" | cut -d: -f1 | head -1 || true)
rest105=$(grep -nF "else ex.serve(route)" <<<"$handle105" | cut -d: -f1 | head -1 || true)
n_gate105=$(grep -cF "!pairingStore.isApproved(reqToken)" "$lansrv" || true)
exact105=$(grep -nxF "        if (route != null && route.open) {" <<<"$handle105" | cut -d: -f1 | head -1 || true)
serves105=$(grep -nF "ex.serve(" <<<"$handle105" | grep -vE "^[0-9]+:[[:space:]]*(//|[*]|/[*])" | cut -d: -f1 | tr '\n' ' ' || true)
want105=""
[ -z "$exact105" ] || [ -z "$rest105" ] || want105="$((exact105 + 1)) $rest105 "
if [ "$n_gate105" != "1" ] || [ -z "$gate105" ] || [ -z "$open105" ] || [ -z "$rest105" ] || [ "$open105" -ge "$gate105" ] || [ "$gate105" -ge "$rest105" ] ||
   [ -z "$exact105" ] || [ "$open105" != "$exact105" ] || [ "$serves105" != "$want105" ]; then
  guard_fail "LanServer.handle must serve the Route.open routes (ex.serve on the line under if (route != null && route.open) {), then check the token on one line (if (reqToken == null || !pairingStore.isApproved(reqToken))), then serve the rest (else ex.serve(route)) - in that order, once each, and call ex.serve nowhere else. Any other order answers an authenticated route before the token, or leaves a second gate a reader will trust instead of the first."
fi
#    (d)
route_test105=app/src/test/java/io/yosemitekids/app/LanRouteTest.kt
[ -f "$route_test105" ] && grep -qF "Route.entries" "$route_test105" ||
  guard_fail "$route_test105 is missing or no longer reads Route.entries. Which routes answer before the token is a value, and a test states it."

# 106. How often both faces check, and how long a resolved stream lives, are each written once.
#     Fifteen minutes is WorkManager's floor for periodic work. The device's
#     sync worker and index crawl run at it, and the hub's crawl and master
#     tick keep step on purpose, so a hub's footprint on YouTube is one
#     phone's and its heartbeat is never later than a phone's. It was spelled
#     four times, each KDoc vouching for the others, and a stream URL's twenty
#     minutes twice the same way. SyncCadence (:core, no clock) holds fifteen
#     and the in-app sweep's five; PlaybackCache (:crawl) holds a stream's
#     twenty and HubStream reads it; a pull's freshness window is the
#     extractor memo's own constant. Code lines only, in every file: a
#     comment that names the constant is not a read of it.
cmt106='^[[:space:]]*(//|[*]|/[*])'
cad_miss=""
for f106 in app/src/main/java/io/yosemitekids/app/data/ConfigSyncWorker.kt app/src/main/java/io/yosemitekids/app/data/IndexCrawlWorker.kt hub/src/main/kotlin/io/yosemitekids/hub/HubCrawl.kt hub/src/main/kotlin/io/yosemitekids/hub/HubMaster.kt; do
  code106=$(grep -vE "$cmt106" "$f106" || true)
  [ -n "$code106" ] || cad_miss="$cad_miss
  guard 106 cannot read $f106; it is blind"
  grep -qF "SyncCadence.BACKSTOP_MS" <<<"$code106" ||
    cad_miss="$cad_miss
  $f106 does not read SyncCadence.BACKSTOP_MS"
  own106=$(grep -E '(^|[^0-9])15L? *[*] *60|[(]15L?, *TimeUnit|toMillis[(]15[)]|(^|[^0-9_])900_?000([^0-9_]|$)' <<<"$code106" || true)
  [ -z "$own106" ] || cad_miss="$cad_miss
  $f106 spells fifteen minutes itself: $own106"
done
vm106=$(grep -vE "$cmt106" app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt || true)
grep -qF "delay(SyncCadence.IN_APP_MS)" <<<"$vm106" ||
  cad_miss="$cad_miss
  MainViewModel.kt's in-app sweep does not wait SyncCadence.IN_APP_MS"
stream106=$(grep -vE "$cmt106" hub/src/main/kotlin/io/yosemitekids/hub/HubStream.kt || true)
grep -qF "URL_TTL_MS = PlaybackCache.TTL_MS" <<<"$stream106" ||
  cad_miss="$cad_miss
  HubStream.kt restates a stream's lifetime instead of reading PlaybackCache.TTL_MS"
ttl106=$(grep -E '(^|[^0-9])20L? *[*] *60' <<<"$stream106" || true)
[ -z "$ttl106" ] || cad_miss="$cad_miss
  HubStream.kt restates a stream's lifetime: $ttl106"
warm106=$(grep -vE "$cmt106" crawl/src/main/kotlin/io/yosemitekids/app/data/WarmPace.kt || true)
grep -qF "PULL_FRESH_MS = YouTubeRepository.INFO_TTL_MS" <<<"$warm106" ||
  cad_miss="$cad_miss
  WarmPace.kt's pull window is not the extractor memo's own constant"
[ -z "$cad_miss" ] ||
  guard_fail "a cadence is written twice:$cad_miss
SyncCadence.BACKSTOP_MS is the one fifteen minutes and SyncCadence.IN_APP_MS the one five; PlaybackCache.TTL_MS is the one stream lifetime. Read them; never restate them."

# 107. A document a store reads back is written whole one way: AtomicWrite.
#     A plain writeText truncates first, so a crash, a power cut or a stopped
#     container leaves a file that parses as nothing - and every reader here
#     is lenient, so the damage arrives as plausible emptiness, never as an
#     error. Twelve stores hand-rolled temp-and-rename with a delete-then-rename
#     fallback (seven with nothing behind the second rename) and none synced
#     the bytes, while AtomicWrite - fsync, then ATOMIC_MOVE - sat beside them
#     used by the index alone; thirteen more wrote whole files with no temp
#     file at all - a kid's lists, a restore slot, the pause marker. (a)
#     AtomicWrite keeps its fsync and its atomic move; (b) nothing else
#     renames or moves a file - File.moveOver is the move for a file already
#     written whole; (c) nothing else names a .tmp sibling; (d) nothing writes
#     a file whole with writeText, except DataDir's probe, which must create
#     the very file to learn whether the volume takes a write. :core is
#     outside (d): it has no disk, and its one writer is the build-time
#     stylesheet generator. Code lines only: a comment that says "rename" is
#     not one.
aw107=crawl/src/main/kotlin/io/yosemitekids/app/data/AtomicWrite.kt
cmt107='^[[:space:]]*(//|[*]|/[*])'
grepcmt107='^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])'
aw_miss=""
if [ -f "$aw107" ]; then
  aw_code=$(grep -vE "$cmt107" "$aw107" || true)
  grep -qF "fd.sync()" <<<"$aw_code" || aw_miss="$aw_miss
  $aw107 no longer syncs the bytes before the move"
  grep -qF "ATOMIC_MOVE" <<<"$aw_code" || aw_miss="$aw_miss
  $aw107 no longer asks for an atomic move"
else
  aw_miss="$aw_miss
  $aw107 is gone"
fi
#    (b)
aw_moves=$(grep -rnE --include=*.kt 'renameTo[(]|Files[.]move[(]|ATOMIC_MOVE' app/src/main core/src/main crawl/src/main hub/src/main/kotlin | grep -vE "$grepcmt107" | grep -vF "/AtomicWrite.kt:" || true)
[ -z "$aw_moves" ] || aw_miss="$aw_miss
  something renames a file outside AtomicWrite:
$aw_moves"
#    (c)
aw_temps=$(grep -rnE --include=*.kt "[.]tmp${q}" app/src/main core/src/main crawl/src/main hub/src/main/kotlin | grep -vE "$grepcmt107" | grep -vF "/AtomicWrite.kt:" || true)
[ -z "$aw_temps" ] || aw_miss="$aw_miss
  something names a temp file outside AtomicWrite:
$aw_temps"
#    (d)
aw_whole=$(grep -rnE --include=*.kt '[.]writeText[(]' app/src/main crawl/src/main hub/src/main/kotlin | grep -vE "$grepcmt107" | grep -vE '^hub/src/main/kotlin/io/yosemitekids/hub/DataDir.kt:[0-9]+:[[:space:]]*probe[.]writeText[(]' || true)
[ -z "$aw_whole" ] || aw_miss="$aw_miss
  something writes a file whole outside AtomicWrite:
$aw_whole"
[ -z "$aw_miss" ] ||
  guard_fail "a file is written past AtomicWrite:$aw_miss
Use File.writeAtomically, or File.moveOver for a file already written whole. A torn document reads as an empty family, never as an error."

# 108. config.json reaches disk through one core, on both faces.
#     ConfigStore (a device) and HubStore (the hub) hand-maintained the same
#     discipline - one lock across read, merge and write, the key stripped on
#     every write, what an unreadable file means, and "did it move" - and the
#     copies drifted: they refused different bodies as not a config, read a
#     blank file differently, disagreed about what a merge that moved only
#     updatedAt was, and only one hub path kept damaged bytes. ConfigFile
#     (:crawl) is that discipline once. The stores keep what is genuinely
#     theirs: a device's last good copy and Keystore, the hub's parse cache,
#     version ring and 503. (a) ConfigFile strips the key in one place,
#     writes the file in one place, and keeps damaged bytes aside; (b)
#     ConfigStore and HubStore hold their file through ConfigFile and never
#     write, strip or merge it themselves; (c) nothing else in :app, :crawl
#     or :hub opens config.json - by its name, or on a device through its
#     DeviceStores row, the one way a device opens that file since the
#     registry. This replaces the unnumbered writer count
#     that stood at the top of this file, whose PowerShell half matched the
#     literal text 'writeAtomically\(' and so counted nothing. Code lines
#     only: a comment that names writeAtomically is not a write.
cf108=crawl/src/main/kotlin/io/yosemitekids/app/data/ConfigFile.kt
cs108=app/src/main/java/io/yosemitekids/app/data/ConfigStore.kt
hs108=hub/src/main/kotlin/io/yosemitekids/hub/HubStore.kt
cmt108='^[[:space:]]*(//|[*]|/[*])'
cf_miss=""
if [ -f "$cf108" ]; then
  cf_code=$(grep -vE "$cmt108" "$cf108" || true)
  [ "$(grep -cF "ConfigJson.stripSecrets(" <<<"$cf_code" || true)" = 1 ] || cf_miss="$cf_miss
  $cf108 must strip the key in exactly one place"
  [ "$(grep -cF "file.writeAtomically(" <<<"$cf_code" || true)" = 1 ] || cf_miss="$cf_miss
  $cf108 must write config.json in exactly one place"
  grep -qF "keepUnreadable" <<<"$cf_code" || cf_miss="$cf_miss
  $cf108 no longer keeps damaged bytes aside"
else
  cf_miss="$cf_miss
  $cf108 is gone"
fi
#    (b)
for f108 in "$cs108" "$hs108"; do
  code108=$(grep -vE "$cmt108" "$f108" || true)
  [ -n "$code108" ] || cf_miss="$cf_miss
  guard 108 cannot read $f108; it is blind"
  grep -qF "ConfigFile(" <<<"$code108" || cf_miss="$cf_miss
  $f108 does not hold its file through ConfigFile"
  own108=$(grep -E 'writeAtomically[(]|stripSecrets[(]|ConfigMerge[.]merge[(]' <<<"$code108" || true)
  [ -z "$own108" ] || cf_miss="$cf_miss
  $f108 reaches config.json past ConfigFile: $own108"
done
#    (c)
cf_opened=$(grep -rnE --include=*.kt "File[(].*${q}config[.]json" app/src/main crawl/src/main hub/src/main/kotlin | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])' | grep -vE "^($cs108|$hs108):" || true)
[ -z "$cf_opened" ] || cf_miss="$cf_miss
  something else opens config.json:
$cf_opened"
cf_row=$(grep -rnE --include=*.kt 'DeviceStores[.]CONFIG\b' app/src/main | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])' | grep -vE "^($cs108|app/src/main/java/io/yosemitekids/app/data/DeviceStores.kt):" || true)
[ -z "$cf_row" ] || cf_miss="$cf_miss
  something else opens config.json through DeviceStores.CONFIG:
$cf_row"
[ -z "$cf_miss" ] ||
  guard_fail "config.json is reached past its one core:$cf_miss
Every write goes through ConfigFile.commit: one strip, one atomic write, damaged bytes kept as config.json.unreadable."

# 103. A television draws inside its safe band, and a row arrives whole or not at all.
#     Five per cent of a panel on every side may be off the glass on a set
#     that overscans, and the family that owns it has no way to say so: on a
#     960 x 540 dp panel that is 48 dp across and 27 dp down - TV_SAFE_H and
#     TV_SAFE_V in FormFactor.kt, held to the arithmetic by ChannelsScreenTest.
#     The rule was written before as a 33 dp TV_SAFE_GUTTER (the handoff's
#     720p figure, 3.4 per cent) and the rail was drawn 10.5 dp from the left
#     edge regardless: on such a set the collapsed rail's icons are not on the
#     screen at all (build/shots/tv-02, measured). A surface may run to the
#     edge; marks, words and anything the remote lands on may not. Screens
#     hosted elsewhere and centred (the settings QR, the PIN pads, the end
#     card) are never near an edge; one anchored to an edge names these.
tvff=app/src/main/java/io/yosemitekids/app/ui/FormFactor.kt
for decl in "val TV_SAFE_H" "val TV_SAFE_V"; do
  grep -q "$decl" "$tvff" ||
    guard_fail "$tvff no longer declares $decl; guard 103 is blind. The television's safe band is decided there, once."
done
#     (a) THE PAGE HOST. Each inset names a TV_ constant on the television,
#         never a number - which is how a 40 dp right edge and 20 dp top and
#         bottom sat inside the band with nobody deciding it.
tvhost=app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt
for side in start end top bottom; do
  line=$(grep -E "^[[:space:]]*$side = if \(phone\)" "$tvhost" | head -1 || true)
  if [ -z "$line" ]; then
    guard_fail "guard 103 found no '$side = if (phone)' page inset in $tvhost; it is blind. The ten-foot page's margins are decided there."
  fi
  tvarm=${line#*else }
  { grep -qE "TV_[A-Z_]+" <<<"$tvarm" && ! grep -qE "[0-9]\.?[0-9]*\.dp" <<<"$tvarm"; } ||
    guard_fail "the television page's $side inset is spelled as a number in $tvhost:
$line
Name it from FormFactor.kt (TV_PAGE_GUTTER, TV_BESIDE_RAIL, TV_SAFE_V) so the safe band is decided in one place."
done
#     (b) THE RAIL. Its surface runs to the edge; its mark, stops and time card
#         start inside the band.
tvrail=app/src/main/java/io/yosemitekids/app/ui/TvNavRail.kt
for want in "start = TV_SAFE_H" "top = TV_SAFE_V" "bottom = TV_SAFE_V"; do
  grep -qF "$want" "$tvrail" ||
    guard_fail "TvNavRail.kt no longer insets the rail's contents with '$want'. On a set that overscans, a rail drawn closer than that has its mark and its stops off the glass."
done
#     (c) THE PLAYER'S CHROME and (d) THE PICKER'S DOOR - the other things a
#         television anchors to an edge.
tvplayer=app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt
grep -qE "val edge = if \(isTv\) TV_SAFE_H" "$tvplayer" ||
  guard_fail "the player's chrome no longer takes its side margin from TV_SAFE_H on a television (val edge in $tvplayer)."
[ "$(grep -cE "vertical = if \(isTv\) TV_SAFE_V" "$tvplayer" || true)" -ge 2 ] ||
  guard_fail "the player's top and bottom chrome rows no longer take their vertical margin from TV_SAFE_V on a television ($tvplayer)."
{ grep -qE "end = if \(isTv\) TV_SAFE_H" "$tvplayer" && grep -qE "top = if \(isTv\) TV_SAFE_V" "$tvplayer"; } ||
  guard_fail "the player's countdown chip no longer sits inside the safe band on a television ($tvplayer)."
tvpicker=app/src/main/java/io/yosemitekids/app/ui/ProfilePicker.kt
{ grep -qE "end = if \(formFactor\.isTv\) TV_SAFE_H" "$tvpicker" && grep -qE "top = if \(formFactor\.isTv\) TV_SAFE_V" "$tvpicker"; } ||
  guard_fail "the picker's door to parent settings no longer sits inside the safe band on a television ($tvpicker)."
#     (e) A ROW ARRIVES WHOLE. The column used to settle the focused TILE a
#         quarter of the way down, so whatever sat above it was cut through
#         its art (build/shots/tv-03, tv-06). Every page a child browses on a
#         television settles a whole shelf at the lead line (TvScroll.kt).
tvscroll=app/src/main/java/io/yosemitekids/app/ui/TvScroll.kt
[ -f "$tvscroll" ] ||
  guard_fail "$tvscroll is gone; guard 103 is blind. How a television page settles a row lives there."
for decl in "fun shelfSnapDistance(" "class TvShelfSnap" "provides TvRowPivot"; do
  grep -qF "$decl" "$tvscroll" ||
    guard_fail "$tvscroll no longer has '$decl'. The snap, its pure arithmetic and the row glide inside a shelf are one design."
done
for f in HomeShelves ChannelShelves VideoGrid YouScreen PlaylistShelves; do
  p=app/src/main/java/io/yosemitekids/app/ui/$f.kt
  grep -qF "TvSnapContainer(" < <(grep -vE '^[[:space:]]*(//|\*|/\*)' "$p") ||
    guard_fail "$f.kt draws a television page that does not settle a row whole (no TvSnapContainer). Without it the row above the focus is left cut through its art (build/shots/tv-03)."
done

# 104. Nothing a child reads moves on its own.
#     A focused title on the television scrolled sideways (basicMarquee), and
#     a five-year-old cannot pause a marquee: mid-scroll it read "ckiest
#     Animals | SciSho" (build/shots/tv-03). A name or a title that does not
#     fit ends in an ellipsis on every face - the browser always did - and the
#     whole of it is on the player's title line, one press away. Comment lines
#     are skipped, so a comment may say why.
marq=$(grep -rnE "basicMarquee|\.marquee\(" --include=*.kt app/src/main | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|\*|/\*)' || true)
[ -z "$marq" ] ||
  guard_fail "text that scrolls on its own. A child cannot pause a marquee, and mid-scroll it reads as half a word; end the line in an ellipsis through TileName in Tiles.kt. Found:
$marq"
stillpage=hub/src/main/resources/web/kid.html
still_code=$(sed -zE 's#/\*([^*]|\*+[^*/])*\*+/##g; s#<!--([^-]|-[^-]|--[^>])*-->##g' "$stillpage" | grep -vE '^[[:space:]]*//' || true)
if [ -z "$still_code" ]; then
  guard_fail "guard 104 read nothing out of $stillpage once its comments were taken out; it is blind."
fi
if grep -qi "marquee" <<<"$still_code"; then
  guard_fail "kid.html scrolls text on its own (a marquee). The browser ends a long title in an ellipsis; keep it that way."
fi
stilltiles=app/src/main/java/io/yosemitekids/app/ui/Tiles.kt
tilename=$(awk '/fun TileName\(/ { f = 1 } f { print } f && /^}/ { exit }' "$stilltiles")
if [ -z "$tilename" ]; then
  guard_fail "$stilltiles no longer declares TileName; guard 104 is blind. It is the one way a tile names its subject."
fi
grep -q "TextOverflow.Ellipsis" <<<"$tilename" ||
  guard_fail "TileName in $stilltiles no longer ends a line that does not fit in an ellipsis."

# 109. A door that counts attempts counts with one window.
#     Six throttles grew in three shapes: HubRate's sliding window (enrolment,
#     the kid's claim, posters per browser), HubSessions' own escalating copy
#     of it, and two maps in LanServer that remembered one time per caller
#     address and threw the whole table away at 256 - the only two with no
#     test. RateWindow (:core, no clock) is the one shape, with escalation and
#     keys as options. GuessLock is the other shape on purpose: wrong answers
#     to a guessable secret, counted per key until a right one.
#     The device's two arms are read out of LanServer's route table, from
#     `Route.POST_SYNC_NOW ->` / `Route.POST_PAIR_REQUEST ->` to the next arm,
#     as guard 89 reads the pairing arm; no end found is blind.
rw=core/src/main/kotlin/io/yosemitekids/app/data/RateWindow.kt
rw_miss=""
[ -f "$rw" ] || rw_miss="$rw_miss
  $rw is gone"
[ ! -e hub/src/main/kotlin/io/yosemitekids/hub/HubRate.kt ] || rw_miss="$rw_miss
  HubRate.kt is back"
rw_decks=$(grep -rnF --include=*.kt "ArrayDeque<Long>" app/src/main core/src/main crawl/src/main hub/src/main/kotlin | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])' | grep -vF "RateWindow.kt:" || true)
[ -z "$rw_decks" ] || rw_miss="$rw_miss
  something hand-rolls a sliding window:
$rw_decks"
lan109=app/src/main/java/io/yosemitekids/app/data/LanServer.kt
rw_arm() {
  awk -v a="$1" 'index($0, a) { f = 1; s = $0 "\n"; next } f && (/^            Route[.]/ || /^        }/) { e = 1; exit } f { s = s $0 "\n" } END { if (e) printf "%s", s }' "$lan109"
}
nudge_arm=$(rw_arm "Route.POST_SYNC_NOW ->")
pair_arm=$(rw_arm "Route.POST_PAIR_REQUEST ->")
if [ -z "$nudge_arm" ] || [ -z "$pair_arm" ]; then
  rw_miss="$rw_miss
  guard 109 cannot find the POST_SYNC_NOW or POST_PAIR_REQUEST arm in $lan109; it is blind"
else
  grep -qF "syncNudges.allows(" <<<"$nudge_arm" || rw_miss="$rw_miss
  the /sync-now arm no longer counts callers with its RateWindow (syncNudges.allows)"
  grep -qF "pairRequests.allows(" <<<"$pair_arm" || rw_miss="$rw_miss
  the /pair-request arm no longer counts callers with its RateWindow (pairRequests.allows)"
fi
for w in "RateWindow(1, SYNC_NUDGE_MIN_GAP_MS" "RateWindow(1, PAIR_REQUEST_MIN_GAP_MS"; do
  grep -qF "$w" "$lan109" || rw_miss="$rw_miss
  $lan109 has no '$w'"
done
[ -z "$rw_miss" ] ||
  guard_fail "a door counts attempts its own way:$rw_miss
Count with RateWindow (:core) - or GuessLock for wrong answers to a guessable secret."

# 110. A short code is minted and redeemed by one machine.
#     A device's enrolment code and a tablet's claim code are one machine:
#     mint a short code for one purpose, sweep the expired, refuse at a cap,
#     redeem it once, and burn a try on every live code for a wrong guess. For
#     a season it was the same forty lines in HubTokens and HubBrowsers, kept
#     in step by a KDoc that said "exactly as HubTokens.approve does". CodeBook
#     is the machine; each store says only what its codes are for. The try
#     count is the part a second copy cannot avoid spelling.
book=hub/src/main/kotlin/io/yosemitekids/hub/CodeBook.kt
cb_miss=""
[ -f "$book" ] || cb_miss="$cb_miss
  $book is gone"
cb_tries=$(grep -rnF --include=*.kt "${q}tries${q}" hub/src/main/kotlin | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|[*]|/[*])' | grep -vF "CodeBook.kt:" || true)
[ -z "$cb_tries" ] || cb_miss="$cb_miss
  something spells the code machine's try count outside CodeBook:
$cb_tries"
for f in hub/src/main/kotlin/io/yosemitekids/hub/HubTokens.kt hub/src/main/kotlin/io/yosemitekids/hub/HubBrowsers.kt; do
  code110=$(grep -vE '^[[:space:]]*(//|[*]|/[*])' "$f" || true)
  grep -qF "CodeBook(" <<<"$code110" || cb_miss="$cb_miss
  $f no longer keeps its codes in a CodeBook"
done
[ -z "$cb_miss" ] ||
  guard_fail "a short code is handled by hand:$cb_miss
Mint and redeem through CodeBook; a store says only what its codes are for (the payload key, the length, the cap)."

# 111. A manifest is read, not just declared: its caps, its empty lines, its helpers.
#     KidSurface declared caps the phone kept second copies of (ROW_PREVIEW,
#     HISTORY_MAX, YOU_PAGE_MAX), empty lines the phone typed again in its own
#     words, and a television list (forTv) and a surface lookup check nobody
#     had wired. A declaration nobody reads is a promise with no keeper.
#     (a) every `val NAME = KidCap("NAME", n, ...)` in KidSurface.kt is read
#     as `KidSurface.NAME.value` by main code outside that file; (b) no other
#     file declares a constant of the same name with a bare number; (c) a
#     file that reads a cap does not also cut a list at that cap's bare number
#     (`.take(n)`, `.takeLast(n)`); (d) :app reads an empty line (`.emptyText`
#     or `emptyLineFor(`), and no code line of app/src/main or kid.html holds
#     the gesture half (after the first sentence) of a declared emptyText - the
#     headline is skipped, because a parent screen may say "Nothing watched
#     yet." on its own; a paraphrase is invisible to grep, which is what
#     emptyLineFor and ScreenSurfaceTest are for; (e) every `fun` in
#     KidSurface.kt and SettingsSurface.kt has a caller: `Obj.fn(` or `Obj::fn`
#     in main code, or an unqualified call in its own file; (f) every literal
#     id handed to `KidSurface.surface("id")` is a declared `id = "id",`.
#     Code lines only, in app/src/main, core/src/main, crawl/src/main and
#     hub/src/main/kotlin.
ks111=core/src/main/kotlin/io/yosemitekids/app/ui/KidSurface.kt
ss111=core/src/main/kotlin/io/yosemitekids/app/data/SettingsSurface.kt
kp111=hub/src/main/resources/web/kid.html
cmt111='^[[:space:]]*(//|[*]|/[*]|<!--)'
corp111=$(mktemp)
grep -rnE --include=*.kt -v "$cmt111" app/src/main core/src/main crawl/src/main hub/src/main/kotlin >"$corp111" || true
m111=""
[ -s "$corp111" ] || guard_fail "guard 111 read no main Kotlin; it is blind."
#    (a) (b) (c)
caps111=$(grep -E '^[[:space:]]*val [A-Z_]+ = KidCap[(]' "$ks111" | sed -E 's/^[[:space:]]*val ([A-Z_]+) = KidCap[(]"([A-Z_]*)", *([0-9]+),.*/\1 \2 \3/' || true)
[ -n "$caps111" ] || guard_fail "guard 111 found no KidCap declared on one line in $ks111; it is blind."
while read -r cn cq cv; do
  case "$cv" in ''|*[!0-9]*) m111="$m111
  $cn is not declared as val $cn = KidCap(\"$cn\", n, \"why\") on one line"; continue ;; esac
  [ "$cn" = "$cq" ] || m111="$m111
  $cn is named \"$cq\" inside its KidCap"
  readers=$(grep -F "KidSurface.$cn.value" "$corp111" | grep -vE "^$ks111:" | cut -d: -f1 | sort -u || true)
  [ -n "$readers" ] || m111="$m111
  KidSurface.$cn is declared and nothing reads it (KidSurface.$cn.value)"
  again=$(grep -E "val $cn( *: *Int)? *= *[0-9]" "$corp111" | grep -vE "^$ks111:" || true)
  [ -z "$again" ] || m111="$m111
  $cn is declared again outside KidSurface:
$again"
  for rf in $readers; do
    cut111=$(grep -E "^$rf:[0-9]+:.*[.]take(Last)?[(]$cv[)]" "$corp111" || true)
    [ -z "$cut111" ] || m111="$m111
  $rf reads KidSurface.$cn and also cuts at its bare number $cv:
$cut111"
  done
done <<<"$caps111"
#    (d)
grep -qE '^app/src/main/[^:]+:[0-9]+:.*([.]emptyText|emptyLineFor[(])' "$corp111" || m111="$m111
  :app reads no KidSurface empty line (.emptyText or emptyLineFor)"
lines111=$(grep -E '^[[:space:]]*emptyText = "[^"]*[.] [^"]+",' "$ks111" | sed -E 's/^[[:space:]]*emptyText = "//; s/",.*$//' || true)
[ -n "$lines111" ] || guard_fail "guard 111 found no two-sentence emptyText in $ks111; it is blind."
while IFS= read -r l111; do
  h111=${l111#*. }
  [ -n "$h111" ] || continue
  typed=$( { grep -E '^app/src/main/' "$corp111" | grep -F -- "$h111"; grep -nF -- "$h111" "$kp111" | grep -vE "^[0-9]+:[[:space:]]*(//|[*]|/[*]|<!--)" | sed "s#^#$kp111:#"; } || true)
  [ -z "$typed" ] || m111="$m111
  types a sentence of a KidSurface empty line (\"$h111\") instead of reading it:
$typed"
done <<<"$lines111"
#    (e)
for pair in "KidSurface $ks111" "SettingsSurface $ss111"; do
  obj=${pair%% *}; src=${pair#* }
  fns=$(grep -vE "$cmt111" "$src" | grep -oE '(^|[[:space:]])fun +[a-zA-Z_][a-zA-Z0-9_]*[(]' | sed -E 's/.*fun +//; s/[(]$//' | sort -u || true)
  [ -n "$fns" ] || m111="$m111
  guard 111 found no fun in $src; it is blind"
  for fn in $fns; do
    grep -qE "$obj([.]$fn[(]|::$fn([^a-zA-Z0-9_]|$))" "$corp111" && continue
    grep -qE "(^|[^a-zA-Z0-9_.])$fn[(]" < <(grep -E "^$src:" "$corp111" | grep -vE "fun +$fn[(]") && continue
    m111="$m111
  $obj.$fn is declared and nothing calls it"
  done
done
#    (f)
ids111=$(grep -oE "KidSurface[.]surface[(]${q}[^${q}]+${q}[)]" "$corp111" | sed -E "s/.*[(]${q}//; s/${q}[)]$//" | sort -u || true)
[ -n "$ids111" ] || m111="$m111
  guard 111 found no literal KidSurface.surface(\"id\") call; it is blind"
for sid in $ids111; do
  grep -qE "^[[:space:]]*id = ${q}$sid${q}," "$ks111" || m111="$m111
  KidSurface.surface(\"$sid\") names no declared surface"
done
rm -f "$corp111"
[ -z "$m111" ] ||
  guard_fail "a manifest is declared and not read:$m111
Read KidSurface's caps as KidSurface.NAME.value, its empty lines through emptyLineFor or .emptyText, and delete a helper nothing calls."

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
kdoc112=$(find app/src/main core/src/main crawl/src/main hub/src/main/kotlin -name '*.kt' | sort | xargs awk '
  function hit() { print where ":" start }
  FNR == 1 { if (pending) hit(); pending = 0; inkdoc = 0 }
  { where = FILENAME }
  inkdoc {
    i = index($0, "*/")
    if (i) { inkdoc = 0; if (substr($0, i + 2) ~ /^[ \t]*$/) pending = 1 }
    next
  }
  pending {
    if ($0 ~ /^[ \t]*$/ || $0 ~ /^[ \t]*\/\//) next
    pending = 0
    if ($0 ~ /^[ \t]*\/\*\*/ && $0 !~ /^[ \t]*\/\*\*\//) hit()
    else if ($0 ~ /^[ \t]*[})]/) { hit(); next }
    else next
  }
  $0 ~ /^[ \t]*\/\*\*/ && $0 !~ /^[ \t]*\/\*\*\// {
    kdocs++; start = FNR; where = FILENAME
    body = $0; sub(/^[ \t]*\/\*\*/, "", body)
    i = index(body, "*/")
    if (i) { if (substr(body, i + 2) ~ /^[ \t]*$/) pending = 1 }
    else inkdoc = 1
  }
  END { if (pending) hit(); print "kdocs " kdocs + 0 }
')
read112=$(printf "%s\n" "$kdoc112" | awk '/^kdocs / { n += $2 } END { print n + 0 }')
[ "$read112" -gt 0 ] ||
  guard_fail "guard 112 read no KDoc in app, core, crawl or hub; it is blind."
hits112=$(printf "%s\n" "$kdoc112" | grep -v "^kdocs " || true)
[ -z "$hits112" ] ||
  guard_fail "these KDocs sit on no declaration:
$hits112
A KDoc is followed by another KDoc, a closing brace, or the end of the file. Merge two on one declaration, move an orphan onto what it describes (or delete it when that is gone), and write a file or section header as /* */."

# 113. A screen nobody can see does no work.
#     Compose stops animations when an activity stops and goes on recomposing,
#     so the home's page fade, caught by a sync while it was behind the player,
#     could never finish and rebuilt the home sixty times a second until
#     somebody opened the app: half a core on a television for days. The other
#     half was clocks that ticked for nobody, and every closed player kept in
#     memory by the service that says whether this is a television. (a) every
#     activity sets its content through setScreenContent, whose frames stop
#     with the activity (OnScreenTest runs it); (b) a loop in the ui package that
#     waits with delay() is a clock, so it waits with screenTick, or holds on
#     awaitInUse or awaitForeground; (c) UI_MODE_SERVICE is asked for through
#     the application's context. Code lines only.
onscreen113=app/src/main/java/io/yosemitekids/app/ui/OnScreen.kt
cmt113='^[[:space:]]*(//|[*]|/[*])'
code113=$(grep -vE "$cmt113" "$onscreen113" 2>/dev/null || true)
for need113 in "fun ComponentActivity.setScreenContent(" "framesWhileStarted(checkNotNull(" "ON_STOP -> clock.pause()" "suspend fun screenTick("; do
  grep -qF "$need113" <<<"$code113" ||
    guard_fail "$onscreen113 no longer has '$need113'; guard 113 is blind, or a hidden screen recomposes again."
done
#    (a)
raw113=$(grep -rnE '(^|[^A-Za-z])setContent[[:space:]]*[({]' app/src/main --include=*.kt | grep -vF "$onscreen113" | grep -vE ':[0-9]+:[[:space:]]*(//|[*]|/[*])' || true)
[ -z "$raw113" ] || guard_fail "an activity sets its content directly:
$raw113
Use setScreenContent: a stopped activity goes on recomposing, and a page fade that cannot finish then runs for ever."
#    (b)
loops113=$(find app/src/main/java/io/yosemitekids/app/ui -name '*.kt' | sort | xargs awk '
  function shut() { if (open && waits && !held) print file ":" at ": " head; open = 0 }
  FNR == 1 { shut(); file = FILENAME }
  { line = $0; sub(/\r$/, "", line) }
  line ~ /^[ \t]*(\/\/|\*|\/\*)/ { next }
  { match(line, /^ */); ind = RLENGTH }
  open && ind <= depth && line ~ /[^ ]/ { shut() }
  !open && line ~ /^ *while \(.*\{ *$/ { open = 1; depth = ind; at = FNR; head = line; sub(/^ */, "", head); waits = 0; held = 0; n++; next }
  open && line ~ /(^|[^A-Za-z])delay\(/ { waits = 1 }
  open && line ~ /(awaitInUse|awaitForeground)\(/ { held = 1 }
  END { shut(); print "loops " n + 0 }')
read113=$(awk '/^loops / { n += $2 } END { print n + 0 }' <<<"$loops113")
[ "$read113" -gt 0 ] || guard_fail "guard 113 read no loop in the ui package; it is blind."
hits113=$(grep -v '^loops ' <<<"$loops113" || true)
[ -z "$hits113" ] || guard_fail "a loop that waits with delay() and never asks whether anyone is looking:
$hits113
In a composable wait with screenTick. In a scope, call awaitInUse (the player) or AppVisibility.awaitForeground first."
#    (c)
ctx113=$(grep -rnE 'getSystemService\(.*UI_MODE_SERVICE' app/src/main --include=*.kt | grep -vE ':[0-9]+:[[:space:]]*(//|[*]|/[*])' | grep -vF 'applicationContext' || true)
[ -z "$ctx113" ] || guard_fail "UI_MODE_SERVICE asked for through a context that may be an activity:
$ctx113
UiModeManager keeps it for the life of the process, so every closed screen stays in memory. Use context.applicationContext."

# 114. A button a remote has to reach is not inside another button.
#     A remote's arrows look outside whatever has the focus, so the up, down
#     and remove buttons of an Up next row could never be reached while the
#     whole row was the play button: a television could not reorder its queue
#     or take anything off it. In QueueList the play press sits on the picture
#     and words alone, which share the row with the buttons by weight(1f).
grid114=app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt
queue114=$(awk '/^internal fun QueueList\(/ { on = 1 } on { print } on && /^}/ { exit }' "$grid114" 2>/dev/null || true)
if ! grep -qF 'onRemove(item)' <<<"$queue114"; then
  guard_fail "guard 114 cannot find QueueList's buttons in $grid114; it is blind."
fi
ok114=$(awk '/[.]weight\(1f\)/ { w = NR } /[.]clickable [{] onPlayFrom\(i\) [}]/ { n++; if (w && NR - w <= 4) good++ } END { if (n == 1 && good == 1) print "ok" }' <<<"$queue114")
[ "$ok114" = ok ] || guard_fail "an Up next row is one big play button again. Put onPlayFrom on the picture and words (weight(1f)), beside the buttons: a remote cannot reach a button inside a focused one."


# 115. version.json never offers a build this tree does not make.
#     version.json at the root of main is what every installed app polls, and
#     pointing it at a release is the last, manual step of one: 1.15.0 was
#     never pointed at, and nothing noticed. It cannot simply be held equal
#     to the build, because the gate runs after the bump and before the APK
#     is published - for that stretch the file is one release behind on
#     purpose. So three things are held, and the lag is said out loud:
#       - never ahead: a versionCode above the one app/build.gradle.kts
#         builds offers every device an update no APK carries, and it is
#         offered again on every poll;
#       - one name per code: the same versionCode under two versionNames, or
#         one versionName on two codes, is a manifest that lies about which
#         build it means;
#       - the constant asset: apkUrl is releases/latest/download, the address
#         the Downloader code also uses, so it never goes stale.
#     Behind is allowed and printed on every run, which is what makes a
#     forgotten last step visible instead of silent.
vjson115=version.json
gradle115=app/build.gradle.kts
url115="https://github.com/mrain1p/yosemite-kids/releases/latest/download/yosemite-kids.apk"
jcode115=$(sed -nE 's/.*"versionCode": *([0-9]+).*/\1/p' "$vjson115" 2>/dev/null | head -1 || true)
jname115=$(sed -nE 's/.*"versionName": *"([^"]+)".*/\1/p' "$vjson115" 2>/dev/null | head -1 || true)
jurl115=$(sed -nE 's/.*"apkUrl": *"([^"]+)".*/\1/p' "$vjson115" 2>/dev/null | head -1 || true)
acode115=$(sed -nE 's/^ *versionCode = ([0-9]+).*/\1/p' "$gradle115" | head -1 || true)
aname115=$(sed -nE 's/^ *versionName = "([^"]+)".*/\1/p' "$gradle115" | head -1 || true)
if [ -z "$jcode115" ] || [ -z "$jname115" ] || [ -z "$jurl115" ]; then
  guard_fail "cannot read versionCode, versionName and apkUrl out of $vjson115; guard 115 is blind. That file is what every installed app polls for an update."
fi
if [ -z "$acode115" ] || [ -z "$aname115" ]; then
  guard_fail "cannot read versionCode and versionName out of $gradle115; guard 115 is blind."
fi
[ "$jurl115" = "$url115" ] ||
  guard_fail "$vjson115 points apkUrl at $jurl115. It is always $url115 - the constant asset name is what keeps the Downloader code and every old manifest from going stale."
[ "$jcode115" -le "$acode115" ] ||
  guard_fail "$vjson115 is ahead of the build: it offers versionCode $jcode115 and $gradle115 builds $acode115. Every device would be offered an update no APK carries. Bump the app, or put $vjson115 back."
if [ "$jcode115" -eq "$acode115" ] && [ "$jname115" != "$aname115" ]; then
  guard_fail "versionCode $acode115 has two names: $vjson115 calls it $jname115 and $gradle115 calls it $aname115. Make them one."
fi
if [ "$jcode115" -lt "$acode115" ] && [ "$jname115" = "$aname115" ]; then
  guard_fail "versionName $aname115 has two codes: $vjson115 says $jcode115 and $gradle115 says $acode115. One name is one build."
fi
[ "$jcode115" -eq "$acode115" ] ||
  echo "   version.json still offers $jname115 ($jcode115); this tree builds $aname115 ($acode115). Right until the release is published, then point it."


# 116. The parent's palette is one table, bound by the app and generated for the console.
#     The console had colours of its own, so one control was #8FCFBE on the
#     phone and #5ec5b6 in the browser, and its dark look had forgotten to
#     name a red at all. ParentTokens.kt in :core is the table; Theme.kt
#     binds it and /parent-tokens.css is written from it on every build
#     (guard 48(a) already refuses a checked-in stylesheet).
ptok116=core/src/main/kotlin/io/yosemitekids/app/ui/ParentTokens.kt
theme116=app/src/main/java/io/yosemitekids/app/ui/Theme.kt
page116=hub/src/main/resources/web/index.html
build116=hub/build.gradle.kts
srv116=hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt
[ -f "$ptok116" ] || guard_fail "$ptok116 is gone; guard 116 is blind. The one parent palette lives there."
#     (a) The app's binding states no colour.
admin116=$(sed -n '/^val AdminDarkColors = /,/^)/p' "$theme116")
[ -n "$admin116" ] || guard_fail "guard 116 cannot find AdminDarkColors in $theme116; it is blind."
lit116=$( { printf '%s\n' "$admin116"; grep -E '^val (Settings|WarningAmber|Chip)[A-Za-z]* = ' "$theme116" || true; } | grep -E 'Color\(0x' || true)
[ -z "$lit116" ] || guard_fail "a parent colour is stated in $theme116. Name it in ParentPalette ($ptok116) and bind it, or the console will not have it. Found:
$lit116"
#     (b) Nor does the console. The theme-color tags cannot read a variable,
#         so they are held to the card's colour, which the header wears.
hex116=$(sed '/<!--/,/-->/d' "$page116" | grep -vE '<meta name="theme-color"' | grep -nE '(:|, ?|\()[[:space:]]*#[0-9a-fA-F]{3,8}[;, )]' || true)
[ -z "$hex116" ] || guard_fail "a colour is stated in $page116. The console's palette is $ptok116, served as /parent-tokens.css. Found:
$hex116"
card116=$(sed -nE 's/^    val CARD = 0xFF([0-9A-F]{6}).*/\1/p' "$ptok116" | tr 'A-F' 'a-f' || true)
[ -n "$card116" ] || guard_fail "guard 116 cannot read CARD out of $ptok116; it is blind."
grep -qF "(prefers-color-scheme: dark)\" content=\"#$card116\"" "$page116" ||
  guard_fail "the dark theme-color in $page116 is not #$card116, the card's colour, so the status bar no longer matches the header under it."
#     (c) The sheet is generated, packaged, served and linked.
for want116 in "resources.srcDir(parentTokensCssDir)" "dependsOn(generateParentTokensCss)"; do
  grep -qF "$want116" "$build116" || guard_fail "$build116 no longer has $want116, so the console's palette is never packaged."
done
grep -qF '"/parent-tokens.css"' "$srv116" ||
  guard_fail "HubServer serves no /parent-tokens.css. \"/\" would answer it with the page's own HTML and a 200, and the console would have no colours."
grep -qF 'href="/parent-tokens.css"' "$page116" || guard_fail "$page116 no longer links /parent-tokens.css, so it has no colours."
#     (d) Every role of the look reaches the sheet.
fields116=$(sed -n '/^data class ParentLook(/,/^)/p' "$ptok116" | grep -cE '^    val [a-zA-Z]+: Int' || true)
roles116=$(sed -n '/fun roles(): List<Pair<String, Int>> = listOf(/,/^    )/p' "$ptok116" | grep -cF '" to ' || true)
if [ "$fields116" -eq 0 ] || [ "$fields116" != "$roles116" ]; then
  guard_fail "ParentLook declares $fields116 roles and roles() names $roles116. A role not listed is not in the stylesheet."
fi

if [ "${1:-}" = "--guards" ]; then echo "source invariants OK"; exit 0; fi



echo "== 1/6 compile (assembleDebug, and every test source set)"
# The tests are COMPILED here and not only in the steps that run them, so
# --quick means what it says. A test that no longer compiles - a renamed
# parameter, a moved constructor - was invisible to quick mode, which is the
# mode used while iterating, which is exactly when a test stops compiling.
./gradlew --no-daemon -q assembleDebug compileDebugUnitTestKotlin \
  :core:compileTestKotlin :crawl:compileTestKotlin :hub:compileTestKotlin

if [ "${1:-}" = "--quick" ]; then echo "compile OK (quick mode)"; exit 0; fi

echo "== 2/6 core tests (no Android — the hub runs this exact code)"
./gradlew --no-daemon -q :core:test

echo "== 3/6 crawl tests (plain JVM — the hub runs this crawler too)"
./gradlew --no-daemon -q :crawl:test

echo "== 4/6 hub tests"
./gradlew --no-daemon -q :hub:test

echo "== 5/6 app unit tests (offline)"
# Every test class except the ones that reach real YouTube, which say so in
# their own first lines (LIVE-YOUTUBE). Derived rather than listed: the same
# two class names were spelled out here, in check.ps1 and in build.yml, and
# three copies of a list is three chances for one of them to be a rename
# behind. Guard 77 holds the marker to the files that need it.
# Recursive, and the package comes from the PATH. The glob used to be one
# directory deep and the class name was pasted onto a fixed package, so a test
# in app/src/test/.../app/data/ would have been listed under the wrong package
# and silently not run - which is the one failure a test list must not have.
live=$(grep -rl "LIVE-YOUTUBE" app/src/test/java || true)
args=()
while IFS= read -r f; do
  case "$live" in *"$f"*) continue ;; esac
  name=${f##*/}; name=${name%.kt}
  pkg=${f#app/src/test/java/}; pkg=${pkg%/*}; pkg=$(printf '%s' "$pkg" | tr '/' '.')
  args+=(--tests "$pkg.$name")
done < <(find app/src/test/java -name '*Test.kt' | sort)
./gradlew --no-daemon -q :app:testDebugUnitTest "${args[@]}"

echo "== 6/6 worker tests"
if command -v node >/dev/null 2>&1; then
  node --test worker/test/*.test.mjs
else
  echo "node not found — skipping worker tests"
fi

echo "all green"
