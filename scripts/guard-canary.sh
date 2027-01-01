#!/usr/bin/env bash
#
# Who checks the checkers.
#
# scripts/check.sh holds sixty-odd guards, and until this file nothing had ever
# verified that any of them can still fail. Each was negative-tested once, by hand, by whoever wrote
# it, and then never again — so a guard that quietly stops covering anything
# looks exactly like a guard that is happy.
#
# That is not hypothetical. In one session:
#
#   - guard 57's route regex was [a-z/.-] with no digits, so a route named
#     /kid-icon-192.png matched NOTHING. It failed OPEN, reporting the kid
#     origin as serving fewer paths than it does.
#   - guard 61(c) read the home-shelf catalogue and was blind to every You-tab
#     shelf, which is how the browser reached four of fourteen screens.
#   - guard 63, written that same day, had an awk range that never closed on a
#     one-line CSS rule, so it reported the whole stylesheet as card geometry.
#
# And the gate itself has broken three times in ways that read as findings:
# grep's exit 1 under pipefail, a PowerShell parse error exiting 0 having run
# nothing, and printf dying of EPIPE into grep -q — the last of which failed
# CI's FIRST step for three releases, so no compile and no test ran either.
#
# The rule this file makes real: **a guard is not finished until something
# other than its author can prove it fails.** Guard 65 in check.sh requires
# every guard to have a case here, so a new guard cannot land without one -
# and CI runs this file after the guards, on Linux, where the
# gate takes seconds (it is five minutes a run on a Windows bash, which is
# why this never had a clean full run by hand).
#
#   bash scripts/guard-canary.sh              # every case, bash gate
#   bash scripts/guard-canary.sh 61 63        # only these
#   GATE=both bash scripts/guard-canary.sh    # against BOTH gates
#
# It works by breaking the tree on purpose, one mutation at a time, and
# asserting the gate notices. Two safety rules follow from that and neither is
# negotiable:
#
#   1. It REFUSES to run on a dirty tree. Restoration is `git checkout --`,
#      which is only trustworthy when there is nothing of yours to lose.
#   2. It restores on any exit, including a Ctrl-C, via a trap. A canary that
#      leaves the working tree broken is worse than no canary.

set -uo pipefail
cd "$(dirname "$0")/.."

RED=$'\033[31m'; GREEN=$'\033[32m'; DIM=$'\033[2m'; OFF=$'\033[0m'

# Modified TRACKED files only. An untracked file is not at risk from
# `git checkout --` and refusing over one would mean this script could never
# be run in the commit that adds it.
dirty=$(git status --porcelain --untracked-files=no)
if [ -n "$dirty" ]; then
  echo "${RED}refusing to run on a dirty tree.${OFF}" >&2
  echo "This script breaks files on purpose and restores them with git checkout," >&2
  echo "which would throw away uncommitted work. Commit or stash first." >&2
  printf '%s\n' "$dirty" >&2
  exit 2
fi

# ONE AT A TIME, and this is not politeness.
#
# Two instances of this script race: one mutates a file while the other
# restores it, so the first one's gate run sees a clean tree and reports the
# guard as blind. That happened - guards 56 and 57 were both reported dead when
# both were fine - and it is the worst failure this script can have, because
# the conclusion "your guard does not work" is the one thing it exists to say
# and the one thing nobody double-checks.
# Through git rather than a literal .git/: in a worktree .git is a FILE that
# points at the real directory, and a lock that cannot be created reads as
# "another canary is running" - which is exactly what happened the first
# time this ran in one.
LOCK="$(git rev-parse --git-dir)/yosemite-guard-canary.lock"
if ! (set -o noclobber; echo "$$" > "$LOCK") 2>/dev/null; then
  echo "${RED}another guard-canary is already running${OFF} (pid $(cat "$LOCK" 2>/dev/null))." >&2
  echo "Two instances mutate and restore the same files and report working guards as blind." >&2
  echo "Wait for it, or remove $LOCK if you are sure it died." >&2
  exit 2
fi

TOUCHED=""
CREATED=""
restore() {
  for f in $TOUCHED; do git checkout -- "$f" 2>/dev/null || true; done
  for f in $CREATED; do rm -f "$f"; done
  TOUCHED=""
  CREATED=""
  rm -f "$LOCK"
}
trap restore EXIT INT TERM

WANT="$*"

# WHICH GATE. The two scripts are mirrors (guard 10 holds their headings
# together), and for a season only one of them was ever proved able to fail:
# every case here shelled out to check.sh, and guard 65 reads check.sh's
# headings. So the gate that runs on Windows - the one the author runs before
# every commit, and the only one many rounds ever see - was the half with no
# canary at all. Mirrored wording is not mirrored behaviour: the review found
# fifteen clauses that differ in what they actually check.
#
#     scripts/guard-canary.sh                 # the bash gate, as always
#     GATE=ps1 scripts/guard-canary.sh        # the PowerShell one
#     GATE=both scripts/guard-canary.sh 57    # one case against both
#
# `both` is the honest default before a release and far too slow for a loop:
# a PowerShell gate run is seconds where bash is tenths, times thirty-odd.
GATE="${GATE:-sh}"
case "$GATE" in
  sh|ps1|both) ;;
  *) echo "GATE must be sh, ps1 or both (got '$GATE')"; exit 2 ;;
esac

# Every gate this run judges by. A case fails if EITHER stays green: a guard
# only one mirror enforces is a guard half the rounds do not have.
gates() {
  case "$GATE" in
    sh) echo "sh" ;;
    ps1) echo "ps1" ;;
    both) echo "sh ps1" ;;
  esac
}

# Run one gate's guards. Output is what it said; the exit code is its own.
run_gate() {
  case "$1" in
    sh) bash scripts/check.sh --guards 2>&1 ;;
    # pwsh first: it is what a Linux runner has, and what a Windows box with
    # PowerShell 7 should be using anyway. `powershell` is the 5.1 fallback
    # every Windows box still has.
    ps1)
      if command -v pwsh >/dev/null 2>&1; then
        pwsh -NoProfile -ExecutionPolicy Bypass -File scripts/check.ps1 -Guards 2>&1
      else
        powershell -NoProfile -ExecutionPolicy Bypass -File scripts/check.ps1 -Guards 2>&1
      fi
      ;;
  esac
}

passed=0
failed=0
skipped=0

# Run the gate and answer: did it fail, and did it say the right thing?
#
# `--guards` only. The canary is about whether a guard FIRES, and compiling the
# app sixteen times to find that out would make this a thing nobody runs.
expect_guard() {
  local num="$1" file="$2" note="$3" expect="$4" only="${5:-}"
  local out rc g label
  for g in $(gates); do
    # A one-gate case (guard 18) is not judged by the other gate at all.
    [ -z "$only" ] || [ "$g" = "$only" ] || continue
    out=$(run_gate "$g")
    rc=$?
    # Named per gate when there is more than one, so a case that fires in bash
    # and not in PowerShell says which half is missing rather than just "no".
    label="$note"
    [ "$GATE" = "both" ] && label="$note [$g]"
    judge "$num" "$label" "$expect" "$out" "$rc"
  done
  git checkout -- "$file" 2>/dev/null || true
  TOUCHED=""
}

# The verdict, shared by the edit-a-file and the create-a-file cases.
judge() {
  local num="$1" note="$2" expect="$3" out="$4" rc="$5"
  if [ "$rc" -eq 0 ]; then
    echo "${RED}FAIL${OFF} guard $num did not fire — $note"
    echo "${DIM}      the mutation was applied and the gate stayed green, so this guard"
    echo "      is not covering what it claims to cover.${OFF}"
    failed=$((failed + 1))
    return
  fi
  # Fired, but was it OURS? Matched on a fragment of the guard's own message,
  # not on its number: guard messages do not carry their number, and greping
  # for one silently matched nothing — which made every case here look broken
  # when only the harness was. A different guard firing means the mutation hit
  # the wrong thing, and counting that as a pass is how a canary comes to
  # certify a guard it never exercised.
  if ! grep -qF "$expect" <<<"$out"; then
    echo "${RED}FAIL${OFF} guard $num — the gate failed, but not with this guard's message"
    echo "${DIM}      expected to see: $expect"
    echo "$(printf '%s\n' "$out" | tail -3 | sed 's/^/      /')${OFF}"
    failed=$((failed + 1))
    return
  fi
  echo "${GREEN} ok ${OFF} guard $num fires — $note"
  passed=$((passed + 1))
}

# A case that CREATES a file rather than editing one. `git checkout --`
# cannot undo a new file, so this removes it itself, and "did the mutation
# land" is simply "does the file exist now".
canary_new() {
  local num="$1" file="$2" note="$3" expect="$4" content="$5"
  if [ -n "$WANT" ]; then
    case " $WANT " in *" $num "*) ;; *) skipped=$((skipped + 1)); return ;; esac
  fi
  if [ -e "$file" ]; then
    echo "${RED}FAIL${OFF} guard $num — $file already exists, so creating it proves nothing"
    failed=$((failed + 1))
    return
  fi
  CREATED="$file"
  printf "%s
" "$content" > "$file"
  local out rc g label
  for g in $(gates); do
    out=$(run_gate "$g")
    rc=$?
    label="$note"
    [ "$GATE" = "both" ] && label="$note [$g]"
    judge "$num" "$label" "$expect" "$out" "$rc"
  done
  rm -f "$file"
  CREATED=""
}

# One case. `mutate` breaks $file; `expect` is a fragment of the message the
# guard should answer with.
#
# A sixth argument, when given, is the ONE gate the case is judged by (sh or
# ps1). Only guard 18 needs it: each gate syntax-checks the OTHER script, so
# its bash half can fire only in check.sh and its PowerShell half only in
# check.ps1 - a check.ps1 that does not parse cannot run its own gate at all,
# and PowerShell exits 0 having run nothing.
canary() {
  local num="$1" file="$2" note="$3" expect="$4" mutate="$5" only="${6:-}"
  if [ -n "$WANT" ]; then
    case " $WANT " in *" $num "*) ;; *) skipped=$((skipped + 1)); return ;; esac
  fi
  if [ -n "$only" ]; then
    case " $(gates) " in
      *" $only "*) ;;
      *) echo "${DIM} --  guard $num - $note: judged by the $only gate only, and this run is GATE=$GATE${OFF}"
         skipped=$((skipped + 1)); return ;;
    esac
  fi
  if [ ! -f "$file" ]; then
    echo "${RED}FAIL${OFF} guard $num — $file is gone, so the canary cannot mutate it"
    failed=$((failed + 1))
    return
  fi
  TOUCHED="$file"
  eval "$mutate"
  # THE MUTATION MUST HAVE LANDED. Without this check a pattern that quietly
  # matched nothing — a CRLF working tree defeating a \n in the regex, say —
  # reads as "the guard did not fire", which is the exact conclusion this
  # script exists to draw correctly. A canary that cannot tell a blind guard
  # from a missed edit is a canary that will one day retire a working guard.
  if git diff --quiet -- "$file"; then
    echo "${RED}FAIL${OFF} guard $num — the mutation did not change $file"
    echo "${DIM}      Nothing was tested. Fix the mutation in this file, not the guard.${OFF}"
    failed=$((failed + 1))
    TOUCHED=""
    return
  fi
  expect_guard "$num" "$file" "$note" "$expect" "$only"
}

