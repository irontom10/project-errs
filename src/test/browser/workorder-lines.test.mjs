import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

const page = name => readFileSync(new URL('../../main/resources/templates/internal/pages/workorder/' + name + '.html', import.meta.url), 'utf8');
const guarded = 'th:if="${linesEditable}"';
test('work order line actions require an editable order', () => {
  const detail = page('detail');
  for (const action of ['parts','labor','charges','sublets','canned']) {
    const form = detail.match(/<form\b[^>]*>/g).find(tag => tag.includes('/' + action + '('));
    assert.ok(form?.includes(guarded), action);
  }
  for (const kind of ['parts','labor']) {
    const html = page(kind + '-window');
    const links = html.match(/<a\b[^>]*>/g).filter(a => a.includes('wo='));
    assert.equal(links.length, 2);
    assert.ok(links.every(a => a.includes(guarded)));
    assert.ok(html.includes('id=${woId}') && html.includes('Close'));
  }
  assert.ok(page('parts-window').match(/<form\b[^>]*>/)[0].includes(guarded));
});

test('expanded parts identifies the vendor column', () => {
  assert.ok(page('parts-window').includes('<th>Vendor</th>'));
});
