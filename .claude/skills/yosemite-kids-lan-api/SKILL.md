---
name: yosemite-kids-lan-api
description: Reference and safe-probing rules for Yosemite Kids' phone-to-device LAN HTTP API (LanServer in data/LanServer.kt, LanClient in data/LanClient.kt). Use when adding a route, debugging sync/pairing, or testing a device over the network.
---

# Yosemite Kids LAN API

Full route table: `docs/LAN-API.md`. Code: `app/src/main/java/io/yosemitekids/app/data/LanServer.kt`
and `LanClient.kt` beside it
(`LanServer.Route` lists the routes and which are open, `LanServer.serve`
answers them, `handle()` frames, bounds and applies the one token gate;
`LanClient` is the phone side).

## Non-negotiables

- Never `POST /pair-request` at a device with no admins while its QR is
  showing — the first requester becomes the admin and locks the family out.
- Never probe a **real** hub's `/approve` or `/login` with a secret you are not
  sure of. Ten wrong ones lock every sign-in — the right one included — for
  fifteen minutes, then thirty, then an hour, doubling to six (`HubSessions`,
  and the counter is global rather than per-IP on purpose). Testing "does it
  refuse a bad token?" against the family's actual box therefore costs them
  their hub for the afternoon, and the escalation does not reset until a
  successful sign-in. Do it against a throwaway hub instead:
  `./gradlew :hub:installDist` then `YOSEMITE_KIDS_DATA=<tmp>
  YOSEMITE_KIDS_PORT=8799 hub/build/install/hub/bin/hub`, which prints its own
  admin token on first boot. If you are locked out of a real one anyway, the
  recovery token from the container log is exempt from the lockout, and
  `YOSEMITE_KIDS_ADMIN_TOKEN` in the compose file always works.
- Never `POST /unenrol` to a real hub with a real device's token, and never
  `POST /leave-hub` or `/admin-leave` to a real device: each one unmakes a
  credential (the hub forgets that enrolment; a TV forgets the calling phone;
  a TV told `/leave-hub` drops its hub and then unenrols itself there). Use a
  throwaway hub, as above.
- Every read from the socket is bounded (line, headers, body, workers). A new
  route that allocates from request data must keep that: read the body only
  after auth, via `readBody()`, and cap ids/params with a bounded regex.
- Answer with a real status (400/403/404/409/413/429). A "200 merged" for a
  refused body is what made sync bugs invisible.
- Mutating routes are `POST`. Auth is `X-Token` only — no cookies, ever
  (that is what keeps a browser on the LAN from driving it).

## Adding a route (checklist)

1. A `LanServer.Route` entry (`open = false`) and its arm in `serve()`, which
   runs after the token gate. Guard 105 refuses a route answered anywhere else.
2. `LanClient` function using the LAN client (1.5 s connect, no retry).
3. Row in `docs/LAN-API.md`; note in `docs/ARCHITECTURE.md` if the UI uses it.
4. If the route touches a store, the store call must be thread-safe: the
   server runs on a worker pool while the UI reads the same files.
5. Decide what the **hub** does about it, because its `"/"` catch-all answers
   everything: either implement it there, or name it in
   `HubServer.DEVICE_ONLY` so it is a JSON 404 rather than the admin page with
   a 200. Guard 22 fails if you do neither, guard 29 if you implement it
   without `authorised(ex)`. `/watchstate` is the model for "implement it
   there": the hub answers it through `HubWatchState` on the devices' own
   wire (`WatchStateWire`, guard 102), a peer rather than a second format.

Adding a route to the **hub** is the same list with different files:
`HubServer.start` plus a handler beside the others, a row in the hub's own
table in `docs/LAN-API.md` (guard 30 reads the `createContext` literals against
it), and `authorised(ex)` first if it is a route a device also speaks.

## Safe probes

```bash
curl -s "http://IP:8765/pair-status?me=00000000000000000000000000000000"   # {"status":"unknown"}
curl -s -H "X-Token: $TOKEN" "http://IP:8765/status"                          # hash/updatedAt/version
curl -s -H "X-Token: $TOKEN" -X POST "http://IP:8765/player?cmd=pause"
curl -s -H "X-Token: $TOKEN" -X POST -H "Content-Type: application/json" \
  -d '{"url":"https://www.youtube.com/watch?v=ID","title":"t","channel":"c","timePercent":100}' \
  "http://IP:8765/play"
```

`$TOKEN` = the admin phone's `device_token` (`shared_prefs/pairing.xml`).
On the emulator the server is reachable from the host at `127.0.0.1` only
after `adb -s emulator-5554 forward tcp:8765 tcp:8765` (`scripts/emu.ps1 forward`).