KIDSRV=hub/src/main/kotlin/io/yosemitekids/hub/HubKidServer.kt
STAMP=core/src/main/kotlin/io/yosemitekids/app/data/ConfigStamp.kt
HUBSRV=hub/src/main/kotlin/io/yosemitekids/hub/HubServer.kt
# Where both faces baseline headers live since 1.12.0, which is where a CORS
# header would be added if anyone ever added one.
HUBHTTP=hub/src/main/kotlin/io/yosemitekids/hub/HubHttp.kt
KIDPAGE=hub/src/main/resources/web/kid.html
CONSOLE=hub/src/main/resources/web/index.html
ARCH=docs/ARCHITECTURE.md
PROBE=app/src/test/java/io/yosemitekids/app/SingleChannelProbeTest.kt
# What was Pairing.kt until ROADMAP 10.8 split it: the device's server, the
# phone's client, and the first-admin window.
LANSRV=app/src/main/java/io/yosemitekids/app/data/LanServer.kt
LANCLI=app/src/main/java/io/yosemitekids/app/data/LanClient.kt
PAIRWIN=app/src/main/java/io/yosemitekids/app/data/PairingWindow.kt
CHANIDX=crawl/src/main/kotlin/io/yosemitekids/app/data/ChannelIndex.kt
HOMESTATE=app/src/main/java/io/yosemitekids/app/ui/HomeState.kt
HOMESCREENS=app/src/main/java/io/yosemitekids/app/ui/HomeScreens.kt
TILES=app/src/main/java/io/yosemitekids/app/ui/Tiles.kt
CHUNKER=crawl/src/main/kotlin/io/yosemitekids/app/data/StreamChunker.kt
GRID=app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt
INDEX=docs/GUARDS.md
CANARY=scripts/guard-canary.sh
APP=app/src/main/java/io/yosemitekids/app/YosemiteKidsApp.kt
SETTINGS=core/src/main/kotlin/io/yosemitekids/app/data/SettingsSurface.kt
KIDSURF=core/src/main/kotlin/io/yosemitekids/app/ui/KidSurface.kt
SAFETEXT=core/src/main/kotlin/io/yosemitekids/app/data/SafeText.kt
HUBWEB=hub/src/main/kotlin/io/yosemitekids/hub/HubWeb.kt
HUBPOLICY=hub/src/main/kotlin/io/yosemitekids/hub/HubPolicy.kt
WATCHMETER=hub/src/main/kotlin/io/yosemitekids/hub/HubWatchMeter.kt
MAINACT=app/src/main/java/io/yosemitekids/app/ui/MainActivity.kt
RAILS=app/src/main/java/io/yosemitekids/app/ui/PlaylistShelves.kt
HUBCRAWL=hub/src/main/kotlin/io/yosemitekids/hub/HubCrawl.kt
HUBTOKENS=hub/src/main/kotlin/io/yosemitekids/hub/HubTokens.kt
HUBBROWSERS=hub/src/main/kotlin/io/yosemitekids/hub/HubBrowsers.kt
# Built from parts so the doc-path guard in check.sh does not look for a plan
# file that exists only for the length of one canary run.
HTTP=crawl/src/main/kotlin/io/yosemitekids/app/data/Http.kt
BACKUP=app/src/main/res/xml/backup_rules.xml
EXTRACT=app/src/main/res/xml/data_extraction_rules.xml
# The registry of every store a device keeps, the AI key's store, and one
# ordinary store, for guard 9's door.
STORES=app/src/main/java/io/yosemitekids/app/data/DeviceStores.kt
SECRETSTORE=app/src/main/java/io/yosemitekids/app/data/SecretStore.kt
# The app's manifest, which names the two rule files (guard 9(h)).
APPMANIFEST=app/src/main/AndroidManifest.xml
# A device-side file with no business opening config.json, for guard 108(c).
BACKUPKT=app/src/main/java/io/yosemitekids/app/data/Backup.kt
NOTICES=app/src/main/java/io/yosemitekids/app/data/SyncNotices.kt
CONFIGSYNC=app/src/main/java/io/yosemitekids/app/data/ConfigSync.kt
GUARD=app/src/main/java/io/yosemitekids/app/data/SessionGuard.kt
VM=app/src/main/java/io/yosemitekids/app/ui/MainViewModel.kt
PLAYER=app/src/main/java/io/yosemitekids/app/ui/PlayerActivity.kt
WARM=app/src/main/java/io/yosemitekids/app/data/ContentWarm.kt
PICKER=app/src/main/java/io/yosemitekids/app/ui/ProfilePicker.kt
SETTINGSUI=app/src/main/java/io/yosemitekids/app/ui/Settings.kt
MERGE=core/src/main/kotlin/io/yosemitekids/app/data/ConfigMerge.kt
FORM=app/src/main/java/io/yosemitekids/app/ui/SettingsForm.kt
SWEEP=app/src/main/java/io/yosemitekids/app/data/CatalogueSweep.kt
LANSERVERS=app/src/main/java/io/yosemitekids/app/ui/LanServers.kt
HUBIMG=.github/workflows/hub-image.yml
DOCKERFILE=hub/Dockerfile
PLANFILE=docs/PLAN-canary
SYNCWORKER=app/src/main/java/io/yosemitekids/app/data/ConfigSyncWorker.kt
HUBSTREAM=hub/src/main/kotlin/io/yosemitekids/hub/HubStream.kt
HUBKIDHIST=hub/src/main/kotlin/io/yosemitekids/hub/HubKidHistory.kt
HUBSTORE=hub/src/main/kotlin/io/yosemitekids/hub/HubStore.kt
REORDER=app/src/main/java/io/yosemitekids/app/ui/Reorder.kt
RAIL=app/src/main/java/io/yosemitekids/app/ui/TvNavRail.kt
TIMELEFT=app/src/main/java/io/yosemitekids/app/ui/TimeLeft.kt
FORMFACTOR=app/src/main/java/io/yosemitekids/app/ui/FormFactor.kt
YOUSCREEN=app/src/main/java/io/yosemitekids/app/ui/YouScreen.kt
SCREEN=app/src/main/java/io/yosemitekids/app/ui/YosemiteScreen.kt
CHANSHELF=app/src/main/java/io/yosemitekids/app/ui/ChannelShelves.kt
WATCHSYNC=app/src/main/java/io/yosemitekids/app/data/WatchSync.kt
# Guards 1-55 (roadmap 10.16).
KIDSSETTINGS=app/src/main/java/io/yosemitekids/app/ui/KidsSettings.kt
ROADMAP=docs/ROADMAP.md
CHECKSH=scripts/check.sh
CHECKPS1=scripts/check.ps1
DOCKERIGNORE=.dockerignore
LANAPI=docs/LAN-API.md
CRAWLWORKER=app/src/main/java/io/yosemitekids/app/data/IndexCrawlWorker.kt
SW=hub/src/main/resources/web/sw.js
HUBMANIFEST=hub/src/main/resources/web/manifest.webmanifest
WHITELIST=core/src/main/kotlin/io/yosemitekids/app/data/Whitelist.kt
HOMESECTIONS=core/src/main/kotlin/io/yosemitekids/app/ui/HomeSections.kt
HOMESHELVES=app/src/main/java/io/yosemitekids/app/ui/HomeShelves.kt
TIMELEFT=app/src/main/java/io/yosemitekids/app/ui/TimeLeft.kt
HUBGRADLE=hub/build.gradle.kts
BUDGET=core/src/main/kotlin/io/yosemitekids/app/data/Budget.kt
LEDGER=core/src/main/kotlin/io/yosemitekids/app/data/UsageLedger.kt
USAGESYNC=app/src/main/java/io/yosemitekids/app/data/UsageSync.kt
YTREPO=crawl/src/main/kotlin/io/yosemitekids/app/data/YouTubeRepository.kt

echo "== breaking things on purpose, one at a time"

# Each case says which guard, which file, what the mutation means, a FRAGMENT
# of the message that guard must answer with, and the mutation itself.
#
# The fragment matters. Guard messages do not carry their own numbers, so an
# earlier version of this file grepped for "guard 61", matched nothing, and
# reported every working guard as broken. Matching the words the guard actually
# says is both stricter and honest about which guard fired.
#
# Mutations use sed line addresses rather than multi-line perl regexes on
# purpose: the working tree is CRLF on Windows, and a `\n` in a slurped regex
# silently matches nothing there — which the harness now catches, but which is
# better not to write in the first place.

# --- the older guards -------------------------------------------------
#
# This file started at guard 56, and guard 65 first demanded a case only from
# there upward. Everything below 56 had been negative-tested once, by hand, by
# whoever wrote it, and never since - and three had gone blind before the
# canary existed. Five came first because they protect the most: the hub's
# egress, the credential that must never reach a cloud backup, a grant landing
# on a device that was asleep, an unauthenticated device route, and a reply
# without its security headers. Roadmap 10.16 gave every other old guard its
# case and took guard 65's floor to 1.
#
# Those cases break text the guard itself pins (a route row, a header name, a
# declaration line), or append one line, so a rewrite of the file around them
# cannot quietly move the target away: the guard would have to change too.

canary 1 "$SETTINGSUI" \
  "a field the settings form writes that no group claims" \
  "no SettingsSurface group claims it" \
  'sed -i "/fun buildCurrentConfig(/a\            canaryField = sponsorSkip," "$SETTINGSUI"'

canary 2 "$KIDSSETTINGS" \
  "a settings section composable the manifest never heard of" \
  "is not in SettingsSurface. Add it" \
  'printf "\nfun CanarySection() {}\n" >> "$KIDSSETTINGS"'

canary 3 "$HUBWEB" \
  "a settings page the phone has and the hub does not serve" \
  "settings page and the hub serves none" \
  'sed -i "/HubPage(\"listing\", /d" "$HUBWEB"'

canary 4 "$CONFIGSYNC" \
  "the reconcile reaching back into the ViewModel" \
  "ConfigSync.kt reaches into the ViewModel" \
  'sed -i "1a import androidx.lifecycle.viewModelScope" "$CONFIGSYNC"'

canary 5 "$VM" \
  "a fourth place that announces an arrived config" \
  "is called outside ConfigSync.kt" \
  'printf "\nprivate val canaryArrival = { c: android.content.Context -> KidNotices.configChange(c, null, null) }\n" >> "$VM"'

canary 6 "$MAINACT" \
  "a worker nothing schedules" \
  "is never scheduled from MainActivity" \
  'sed -i "s/ContentWarmWorker\.schedule(/ContentWarmWorker.scheduleCanary(/" "$MAINACT"'

canary 7 "$HTTP" \
  "the hub allowed to reach something that is not YouTube" \
  "which is not one of YouTube's hosts" \
  'sed -i "s/\"ytimg.com\"/\"canary.example\"/" "$HTTP"'

# 7(g): the list checking the request as asked and no redirect after it.
canary 7 "$HTTP" \
  "the allow-list checking only the first hop" \
  "checks only the first hop" \
  'sed -i "s/[.]addNetworkInterceptor(HostAllowList)//" "$HTTP"'

