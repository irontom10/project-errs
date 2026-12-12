# ERRS native theme (first pass)

Opt-in presentation layer for Project-ERRS. Navy, gold, gray and JetBrains Mono match the original internal layout. The legacy UI stays default; click Theme: Legacy in the menu bar to enable the native theme. Preference is per browser. No transaction logic, routes, schema or dependencies change.

This branch intentionally adds an alternate stylesheet, a browser preference script, and two includes to the shared head. It does not replace the legacy templates or change a2k.css. Inline colors in legacy templates may need page-specific adjustments; document-specific print layouts are not implemented by this theme. No live browser/database integration tests have been run.

Verification before merging: compare both modes on main menu, work order detail, customer and inventory lists, dialogs, reports, and print preview. Confirm form actions and HTMX navigation still work, and run the existing disposable-DB test battery only (see CONVENTIONS.md).

Toolbar correction: theme script and shared navigation initializer are idempotent; one theme control survives repeated script execution and HTMX swaps. Native menu stays a single scrollable row. Its fixed-position dropdowns are clamped to the viewport and close on strip scroll, resize, theme change or outside click. Legacy menu wrapping remains unchanged. Part detail actions are grouped independently of the stock indicator. No backend changes.

Adaptive maintenance follow-up: main menu, Part Detail, Part Search, and Add/Edit Part opt into a dedicated viewport and scoped responsive CSS. Part Search's GET form ends before the result rows: each Add-to-WO POST is independent and the search retains its `wo` context. Existing part mutations and price-level bindings remain unchanged. Part Detail's notes, vendor reference fields and price inputs fit narrow panels. Source structure and form contracts checked; live application tests pending.
