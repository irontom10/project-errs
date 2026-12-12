import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

const page = name => readFileSync(new URL('../../main/resources/templates/internal/pages/' + name + '.html', import.meta.url), 'utf8');

// DECIMAL(18,4) stock quantities and DECIMAL(10,3) hours can be smaller
// than 0.01. The templates should display the original BigDecimal.
for (const [name, fields] of Object.entries({
  'workorder/parts-window': ['p.qty'],
  'workorder/labor-window': ['l.hours'],
  'workorder/detail': ['l.qty','p.qty'],
  'inventory/history': ['m.quantityChange'],
  'inventory/low': ['r.onHand','r.minimumQuantity','r.reorderQuantity'],
  'parts/detail': ['part.onHand','part.minimumQuantity','part.reorderQuantity','kc.quantity','mv.quantityChange']
})) {
  test(name + ' keeps fractional units', () => {
    const html = page(name);
    for (const field of fields) {
      assert.ok(html.includes(field));
      assert.ok(!html.includes('formatDecimal(' + field + ','), field);
    }
  });
}

test('expanded labor handles missing time before multiplying', () => {
  assert.ok(page('workorder/labor-window').includes('l.hours == null'));
});