# Built from two parts: guard 8 searches scripts/ as well, so an anchor
# written here whole would resolve against this very file and the guard
# would stay green.
canary 8 "$ROADMAP" \
  "a roadmap item pointing at code that is gone" \
  "which is gone from the codebase" \
  'printf "\n| §99 canary | \140%s%s\140 | code |\n" "canaryAnchorThat" "IsGone" >> "$ROADMAP"'

canary 9 "$BACKUP" \
  "the AI API key included in a cloud backup" \
  "backs up the AI API key store" \
  'sed -i "/<full-backup-content>/a\    <include domain=\"sharedpref\" path=\"secrets\" \/>" "$BACKUP"'

# 9(d) with the file name the sharedpref domain really takes (the old check
# matched only the bare name), in the API 31+ file's transfer block.
canary 9 "$EXTRACT" \
  "the AI API key's store included, as secrets_plain.xml, in a device-to-device transfer" \
  "backs up the AI API key store" \
  'sed -i "/<device-transfer>/a\        <include domain=\"sharedpref\" path=\"secrets_plain.xml\" \/>" "$EXTRACT"'

# 9(b): the plain fallback of the key decided as riding along.
canary 9 "$STORES" \
  "the AI key's plain fallback store marked as backed up" \
  "that is neither backed up nor carried by a transfer" \
  'sed -i "/val SECRETS_PLAIN = store(/s/backedUp = false, travels = false/backedUp = true, travels = true/" "$STORES"'

# 9(a): a row whose name is not on its first line, which the guard cannot read.
canary 9 "$STORES" \
  "a DeviceStores row the guard cannot read its decisions from" \
  "is not written on one line in the row shape" \
  'sed -i "s/store(\"diag\", Domain/store(DIAG_FILE, Domain/" "$STORES"'

# 9(c): the key kept under some other row, so the credential rows guard nothing.
canary 9 "$SECRETSTORE" \
  "the AI key's fallback opened through a row that rides" \
  "SecretStore no longer opens DeviceStores.SECRETS" \
  'sed -i "s/DeviceStores.SECRETS_PLAIN.prefs(appContext)/DeviceStores.SETTINGS.prefs(appContext)/" "$SECRETSTORE"'

# 9(c), the other half: both of the key's rows still opened, and a third beside
# them that rides. The guard used to ask only that the two names appear.
canary 9 "$SECRETSTORE" \
  "a row that rides opened beside the key's two" \
  "besides DeviceStores.SECRETS and DeviceStores.SECRETS_PLAIN" \
  'sed -i "\$a private fun canaryRow(c: android.content.Context) = DeviceStores.SETTINGS.prefs(c)" "$SECRETSTORE"'

# 9(d) with the include wrapped across two lines: the bash mirror read the XML
# line by line and passed it, while the PowerShell one read it whole.
canary 9 "$BACKUP" \
  "the AI API key included in a cloud backup by an element wrapped across two lines" \
  "backs up the AI API key store" \
  'sed -i -e "/<full-backup-content>/a\    <include domain=\"sharedpref\"" -e "/<full-backup-content>/a\        path=\"secrets.xml\" \/>" "$BACKUP"'

# 9(a): a file row and a folder row for one path under filesDir. Both open
# File(filesDir, name), so they are two backup decisions for one path.
canary 9 "$STORES" \
  "a folder row named for the file config.json" \
  "DeviceStores names a store twice" \
  'sed -i "s/store(\"video_cache\", Domain.DIR/store(\"config.json\", Domain.DIR/" "$STORES"'

# 9(e): the door. A store opened the old way is a store nobody decided about.
canary 9 "$NOTICES" \
  "a prefs file opened outside DeviceStores" \
  "is opened outside DeviceStores" \
  'sed -i "s/DeviceStores.SYNC_NOTICES.prefs(context)/context.applicationContext.getSharedPreferences(\"sync_notices\", Context.MODE_PRIVATE)/" "$NOTICES"'

# 9(g): the transfer block drifting from its rows: a store a row keeps home
# carried by a device-to-device transfer, once its exclude is gone.
canary 9 "$EXTRACT" \
  "a store kept home by its row carried by a device-to-device transfer" \
  "<device-transfer> does not say what DeviceStores decides" \
  'sed -i "/<device-transfer>/,/<\/device-transfer>/{/path=\"source_cache.xml\"/d}" "$EXTRACT"'

# 9(g): a row's decision changed and the rule files left as they were.
canary 9 "$STORES" \
  "the kid-to-store map decided as staying home while the rules still carry it" \
  "backup_rules.xml does not say what DeviceStores decides" \
  'sed -i "/val PROFILE_NS = store(/s/backedUp = true, travels = true/backedUp = false, travels = false/" "$STORES"'

# 9(g): a rule wrapped across two lines, which the set comparison would read past.
canary 9 "$BACKUP" \
  "a rule written across two lines" \
  "holds a rule that is not written in the one shape" \
  'sed -i "s|<include domain=\"file\" path=\"lists\" />|<include domain=\"file\"\n        path=\"lists\" />|" "$BACKUP"'

# 9(f): a per-kid prefs store decided as staying home, which the grammar cannot do.
canary 9 "$STORES" \
  "a kid's recent searches decided as never riding" \
  "cannot be left out" \
  'sed -i "/val SEARCH_HISTORY = store(/s/backedUp = true, travels = true/backedUp = false, travels = false/" "$STORES"'

# 9(f), the other half: a per-kid file at the files root decided as riding.
canary 9 "$STORES" \
  "Up next, at the files root, decided as riding" \
  "sits at the files root" \
  'sed -i "/val QUEUE = store(/s/backedUp = false, travels = false/backedUp = true, travels = true/" "$STORES"'

# 9(h): a custom backup agent, under which the rule files stop being the decision.
canary 9 "$APPMANIFEST" \
  "a custom backup agent named in the manifest" \
  "names a custom backup agent" \
  'sed -i "s|android:allowBackup=\"true\"|android:allowBackup=\"true\" android:backupAgent=\".Agent\"|" "$APPMANIFEST"'

canary 10 "$CHECKPS1" \
  "a guard heading in one mirror only" \
  "They are mirrors; add it to both" \
  'printf "\n# 999. A canary heading the bash gate does not have.\n" >> "$CHECKPS1"'

canary 11 "$CONSOLE" \
  "a hub page with no renderer behind its tab" \
  "with no renderer in index.html ROUTES" \
  'sed -i "s/listing: page/listingCanary: page/" "$CONSOLE"'

canary 12 "$VM" \
  "a ViewModel property declared below the init that reads it" \
  "must come after the last property declaration" \
  'printf "\n    val canaryBelowInit = 0\n" >> "$VM"'

canary 13 "$DOCKERIGNORE" \
  "a Dockerfile COPY source the build context leaves out" \
  "but .dockerignore does not allow it" \
  'sed -i "/^!crawl\/src$/d" "$DOCKERIGNORE"'

# A device route the LAN-API table does not have. Proves guard 14 reads
# LanServer.kt's routes at all: its bash loop passed over nothing, silently,
# the moment the file it named was renamed, which is what ROADMAP 10.8's
# split of Pairing.kt would have done to it. The literal is both the old
# `path == "/x"` spelling and the LanServer.Route entry's.
canary 14 "$LANSRV" \
  "a device route with no row in the LAN-API table" \
  "docs/LAN-API.md has no row for it" \
  'sed -i "s/\"\/check-updates\"/\"\/zz-canary-route\"/" "$LANSRV"'

# The other half of guard 14: the route is still answered and its table row
# is what went missing.
canary 14 "$LANAPI" \
  "a device route whose LAN-API row was deleted" \
  "docs/LAN-API.md has no row for it" \
  'sed -i "/^| .GET \/looks. /d" "$LANAPI"'

canary 15 "$SETTINGSUI" \
  "the form's baseline adopted outside adopt()" \
  "Settings.kt assigns baseline in" \
  'sed -i "s/^\( *\)baseline = .*/&\n\1baseline = canaryStale/" "$SETTINGSUI"'

canary 16 "$GUARD" \
  "a second reader of the legacy bonus store" \
  "Sum the two stores in bonusMs()" \
  'printf "\nprivate fun canaryBonus(p: android.content.SharedPreferences) = p.getLong(\"bonusMs\", 0L)\n" >> "$GUARD"'

canary 17 "$CRAWLWORKER" \
  "the crawl worker growing a loop of its own" \
  "the app defines its own PAGES_PER_RUN" \
  'printf "\nprivate const val PAGES_PER_RUN = 12\n" >> "$CRAWLWORKER"'

# Guard 18 is each gate syntax-checking the OTHER script, so each half is
# judged by the one gate that holds it (the sixth argument). The bash half
# asks PowerShell to parse check.ps1 and is a no-op where there is none, so
# there it is skipped out loud rather than reported blind.
if command -v pwsh >/dev/null 2>&1 || command -v powershell >/dev/null 2>&1; then
canary 18 "$CHECKPS1" \
  "the PowerShell gate left unparseable, which exits 0 having run nothing" \
  "scripts/check.ps1 does not parse" \
  'printf "\nif (\n" >> "$CHECKPS1"' sh
else
  case " ${WANT:-18} " in *" 18 "*) echo "${DIM} --  guard 18, bash half: no PowerShell here to parse check.ps1, skipped${OFF}" ;; esac
  skipped=$((skipped + 1))
fi
canary 18 "$CHECKSH" \
  "the bash gate left unparseable" \
  "scripts/check.sh does not parse (bash -n)" \
  'printf "\nif true; then\n" >> "$CHECKSH"' ps1

canary 19 "$SW" \
  "the service worker caching the family's config" \
  "the hub's service worker caches /api/state" \
  'sed -i "/^var SHELL = \[/a\  \"/api/state\"," "$SW"'

canary 20 "$HUBMANIFEST" \
  "an icon the manifest names and the hub does not serve" \
  "and HubServer serves no such route" \
  'sed -i "s|\"/icon-192.png\"|\"/icon-canary.png\"|" "$HUBMANIFEST"'

canary 21 "$CONFIGSYNC" \
  "a grant that never lands on the device that was asleep" \
  "no longer applies the config's grants on arrival" \
  'sed -i "s/guard.applyGrants(/guard.applyGrantsCanary(/" "$CONFIGSYNC"'

canary 22 "$HUBSRV" \
  "a device route the hub answers with the admin page" \
  "nor names it in HubServer.DEVICE_ONLY" \
  'sed -i "s/\"\/looks\"/\"\/looks-canary\"/" "$HUBSRV"'

canary 23 "$CONSOLE" \
  "the browser minting an id" \
  "mints an id with Math.random" \
  'printf "\n<script>var canaryId = Math.random().toString(36);</script>\n" >> "$CONSOLE"'

canary 24 "$LANCLI" \
  "the device header spelled one way on the phone and another on the hub" \
  "no longer names \"X-Device-Id\". Both ends must spell it the same" \
  'sed -i "s/\"X-Device-Id\"/\"X-Device-Ident\"/g" "$LANCLI"'

