/**
 * Which browser engine a smoke walk drives.
 *
 * Both walks ran in Chromium and nothing else, while the browser this face
 * exists for is an iPad's, which is WebKit. `SMOKE_BROWSER=webkit` runs the
 * same walk in Playwright's WebKit build; unset, it is Chromium as before.
 *
 * What a WebKit pass is and is not: it is Safari's layout, CSS and script
 * engine, so a rule or an API Safari lacks fails here instead of on a child's
 * tablet. It is not iOS. The hold gesture, the home-screen install and the
 * Back swipe are still only seen on a real iPad, and its media stack is the
 * desktop port's, so a playback result here is a hint and not a verdict.
 *
 * One place, so the two walks cannot disagree about what the variable means,
 * and a misspelt engine is an error and not a quiet Chromium run reported as
 * the WebKit one.
 */

import { chromium, webkit } from "playwright";

const engines = { chromium, webkit };

export const engineName = process.env.SMOKE_BROWSER || "chromium";

if (!engines[engineName]) {
  console.error(`SMOKE_BROWSER must be one of: ${Object.keys(engines).join(", ")} (got '${engineName}')`);
  process.exit(2);
}

export const engine = engines[engineName];
