import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

const html = readFileSync(new URL('../../main/resources/templates/internal/pages/workorder/new.html', import.meta.url), 'utf8');
const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];
function wizard(id) {
  const rows = ['1','2'].map(customer => {
    const row = new EventTarget();
    row.dataset = {customer};
    row.getAttribute = () => customer;
    row.style = {};
    const classes = new Set();
    row.classList = {add: s=>classes.add(s), remove:s=>classes.delete(s),
      toggle:(s,on)=>on?classes.add(s):classes.delete(s), contains:s=>classes.has(s)};
    return row;
  });
  const go = new EventTarget();
  const entry = id ? {dataset:{customerId:id}} : null;
  const form = {action:'https://example.test/workorders/new'};
  const nodes = {'cs-continue':go, 'wo-entry':entry, 'cs-form':form};
  const document = {getElementById: key=>nodes[key],querySelectorAll:()=>rows,
    querySelector: () => rows.find(r=>r.classList.contains('sel'))};
  const location = {href:form.action};
  const FormData = class extends URLSearchParams {constructor() {super('ticket=counter&company=Fleet');}};
  runInNewContext(script,{document,location,URL,URLSearchParams,FormData});
  return {rows,entry,go,location};
}
test('selecting another customer hides the old vehicle and creation form', () => {
  const {rows,entry,go} = wizard('1');
  assert.ok(rows[0].classList.contains('sel'));
  rows[1].dispatchEvent(new Event('click'));
  assert.equal(entry.hidden,true);
  assert.equal(go.disabled,false);
  rows[0].dispatchEvent(new Event('click'));
  assert.equal(entry.hidden,false);
  assert.equal(go.disabled,true);
});
test('Continue preserves counter sale and customer search criteria', () => {
  const {rows,go,location} = wizard(null);
  assert.equal(go.disabled,true);
  rows[1].dispatchEvent(Object.assign(new Event('keydown'),{key:'Enter'}));
  go.dispatchEvent(new Event('click'));
  const params = new URL(location.href).searchParams;
  assert.equal(params.get('customerId'),'2');
  assert.equal(params.get('company'),'Fleet');
  assert.equal(params.get('ticket'),'counter');
});
test('Add opens the entry forms and carries the selected vehicle owner', () => {
  assert.ok(html.includes('@{/customers(add=true)}'));
  assert.ok(html.includes('@{/customers/{id}/vehicles(id=${customerId},add=true)}'));
  for (const page of ['customer','vehicle']) {
    const list = readFileSync(new URL('../../main/resources/templates/internal/pages/' + page + '/list.html', import.meta.url), 'utf8');
    assert.ok(list.includes("param.add == null ? 'a2k-hidden'"));
    if (page === 'vehicle') assert.match(list, /name="customerId"[^>]+th:value="\$\{cid\}"/);
  }
});