canary 25 "$HUBWEB" \
  "a second spelling of the admin header, so a second gate" \
  "(must be exactly once, in adminGate)" \
  'printf "\nprivate const val CANARY_HEADER = \"X-Admin-Token\"\n" >> "$HUBWEB"'

# 25(c): the secret printed where every container log keeps it.
canary 25 "$HUBWEB" \
  "the hub printing a password into the container log" \
  "the hub prints something on a line naming a password or secret" \
  'printf "\nprivate fun canaryBoot(password: String) = println(\"password: \" + password)\n" >> "$HUBWEB"'

canary 26 "$WHITELIST" \
  "a config field neither face can set" \
  "is claimed by 0 control and exempted 0 times in SettingsSurface" \
  'sed -i "/^data class Limits(/a\    val canaryLeaf: Int = 0," "$WHITELIST"'

# The record walk - sections, faces, the why - is the part most able to go
# blind without saying so; this exercises all of it on a control whose
# writes = clause (a) pins.
canary 26 "$SETTINGS" \
  "a control made one-face with no reason recorded" \
  "is PHONE-only with a blank why" \
  'sed -i "s/writes = \"autoplayNext\"/where = Where.PHONE, writes = \"autoplayNext\"/" "$SETTINGS"'

canary 27 "$HUBWEB" \
  "the hub reading the container's calendar" \
  "names LocalDate. The container's clock is UTC and the family's is not" \
  'printf "\nprivate val canaryToday = java.time.LocalDate.of(2026, 1, 1)\n" >> "$HUBWEB"'

# 27(b): a zone guessed, which is wrong for every family not in it.
canary 27 "$HUBWEB" \
  "the hub guessing a zone instead of reading the family's" \
  "the hub names a time zone that did not come from the family's config" \
  'printf "\nprivate val canaryZone = java.time.ZoneId.of(\"UTC\")\n" >> "$HUBWEB"'

canary 28 "$HUBWEB" \
  "a second spelling of the backup envelope" \
  "the backup envelope's \"yosemite-kids-backup\" is spelled out in" \
  'printf "\nprivate const val CANARY_KIND = \"yosemite-kids-backup\"\n" >> "$HUBWEB"'

canary 29 "$HUBSRV" \
  "a device route open to every peer on the LAN" \
  "without calling authorised(ex)" \
  'sed -i "s/if (!authorised(ex)) return/if (!authorisedCanary(ex)) return/" "$HUBSRV"'

canary 30 "$LANAPI" \
  "a hub route with no row in the hub's table" \
  "docs/LAN-API.md's hub section has no row for it" \
  'sed -i "/^| .POST \/recovery. /d" "$LANAPI"'

canary 31 "$MAINACT" \
  "the form factor asked for a second time" \
  "the form factor is detected somewhere new" \
  'printf "\nprivate val canaryTv = android.content.res.Configuration.UI_MODE_TYPE_TELEVISION\n" >> "$MAINACT"'

canary 32 "$TILES" \
  "a leaf reading the form factor instead of taking it" \
  "LocalFormFactor.current is read outside a default-parameter expression" \
  'printf "\nprivate fun canaryFormFactor() = LocalFormFactor.current\n" >> "$TILES"'

canary 33 "$HOMESECTIONS" \
  "a shelf id no home can draw" \
  "HomeShelf.CANARY is not in HOME_SHELVES" \
  'sed -i "/^object HomeShelf {/a\    const val CANARY = \"canary\"" "$HOMESECTIONS"'

canary 34 "$TIMELEFT" \
  "the 1 Hz chrome re-reading the guard that writes prefs" \
  "TimeLeft.kt reads SessionGuard" \
  'printf "\nprivate fun canaryReread(g: SessionGuard) = g.remainingAll()\n" >> "$TIMELEFT"'

canary 35 "$RAIL" \
  "the rail watching its ancestor instead of its own children" \
  "TvNavRail.kt writes .focusGroup().onFocusChanged" \
  'sed -i "s/\.onFocusChanged {/.focusGroup().onFocusChanged {/" "$RAIL"'

canary 36 "$TILES" \
  "a colour literal on a kid's card" \
  "colour literal on a kid-facing screen in Tiles.kt" \
  'printf "\nprivate val canaryInk = Color(0xFFFF00AA)\n" >> "$TILES"'

canary 37 "$PLAYER" \
  "a focus modifier taking the d-pad from the player's cursor" \
  "a focus modifier in the player" \
  'printf "\nprivate val canaryFocus = Modifier.focusable()\n" >> "$PLAYER"'

canary 38 "$STAMP" \
  "a unit the stamper mints and the merge never decides" \
  "and nothing in ConfigMerge.merge decides it" \
  'sed -i "/^object ConfigStamp {/a\    fun canaryUnit(id: String) = \"canary|\" + id" "$STAMP"'

canary 39 "$HUBGRADLE" \
  "the hub advertising a version that is not the release" \
  "Set hubVersion in hub/build.gradle.kts to" \
  'sed -i "s/^val hubVersion = \"/val hubVersion = \"0./" "$HUBGRADLE"'

canary 40 "$SW" \
  "the service worker evicting caches it does not own" \
  "deletes caches it does not own" \
  'sed -i "s/ && k\.indexOf(PREFIX) === 0//" "$SW"'

canary 41 "$HUBSRV" \
  "a console reply that carries no security headers" \
  "of them call securityHeaders(ex)" \
  'sed -i "0,/securityHeaders(ex)/s//securityHeadersCanary(ex)/" "$HUBSRV"'

canary 42 "$HUBWEB" \
  "a browser's pinned ranks stored as sent" \
  "no longer stores normalisedPins(current, next)" \
  'sed -i "s/pins = normalisedPins(current, next)/pins = next.pins/" "$HUBWEB"'

canary 43 "$BUDGET" \
  "a second spelling of a family day in :core" \
  "In :core it belongs in" \
  'printf "\nprivate val canaryDay = java.time.LocalDate.of(2026, 1, 1)\n" >> "$BUDGET"'

canary 44 "$LEDGER" \
  "the ledger's join taking a clock in disguise" \
  "UsageLedger.merge is no longer" \
  'sed -i "s/fun merge(a: Ledger, b: Ledger): Ledger/fun merge(a: Ledger, b: Ledger, today: String): Ledger/" "$LEDGER"'

canary 45 "$GUARD" \
  "a second reader of the raw daily tally" \
  "reads dailyWatchedMs in" \
  'printf "\nprivate fun canaryTally(p: android.content.SharedPreferences) = p.getLong(\"dailyWatchedMs\", 0L)\n" >> "$GUARD"'

# The defect guard 46(d) was extended for, put back: autoplay's candidates
# filtered by the block half alone. `filter.passes(v)` is channelCandidates'
# and nobody else's (Similar's reads `filter.passes(it)`), so only that line
# changes.
canary 46 "$PLAYER" \
  "autoplay filtered by blocks alone, the way it was before KidFilter" \
  "decides what a kid sees without KidFilter" \
  'sed -i "s/filter.passes(v)/familyConfig?.isBlockedFor(v.videoId, gateProfileId) != true/" "$PLAYER"'

# And clause (c): the length rule spelled out in the ViewModel again. A fun,
# not a property, so guard 12's "every property above the init" stays quiet.
canary 46 "$VM" \
  "the length rule spelled out again in the ViewModel" \
  "a row rule spelled outside KidFilter" \
  'sed -i "/private fun kidFilter(): KidFilter/i\    private fun canaryShort(v: Video) = v.durationSeconds in 1 until 60L" "$VM"'

# Clause (d)'s exemption is the cast handler's one call, not the whole file:
# a second half-filter in MainActivity, the kid's own home activity.
canary 46 "$MAINACT" \
  "a second blocks-only filter hiding in the file the cast handler lives in" \
  "46(d) exempts only the cast handler's one" \
  'sed -i "/^class MainActivity/i\private fun canaryHalf(c: io.yosemitekids.app.data.Whitelist, v: String) = c.isBlockedFor(v, null)" "$MAINACT"'

# Clause (e): the player stops filtering and its import stays behind. Every
# mention outside the import is renamed, comments included, so only an
# import line still names KidFilter - which names it and filters nothing.
canary 46 "$PLAYER" \
  "the player filtering nothing, with only its import left naming KidFilter" \
  "no longer names KidFilter" \
  'sed -i "/^import /!s/KidFilter/KidFiltre/g" "$PLAYER"'


canary 47 "$HOMESHELVES" \
  "a copy of the shelf model kept in :app" \
  "the shelf model is being declared in :app as well as :core" \
  'printf "\nobject HomeShelf { const val CANARY = \"canary\" }\n" >> "$HOMESHELVES"'

canary_new 48 "hub/src/main/resources/web/kid-tokens.css" \
  "a hand-written copy of the generated palette" \
  "a stylesheet is checked in under hub/src" \
  "/* canary */"

canary 49 "$GUARD" \
  "a second answer to whether a kid shares a budget" \
  "a budget scope is compared against BUDGET_SCOPE_SHARED outside" \
  'printf "\nprivate fun canaryShared(l: Limits) = l.budgetScope == BUDGET_SCOPE_SHARED\n" >> "$GUARD"'

# 49(c): a ledger cell authored from the shared total, so the budget
# consumes itself.
canary 49 "$USAGESYNC" \
  "a ledger cell authored from the shared total, a budget that eats itself" \
  "authors a watch-ledger cell and also reads the SHARED total" \
  'sed -i "s/\.ownWatchedTodayMin()/.watchedTodayMin()/" "$USAGESYNC"'

# SessionGuard asks ScreenTime for the week now and has no isWeekend of its
# own, so the second weekend test goes in beside the one function that
# names the week.
canary 50 "$GUARD" \
  "the day's allowance worked out a second time" \
  "computed outside Budget.kt" \
  'sed -i "/    private fun week(now: Long)/i\    private val canaryWeekend = Calendar.SATURDAY" "$GUARD"'


canary 51 "$GUARD" \
  "the phone writing its own words for a rule the hub already has words for" \
  "writes its own kid-facing sentences" \
  'sed -i "s/return KidWords.breakStarting()/return \"Time for a break, canary watching\"/" "$GUARD"'

# 51(c): a kid face spelling time left for itself, beside the pill that
# says it through KidWords.timeLeft.
canary 51 "$TILES" \
  "a kid face spelling time left itself" \
  "spells time left itself" \
  'sed -i "/^internal fun TimeChip(/i private val canaryPillWords = \"3 min left\"" "$TILES"'


canary 52 "$YTREPO" \
  "a channel's description reaching a child unstripped" \
  "has not been through SafeText.forKids" \
  'sed -i "0,/about = SafeText\.forKids(/s//about = (/" "$YTREPO"'

canary 62 "$VM" \
  "the phone describing a kid shelf without the manifest" \
  "reads KidSurface" \
  'sed -i "s/KidSurface/ShelfCatalogueCanary/g" "$VM"'


canary 53 "$CONFIGSYNC" \
  "a second key derivation, at a cost of its own" \
  "a key derivation outside Pbkdf2" \
  'sed -i "1a import javax.crypto.SecretKeyFactory\nprivate val canaryKdf = SecretKeyFactory.getInstance(\"PBKDF2WithHmacSHA1\")" "$CONFIGSYNC"'


