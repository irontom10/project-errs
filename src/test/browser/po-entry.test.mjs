import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';
const html = readFileSync(new URL('../../main/resources/templates/internal/pages/purchasing/form.html', import.meta.url),'utf8');

test('new PO accepts part or description, ignores unused rows and flags incomplete lines', () => {
  assert.ok(html.includes('name="lineDescription"'));
  const form = new EventTarget();
  function row() {
    const fields = ['linePartNumber','lineDescription','lineQuantity','lineUnitCost'].map(name =>
      Object.assign(new EventTarget(), {name,value:'',setCustomValidity(s){this.error=s;},reportValidity(){}}));
    return {fields, querySelectorAll: () => fields, querySelector: sel =>
      fields.find(i=>sel.includes(i.name)) || {textContent:''}};
  }
  const rows = [row(),row()];
  const document = {querySelectorAll:()=>rows,getElementById:id=>id==='po-create'?form:{}};
  runInNewContext(html.match(/<script>([\s\S]*?)<\/script>/)[1],{document,window:new EventTarget()});
  const valid = () => form.dispatchEvent(new Event('submit',{cancelable:true}));
  const enter = (r,i,value) => {
    const field=rows[r].fields[i];
    field.value=value;
    field.dispatchEvent(new Event('input'));
    form.dispatchEvent(new Event('input'));
  };
  assert.equal(valid(),false);
  enter(1,1,'Freight');
  assert.equal(valid(),false);
  enter(1,2,'1');
  assert.equal(valid(),true);
  enter(0,3,'12');
  assert.equal(valid(),false);
  enter(0,0,'P1');
  enter(0,2,'2');
  assert.equal(valid(),true);
});

test('mixed orders can receive only the outstanding quantity on a linked part', () => {
  const detail = readFileSync(new URL('../../main/resources/templates/internal/pages/purchasing/detail.html', import.meta.url),'utf8');
  assert.ok(detail.includes("po.bucket == 'open' and l.partId != null and l.remaining gt 0"));
  assert.ok(detail.includes('name="lineId" th:value="${l.id}"'));
  assert.ok(detail.includes('th:max="${l.remaining}"'));
  assert.ok(detail.includes('remaining gt 0 and partId == null'));
  assert.ok(detail.includes("ev.target.closest('input,button')"));
});
