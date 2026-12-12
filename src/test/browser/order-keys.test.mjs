import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';
const read = path => readFileSync(new URL('../../main/resources/' + path, import.meta.url),'utf8');

for (const name of ['list','open-tickets']) {
  test(name + ' connects ticket rows to shared keyboard navigation', () => {
    const html = read('templates/internal/pages/workorder/' + name + '.html');
    assert.match(html, /<table[^>]+id="errs-list"/);
    assert.match(html, /<tr[^>]+tabindex="-1"[^>]+th:data-href=/);
  });
}
test('arrow selects adjacent ticket and Enter opens its URL', () => {
  const document = new EventTarget();
  const location = {};
  const script = read('static/scripts/a2k.js');
  runInNewContext(script.slice(script.indexOf('/* Shared list behavior')), {document,location});
  const next = {dataset:{href:'/workorders/7'},focus(){this.focused=true;},click(){this.selected=true;}};
  const current = {nextElementSibling:next};
  function press(row,key) {
    const event = Object.assign(new Event('keydown',{cancelable:true}),{key});
    Object.defineProperty(event,'target',{value:{closest:selector=>selector==='#errs-list tr[data-href]'?row:null}});
    document.dispatchEvent(event);
    assert.equal(event.defaultPrevented,true);
  }
  press(current,'ArrowDown');
  assert.ok(next.focused && next.selected);
  press(next,'Enter');
  assert.equal(location.href,'/workorders/7');
});