canary 55 "$PLAYER" \
  "the door into the little window no longer asking first" \
  "no longer asks pipEligible()" \
  'sed -i "/private fun enterPip()/,/^    }/ s/pipEligible()/canaryAlwaysEligible()/" "$PLAYER"'

canary 56 "$CHUNKER" \
  "a second copy of the range arithmetic" \
  "wanted exactly one" \
  'printf "\nobject StreamChunker { /* canary */ }\n" >> "$CHUNKER"'

canary 57 "$KIDSRV" \
  "an unreviewed route under /kid" \
  "Adding one is a decision" \
  'sed -i "/createContext(\"\/kid\/whoami\")/i\        s.createContext(\"\/kid\/canary9\") { ex -> guarded(ex) { whoami(ex) } }" "$KIDSRV"'

canary 57 "$HUBSRV" \
  "a kid path registered from the console side" \
  "registered from HubServer" \
  'sed -i "/createContext(\"\/login\")/i\        s.createContext(\"\/kid\/canary9\") { ex -> guarded(ex) { login(ex) } }" "$HUBSRV"'

canary 58 "$HUBHTTP" \
  "a CORS header letting another site read a kid reply" \
  "the hub sets a CORS header" \
  'sed -i "/X-Content-Type-Options/i\        ex.responseHeaders.add(\"Access-Control-Allow-Origin\", \"*\")" "$HUBHTTP"'

canary 59 "$KIDSRV" \
  "the kid throttle sharing the parents bucket" \
  "has no RateWindow of its own" \
  'sed -i "s/RateWindow(MAX_CLAIMS_PER_WINDOW/RateWindowCanary(MAX_CLAIMS_PER_WINDOW/" "$KIDSRV"'

canary 59 "$HUBSRV" \
  "the parents session becoming a cookie again" \
  "sets or reads a cookie" \
  'sed -i "/private fun logout(ex: HttpExchange)/a\        ex.responseHeaders.add(\"Set-Cookie\", \"canary=1\")" "$HUBSRV"'

canary 59 "$KIDSRV" \
  "the kid cookie losing its /kid/ path scope" \
  "scoped to Path=" \
  'sed -i "s/Path=\$KID_PATH\/; Max-Age=/Path=\/; Max-Age=/" "$KIDSRV"'

canary 60 "$KIDSRV" \
  "a kid route that does not resolve the claim cookie" \
  "does not call watching(ex)" \
  'sed -i "/private fun you(ex: HttpExchange)/,/^    }$/ s/val browser = watching(ex) ?: return/val browser = browsers.any()/" "$KIDSRV"'

canary 61 "$KIDPAGE" \
  "the page deciding what a child may see" \
  "filters, sorts or caps something" \
  'printf "\n<script>var canary = [].filter(function(x){return x;});</script>\n" >> "$KIDPAGE"'

canary 61 "$KIDPAGE" \
  "a colour written into the page" \
  "the kid page names a colour" \
  'printf "\n<style>.canary { color: #ff00aa; }</style>\n" >> "$KIDPAGE"'

canary 61 "$KIDPAGE" \
  "the kid page timing its beat with a number of its own" \
  "beats at a cadence of its own" \
  'sed -i "s/}, beatMs());/}, 20000);/" "$KIDPAGE"'

canary 62 "$HOMESTATE" \
  "a kid screen nobody decided about" \
  "it must be exactly one" \
  'sed -i "/^    data object Home : Screen/i\    data object CanaryScreen : Screen" "$HOMESTATE"'

canary 63 "$KIDPAGE" \
  "a card geometry number written twice" \
  "bare length in card geometry" \
  'sed -i "/^  \.card {/a\    margin-top: 7px;" "$KIDPAGE"'

canary 63 "$TILES" \
  "the app drawing a card corner the browser cannot read" \
  "VideoCard writes a bare corner radius" \
  'sed -i "s/RoundedCornerShape(KidGeometry.CARD_RADIUS.dp)/RoundedCornerShape(11.dp)/" "$TILES"'

canary 63 "$KIDPAGE" \
  "a picker face sized by hand" \
  "bare length in card geometry" \
  'sed -i "/^  \.who-face {/a\    width: 96px;" "$KIDPAGE"'

canary 63 "$KIDPAGE" \
  "a breakpoint written in the page" \
  "sets a breakpoint of its own" \
  'sed -i "/^<\/style>/i\  @media (min-width: 700px) { .grid { gap: 0; } }" "$KIDPAGE"'

canary 63 "$KIDPAGE" \
  "a role the stylesheet carries that the page never draws" \
  "the page never draws it" \
  'sed -i "s/var(--yk-watched)/var(--yk-on-surface-variant)/" "$KIDPAGE"'

canary 63 "$GRID" \
  "a finished card dimmed by a number of its own" \
  "dimmed by a number of its own" \
  'sed -i "s/cardDim(finished, focused)/if (finished \&\& !focused) 0.5f else 1f/" "$GRID"'

canary 64 "$GRID" \
  "the grid forgetting whether the child scrolled" \
  "VideoGrid lost childScrolled" \
  'sed -i "s/childScrolled/scrolledCanary/g" "$GRID"'

# Editing this very file while it runs is safe on purpose: sed -i writes a
# new file and renames it over the old one, and the bash that is running
# keeps reading the inode it opened. git checkout restores the same way.
canary 65 "$CANARY" \
  "a guard with no canary case" \
  "has no case in scripts/guard-canary.sh" \
  'sed -i "s/^canary 64 /canary 640 /" "$CANARY"'

# The floor is 1 now: an old guard losing its only case fails too, which the
# case above (a guard from 56 up) could never show.
canary 65 "$CANARY" \
  "an old guard losing its only case, now that the floor is 1" \
  "guard 1 has no case in scripts/guard-canary.sh" \
  'sed -i "s/^canary 1 /canary 1000 /" "$CANARY"'

canary_new 66 "$PLANFILE.md" \
  "a finished plan left beside the live docs" \
  "sits in docs/ beside the live documents" \
  "# canary"

canary 67 "$INDEX" \
  "the guard index falling behind the guards" \
  "is behind the guards" \
  'printf "| 999 | canary | - | - |\n" >> "$INDEX"'

canary 68 "$APP" \
  "a warning logged past the diagnostic ring" \
  "past the diagnostic ring" \
  'sed -i "/Diag.install(this)/a\        android.util.Log.w(\"YosemiteKids\", \"canary\")" "$APP"'

canary 62 "$KIDSURF" \
  "a surface the television skips with no reason" \
  "not drawn on the television and say nothing" \
  'sed -i "s/tvWhy = \"Reached from the rail/onTv = false, tvWhyX = \"Reached from the rail/" "$KIDSURF"'

# The clause this case proves was scaffolding for a year of surfaces: it
# grepped for every rule name and threw the answer away. Eleven surfaces are
# drawn in a browser now, so a rule still stranded in :app is a page the hub
# cannot build - and the manifest was the only thing claiming it could.
canary 62 "$KIDSURF" \
  "a drawn surface decided by a rule the hub cannot reach" \
  "no fun/val called forKidsCanary exists in :core or :crawl" \
  'sed -i "s/listOf(\"SafeText.forKids\",/listOf(\"SafeText.forKidsCanary\",/" "$KIDSURF"'

# 62(b) reads code, not comments: the day bar's only code mention of its
# surface id goes, and the page's comments still name it.
canary 62 "$KIDPAGE" \
  "a surface the page names only in a comment" \
  "KidSurface says \"time-today\" is drawn in a browser" \
  'sed -i "s/ data-surface=\"time-today\"//" "$KIDPAGE"'

# 62(d) finds declarations, not comments: the rule's only declaration becomes
# a comment that still spells it.
canary 62 "$SAFETEXT" \
  "a rule whose only declaration is commented out" \
  "no fun/val called forKids exists in :core or :crawl" \
  'sed -i "s/^    fun forKids(/    \/\/ fun forKids(/" "$SAFETEXT"'

canary 70 "$HUBWEB" \
  "a browser's row ranks taken as sent" \
  "HomeRows.withOrder" \
  'sed -i "s/homeRows = normalisedRows(current, next)/homeRows = next.homeRows/" "$HUBWEB"'

# 70(d): the phone resolving a parent-added row without the shared join, the
# shape that drew - and fetched - a playlist no visible channel listed.
canary 70 "$VM" \
  "the phone's parent-added row resolved without the fail-closed join" \
  "customRows no longer resolves" \
  'sed -i "s/HomeRows[.]rowSource(/HomeRows.rowSourceCanary(/" "$VM"'

# Each guard-69 case is scoped to one control's block, from its id line to the
# 16-space paren that closes it, so it changes that control and no other.
canary 69 "$SETTINGS" \
  "a setting the browser claims to honour and the hub never reads" \
  "reads .sponsorSkip" \
  'sed -i "/\"playback-sponsor-skip\"/,/^                )/s/honouredBy = listOf(FACE_PHONE, FACE_TV)/honouredBy = KID_FACES/" "$SETTINGS"'

canary 69 "$SETTINGS" \
  "a setting that says nothing about which kid faces obey it" \
  "declares no honouredBy" \
  'sed -i "/\"listening-rate\"/,/^                )/{/honouredBy = /d}" "$SETTINGS"'

canary 69 "$SETTINGS" \
  "a kid-facing setting filed as parent-only" \
  "is declared PARENT_ONLY, and the hub's kid path reads .pageSize" \
  'sed -i "/\"listing-page-size\"/,/^                )/s/honouredBy = KID_FACES/honouredBy = PARENT_ONLY, honourWhy = \"canary\"/" "$SETTINGS"'

# The row filter named through a class the hub never calls it on. KidReach.of
# is declared, and a bare of( is all over the kid path (FamilyDay.of too), so
# only the qualified Object.fn( check can tell.
canary 69 "$SETTINGS" \
  "a shared rule named through an object the hub never calls it on" \
  "nothing on the hub's kid path calls KidReach.of(" \
  'sed -i "s/listOf(\"KidFilter.of\")/listOf(\"KidReach.of\")/" "$SETTINGS"'

# An expression in honouredBy. It compiles and passes SettingsSurfaceTest,
# and the guard once read only its leading name - KID_FACES, every face, no
# gap - so the browser's gap went unprinted and the refusal never ran.
canary 69 "$SETTINGS" \
  "a face taken out of honouredBy by arithmetic the guard could not read" \
  "spells honouredBy as KID_FACES - FACE_WEB" \
  'sed -i "/\"listing-page-size\"/,/^                )/s/honouredBy = KID_FACES/honouredBy = KID_FACES - FACE_WEB/" "$SETTINGS"'

canary 71 "$RAILS" \
  "the playlist strip's placeholder in keys of its own" \
  "wanted key" \
  'sed -i "0,/key = \"pl:row\"/s//key = \"plc:row\"/" "$RAILS"'

canary 72 "$HUBCRAWL" \
  "the production hub crawling at a pace of its own" \
  "passes a pacingMs of its own" \
  'sed -i "s/                dropSource = crawler::dropSource,/                dropSource = crawler::dropSource, pacingMs = 0L,/" "$HUBCRAWL"'

