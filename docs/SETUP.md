# Setting up Yosemite Kids, step by step

This guide assumes **no technical background**. It takes about 20 minutes:
ten for the TV, five for your phone, five to pair them and add channels.

> **Yosemite Kids is in beta.** The setup below is the well-trodden path, but some
> newer features are still being confirmed across different phones, tablets and
> TVs — expect the occasional rough edge. Your channels and settings are stored
> on the devices themselves, not in the cloud, so keep in mind that uninstalling
> the app throws them away.

Yosemite Kids isn't in any app store (see the README for why), so you install it
by "sideloading" — which just means installing an app from a file instead of
from a store. Millions of people do this; the only catch is that Android makes
you flip a permission switch first.

**What you need:**

- Your Google TV / Android TV device (Chromecast with Google TV, or a TV
  running Google TV)
- The parent's Android phone
- Both on the same home Wi-Fi

---

## Part 1 — Install Yosemite Kids on the TV

You'll use the free **Downloader** app — no computer needed.

First, two one-time preparations — doing them now means the install later
runs straight through without security interruptions:

1. On the TV, open the **Play Store** and search for **Downloader by
   AFTVnews** (orange icon). Install it.
2. Flip the permission switch for it: go to **Settings → Apps → Security &
   Restrictions → Unknown sources** (on some TVs: **Settings → Privacy →
   Security & Restrictions**), find **Downloader** in the list and turn it
   **on**. This tells the TV "apps this app downloads are allowed to
   install" — it's the switch every sideload needs, and it only appears in
   the list *after* Downloader is installed, which is why it's step 2.

Now the install itself:

3. Open Downloader. The first time, it asks for permission to access
   files — allow it.
4. In Downloader's URL box, type the address of the newest build:

   ```
   github.com/mrain1p/yosemite-kids/releases/latest/download/yosemite-kids.apk
   ```

   The download starts straight away and asks to install.
5. Press **Install**. (If instead the TV says *"your TV is not allowed to
   install unknown apps from this source"*, step 2 was missed — press
   **Settings** right on that message, turn Downloader **on**, go back, and
   the install screen returns.)
6. Done — Yosemite Kids appears in your TV's app row. Keep Downloader: a
   newer build is installed the same way, over the top, and keeps everything
   you set up.

---

## Part 2 — Install Yosemite Kids on the parent's phone

You'll see two security prompts along the way — both are the standard
Android ritual for *any* app installed outside a store, not something wrong.

1. On the phone, open this address in Chrome — the download starts
   immediately:
   **github.com/mrain1p/yosemite-kids/releases/latest/download/yosemite-kids.apk**
2. Chrome warns the file "might be harmful" (prompt one — it says this for
   every APK): tap **Download anyway**.
3. Open the downloaded file (notification shade, or Files → Downloads).
4. Android asks to allow Chrome (or Files) to install unknown apps (prompt
   two): allow it, then press **Install**.
5. Open Yosemite Kids. It looks empty — that's right, nothing is allowed yet.

If a kid has their own phone or tablet, install Yosemite Kids on it the same way.

---

## Part 3 — Pair the phone with the TV

1. On the **TV**: open Yosemite Kids and press the **⚙ settings** icon (top
   right). A **QR code** appears.
2. On the **phone**: open the normal camera app and point it at the QR
   code. Tap the link that pops up — Yosemite Kids opens and asks
   *"Pair with …?"* — confirm.
3. That's it. The **first phone to pair becomes the admin** automatically.
   (Any phone that scans later needs your approval on the first phone, so a
   visitor photographing your TV gains nothing.)

Everything from here is done on the phone, in **Yosemite Kids → ⚙ →** (it asks
for your fingerprint, or a parent PIN you set on first use).

---

## Part 4 — First-time setup on the phone

Do these in order. There is no Save button: every change saves itself a
moment after you make it and goes to the TV on its own.

1. **Add your first kid** — the first time you open settings, the top card
   says **Add your first kid**: their name, age and a color. The age matters
   if you use AI screening later. More kids go under *Kids* → **Add a kid**.
   With **one** kid the app looks unchanged; adding a **second** kid brings
   the "Who's watching?" screen on the TV.
2. **Add channels** — under *Channels & playlists*, tap **Add** → **Search
   YouTube**, find a channel your kid loves and add it. Repeat. (Or browse
   the in-app **Suggested channels** directory for ready-vetted picks, or
   import an exported `whitelist.txt` file — see the
   [whitelists folder](../whitelists/) for themed lists in that format.)
   Once you have two or more kids, every add asks **Who is this for?** first
   — Everyone, or the kids you pick — starting from your last answer while
   you stay in settings.
3. **Screen time** — open a kid, then set a daily limit, or a time per
   session and a number of sessions (set both and the smaller wins), and a
   bedtime under *Blocked times*. A kid you add after the first starts with
   **Same rules as** your first kid ticked; untick it to start from no
   rules, or change any rule to make it their own. **Copy rules from** a
   sibling is still on every kid's page. Under the kids, **Home time zone**
   names the clock those rules follow on every screen: the phone fills in its
   own the first time a kid gets a bedtime or a daily limit, so check it names
   where the kids live.
