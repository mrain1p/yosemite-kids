/**
 * The kid page, driven in a real browser.
 *
 * ## Why this exists
 *
 * Two page-level defects shipped in a fortnight and neither could have been
 * caught by anything the repo had. 1.9.0 defined the playlist strip, the
 * See-all page and the playlist page, drove every route with curl — and the one
 * edit that puts the strip on a channel page had silently missed its anchor, so
 * a browser showed no playlists at all. 1.11.0's HD path resolved, streamed and
 * answered every assertion while dash.js sat at 144p for the whole video,
 * because the page's own settings told it a fast hub was a browser cache.
 *
 * Guard 61 lints this page; `HubWebTest` tests the shape of what it sends. Only
 * a browser runs it. So this signs in the way a family does, walks the four
 * screens a child actually uses, and asserts the one thing no unit test can
 * reach: that the rails have cards in them.
 *
 * ## Two widths, and the shape the phone draws
 *
 * The walk runs at a phone's 390 px and again at a tablet's 1024 px, because
 * the browser is the face Apple devices get and 10.11 found its defects at the
 * width nobody had looked at: a feed that left two thirds of a tablet empty, a
 * picker of small tiles, emoji where the other faces draw the icon set. Each
 * walk checks the shape the phone draws (icons in the tabs, search behind a
 * header button, one card a row on a phone and columns on a tablet, a
 * channel's initial where it has no art, no broken poster, the theme behind
 * the kid's face), so a page that drifts from it fails here, not in a walk a
 * person has to remember to take. `--shots <dir>` writes what each width
 * looked like, for the walk after a round.
 *
 * ## A television's heart
 *
 * Once, at the first width, this plays the television: with the enrolment
 * `SmokeHub` minted (its token in `device.token`), it posts a heart to
 * `/watchstate` and expects it on the You tab, adds to Watch later in the
 * browser and expects it in what a device pulls, and then sends a newer
 * un-heart and expects it gone. That is the hub as a peer on the devices'
 * wire, seen from both ends. With no token file (an older SmokeHub) the check
 * says so and is skipped, rather than failing a walk that never could.
 *
 * ## What it must never do
 *
 * Touch the network. The hub it drives is `SmokeHub`, which is `HubServer`
 * with the election and the crawl left null — the two things in `Main` that
 * reach YouTube. The play assertion below depends on that: a request for a
 * video this kid may not see has to come back `403` with a policy reason, and
 * a `502` would mean the gate let it through and the hub went looking for a
 * stream. That is the check-ordering `HubMediaRouteTest` states in Kotlin,
 * stated again from the outside.
 *
 * Run: node scripts/smoke/smoke.mjs <baseUrl> <kidId> <password> <hiddenVideoId> [--shots <dir>]
 * In WebKit, the iPad's engine: SMOKE_BROWSER=webkit before it (engine.mjs).
 * One walk per SmokeHub: it leaves hearts and Watch later behind, so a second
 * walk on the same hub fails in any engine. Restart the hub, which reseeds.
 */

