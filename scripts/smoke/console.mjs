/**
 * The parents' console, driven in a real browser.
 *
 * ## Why this exists
 *
 * smoke.mjs walks the kid page; nothing walked the console, and the console
 * is where the worst defect of 10.10 lived. Every kid edit sent the whole
 * profiles array back, the browser wrote an open-ended pause (Long.MAX_VALUE)
 * as 9223372036854776000, and the hub read that back as a negative number,
 * so renaming a kid on the console quietly let them watch again. HubWebTest
 * pins the hub's half in Kotlin; only a browser can show the page's half, so
 * this sets the pause, renames the kid, reloads, and reads the line again.
 *
 * It also holds the console's layout to what 10.10 promised: one column on a
 * phone, the list beside the page from 1000px, the hub's mark and address on
 * the signed-out cards, a row that moves when its handle is dragged, and a
 * recovery token that can be copied (with an honest fallback where the
 * clipboard API does not exist) and downloaded.
 *
 * ## What it must never do
 *
 * Touch the network. It drives SmokeHub, which has no election and no crawl,
 * and the first-run reveal is drawn from canned replies to /setup, /password
 * and /login, so the hub it runs against is never claimed and a second run
 * meets the same hub. Everything it changes it puts back: the name, the
 * pause, the row order.
 *
 * Run: node scripts/smoke/console.mjs <baseUrl> <adminToken>
 * In WebKit, the iPad's engine: SMOKE_BROWSER=webkit before it (engine.mjs).
 * (SmokeHub's admin token is smoke-admin-token.) Shots land in build/shots.
 */