4. **Optional — lock a profile**: Kids → the kid → **Set code**. The code is
   four presses of the remote's arrows/OK button, entered blind (only dots
   show on the TV) — so a younger sibling can't pick an older kid's profile.
   If you run the hub, the same page has **Password for the kid app**: set
   one and that kid can sign themselves in on a tablet from "Who's
   watching?", instead of you scanning a QR for them. It is their password,
   not yours, and it opens nothing but their own shelves.
5. **Optional — AI screening**: under *Content screening*, pick a
   provider, paste an API key, write your house rules in plain words. New
   videos are checked per kid's age before kids can see them, and the first
   time a video is pressed it gets a **deep check** of its description, tags
   and transcript before it plays. Anything the AI is unsure about waits for
   your OK under *Waiting for your OK*; anything it blocks is listed under
   *Blocked videos*, where Allow overrules it.

   A deep check can't always finish — a video with no description or no
   English subtitles, a provider that's down, an answer that takes too long.
   By default the video plays that once and nothing is remembered, so an
   outage doesn't punish the kid. Turn on **Hold videos the check couldn't
   finish** to park those under *Waiting for your OK* instead. Flipping it
   re-screens the catalogue, the same way editing the rules does.

   Need different rules for one channel? Tap 📝 next to it under *Channels &
   playlists* and write them there ("only the engineering builds — no prank
   videos"). They apply to that channel only, on top of the family rules.

   Don't have a key yet? Pick one provider and get a key from it — you only
   need one:

   - **OpenRouter** (recommended — one key, works with lots of models,
     usually cheapest to start): go to
     [openrouter.ai/settings/keys](https://openrouter.ai/settings/keys),
     sign up, click **Create Key**, add a few dollars of credit, copy the
     key (starts with `sk-or-`).
   - **OpenAI**: go to
     [platform.openai.com/api-keys](https://platform.openai.com/api-keys),
     sign up, click **Create new secret key**, copy it (starts with `sk-`).
     You'll need billing set up under *Settings → Billing*.
   - **Anthropic**: go to
     [console.anthropic.com/settings/keys](https://console.anthropic.com/settings/keys),
     sign up, click **Create Key**, copy it (starts with `sk-ant-`). Add
     credit under *Plans & Billing*.
   - **Gemini**: go to
     [aistudio.google.com/apikey](https://aistudio.google.com/apikey), sign
     in with a Google account, click **Create API key**, copy it. Gemini has
     a free tier, so this is the only option that may cost nothing.

   Whichever you pick, paste the key into the **API key** field in Yosemite Kids
   right after tapping that provider's button — the key never leaves your
   phone and TV (and your hub, if you run one) except to talk directly to
   that provider.
6. Nothing to press at the end — under *Devices & sync* the TV's row says
   **In sync** once it has everything.

**Check it worked:** at the foot of *Devices & sync* the phone says
**Same on every device**, or names the device that differs. Under it is the
settings fingerprint (`Settings #a1b2c3d4`), and the TV's ⚙ screen shows the
same number: matching numbers = provably in sync.

---

## Everyday things

- **Give bonus time:** ⚙ → the kid's card at the top → **Add time** (or
  *Kids* → the kid → *Grant extra time*).
- **Stop watching:** ⚙ → the kid's card → **Turn off watching**, then
  **Until midnight** or **Until I turn it back on** (**Resume** undoes it);
  for every kid at once, **Turn off all watching** under *Everyone at once*
  on the same screen, which asks the same question.
- **See what's playing / today's minutes:** ⚙ → *Devices & sync* → the TV →
  **Stats** — works even while the TV is off (it shows the last report).
- **Approve a download** the kid requested: ⚙ → *Devices & sync* → this
  phone → *Offline downloads*.
- **Updates:** ⚙ → *App, hub & backup* → **Check for updates** — installs new
  releases from inside the app; no more sideloading after the first time.

## If something doesn't work

- **Forgot the parent PIN** — tap **Forgot the PIN?** under the keypad. If
  the phone has a screen lock (fingerprint, face, pattern or its own PIN),
  **Use screen lock** opens settings with it. If it has none, set one in the
  phone's Settings › Security, then come back and do the same. There is no
  reset that wipes the PIN, on purpose: it would have to wipe what it guards.
- **TV shows "offline" on the phone** — open Yosemite Kids on the TV (the
  pairing service runs while the app is open) and check both devices are on
  the same Wi-Fi, then try again.
- **Channels look thin right after changing AI rules or kids' ages** — the
  catalog is being re-checked against the new rules; tiles reappear as the
  AI clears them (minutes, not hours).
- **A kid's videos stopped resolving app-wide** — usually a YouTube-side
  change; check the
  [open issues](https://github.com/mrain1p/yosemite-kids/issues) — a fix
  build typically follows within days, installed the same way as the first.
