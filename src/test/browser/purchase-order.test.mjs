import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';
const read = path => readFileSync(new URL('../../main/' + path, import.meta.url), 'utf8');
const html = read('resources/templates/internal/pages/purchasing/detail.html');

test('payment tab leaves both controls visible and disables hidden line deletion', () => {
  function element(pane) {
    const classes = new Set();
    return Object.assign(new EventTarget(), {
      dataset: {pane}, getAttribute: () => pane, closest: () => null,
      classList: {add: c=>classes.add(c),remove: c=>classes.delete(c),contains:c=>classes.has(c),
        toggle:(c,on)=>on?classes.add(c):classes.delete(c)}
    });
  }
  const tabs = ['po-details','po-payments'].map(element);
  const panes = ['po-details','po-payments'].map(element);
  const bar = {querySelectorAll:()=>tabs,closest:()=>null};
  const grid = element(), del = element();
  const document = {querySelector:()=>bar,
    querySelectorAll:s=>s==='[data-pane]'?[...tabs,...panes]:panes,
    getElementById:id=>id==='po-grid'?grid:del};
  let posts = 0;
  const form = {requestSubmit: () => posts++};
  const row = element();
  row.querySelector = () => form;
  grid.querySelectorAll = () => [row];
  function choose() {
    const event = new Event('click');
    Object.defineProperty(event, 'target', {value:{closest:()=>row}});
    grid.dispatchEvent(event);
  }
  runInNewContext(html.match(/<script>([\s\S]*?)<\/script>/)[1], {document,window:{confirm:()=>true}});
  choose();
  assert.equal(del.disabled,false);
  tabs[1].dispatchEvent(new Event('click'));
  assert.ok(tabs.every(t=>!t.classList.contains('a2k-hidden')));
  assert.equal(del.disabled,true);
  assert.ok(panes[0].classList.contains('a2k-hidden'));
  tabs[0].dispatchEvent(new Event('click'));
  assert.ok(panes[1].classList.contains('a2k-hidden'));
  del.dispatchEvent(new Event('click'));
  assert.equal(posts,1);
  row.querySelector = () => null;
  choose();
  assert.equal(del.disabled,true);
  del.dispatchEvent(new Event('click'));
  assert.equal(posts,1);
});
test('deletion uses a rendered POST only for open unreceived lines', () => {
  assert.ok(html.includes('th:action="@{/purchasing/{id}/lines/{lineId}/delete'));
  assert.ok(html.includes("po.bucket == 'open' and l.received == 0"));
  assert.ok(html.includes('.requestSubmit()'));
});
test('purchase order notes save once with a typed date for the current shop', () => {
  const method = read('java/net/errs/internal/purchasing/PurchasingService.java').split('public void updateNotes')[1].split('public void recalculate')[0];
  assert.equal(method.match(/ps.executeUpdate\(\)/g).length,1);
  assert.ok(method.includes('AND shop_id = ?'));
  assert.ok(method.includes('ps.setDate('));
  assert.match(html,/type="date" name="expectedAt"/);
});
