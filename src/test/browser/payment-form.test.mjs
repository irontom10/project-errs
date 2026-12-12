import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const html = readFileSync(new URL('../../main/resources/templates/internal/pages/workorder/payment.html', import.meta.url), 'utf8');

test('Update and payment entry share the payable-invoice guard', () => {
  for (const tag of ['button', 'form']) {
    assert.ok(html.match(new RegExp('<' + tag + '[^>]*'))[0].includes('th:if="${payable}"'));
  }
  assert.ok(html.includes("invoice.status == 'issued' or invoice.status == 'paid'"));
  assert.ok(html.includes('invoice.balance gt 0'));
});
test('amount is bounded by balance, and reference is required', () => {
  const field = name => html.match(/<input\b[^>]*>/g).find(t => t.includes('name="' + name + '"'));
  for (const attr of ['required','type="number"','min="0.01"','step="0.01"', 'th:max="${invoice.balance}"','th:value="${invoice.balance}"']) {
    assert.ok(field('payment1').includes(attr), attr);
  }
  assert.ok(field('checkNumber').includes('required'));
  assert.ok(!html.includes('<td>Payment Amount</td>'));
});
