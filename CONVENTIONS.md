# ERRS application conventions (binding for all module work)

The application replaces Autos2000 (legacy Access desktop app) with a
browser application that looks and operates like the legacy app. The
transaction engine `net.errs.engine` is the ONLY accounting/money
implementation: modules never recompute totals, taxes, allocations or
journal entries.

## 1. Page skeleton (copy exactly; add module files only)

```html
<!DOCTYPE html>
<html lang="en" xmlns:th="http://www.thymeleaf.org">
<head th:replace="~{internal/layout/a2kbase :: head('Page Title')}"></head>
<body>
<div class="a2k-desktop">
  <div th:replace="~{internal/fragments/a2k/menubar :: menubar}"></div>
  <div style="padding:8px;">
    <div class="a2k-window">
      <div th:replace="~{internal/fragments/a2k/titlebar :: tb('Window Title')}"></div>
      <div class="a2k-toolbar"> ... .a2k-toolbtn buttons ... </div>
      <div class="a2k-gridwrap"> <table class="a2k-grid"> ... </table> </div>
    </div>
  </div>
  <div th:replace="~{internal/fragments/a2k/statusbar :: statusbar}"></div>
</div>
</body>
</html>
```

Visual rules: use ONLY classes defined in `static/css/a2k.css`
(desktop gray, maroon titlebars, black grids, beveled controls, Tahoma
11px). No rounded cards, no animations, no oversized whitespace, no
generic dashboard styling. Module-specific CSS (only if unavoidable)
goes in `static/css/<module>.css`, linked from that module's pages —
never edit a2k.css or shared fragments.

Thymeleaf 3.1 note: dynamic `th:replace="${content}"` does NOT split
"template :: selector" strings. Use literal fragment expressions only.

## 2. Fixed module routes (legacy menu parity)

/workorders, /canned, /employees, /customers, /accounting, /vendors,
/parts, /inventory, /labor, /reports, /system. Sub-pages under the same
prefix (/customers/123 etc.). Main menu links already point here.

## 3. Navigation registration

Each module registers its menubar dropdown by implementing
`net.errs.common.nav.NavMenuContributor` as a @Component returning
`new NavMenu("<legacy label>", List.of(new NavItem("...", "/route")))`.
Labels must be one of NavMenu.LEGACY_LABELS. Never edit shared nav
files or the main menu page.

## 4. Backend layout

- Package `net.errs.internal.<module>`: `<Module>PageController`
  (Thymeleaf page routes), `<Module>ApiController` (REST `/api/v1/...`),
  `<Module>Service` (plain JDBC via EngineDb + injected DataSource).
- Engine access: inject `net.errs.common.engine.EngineHolder`, call
  `engine().workOrders()` etc. Shop id from `ShopContext`.
- Financial mutations ONLY through engine services. Reads of historical
  rows use plain EngineDb queries (read-only browsing is fine).
- Money: `net.errs.engine.Money` (BigDecimal scale 2 HALF_UP). Never
  double, never ad-hoc setScale.
- Errors: throw `ErrsException.Validation/State/Duplicate/Mapping/
  Invariant`; GlobalExceptionHandler maps them (400/409/500) for both
  pages and /api/** JSON. Never swallow engine exceptions.
- API contract: list endpoints accept `?q=&page=&size=` (size cap 500),
  return JSON; mutations accept/return JSON; duplicate submissions are
  idempotent (schema unique keys + engine Duplicate).

## 5. Data rules

- The dev instance serves ONE shop (`errs.shop-id`), the imported
  historical population (tools/import_history.py). Preserve imported
  identifiers; never update/delete imported rows outside engine
  operations (reopen/reclose/reversal are engine operations).
- No runtime DDL. Schema changes go through errs-web/errs-db
  migrations only, and must be reported to the integrator.
- Never point at or touch production/remote databases.

## 6. Tests

- Name every test class `Engine<Thing>Test` so `-Dtest='Engine*Test'`
  runs it. NEVER run plain `mvnw test` (BackendApplicationTests hits a
  remote DB). Run: `./mvnw -Dtest='Engine*Test' -DfailIfNoTests=false test`.
- Web/API tests use MockMvc against the local disposable DB and must
  clean up or use unique fixtures; they may create rows (disposable DB).
- Cover: happy path, invalid input (400), duplicate submission (409 or
  idempotent), rollback (no partial commit), and one historical row read.

## 7. Git

- Work on branch `worker/<slug>` in your assigned worktree. Commit
  often; never push. Do not modify files outside your module's
  packages/templates/css/tests (shared-file changes come back to the
  integrator). If you need a new config key or dependency, note it in
  your final report instead of editing shared config.