# Comments out warmCaches' walk ALONE, inside a sed range from its signature
# to its closing brace: warmNew and the bare-tile pass keep theirs, which is
# exactly what a file-wide presence check stayed green on. Commented rather
# than renamed, so the text stays on a comment line: a check that read
# comments as code would stay green here too.
canary 72 "$VM" \
  "the home's page-1 warm walking without the paced loop while its other walks keep theirs" \
  "warms page 1 without WarmPace.walk" \
  'sed -i "/private suspend fun warmCaches(/,/^    }$/ s/^\( *\)WarmPace\.walk(/\1\/\/ WarmPace.walk(/" "$VM"'

canary 72 "$WARM" \
  "the background warm passing a cap of its own" \
  "a crawl caller sets its own pace" \
  'sed -i "s/WarmPace\.pick(known, /WarmPace.pick(known, perRun = 50, /" "$WARM"'

# The worker walking every known channel: still through WarmPace.walk, so
# only a check that asks for pick - the cap and the window - can see it.
canary 72 "$WARM" \
  "the background warm walking every channel it knows, with no cap and no window" \
  "no longer picks through WarmPace.pick" \
  'sed -i "s/WarmPace\.pick(known, { s -> cache\.ageMillis(s\.id, now) })/known/" "$WARM"'

# The hub's refresh renamed out of existence: the class still compiles in
# :crawl and every HubCrawl test builds its own, so only the guard can see a
# production tick that never asks for a finished channel's page 1.
canary 72 "$HUBCRAWL" \
  "the hub forgetting to refresh a finished channel's page 1" \
  "no longer refreshes the index" \
  'sed -i "s/RefreshRun\.run(/RefreshRun.skip(/" "$HUBCRAWL"'

canary 72 "$HUBCRAWL" \
  "the production hub built without its refresh" \
  "does not wire refreshOnce" \
  'sed -i "/refreshOnce = { crawler\.refreshOnce(it) },/d" "$HUBCRAWL"'

# The same hub, with the line kept and the extractor swapped for null: it
# compiles, and a clause that matched any assignment stayed green.
canary 72 "$HUBCRAWL" \
  "the production hub wiring a refresh of nothing" \
  "does not wire refreshOnce" \
  'sed -i "s/refreshOnce = { crawler\.refreshOnce(it) },/refreshOnce = null,/" "$HUBCRAWL"'

canary 73 "$KIDPAGE" \
  "the kid page forgetting to redraw the You tab after a heart" \
  "no longer redraws the You tab" \
  'sed -i "s/          if (state.view === \"you\") showTab(\"you\");/          \/\/ canary/" "$KIDPAGE"'


canary 74 "$CONSOLE" \
  "the parent console dropping the floor under a tap target" \
  "no longer declares a 44px floor" \
  'sed -i "s/min-height: 44px/min-height: 33px/" "$CONSOLE"'


canary 75 "$LANCLI" \
  "the phone reading a peer reply with no limit on it" \
  "unbounded body read in LanClient.kt" \
  'sed -i "s/if (resp.isSuccessful) resp.text() else null/if (resp.isSuccessful) resp.body?.string() else null/" "$LANCLI"'


canary 76 "$ARCH" \
  "the map losing the file a daily limit is decided in" \
  "does not name: Budget.kt" \
  'sed -i "s/Budget[.]kt/BudgetGone.kt/" "$ARCH"'


canary 77 "$PROBE" \
  "a live-YouTube test losing the marker every gate excludes it by" \
  "carries no LIVE-YOUTUBE marker" \
  'sed -i "s/LIVE-YOUTUBE/LIVE-SOMETHING/" "$PROBE"'


canary 78 "$CONSOLE" \
  "the console working out a day for itself again" \
  "reads the grant list" \
  'sed -i "s/var BONUS_PRESETS = /var canaryGrants = state.config.grants; var BONUS_PRESETS = /" "$CONSOLE"'

canary 79 "$STAMP" \
  "a daily limit the stamper stops noticing" \
  "is not compared by ConfigStamp.sameRules" \
  'sed -i "/a[.]weekendMinutes == b[.]weekendMinutes/d" "$STAMP"'

# The mirror half: the enforcer's copy written by something other than the
# wire's own serialiser, which is the shape the daily cap slipped through.
canary 79 "$GUARD" \
  "the enforcer's mirror written by a hand list again" \
  "SessionGuard.saveLimits no longer writes the mirror through ConfigJson.limitsMirror" \
  'sed -i "s/ConfigJson[.]limitsMirror(l)/l.toString()/" "$GUARD"'


canary 80 "$VM" \
  "the phone resolving its rules for no device in particular" \
  "resolves rules without saying which device it is" \
  'sed -i "s/sessionGuard.rulesFor(list, activeProfileId)/list.limitsFor(activeProfileId)/" "$VM"'

canary 81 "$CONFIGSYNC" \
  "a rule that lands with no screen up and never reaches the player" \
  "applyArrived no longer rewrites the enforcer's mirror" \
  'sed -i "s/guard[.]mirrorEveryKid()/guard.mirrorEveryKidCanary()/" "$CONFIGSYNC"'

canary 81 "$GUARD" \
  "a second writer of the mirror, around the one that reads fresh" \
  "SessionGuard.saveLimits is no longer private" \
  'sed -i "s/^    private fun saveLimits(/    fun saveLimits(/" "$GUARD"'

canary 82 "$LANCLI" \
  "a refused push logged with the device's name stripped out of it" \
  "has lost an interpolation" \
  'sed -i "s/ to [^ ]* was refused/ to  was refused/" "$LANCLI"'

# The continuation half: the literal sits on the line after its println(,
# which is the logic most likely to drift between the awk and the PowerShell.
canary 82 "$CHANIDX" \
  "the index quarantine line losing the file it kept, on a continuation line" \
  "has lost an interpolation" \
  'sed -i "s/kept it as [^ ]* and ordered/kept it as  and ordered/" "$CHANIDX"'

# The name is removed rather than turned into a superstring: attemptCanary(
# does not contain .attempt(, so both verify lines in the picker go uncounted.
canary 83 "$PICKER" \
  "the picker checking a kid's code and password without counting the guess" \
  "without counting the guess" \
  'sed -i "s/[.]attempt(/.attemptCanary(/g" "$PICKER"'

# The other clause: the direction PIN compared as text again, still inside
# the count, which is the shape the picker shipped with.
canary 83 "$PICKER" \
  "the picker comparing the direction PIN with == again" \
  "compares a direction PIN with == or !=" \
  'sed -i "s/directionPinMatches(profile[.]pin, entered)/profile.pin == entered/" "$PICKER"'

# The floor: the parent PIN's check renamed out of the scan's sight - what an
# IDE rename of SettingsStore.checkPin does to its one call site. Still inside
# attempt(), so only the floor can see the door is gone.
canary 83 "$SETTINGSUI" \
  "the parent PIN's check renamed so the scan no longer finds it" \
  "finds no code-line call matching" \
  'sed -i "s/settings[.]checkPin(pin)/settings.verifyPinCanary(pin)/" "$SETTINGSUI"'

# One screen-time engine: the browser's sitting moved by something other
# than it. Not HubPolicy's ScreenTime.decide any more: guard 69 now requires
# that call through honouredVia and runs first, so renaming it fails the gate
# with 69's message and never reaches 84's. No honouredVia names afterTick.
canary 84 "$WATCHMETER" \
  "the browser's sitting measured by a second engine again" \
  "HubWatchMeter no longer measures a browser's sitting through ScreenTime.afterTick" \
  'sed -i "s/ScreenTime[.]afterTick(/ScreenTimeCanary.afterTick(/" "$WATCHMETER"'

# The other half: a window tested beside the engine, on the device, which is
# exactly how SessionGuard and HubPolicy came to answer two different ways.
canary 84 "$GUARD" \
  "a bedtime tested beside the engine instead of inside it" \
  "a screen-time rule is evaluated outside ScreenTime" \
  'sed -i "/    private fun week(now: Long)/i\    private val canaryWindow = TimeWindows.activeAt(emptyList(), 1, 0)" "$GUARD"'

# A kid who is gone, resolved by a rule of the merge's own again. The exact
# call is renamed rather than wrapped, so no superstring of it survives.
canary 85 "$MERGE" \
  "the merge resolving a deleted kid by a rule of its own" \
  "resolves a kid list without KidRefs" \
  'sed -i "s/KidRefs[.]scrub(/KidRefz.scrub(/" "$MERGE"'

# The other half: the phone's autosave intersecting a kid list by hand, the
# shape that turned a reserved channel into everyone 1.5 s after the merge.
canary 85 "$FORM" \
  "the phone's autosave intersecting a kid list by hand again" \
  "resolves a kid list without KidRefs" \
  'sed -i "s/fun toConfig(baseline: Whitelist): Whitelist {/fun toConfig(baseline: Whitelist): Whitelist { val canary = sources.map { it.profileIds.intersect(emptySet()) }/" "$FORM"'

# One door: the console's paste appending straight onto the list again,
# which is how four of the six ways in landed a channel for every kid.
canary 86 "$HUBWEB" \
  "the console's paste appending channels straight onto the list" \
  "outside SourceDoor.withAdded" \
  'sed -i "s/sources = SourceDoor[.]withAdded(current[.]sources, parsed[.]sources, audience),/sources = current.sources + parsed.sources,/" "$HUBWEB"'

# One place for a ruling: the console reading a ruling map again, the first
# step back to the page deciding a ruling over its own copy and patching it
# whole, which is how a per-kid allow sat dead behind a family block.
canary 87 "$CONSOLE" \
  "the console reading a ruling map and deciding for itself" \
  "deciding a ruling" \
  'sed -i "s/  function review() { return state[.]review || null; }/  function review() { var held = cfg().blockedFor; return state.review || null; }/" "$CONSOLE"'

# Identities at a seam: the device row's own identity typed as a String
# again, the refactor that would let an enrolment token back into its place.
canary 88 "$HUBTOKENS" \
  "the device row's own identity goes back to being a String" \
  "a seam between two identities is a String again" \
  'sed -i "s/val deviceId: PairingToken? = null,/val deviceId: String? = null,/" "$HUBTOKENS"'

# The way round the type: wrapping the enrolment token as a pairing token to
# make the assignment compile, which is the season-long bug spelled typed.
canary 88 "$HUBWEB" \
  "the assignment wraps the enrolment token to make it compile" \
  "one identity is wrapped in another" \
  'sed -i "s/val id = device.deviceId ?: return Assigned.NEVER_CALLED/val id = PairingToken(device.token.value)/" "$HUBWEB"'

# The same bug in its most natural spelling: the hub filling a missing device
# id with the enrolment token it minted, a local named plain `token`, which
# only a dotted `x.token` used to be caught as.
canary 88 "$HUBSRV" \
  "the hub fills a missing device id with its own enrolment token" \
  "one identity is wrapped in another" \
  'sed -i "s/announcedId(ex),$/announcedId(ex) ?: PairingToken(token.value),/" "$HUBSRV"'

# The hub taking X-Device-Id off the wire without the parser, so a malformed
# id could take the first-writer slot an assignment is filed under.
canary 88 "$HUBSRV" \
  "the hub takes X-Device-Id without the parser" \
  "X-Device-Id must be read once" \
  'sed -i "s/PairingToken.parse(ex.requestHeaders/PairingToken(ex.requestHeaders/" "$HUBSRV"'

