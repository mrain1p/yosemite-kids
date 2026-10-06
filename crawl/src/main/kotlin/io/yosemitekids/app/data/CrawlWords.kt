package io.yosemitekids.app.data

/**
 * What the faces say about the hub's crawl, written once.
 *
 * The console's Search index card and the phone's hub row both say the crawl
 * is standing aside for a child watching in a browser, about the same count
 * (`HubCrawl.stoodAside`, carried as `standingAside` on `/api/state` and as
 * `crawlWaits` on the hub's `/status`). Each face used to build the sentence
 * itself, and the hub's own log line called the same count ticks, so a word
 * changed on one face left the others saying something else about it. The
 * hub renders this into `/api/state` (as it does [CatalogueWords]) and the
 * phone calls it.
 */
object CrawlWords {

    /** The crawl standing aside for a watching child [n] turns in a row; lower case, for the middle of a line. */
    fun standingAside(n: Int): String =
        "standing aside for a watching child, $n " + (if (n == 1) "turn" else "turns") + " in a row"
}