import { engine, engineName } from "./engine.mjs";
import { existsSync, mkdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const positional = [];
let shotsDir = null;
for (let i = 2; i < process.argv.length; i++) {
  if (process.argv[i] === "--shots") shotsDir = process.argv[++i];
  else positional.push(process.argv[i]);
}
const [baseUrl, kidId, password, hiddenVideo] = positional;
if (!baseUrl || !kidId || !password || !hiddenVideo) {
  console.error("usage: smoke.mjs <baseUrl> <kidId> <password> <hiddenVideoId> [--shots <dir>]");
  process.exit(2);
}
if (shotsDir) mkdirSync(shotsDir, { recursive: true });

// SmokeHub writes it beside its data; the default is where :hub:smokeHub puts
// that data, found from this file so CI (at the repo root) and DEV.md (in
// scripts/smoke) both reach it.
const tokenFile = process.env.SMOKE_DEVICE_TOKEN_FILE ||
  fileURLToPath(new URL("../../hub/build/smoke-hub/device.token", import.meta.url));

const failures = [];
function check(name, ok, detail) {
  if (ok) {
    console.log(`  ok   ${name}`);
  } else {
    console.log(`  FAIL ${name}${detail ? " — " + detail : ""}`);
    failures.push(name);
  }
}

// What a child would read as a picture rather than chrome: emoji, dingbats
// and the arrows the page used to draw as text.
const GLYPH = /[\u{1F000}-\u{1FFFF}\u{2600}-\u{27BF}\u{2190}-\u{21FF}]/u;

const watchUrl = (id) => "https://www.youtube.com/watch?v=" + id;

/** The television's side of `/watchstate`, from Node: what an enrolled device sends. */
async function device(method, body) {
  const token = readFileSync(tokenFile, "utf8").trim();
  const r = await fetch(baseUrl + "/watchstate", {
    method,
    headers: { "X-Token": token, "Content-Type": "application/json" },
    body: body ? JSON.stringify(body) : undefined
  });
  let json = null;
  try { json = await r.json(); } catch (e) { json = null; }
  return { status: r.status, json };
}

async function waitForCards(page) {
  await page.waitForFunction(
    () => document.querySelectorAll("#main .card").length > 0,
    null,
    { timeout: 15000 }
  );
}

async function walk(browser, label, viewport, travel) {
  console.log(`\n${label} (${viewport.width}x${viewport.height})`);
  const context = await browser.newContext({ viewport });
  const page = await context.newPage();
  const shot = async (name) => {
    if (shotsDir) await page.screenshot({ path: join(shotsDir, `web-kid-${label}-${name}.png`) });
  };

  // A page error is a failure even if every assertion below passes: the page is
  // written to report its own errors, and a silent one is the class of defect
  // this file exists for.
  // A thrown exception, or a console error the page itself wrote. NOT a
  // resource that failed to load: this hub has no network on purpose, so every
  // poster 502s, the pre-sign-in fetch 401s and the gate probe below 403s —
  // all of which are the hub answering correctly and the page handling it.
  // Filtering those is what leaves this check meaning "the page broke".
  const pageErrors = [];
  page.on("pageerror", (e) => pageErrors.push(String(e)));
  page.on("console", (m) => {
    if (m.type() !== "error") return;
    const text = m.text();
    if (text.includes("Failed to load resource")) return;
    pageErrors.push(text);
  });

  try {
    await page.goto(baseUrl + "/kid", { waitUntil: "domcontentloaded" });

    // --- signing in, the way a family does --------------------------------
    await page.waitForSelector("#claim:not([hidden])", { timeout: 15000 });
    await page.waitForSelector("#whoGrid .who-face", { timeout: 15000 });
    const faces = await page.locator("#whoGrid .who-face").count();
    const face = await page.locator("#whoGrid .who-face").first().boundingBox();
    check(
      "the picker draws every listed child as a big face",
      faces >= 2 && face && face.width >= 100,
      `${faces} faces, ${face && Math.round(face.width)} px wide`
    );
    // Sam has no password, so the page owes him its one sentence, and it
    // must name no infrastructure a child cannot act on.
    const hint = (await page.locator("#claimHint").innerText()).trim();
    check(
      "and tells whoever is not listed to ask a grown-up, with no hub and no code",
      hint.length > 0 && !/hub|code/i.test(hint),
      JSON.stringify(hint)
    );
    await shot("signin");
    const avatar = page.locator(`#whoGrid [data-kid="${kidId}"]`);
    if (await avatar.count()) {
      await avatar.first().click();
    } else {
      // Older markup put the children in plain buttons; the name is enough.
      await page.locator("#whoGrid button").first().click();
    }
    await page.waitForSelector("#whoForm:not([hidden])", { timeout: 5000 });
    await shot("password");
    await page.fill("#password", password);
    await page.click("#go");
    await page.waitForSelector("#app:not([hidden])", { timeout: 15000 });
    check("signing in with a kid's password reaches the app", true);

    // --- the home, and its rails ------------------------------------------
    await waitForCards(page);
    const homeCards = await page.locator("#main .card").count();
    check("the home draws cards", homeCards > 0, `${homeCards} cards`);
    const homeText = await page.locator("#main").innerText();
    check(
      "and only this kid's channels are in them",
      !homeText.includes("Only Sam may watch this"),
      "a video from a channel this kid may not see is on the home screen"
    );
    // The pinned card plays its channel's newest video (the hub's pin.play),
    // as the phone's hero circle does; a pin with no disc is a ▶ that opens a list.
    const discs = await page.locator("#main .hero .playdisc").count();
    check("the pinned card carries a play disc", discs > 0, `${discs} discs`);

    // The tabs are the icon set's, as on the phone and the television.
    const tabs = await page.evaluate(() => {
      const t = document.getElementById("tabs");
      return { text: t.innerText, icons: t.querySelectorAll(".icon").length };
    });
    check(
      "the tabs are drawn from the icon set, not emoji",
      !GLYPH.test(tabs.text) && tabs.icons >= 2,
      `${tabs.icons} icons, text ${JSON.stringify(tabs.text)}`
    );
    check("search is not a field on the home", !(await page.locator("#q").isVisible()));

    // One card a row on a phone and columns on a tablet: KidGeometry's rule,
    // which the generator writes because a media query cannot read a property.
    await page.waitForSelector("#main .grid.feed", { timeout: 5000 });
    const columns = await page.evaluate(() =>
      getComputedStyle(document.querySelector("#main .grid.feed"))
        .gridTemplateColumns.split(" ").filter(Boolean).length
    );
    const phone = viewport.width < 600;
    check(
      `the feed is ${phone ? "one card a row" : "three or more columns"}`,
      phone ? columns === 1 : columns >= 3,
      `${columns} columns`
    );
    // Every poster here fails (no network); a failed one removes itself.
    await page.waitForTimeout(1500);
    const broken = await page.evaluate(() =>
      [...document.querySelectorAll("#main img")].filter((i) => i.complete && i.naturalWidth === 0).length
    );
    check("no broken poster is left on the home", broken === 0, `${broken} broken`);
    await shot("home");

    // --- channels ----------------------------------------------------------
    await page.click("#tab-channels");
    // A card alone does not say the tab has drawn: the home's own cards are
    // still in #main until /kid/channels answers, and a cold hub's first
    // answer is slow enough that the count below once read the home's. The
    // Surprise card is drawn in the same pass as the grid, so wait for it; a
    // tab that has lost it still fails the check below, after the wait.
    await page.waitForSelector('#main [data-surface="surprise"]', { timeout: 15000 }).catch(() => {});
    await waitForCards(page);
    const channelCards = await page.locator("#main .card.chan").count();
    check("the channels tab draws the family's channels", channelCards > 0, `${channelCards}`);
    // The browser's one way to Surprise, as on the phone: the card that leads the tab.
    const surprise = await page.locator('#main [data-surface="surprise"]').count();
    check("the channels tab leads with the Surprise card", surprise === 1, `${surprise}`);
    // A channel the crawl found no picture for wears its initial (channelInitial).
    const initials = await page.evaluate(() =>
      [...document.querySelectorAll("#main .card.chan .art")]
        .filter((a) => !a.querySelector("img"))
        .map((a) => (a.querySelector(".initial") || {}).textContent || "")
    );
    check(
      "a channel with no art wears its initial",
      initials.length > 0 && initials.every((t) => t.trim().length > 0),
      JSON.stringify(initials)
    );
    await shot("channels");

    // --- Surprise ----------------------------------------------------------
    // First with the hub slow to answer, and the child gone back to Channels
    // before it does. The late reply used to draw Surprise over the tab they
    // were on; CI's WebKit met it by being quick.
    await page.route("**/kid/surprise*", async (route) => {
      await new Promise((r) => setTimeout(r, 1000));
      await route.continue();
    });
    const late = page.waitForResponse(/\/kid\/surprise/, { timeout: 15000 });
    await page.click('#main [data-surface="surprise"]');
    await page.click("#tab-channels");
    await (await late).finished();
    await page.waitForTimeout(300);
    check(
      "a reply that arrives late does not take the page from a child who moved on",
      (await page.locator('#main [data-surface="surprise"]').count()) === 1
    );
    await page.unroute("**/kid/surprise*");

    // Then as it is meant to go. The Channels tab draws cards in a grid too,
    // so the page has arrived when that tab's own door has gone.
    await page.click('#main [data-surface="surprise"]');
    const left = () =>
      !document.querySelector('#main [data-surface="surprise"]') &&
      document.querySelectorAll("#main .grid .card").length > 0;
    await page.waitForFunction(left, null, { timeout: 15000 });
    check("the Surprise card opens a grid of videos", true);

    // --- a channel page ----------------------------------------------------
    await page.click("#tab-channels");
    await waitForCards(page);
    await page.locator("#main .card.chan").first().click();
    await page.waitForFunction(left, null, { timeout: 15000 });
    const onChannel = await page.locator("#main .card").count();
    check("a channel page draws its videos", onChannel > 0, `${onChannel} cards`);

    // --- the You tab -------------------------------------------------------
    await page.click("#tab-you");
    await page.waitForSelector("#main .shelf", { timeout: 15000 });
    const youText = await page.locator("#main").innerText();
    check("the You tab draws its shelves", youText.length > 0);
    // SmokeHub seeds one finished video for Ada. Its card keeps its length on
    // the poster and says WATCHED beside its channel line, as the app's does.
    const finishedCard = await page.evaluate(() => {
      const card = document.querySelector("#main .card.watched");
      if (!card) return null;
      const badge = card.querySelector(".poster .badge");
      return {
        tags: card.querySelectorAll(".sub .watched-tag").length,
        badge: badge ? badge.textContent : ""
      };
    });
    check(
      "a finished card says WATCHED beside its channel line",
      !!finishedCard && finishedCard.tags > 0 && /^\d+:\d\d/.test(finishedCard.badge),
      JSON.stringify(finishedCard)
    );
    // The phone took its chip strip out as noise (KidSurface "you"); the
    // blocked-times card is chips by design and is not that strip.
    const stripBefore = await page.evaluate(() => {
      const first = document.querySelector("#main .shelf");
      return [...document.querySelectorAll("#main .chips")].filter((c) =>
        c.id !== "time-block-times" &&
        (c.compareDocumentPosition(first) & Node.DOCUMENT_POSITION_FOLLOWING)
      ).length;
    });
    check("the You tab has no chip strip above its shelves", stripBefore === 0, `${stripBefore} strips`);
    await shot("you");

    // --- the kid's corner --------------------------------------------------
    // The face opens the theme sheet; its three looks are KidWords.THEMES.
    await page.click("#kidFace");
    await page.waitForSelector("#kid-corner[open]", { timeout: 5000 });
    const looks = await page.locator("#kid-corner #cornerLooks .chip").count();
    check("the kid's face opens the theme sheet with three looks", looks === 3, `${looks} chips`);
    await shot("corner");
    const pressed = page.locator('#cornerLooks .chip[aria-pressed="true"]');
    const was = (await pressed.count()) ? await pressed.first().innerText() : null;
    await page.locator("#cornerLooks .chip", { hasText: "Light" }).click();
    const theme = await page.evaluate(() => document.documentElement.getAttribute("data-yk-theme"));
    check("the Light chip turns the page light", theme === "light", `data-yk-theme ${theme}`);
    // Put the kid's own look back, so the shots that follow are the family's.
    if (was) await page.locator("#cornerLooks .chip", { hasText: was }).first().click();
    await page.click("#cornerClose");

    // --- search ------------------------------------------------------------
    // A header button opens the search page, as on the phone; the box is
    // hidden everywhere else.
    await page.click("#tab-home");
    await waitForCards(page);
    await page.click("#search");
    await page.waitForSelector("#searchrow:not([hidden])", { timeout: 5000 });
    const focused = await page.evaluate(() => document.activeElement && document.activeElement.id);
    check(
      "the search button opens the field, focused",
      (await page.locator("#q").isVisible()) && focused === "q",
      `focus on ${focused}`
    );
    await shot("search");
    await page.fill("#q", "otters");
    await page.keyboard.press("Enter");
    await page.waitForTimeout(1200);
    const searchText = await page.locator("#main").innerText();
    check(
      "a search answers",
      searchText.length > 0 && !searchText.includes("Only Sam"),
      "a hidden channel's video appeared in search"
    );
    await page.fill("#q", "zzqqxx");
    await page.keyboard.press("Enter");
    await page.waitForSelector("#main .note strong", { timeout: 5000 }).catch(() => null);
    const nothing = await page.locator("#main .note strong").first().innerText().catch(() => "");
    check(
      "a search that finds nothing says the manifest's line",
      nothing === "Nothing with that name in your channels.",
      JSON.stringify(nothing)
    );

    // --- the gate runs before anything is resolved -------------------------
    const gate = await page.evaluate(async (v) => {
      const r = await fetch("/kid/media?v=" + v, {
        credentials: "same-origin",
        headers: { Range: "bytes=0-1" }
      });
      let body = null;
      try { body = await r.json(); } catch (e) { body = null; }
      return { status: r.status, error: body && body.error, say: body && body.say };
    }, hiddenVideo);
    check(
      "a video this kid may not see is refused by the rules, not by a failed fetch",
      gate.status === 403 && !!gate.error,
      `status ${gate.status}, error ${gate.error}`
    );
    check(
      "and the refusal carries words a child can read",
      typeof gate.say === "string" && gate.say.length > 0,
      JSON.stringify(gate.say)
    );

    if (travel) await favouritesTravel(page);

    check("the page logged no errors of its own", pageErrors.length === 0, pageErrors.join(" | "));
  } catch (e) {
    check(`the ${label} walk finished`, false, String(e));
  } finally {
    await context.close();
  }
}

/**
 * A television's heart reaches the browser, the browser's Watch later
 * reaches the television, and a newer un-heart from the television wins.
 */
async function favouritesTravel(page) {
  if (!existsSync(tokenFile)) {
    console.log(`  skip favourites travel — no device token at ${tokenFile}`);
    return;
  }
  const nest = watchUrl("share00000b");
  const addedAt = Date.now();
  const sent = await device("POST", {
    profilesState: {
      [kidId]: {
        watchlist: [{ u: nest, t: "How a nest is built", c: "Nature", th: "", d: 540, a: addedAt }]
      }
    }
  });
  check("the hub takes a television's watch state", sent.status === 200, `status ${sent.status}`);

  await page.click("#tab-you");
  await page.waitForSelector("#shelf-favorites", { timeout: 15000 });
  const hearted = await page.locator("#shelf-favorites").innerText();
  check(
    "a television's heart is on the browser's You tab",
    hearted.includes("How a nest is built"),
    JSON.stringify(hearted.slice(0, 120))
  );

  // The browser's own write, through the hold menu a child uses.
  await page.click("#tab-home");
  await page.waitForSelector("#main .grid.feed .card", { timeout: 15000 });
  const card = page.locator("#main .grid.feed .card").first();
  await card.scrollIntoViewIfNeeded();
  const box = await card.boundingBox();
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 3);
  await page.mouse.down();
  await page.waitForTimeout(800);
  await page.mouse.up();
  await page.waitForSelector("#hold-menu[open]", { timeout: 5000 });
  const heldTitle = (await page.locator("#holdTitle").innerText()).trim();
  await page.locator("#holdRows button", { hasText: "Add to Watch later" }).click();
  await page.waitForFunction(() => !document.getElementById("hold-menu").open, null, { timeout: 5000 });
  const pulled = await device("GET");
  const kid = (pulled.json && pulled.json.profilesState && pulled.json.profilesState[kidId]) || {};
  const later = kid.watchLater || [];
  check(
    "the browser's Watch later is in what a television pulls",
    later.some((e) => e.t === heldTitle && String(e.u).startsWith(watchUrl(""))),
    `${heldTitle} in ${JSON.stringify(later.map((e) => e.t))}`
  );

  // An un-heart newer than the add, sent the way a television sends one.
  const gone = await device("POST", {
    profilesState: { [kidId]: { removed: { [nest]: addedAt + 1000 } } }
  });
  check("the hub takes a television's un-heart", gone.status === 200, `status ${gone.status}`);
  await page.click("#tab-you");
  await page.waitForSelector("#main .shelf", { timeout: 15000 });
  // An empty shelf may say so or not be drawn at all; either is "gone".
  const shelf = page.locator("#shelf-favorites");
  const after = (await shelf.count()) ? await shelf.innerText() : "";
  check(
    "and the newer un-heart wins in the browser",
    !after.includes("How a nest is built"),
    JSON.stringify(after.slice(0, 120))
  );
}

console.log(`engine: ${engineName}`);
const browser = await engine.launch();
try {
  await walk(browser, "phone", { width: 390, height: 844 }, true);
  await walk(browser, "tablet", { width: 1024, height: 768 }, false);
} finally {
  await browser.close();
}

if (failures.length) {
  console.error(`\n${failures.length} smoke check(s) failed: ${failures.join(", ")}`);
  process.exit(1);
}
console.log("\nkid page smoke: all green");