# The first-admin bootstrap decided inline in the route again, out of reach of
# the test that states it.
canary 89 "$LANSRV" \
  "the pairing route deciding the first admin inline again" \
  "no longer asks LanServer.pairVerdict" \
  'sed -i "s/pairVerdict(phoneToken, pairingStore/inlineVerdict(phoneToken, pairingStore/" "$LANSRV"'

# A second reader of the pairing window: a second door to the admin slot.
canary 89 "$PAIRWIN" \
  "a second reader of the pairing window" \
  "must be read exactly once" \
  'sed -i "s/^        openUntil = 0L$/        openUntil = 0L; if (PairingWindow.isOpen()) Unit/" "$PAIRWIN"'

# Where the slice ends. The /pair-request arm decides inline again, and the
# arm after it, on the very line the slice ends at, calls pairVerdict(
# instead. The bash half once ran to the end of the file, took in
# pairVerdict's own declaration and passed (a) whatever the route did; a
# slice that runs on, or keeps its end line, is vouched for by the next arm,
# and both halves must still say the /pair-request arm no longer asks.
canary 89 "$LANSRV" \
  "a pairVerdict( in the next arm vouching for a /pair-request arm that no longer calls it" \
  "no longer asks LanServer.pairVerdict" \
  'sed -i -e "s/pairVerdict(phoneToken, pairingStore/inlineVerdict(phoneToken, pairingStore/" -e "s/^            Route[.]GET_PAIR_STATUS -> {$/            Route.GET_PAIR_STATUS -> { pairVerdict(\"\", emptySet(), false)/" "$LANSRV"'

# The hub revoking a token the caller named in the body instead of the one
# it presented: one device ending another's access.
canary 90 "$HUBSRV" \
  "the hub revoking a token the caller named instead of the one it presented" \
  "revoke exactly the token it authenticated" \
  'sed -i "s/tokens.revokeSelf(enrolmentOf(ex))/tokens.revokeSelf(EnrolmentToken.parse(body.optString(\"token\")))/" "$HUBSRV"'

# The phone's Disconnect sending a hub the television's word again, which the
# hub answers with a 404 while it keeps serving the API key.
canary 90 "$LANCLI" \
  "the phone sending a hub the device's leave route" \
  "LanClient.leave no longer names" \
  'sed -i "s/val path = if (device.isHub) \"\/unenrol\" else \"\/admin-leave\"/val path = \"\/admin-leave\"/" "$LANCLI"'

# The hub handing its catalogue to any enrolment: a television that leased
# rows would sit on them unscreened, and it holds no key to screen with.
canary 91 "$HUBSRV" \
  "the hub handing its catalogue to a device that cannot screen it" \
  "no longer refuses a caller that is not a parent" \
  'sed -i "s/!= HubTokens.Kind.PARENT) return respond(ex, 403/!= null) return respond(ex, 403/" "$HUBSRV"'

# A phone screening the hub's catalogue on a phone where nobody turned it
# on: every quarter hour, on the parent's API balance.
canary 91 "$SWEEP" \
  "a phone screening the hub's catalogue nobody asked it to" \
  "without the parent's opt-in" \
  'sed -i "s/!optedIn -> Outcome.OFF/false -> Outcome.OFF/" "$SWEEP"'

# The hub image publishing on a push of its own again, beside the gate rather
# than after it: :latest from a commit whose guards or tests failed.
canary 92 "$HUBIMG" \
  "the image publishes on a push of its own again, beside the gate" \
  "publishes on its own trigger again" \
  'sed -i "/^  workflow_dispatch:/i\  push:" "$HUBIMG"'

# The job no longer asking whether the Build it follows was a push: a pull
# request's green Build, a fork's included, could publish :latest.
canary 92 "$HUBIMG" \
  "a pull request's green Build could publish :latest" \
  "no longer requires" \
  'sed -i "s/github.event.workflow_run.event == .push./true/" "$HUBIMG"'

# arm64 dropped while docs/HUB.md and the phone's hub card still invite a Pi.
canary 93 "$HUBIMG" \
  "arm64 dropped while the docs still invite a Pi" \
  "platforms do not include linux/arm64" \
  'sed -i "s|linux/amd64,linux/arm64|linux/amd64|" "$HUBIMG"'

# The Gradle stage following the target platform again: the whole build a
# second time under emulation, for every platform.
canary 93 "$DOCKERFILE" \
  "the Gradle stage follows the target platform again" \
  "is not pinned to --platform" \
  'sed -i "s|^FROM --platform=[^ ]* eclipse-temurin:17-jdk|FROM eclipse-temurin:17-jdk|" "$DOCKERFILE"'

# The console no longer reading the sentence that names the kids a missing
# home zone stops: the banner and the day bar fall silent again. Renamed to a
# word that does not contain the old one, or the guard would stay green.
canary 94 "$CONSOLE" \
  "a console that never says a kid needs a home zone" \
  "the console never reads homeZoneNeeded" \
  'sed -i "s/homeZoneNeeded/homeZoneUnsaid/g" "$CONSOLE"'

# The hub storing whatever zone a page sends, one nothing can read included.
canary 94 "$HUBWEB" \
  "a hub that stores a zone it cannot read" \
  "refuses no zone it cannot read" \
  'sed -i "s/FamilyDay[.]zoneOrNull(/FamilyDay.zoneOrNullCanary(/" "$HUBWEB"'

# /api/state no longer carrying the family's flag. HubWeb still has code named
# for it (homeZoneNeeded(config), needsHomeZoneFor), which a bare-name match
# took for the wire key, so the banner could go silent with the guard green.
canary 94 "$HUBWEB" \
  "a hub that stops telling the console the family needs a home zone" \
  "HubWeb no longer sends homeZoneNeeded" \
  'sed -i "s/put(\"homeZoneNeeded\"/put(\"zoneUnsaid\"/" "$HUBWEB"'

# The nudge path no longer saying it is a nudge: one that lands while the
# device is still sweeping for its own push is dropped until the next tick.
canary 95 "$LANSERVERS" \
  "a nudge that lands mid-sweep dropped again" \
  "the nudge path no longer says it is a nudge" \
  'sed -i "s/nudged = true/nudged = false/" "$LANSERVERS"'

# 96: the device working out "resting" for itself instead of through
# KidState.of, and a face picking its glyph out of a child's sentence again.
canary 96 "$GUARD" \
  "a face working out resting for itself" \
  "no longer computes the page's state" \
  'sed -i "s/KidState.of(/KidState.ofCanary(/" "$GUARD"'

canary 96 "$TILES" \
  "a face picking a glyph out of a child's sentence" \
  "picks a glyph out of a child" \
  'sed -i "/^internal fun RestBanner(/i private val canarySniff = listOf(\"🌙\", \"⏰\").firstOrNull { it in \"x\" }" "$TILES"'

# 97: the corner window moving on at a video's end without asking PlayerPip,
# and a kid dialog drawn as a bare AlertDialog instead of a KidDialog.
canary 97 "$PLAYER" \
  "a picture-in-picture window that moves on through the channel unwatched" \
  "showEndCard no longer asks PlayerPip.atVideoEnd" \
  'sed -i "s/PlayerPip.atVideoEnd(inPip.value/PlayerPip.atVideoEnd(false/" "$PLAYER"'

canary 97 "$HOMESCREENS" \
  "a kid dialog that is not a KidDialog" \
  "opens a dialog that is not a KidDialog" \
  'sed -i "s/^        KidDialog(/        AlertDialog(/" "$HOMESCREENS"'

canary 98 "$REORDER" \
  "the drag handle losing a move a parent who cannot drag uses" \
  "no longer offers" \
  'sed -i "s/\"Move down\"/\"Move lower\"/" "$REORDER"'

canary 98 "$CONSOLE" \
  "the console's handle losing its keyboard path" \
  "no longer moves a row on ArrowDown" \
  'sed -i "s/e[.]key === \"ArrowDown\"/e.key === \"PageDown\"/" "$CONSOLE"'

# The console's Playback row built from a sentence the hub no longer ships:
# HubWeb stops calling SettingsLines.playback, and the console would draw an
# empty row or go back to wording it itself.
canary 99 "$HUBWEB" \
  "the console building its Playback line for itself again" \
  "HubWeb no longer ships SettingsLines.playback" \
  'sed -i "s/SettingsLines[.]playback(/SettingsLinesCanary.playback(/" "$HUBWEB"'

canary 99 "$CONSOLE" \
  "the console spelling a pause state of its own" \
  "spells a pause state of its own" \
  'sed -i "s/^  var BONUS_PRESETS = /  var canaryPaused = \"Paused until midnight\"; var BONUS_PRESETS = /" "$CONSOLE"'

# The console reading a kid's pause off the number again: the number a
# browser holds for the open-ended pause is not the one the hub stored.
canary 100 "$CONSOLE" \
  "the console reading a kid's pause off the number again" \
  "pausedUntil again" \
  'sed -i "s/^  function kidLine(k) {$/  function kidLine(k) { var canaryPaused = (k.limits || {}).pausedUntil;/" "$CONSOLE"'

canary 100 "$HUBWEB" \
  "the hub handing the console the sentinel as a number again" \
  "no longer names pausedOpen" \
  'sed -i "s/\"pausedOpen\"/\"pausedOpenCanary\"/g" "$HUBWEB"'
# 101: the back arrow drawn as a text arrow again (U+2190, written with printf
# so this file stays ASCII), and the television borrowing a Material glyph the
# browser cannot draw.
canary 101 "$KIDPAGE" \
  "the back button drawn as a text arrow again" \
  "draws an emoji or an arrow as text" \
  'sed -i "s|aria-label=\"Back\"><span class=\"icon\" style=\"--i: var(--yk-icon-back)\"></span></button>|aria-label=\"Back\">$(printf "\342\206\220")</button>|" "$KIDPAGE"'

canary 101 "$RAIL" \
  "the television borrowing a Material glyph the browser cannot draw" \
  "a Material icon on a kid-facing screen" \
  'sed -i "s/Home(\"home\", YosemiteIcons.Home),/Home(\"home\", Icons.Filled.Home),/" "$RAIL"'

# The console's row handle masked by a name the set lacks: the mask is then
# invalid, and the browser draws a solid square where the phone draws six dots.
canary 101 "$CONSOLE" \
  "the console's handle drawn from a name the icon set lacks" \
  "the console draws the icon" \
  'sed -i "s/mask: var(--yk-icon-drag-handle) center/mask: var(--yk-icon-drag-grip) center/" "$CONSOLE"'

# 102: a device parsing the watch-state payload by hand again, which is how a
# renamed key stops a heart travelling with no error anywhere; and a
# television that no longer reaches the hub's lists on its own sweep.
canary 102 "$WATCHSYNC" \
  "a device parsing the watch-state payload by hand again" \
  "does not encode and decode through WatchStateWire" \
  'sed -i "s/WatchStateWire[.]decode(/org.json.JSONObject(/" "$WATCHSYNC"'

