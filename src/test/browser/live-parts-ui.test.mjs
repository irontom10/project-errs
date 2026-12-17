// Real-browser (Playwright/Chromium headless) verification of the
// round-8 parts/purchasing/canned UI workflows against the private
// dev instance (port 8094, dev profile). Run with the dev instance
// up and fixtures seeded (BR16 tags):
//   node src/test/browser/live-parts-ui.test.mjs
//
// Covers: alias search on the parts list, Tire Search (Limit to
// Tires), PO datasheet Quick Add (part + vendor QA dialogs), the
// order-form print surface from PO detail, canned parts/labor
// blow-ups, the canned conformation (frmCannedConfirm) after a real
// copy-to-WO, and the frmSelectLabel label-sheet print. Every page
// visit is console-error checked.
import { createRequire } from 'node:module';

const BASE = process.env.ERRS_BASE || 'http://127.0.0.1:8094';
const RUN = 'BR16';

let chromium;
try {
  ({ chromium } = await import('playwright'));
} catch {
  ({ chromium } = createRequire(import.meta.url)(
      '/usr/lib/node_modules/playwright'));
}

const consoleErrors = [];
const IGNORE = [/favicon/i];

function watch(page, label) {
  page.on('console', (msg) => {
    if (msg.type() !== 'error') return;
    const t = msg.text();
    if (!IGNORE.some((re) => re.test(t))) {
      consoleErrors.push(`${label}: ${t}`);
    }
  });
  page.on('pageerror', (err) => {
    consoleErrors.push(`${label}: ${err.message}`);
  });
}

let failures = 0;
function check(name, ok, detail) {
  if (ok) {
    console.log(`PASS ${name}`);
  } else {
    failures++;
    console.log(`FAIL ${name}${detail ? ' — ' + detail : ''}`);
  }
}

const browser = await chromium.launch({ headless: true });
const page = await browser.newPage();
watch(page, 'live-parts-ui');

