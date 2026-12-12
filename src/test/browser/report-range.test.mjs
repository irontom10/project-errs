import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

test('all report actions share the date constraint through edits and history restoration', () => {
  const from = Object.assign(new EventTarget(), {value:'2026-12-12'});
  const to = {};
  const window = new EventTarget();
  const document = {querySelector: () => ({elements:{from, to}})};
  runInNewContext(readFileSync(new URL('../../main/resources/static/scripts/errs-report-range.js', import.meta.url), 'utf8'), {window,document});
  assert.equal(to.min, '2026-12-12');
  from.value = '';
  from.dispatchEvent(new Event('input'));
  assert.equal(to.min, '');
  from.value = '2026-01-01';
  window.dispatchEvent(new Event('pageshow'));
  assert.equal(to.min, '2026-01-01');
});