canary 102 "$CONFIGSYNC" \
  "a television that never reaches the hub's lists" \
  "no longer trades watch state with its hub" \
  'sed -i "s/WatchSync[.]exchange(/WatchSync.skip(/" "$CONFIGSYNC"'

# A route answered outside the table: a path test in handle() is a route
# nobody declared, open or not. /status has a LAN-API row and an
# authenticated handler on the hub, so guards 14, 22 and 29 stay quiet.
canary 105 "$LANSRV" \
  "a route answered outside the table" \
  "answers a path outside LanServer.Route" \
  'sed -i "s/^        val route = Route.of(method, path)$/        val route = Route.of(method, path); if (path == \"\/status\") Unit/" "$LANSRV"'

# Every route served before the token is looked at: the open check no longer
# asks whether the route is open.
canary 105 "$LANSRV" \
  "an authenticated route served before the token is checked" \
  "then check the token on one line" \
  'sed -i "s/^        if (route != null && route.open) {$/        if (route != null) {/" "$LANSRV"'

# 105(c): an authenticated route served a second time, above the gate. The
# first open line, the gate and the else are where they were, which is all
# the guard used to read.
canary 105 "$LANSRV" \
  "an authenticated route served again above the token check" \
  "then check the token on one line" \
  'sed -i "s/^        if (reqToken == null || !pairingStore.isApproved(reqToken)) {$/        if (route != null) ex.serve(route)\n        if (reqToken == null || !pairingStore.isApproved(reqToken)) {/" "$LANSRV"'

# The device's sync worker spelling its own fifteen minutes again: it still
# runs at the floor, so nothing but the guard can see it has left the
# timetable the hub keeps step with.
canary 106 "$SYNCWORKER" \
  "the device's sync worker spelling fifteen minutes itself again" \
  "spells fifteen minutes itself" \
  'sed -i "s/SyncCadence[.]BACKSTOP_MS, TimeUnit[.]MILLISECONDS/15, TimeUnit.MINUTES/" "$SYNCWORKER"'

# The hub's stream cache keeping a lifetime of its own: the same twenty
# minutes today, a second number the day either moves.
canary 106 "$HUBSTREAM" \
  "the hub's stream cache keeping a lifetime of its own" \
  "restates a stream's lifetime" \
  'sed -i "s/URL_TTL_MS = PlaybackCache[.]TTL_MS/URL_TTL_MS = 20 * 60_000L/" "$HUBSTREAM"'

# A store renaming its own temp file again: the shape twelve stores had, with
# no fsync and, in seven, a delete before a rename nothing stood behind.
canary 107 "$HUBKIDHIST" \
  "a store renaming its own temp file again" \
  "renames a file outside AtomicWrite" \
  'sed -i "\$a private fun canaryRename(a: java.io.File, b: java.io.File) = a.renameTo(b)" "$HUBKIDHIST"'

# A store writing its document with a plain writeText again: it truncates
# first, so a stopped container leaves a file that reads as nothing.
canary 107 "$HUBKIDHIST" \
  "a store writing its document with a plain writeText again" \
  "writes a file whole outside AtomicWrite" \
  'sed -i "\$a private fun canaryWrite(f: java.io.File) = f.writeText(\"paused\")" "$HUBKIDHIST"'

# The hub writing config.json itself again, past the core it shares with a
# device: an atomic write, so guard 107 is content, and a write that no
# longer strips the key or keeps damaged bytes the way a device's does.
canary 108 "$HUBSTORE" \
  "the hub writing config.json past the shared core" \
  "reaches config.json past ConfigFile" \
  'sed -i "\$a private fun canaryCommit(f: java.io.File, s: String) = f.writeAtomically(s)" "$HUBSTORE"'

# 108(c) on a device: a second writer reaching config.json through its row,
# the one way a device opens that file since the registry. The guard looked
# only for File(... "config.json".
canary 108 "$BACKUPKT" \
  "a device writing config.json through its DeviceStores row, past ConfigFile" \
  "opens config.json through DeviceStores.CONFIG" \
  'sed -i "\$a private fun canaryConfig(c: android.content.Context) = DeviceStores.CONFIG.file(c).writeAtomically(\"{}\")" "$BACKUPKT"'

# A ten-foot page edge spelled as a bare number again: the way a 40 dp edge
# and 20 dp top and bottom sat inside the overscan band with nobody deciding.
canary 103 "$SCREEN" \
  "a ten-foot page edge spelled as a bare number" \
  "spelled as a number" \
  'sed -i "s/end = if (phone) 12.dp else TV_PAGE_GUTTER/end = if (phone) 12.dp else 40.dp/" "$SCREEN"'

# A television grid that settles the tile, not the shelf, again: the row
# above the focus is left cut through its art.
canary 103 "$CHANSHELF" \
  "a television grid that leaves the row above the focus cut through its art" \
  "does not settle a row whole" \
  'sed -i "s/TvSnapContainer(/Column(/" "$CHANSHELF"'

# A focused title that scrolls on its own again: a child cannot pause it.
canary 104 "$TILES" \
  "a focused title that scrolls on its own" \
  "scrolls on its own" \
  'sed -i "\$a private val canaryMarquee = androidx.compose.ui.Modifier.basicMarquee()" "$TILES"'

# The device's sync nudge counted some other way again: the per-address map
# that had no test and threw its table away at 256.
canary 109 "$LANSRV" \
  "the sync nudge counted by a map of its own again" \
  "no longer counts callers with its RateWindow" \
  'sed -i "s/syncNudges[.]allows(/syncNudgeOpen(/" "$LANSRV"'

# A tablet's claim code burning tries by hand again: the second copy of the
# code machine CodeBook replaced, which cannot avoid spelling the try count.
canary 110 "$HUBBROWSERS" \
  "a tablet's claim code burning tries by hand again" \
  "spells the code machine's try count" \
  'sed -i "/fun pending(now: Long)/i\    private val canaryTries = \"tries\"" "$HUBBROWSERS"'

# A cap kept twice again: the You tab's own ROW_PREVIEW beside the manifest's,
# the copy that could drift to a different shelf length with nobody noticing.
canary 111 "$YOUSCREEN" \
  "a KidSurface cap declared a second time in :app" \
  "is declared again outside KidSurface" \
  'sed -i "/^internal fun shelfIcon(/i private const val ROW_PREVIEW = 12" "$YOUSCREEN"'

# An empty shelf that types its own sentence again instead of reading it.
canary 111 "$YOUSCREEN" \
  "an empty shelf that types the manifest's sentence by hand" \
  "types a sentence of a KidSurface empty line" \
  'sed -i "s/emptyLineFor(shelf.screen),/\"Nothing lined up. Hold a video and pick Add to Up next.\",/" "$YOUSCREEN"'

# The rail drawing every stop again without asking the manifest which the
# television draws: forTv is left with no caller.
canary 111 "$RAIL" \
  "a manifest helper nothing calls" \
  "and nothing calls it" \
  'sed -i "s/KidSurface.forTv()/KidSurface.surfaces/" "$RAIL"'

# A KDoc left behind when the declaration it described went, stacked on the
# next one's: guard 112 must name it.
canary 112 "$KIDSURF" \
  "a KDoc stacked on another" \
  "sit on no declaration" \
  'sed -i "/^    \/\*\* Rows a shelf previews before/i\    /** canary: the declaration this described has gone. */" "$KIDSURF"'

# The three ways a hidden screen went on working: an activity that sets its
# content past setScreenContent, a clock that ticks for nobody, and an activity
# handed to the service that keeps it.
canary 113 "$PLAYER" \
  "an activity that sets its content directly" \
  "sets its content directly" \
  'sed -i "s/        setScreenContent {/        setContent {/" "$PLAYER"'
canary 113 "$TIMELEFT" \
  "a clock that ticks behind a hidden screen" \
  "never asks whether anyone is looking" \
  'sed -i "s/screenTick(1_000)/kotlinx.coroutines.delay(1_000)/" "$TIMELEFT"'
canary 113 "$FORMFACTOR" \
  "an activity handed to the UI mode service" \
  "through a context that may be an activity" \
  'sed -i "s/context.applicationContext.getSystemService/context.getSystemService/" "$FORMFACTOR"'

# The whole Up next row as the play button, the shape that hid its buttons
# from a remote.
VIDEOGRID=app/src/main/java/io/yosemitekids/app/ui/VideoGrid.kt
canary 114 "$VIDEOGRID" \
  "an Up next row that is one big button" \
  "one big play button again" \
  'sed -i "s/^                    .weight(1f)$/                    .fillMaxWidth()/" "$VIDEOGRID"'

# The manifest every installed app polls, offering a build nobody has made.
VERSIONJSON=version.json
canary 115 "$VERSIONJSON" \
  "version.json offering a versionCode above the build's" \
  "is ahead of the build" \
  'sed -i -E "s/\"versionCode\": *[0-9]+/\"versionCode\": 99999/" "$VERSIONJSON"'
# The build's own code is written in first: between a version bump and its
# release the file is one behind, where another name is right and this case,
# renaming alone, failed the build of every release commit.
canary 115 "$VERSIONJSON" \
  "the build's versionCode under another name in version.json" \
  "has two names" \
  'sed -i -E "s/\"versionCode\": *[0-9]+/\"versionCode\": $(sed -nE "s/^ *versionCode = ([0-9]+).*/\1/p" app/build.gradle.kts | head -1)/; s/\"versionName\": *\"/\"versionName\": \"0./" "$VERSIONJSON"'
canary 115 "$VERSIONJSON" \
  "version.json pointing at a versioned asset instead of the constant one" \
  "points apkUrl at" \
  'sed -i "s#releases/latest/download#releases/download/v0.0.0#" "$VERSIONJSON"'

# The parent's palette growing a second table, on either face.
PARENTTHEME=app/src/main/java/io/yosemitekids/app/ui/Theme.kt
PARENTTOK=core/src/main/kotlin/io/yosemitekids/app/ui/ParentTokens.kt
canary 116 "$PARENTTHEME" \
  "a parent colour typed into the app's theme" \
  "a parent colour is stated in" \
  'sed -i "s/^    primary = Color(ParentPalette.ACCENT)/    primary = Color(0xFF5EC5B6)/" "$PARENTTHEME"'
canary 116 "$CONSOLE" \
  "a colour typed into the console's stylesheet" \
  "a colour is stated in" \
  'sed -i "s/  :root { --radius: 10px; }/  :root { --radius: 10px; --brand: #5ec5b6; }/" "$CONSOLE"'
canary 116 "$CONSOLE" \
  "the console no longer linking its palette" \
  "no longer links /parent-tokens.css" \
  'sed -i "/href=\"\/parent-tokens.css\"/d" "$CONSOLE"'
canary 116 "$PARENTTOK" \
  "a parent role that never reaches the stylesheet" \
  "roles and roles() names" \
  'sed -i "/^        \"danger\" to danger,/d" "$PARENTTOK"'

echo
if [ "$failed" -gt 0 ]; then
  echo "${RED}$failed of $((passed + failed)) canaries did not fire.${OFF}"
  echo "A guard that cannot fail is not protecting anything. Fix the guard, not this file."
  exit 1
fi
echo "${GREEN}all $passed canaries fired${OFF}${skipped:+ ($skipped skipped)}"

