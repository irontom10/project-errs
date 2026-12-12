# Navigation prefetch

The vendored HTMX preload 2.1.2 extension is loaded by every shared shell.
The delegated intent scheduler uses its custom event on audited native
links; GET pagination buttons serialize successful form controls plus
the clicked submitter and use the same HX-Preloaded protocol. No global
hx-boost or replacement of normal navigation. No eager crawl or requests
on every keystroke. Hover/focus dwell 160ms, at most 16 per document,
300ms between requests, repeated URL suppressed for five seconds.
Touch initiation is best-effort; ordinary navigation never waits.

NavigationPrefetch filters speculative requests against an explicit
read-only route allowlist. Successful HTML is held for at most five
seconds in server memory (32 entries, 512 KiB each, two concurrent
renders). Only authenticated existing sessions with the ERRS AuthUser
principal participate. The key includes session, user, shop, URI,
exact query, and language. An ordinary GET consumes a cached response
once, only after module authorization. Browser no-store remains;
no shared HTTP cache or persistent browser storage is introduced.
Writes invalidate the cache before and after execution. Multi-process
deployments or external database writers are not synchronized;
short TTL bounds staleness. No cached data is reused across sessions.

Included: menu navigation, selected maintenance lists and details,
company/pricing tabs, safe pagination. Excluded: logout/login, POST
and other mutations, new-number forms, payment and accounting detail
screens, user administration, print/export/report generation, bulk
price operations, expensive inventory valuation and computed sorts,
large page sizes, logo payloads, downloads, external URLs, hashes,
and HTMX fragment requests (different response contract). Add future
routes only after auditing GET side effects and bounded cost. Use
data-no-prefetch on links/containers to opt out. Unsupported browsers
and anonymous development sessions retain ordinary navigation.

No schema change. Measure actual hit rates and latency in the deployed
application; browser-visible requests are still authenticated GETs.
