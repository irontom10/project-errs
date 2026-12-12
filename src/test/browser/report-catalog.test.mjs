import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

test('report search ignores action buttons and boundaries between columns', () => {
  const input = new EventTarget();
  const row = (...fields) => ({
    textContent: fields.join(''),
    cells: fields.map(textContent => ({textContent}))
  });
  const rows = [row('Open Tickets','Shop','WO1','Open'), row('Sales','Daily','R2','Open')];
  const nodes = {'report-search': input, 'report-rows': {rows}, 'report-count': {}, 'report-empty': {}};
  const document = {getElementById: id => nodes[id]};
  input.value = 'open';
  runInNewContext(readFileSync(new URL('../../main/resources/static/scripts/errs-report-catalog.js', import.meta.url), 'utf8'), {document});
  assert.deepEqual(rows.map(r => r.hidden), [false, true]);
  assert.equal(nodes['report-count'].textContent, '1 report');
  for (const query of ['salesdaily', 'daily', ' r2 ', '']) {
    input.value = query;
    input.dispatchEvent(new Event('input'));
    assert.equal(nodes['report-empty'].hidden, query !== 'salesdaily');
    assert.equal(rows[1].hidden, query === 'salesdaily');
    assert.equal(rows[0].hidden, query !== '');
  }
});
