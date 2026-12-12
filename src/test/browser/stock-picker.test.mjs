import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

const read = path => readFileSync(new URL('../../main/' + path, import.meta.url), 'utf8');
const page = read('resources/templates/internal/pages/inventory/adjust.html');

test('stock adjustments never silently select the first match', () => {
  assert.ok(page.includes('<option value="">'));
  assert.ok(page.includes('th:disabled="${#lists.isEmpty(stockParts)}"'));
  assert.ok(page.includes('th:action="@{/inventory/adjust}"'));
  assert.ok(page.includes('name="q"'));
  assert.ok(read('resources/templates/internal/pages/parts/detail.html').includes('@{/inventory/adjust(partId=${part.partId})}'));
});

test('adjustment choices restrict exact IDs and search results to stock', () => {
  const service = read('java/net/errs/internal/parts/PartService.java');
  const picker = service.split('stockOptions(')[1]?.split('public List<PartOption> partOptions')[0];
  assert.ok(picker?.includes('stock_item = TRUE'));
  assert.ok(picker.includes('AND part_id = ?'));
  assert.ok(picker.includes('part_number LIKE ? OR description LIKE ?'));
  const controller = read('java/net/errs/internal/inventory/InventoryPageController.java');
  assert.ok(controller.includes('parts.stockOptions(partId,'));
});