import { engine, engineName } from "./engine.mjs";
import { mkdirSync, readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";

const [baseUrl, adminToken] = process.argv.slice(2);
if (!baseUrl || !adminToken) {
  console.error("usage: console.mjs <baseUrl> <adminToken>");
  process.exit(2);
}
const host = new URL(baseUrl).host;
const shots = fileURLToPath(new URL("../../build/shots/", import.meta.url));
mkdirSync(shots, { recursive: true });

const failures = [];
function check(name, ok, detail) {
  if (ok) {
    console.log(`  ok   ${name}`);
  } else {
    console.log(`  FAIL ${name}${detail ? " — " + detail : ""}`);
    failures.push(name);
  }
}

// A thrown exception, or a console error the page wrote itself. Not a
// resource that failed to load: the boot's /api/state is a 401 until the
// sign-in, and that is the hub answering correctly.
function watchErrors(page, into) {
  page.on("pageerror", (e) => into.push(String(e)));
  page.on("console", (m) => {
    if (m.type() !== "error") return;
    const text = m.text();
    if (text.includes("Failed to load resource")) return;
    into.push(text);
  });
}

// Every page photographed is also read for its fonts. A control does not
// inherit the page's font on its own, so one rule missing from the stylesheet
// drew the console's buttons in the browser's default: Arial in Chromium,
// Times in WebKit, and no assertion about text could tell.
const strayFonts = new Set();
async function shot(page, name) {
  const stray = await page.evaluate(() => {
    const own = getComputedStyle(document.body).fontFamily;
    return [...document.querySelectorAll("button, input, select, textarea")]
      .filter((n) => getComputedStyle(n).fontFamily !== own)
      .map((n) => n.tagName.toLowerCase() + (n.id ? "#" + n.id : n.className ? "." + n.className : ""));
  });
  for (const s of stray) strayFonts.add(s);
  await page.screenshot({ path: shots + name + ".png", fullPage: true });
}
const shown = (page, sel) => page.$eval(sel, (n) => getComputedStyle(n).display !== "none");
const pauseRow = '#page [data-control="rules-pause"]';
const OPEN = "Until I turn it back on";
const PAUSED_OPEN = "Paused until you turn it back on";

/** The kid's Name field on their page. */
const nameField = (page) =>
  page.locator("#page label.field").filter({ has: page.locator("span", { hasText: /^Name$/ }) }).locator("input");

async function rename(page, to) {
  await nameField(page).fill(to);
  await nameField(page).press("Tab");
  await page.waitForFunction(
    (n) => [...document.querySelectorAll("#nav button.row .name")].some((e) => e.textContent.trim().endsWith(n)),
    to,
    { timeout: 15000 }
  );
}

/** The listing card's row names, top to bottom, without their numbers. */
const rowNames = (page) =>
  page.$$eval('#page [data-control="listing-rows"] ul.rows > li .grow > :first-child', (ns) =>
    ns.map((n) => n.textContent.replace(/^\d+\.\s*/, "").trim())
  );

/**
 * The first-run reveal, drawn from canned replies so no hub is claimed.
 * [secure] false makes the page believe it is on plain HTTP, which is what
 * a LAN address is, so the Copy fallback runs.
 */
async function reveal(browser, secure) {
  const token = "rk-smoke-" + (secure ? "secure" : "plain") + "-0123456789";
  // No service worker here. In WebKit, requests from a page it controls go
  // past page.route, so the canned replies below were never used: the real
  // hub was asked to set a password and refused. The walk above keeps it.
  const context = await browser.newContext({
    viewport: { width: 390, height: 844 }, acceptDownloads: true, serviceWorkers: "block"
  });
  // Only Chromium has clipboard permissions to grant; asking WebKit for them
  // throws before the page is ever opened. There the Copy still has to say
  // what it did, and the read-back is skipped out loud, not passed quietly.
  const canReadClipboard = engineName === "chromium";
  if (secure && canReadClipboard) await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: baseUrl });
  if (!secure) {
    await context.addInitScript(() => {
      Object.defineProperty(window, "isSecureContext", { get: () => false });
    });
  }
  const page = await context.newPage();
  const errors = [];
  watchErrors(page, errors);
  const json = (body) => ({ status: 200, contentType: "application/json", body: JSON.stringify(body) });
  await page.route(baseUrl + "/setup", (r) => r.fulfill(json({ password: false })));
  await page.route(baseUrl + "/password", (r) => r.fulfill(json({ recovery: token })));
  await page.route(baseUrl + "/login", (r) => r.fulfill(json({ session: "canned" })));
  const label = secure ? "(secure)" : "(plain HTTP)";
  try {
    await page.goto(baseUrl + "/", { waitUntil: "domcontentloaded" });
    await page.waitForSelector("#claim:not([hidden])", { timeout: 15000 });
    await page.fill("#claimToken", "from-the-log");
    await page.fill("#claimNext", "a long hub password");
    await page.fill("#claimAgain", "a long hub password");
    await page.click("#claimGo");
    await page.waitForSelector("#reveal:not([hidden])", { timeout: 15000 });
    check(`the reveal shows the hub's mark and address ${label}`,
      (await page.textContent("#reveal .brandmark .where")) === "at " + host);
    check(`the reveal shows the token ${label}`, (await page.textContent("#revealValue")) === token);
    check(`Continue waits for the box ${label}`, await page.isDisabled("#revealGo"));

    await page.click("#revealCopy");
    await page.waitForFunction(() => document.getElementById("revealSaid").textContent.length > 0, null, { timeout: 5000 });
    const said = await page.textContent("#revealSaid");
    if (secure) {
      check("Copy on a secure origin says Copied.", said === "Copied.", said);
      if (canReadClipboard) {
        const pasted = await page.evaluate(() => navigator.clipboard.readText()).catch((e) => String(e));
        check("and the clipboard holds the token", pasted === token, pasted);
      } else {
        console.log(`  skip and the clipboard holds the token (${engineName} cannot be granted a clipboard to read)`);
      }
    } else {
      check("Copy without the clipboard API says what it did", /^(Copied\.|Selected — press Ctrl\+C)/.test(said), said);
    }

    const [download] = await Promise.all([page.waitForEvent("download"), page.click("#revealDownload")]);
    const file = download.suggestedFilename();
    const where = new URL(baseUrl).hostname.replace(/[^A-Za-z0-9.-]+/g, "-");
    check(`Download names the hub and the day ${label}`,
      new RegExp("^yosemite-kids-hub-recovery-" + where.replace(/\./g, "\\.") + "-\\d{4}-\\d{2}-\\d{2}\\.txt$").test(file), file);
    const text = readFileSync(await download.path(), "utf8");
    check(`the file holds the token and the hub's address ${label}`, text.includes(token) && text.includes(host));

    await page.check("#revealSaved");
    check(`ticking the box enables Continue ${label}`, !(await page.isDisabled("#revealGo")));
    if (secure) await shot(page, "d2-web-09-reveal-390");
    check(`the reveal logged no errors ${label}`, errors.length === 0, errors.join(" | "));
  } catch (e) {
    check(`the reveal walk finished ${label}`, false, String(e));
  } finally {
    await context.close();
  }
}