try {
  // 1. Alias search: typing the alias number finds the catalog part
  //    (kb/06 symmetric resolution; 12c10ee).
  await page.goto(`${BASE}/parts?q=ALQALT-${RUN}`);
  check('alias search lists the part',
        (await page.locator('td', { hasText: `ALQ-${RUN}` }).count()) > 0,
        'ALQALT query must match the part via part_aliases');

  // 2. Tire Search: the nav entry and the tires=on restriction
  //    (6c8952a).
  check('Tire Search nav entry exists',
        (await page.locator('a[href="/parts?tires=on"]').count()) > 0);
  await page.goto(`${BASE}/parts?tires=on`);
  check('tire search lists the tire fixture',
        (await page.locator('td', { hasText: `TIREB-${RUN}` }).count())
        > 0);
  check('tire search excludes the non-tire fixture',
        (await page.locator('td', { hasText: `ALQ-${RUN}` }).count()) === 0);
  const tiresBox = page.locator('input[name="tires"]');
  check('Limit to Tires checkbox is checked',
        await tiresBox.isChecked());

  // 3. Vendor Quick Add on the PO datasheet (1d2cddc).
  await page.goto(`${BASE}/purchasing/new`);
  await page.click('#vqa-open');
  check('vendor QA dialog opens',
        await page.locator('#qa-vendor').isVisible());
  await page.fill('#qa-vendor-name', `VQA-${RUN}`);
  await page.click('#qa-vendor-quick');
  await page.waitForFunction(
      (n) => {
        const sel = document.getElementById('po-vendor');
        return sel && [...sel.options].some(
            (o) => o.textContent === n && sel.value === o.value);
      },
      `VQA-${RUN}`, { timeout: 5000 });
  check('vendor QA created and selected the vendor', true);

  // 4. Part Quick Add: unknown typed number raises the QA prompt;
  //    &Quick Add creates the part and re-submits the PO form.
  await page.locator('[name="linePartNumber"]').first()
      .fill(`QAP-${RUN}`);
  await page.locator('[name="lineDescription"]').first()
      .fill('Quick Add browser fixture');
  await page.locator('[name="lineQuantity"]').first().fill('1');
  await page.click('button:has-text("Create Purchase Order")');
  check('part QA dialog raises on unknown number',
        await page.locator('#qa-part').isVisible());
  check('QA prompt shows the typed number',
        (await page.locator('#qa-part-number').textContent())
        === `QAP-${RUN}`);
  check('&Setup link carries the typed number',
        (await page.locator('#qa-part-setup').getAttribute('href'))
        === `/parts/new?number=QAP-${RUN}`);
  await page.click('#qa-part-quick');
  await page.waitForURL(/\/purchasing\/\d+$/, { timeout: 8000 });
  check('Quick Add re-submits to the PO detail', true);
  const poUrl = page.url();
  check('PO detail carries the quick-added part',
        (await page.locator(`td:has-text("QAP-${RUN}")`).count()) > 0,
        poUrl);

  // The part really exists in the catalog now.
  await page.goto(`${BASE}/parts?q=QAP-${RUN}`);
  check('quick-added part exists in the catalog',
        (await page.locator('td', { hasText: `QAP-${RUN}` }).count()) > 0);

  // 5. Order-form print surface from the PO detail (kb/15 delta).
  await page.goto(poUrl);
  const printHref = await page
      .locator('a[href*="/reports/print/order-form"]').first()
      .getAttribute('href');
  check('PO detail offers the order-form print link',
        printHref != null && printHref.includes('po='));
  await page.click('a[href*="/reports/print/order-form"]');
  await page.waitForLoadState('domcontentloaded');
  check('order-form print renders the PO',
        (await page.locator('td',
            { hasText: 'Quick Add browser fixture' }).count()) > 0
        && (await page.locator('td',
            { hasText: `VQA-${RUN}` }).count()) > 0,
        page.url());

  // 6. Canned blow-ups (a09c70c): kind-split windows.
  await page.goto(`${BASE}/canned/269`);
  await page.click('a:has-text("Parts Blow-Up")');
  await page.waitForURL('**/canned/269/parts');
  check('parts blow-up shows part lines only',
        (await page.locator('td', { hasText: 'BrowserUpPart BR16' }).count())
        > 0
        && (await page.locator('td',
            { hasText: 'BrowserUpLabor BR16' }).count()) === 0,
        page.url());
  await page.goto(`${BASE}/canned/269`);
  await page.click('a:has-text("Labor Blow-Up")');
  await page.waitForURL('**/canned/269/labor');
  check('labor blow-up shows labor lines only',
        (await page.locator('td',
            { hasText: 'BrowserUpLabor BR16' }).count()) > 0
        && (await page.locator('td',
            { hasText: 'BrowserUpPart BR16' }).count()) === 0,
        page.url());

  // 7. frmCannedConfirm: real copy-to-WO then the conformation.
  await page.goto(`${BASE}/canned/269`);
  await page.fill('input[name="woId"]', '20759');
  await page.click('button:has-text("Copy lines to WO")');
  await page.waitForURL(/\/canned\/269\?imported=20759/,
                        { timeout: 8000 });
  check('conformation dialog shows after copy',
        (await page.locator('text=Canned Job was imported successfully')
            .count()) > 0);
  check('conformation shows the matched vehicle fields',
        (await page.locator('text=BRAC').count()) > 0
        && (await page.locator('text=MODEL-BR16').count()) > 0);

  // 8. frmSelectLabel label sheet (421a395).
  await page.goto(`${BASE}/reports/print/parts-barcode`
                  + `?q=LBQSKU-${RUN}&pCols=2&pStart=5`);
  check('label sheet renders the grid note',
        (await page.locator('text=labels per row').count()) > 0);
  check('label sheet carries the fixture part',
        (await page.locator('td, div',
            { hasText: `LBQB-${RUN}` }).count()) > 0,
        page.url());

  // Console-error battery.
  check('no console errors across all flows',
        consoleErrors.length === 0, consoleErrors.join(' | '));
} catch (err) {
  failures++;
  console.log(`FAIL exception — ${err.message}`);
} finally {
  await browser.close();
}

console.log(failures === 0
    ? 'live-parts-ui: ALL PASS'
    : `live-parts-ui: ${failures} FAILURE(S)`);
process.exit(failures === 0 ? 0 : 1);