console.log(`engine: ${engineName}`);
const browser = await engine.launch();
const pageErrors = [];
const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
watchErrors(page, pageErrors);

try {
  // --- signing in, at phone width ---------------------------------------
  await page.goto(baseUrl + "/", { waitUntil: "domcontentloaded" });
  await page.waitForSelector("#claim:not([hidden]), #login:not([hidden])", { timeout: 15000 });
  if (await page.isVisible("#claim")) {
    check("the first-run card shows the hub's mark and address",
      (await page.textContent("#claim .brandmark .where")) === "at " + host);
    await page.click("#claimSkip");
  }
  await page.waitForSelector("#login:not([hidden])");
  check("the sign-in card shows the hub's mark and address",
    (await page.textContent("#login .brandmark .where")) === "at " + host);
  await shot(page, "d2-web-01-signin-390");
  await page.fill("#token", adminToken);
  await page.click("#signin");
  await page.waitForSelector("#app:not([hidden])", { timeout: 15000 });
  await page.waitForFunction(() => document.querySelectorAll("#page .card").length > 0, null, { timeout: 15000 });
  check("at 390px the list beside the page is not shown", !(await shown(page, "#nav")));
  check("and the root still leads with the kids and the groups",
    (await page.textContent("#page")).includes("Kids & content"));
  await shot(page, "d2-web-03-root-390");

  // --- the same page, wide ----------------------------------------------
  await page.setViewportSize({ width: 1280, height: 900 });
  await page.waitForFunction(() => document.getElementById("title").textContent === "Overview", null, { timeout: 5000 });
  check("at 1280px the list is shown", await shown(page, "#nav"));
  const nav = await page.locator("#nav").boundingBox();
  const body = await page.locator("#page").boundingBox();
  check("and the page lies to its right", nav && body && nav.x + nav.width <= body.x, JSON.stringify({ nav, body }));
  check("and the root no longer repeats the list", !(await page.textContent("#page")).includes("Kids & content"));
  check("no row is current at the root", (await page.locator("#nav li.current").count()) === 0);
  check("the overview's family pause offers both lengths", (await page.locator(pauseRow + " button").count()) === 2);
  await shot(page, "d2-web-02-home-1280");

  // --- Ada's open-ended pause survives a rename -------------------------
  // By the row's own target, and waited on: the overview carries the
  // family's pause row too, so a wait for any pause row is already over.
  const adaRow = page.locator("#nav button.row", { hasText: "Ada" }).first();
  const adaHash = await adaRow.getAttribute("data-go");
  await adaRow.click();
  await page.waitForFunction((h) => location.hash === h, adaHash, { timeout: 15000 });
  await nameField(page).waitFor({ timeout: 15000 });
  check("Ada's row is the current one",
    (await page.locator("#nav li.current button.row").getAttribute("data-go")) === adaHash);
  await shot(page, "d2-web-04-kid-1280");
  if ((await page.locator(pauseRow + " button").count()) === 1) {
    // A run that died half way left her paused; Resume first.
    await page.locator(pauseRow + " button").click();
    await page.waitForFunction((s) => document.querySelectorAll(s + " button").length === 2, pauseRow, { timeout: 15000 });
  }
  check("her pause offers both lengths", (await page.locator(pauseRow + " button").count()) === 2);
  await page.locator(pauseRow + " button", { hasText: OPEN }).click();
  await page.waitForFunction((a) => document.querySelector(a[0]).textContent.includes(a[1]), [pauseRow, PAUSED_OPEN], { timeout: 15000 });
  const navAda = () => page.locator("#nav li", { hasText: "Ada" }).first().textContent();
  check(`her page and her row say "${PAUSED_OPEN}"`, (await navAda()).includes(PAUSED_OPEN), await navAda());

  await rename(page, "Ada Smoke");
  await page.reload({ waitUntil: "domcontentloaded" });
  await page.waitForSelector(pauseRow, { timeout: 15000 });
  check("after a rename and a reload her page still says it",
    (await page.textContent(pauseRow)).includes(PAUSED_OPEN), await page.textContent(pauseRow));
  check("and so does her row", (await navAda()).includes(PAUSED_OPEN), await navAda());
  await shot(page, "d2-web-05-kid-renamed-1280");
  await rename(page, "Ada");
  await page.locator(pauseRow + " button", { hasText: "Resume" }).click();
  await page.waitForFunction((s) => document.querySelectorAll(s + " button").length === 2, pauseRow, { timeout: 15000 });
  check("Resume lifts it", !(await page.textContent(pauseRow)).includes(PAUSED_OPEN));

  // --- a handle drag moves a row ----------------------------------------
  await page.evaluate(() => { location.hash = "#/listing"; });
  await page.waitForSelector('#page [data-control="listing-rows"] ul.rows > li button.handle', { timeout: 15000 });
  const before = await rowNames(page);
  const wasDefault = !(await page.locator('#page [data-control="listing-rows"] button', { hasText: "Reset to default" }).count());
  const rows = page.locator('#page [data-control="listing-rows"] ul.rows > li');
  const grip = await rows.nth(0).locator("button.handle").boundingBox();
  const second = await rows.nth(1).boundingBox();
  const x = grip.x + grip.width / 2;
  const y = grip.y + grip.height / 2;
  await page.mouse.move(x, y);
  await page.mouse.down();
  await page.mouse.move(x, y + 8, { steps: 2 });
  await page.mouse.move(x, second.y + second.height * 0.7, { steps: 8 });
  await page.mouse.up();
  await page.waitForFunction(
    (first) => {
      const n = document.querySelector('#page [data-control="listing-rows"] ul.rows > li .grow > :first-child');
      return n && n.textContent.replace(/^\d+\.\s*/, "").trim() !== first;
    },
    before[0],
    { timeout: 15000 }
  ).catch(() => {});
  const after = await rowNames(page);
  check("dragging the first handle below the second swaps the two rows",
    after[0] === before[1] && after[1] === before[0], JSON.stringify({ before: before.slice(0, 2), after: after.slice(0, 2) }));
  await shot(page, "d2-web-06-listing-1280");
  if (wasDefault) {
    await page.locator('#page [data-control="listing-rows"] button', { hasText: "Reset to default" }).click();
    await page.waitForFunction(
      () => !/Reset to default/.test(document.querySelector('#page [data-control="listing-rows"]').textContent),
      null,
      { timeout: 15000 }
    );
  }

  // --- every other page at 1280, for the eye ----------------------------
  const pages = ["channels", "devices", "screening", "playback", "backup"];
  for (let i = 0; i < pages.length; i++) {
    await page.evaluate((p) => { location.hash = "#/" + p; }, pages[i]);
    await page.waitForFunction((p) => {
      const cur = document.querySelector("#nav li.current button");
      return cur && cur.dataset.go === "#/" + p;
    }, pages[i], { timeout: 15000 });
    await page.waitForTimeout(300);
    await shot(page, `d2-web-${String(10 + i).padStart(2, "0")}-${pages[i]}-1280`);
  }
  check("every page marks its row in the list", true);

  check("the console reported no trouble", await page.isHidden("#trouble"),
    await page.textContent("#troubleWhat").catch(() => ""));
  check("the console logged no errors of its own", pageErrors.length === 0, pageErrors.join(" | "));
} catch (e) {
  check("the console walk finished", false, String(e));
}

await reveal(browser, true);
await reveal(browser, false);
await browser.close();
check("every button and field wears the page's font", strayFonts.size === 0, [...strayFonts].join(", "));

if (failures.length) {
  console.error(`\n${failures.length} console check(s) failed: ${failures.join(", ")}`);
  process.exit(1);
}
console.log("\nconsole smoke: all green");
