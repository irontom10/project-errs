import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';
const html = readFileSync(new URL('../../main/resources/templates/internal/pages/purchasing/form.html', import.meta.url),'utf8');

/** Runs the PO form script against a stub DOM. The stub mirrors the
 *  elements the template script touches at load time and on submit;
 *  fetch/requestSubmit are recorded so the Quick Add flow (kb/07) is
 *  testable without a browser. */
function harness(fetchImpl) {
  const el = (extra = {}) => Object.assign(new EventTarget(), {
    textContent: '', hidden: true, value: '', href: '',
    focus() {}, appendChild(child) { (this.children ||= []).push(child); },
    ...extra,
  });
  const form = new EventTarget();
  let submits = 0;
  form.requestSubmit = () => { submits++; form.dispatchEvent(new Event('submit', {cancelable: true})); };
  function row() {
    const fields = ['linePartNumber','lineDescription','lineQuantity','lineUnitCost'].map(name =>
      Object.assign(new EventTarget(), {name,value:'',setCustomValidity(s){this.error=s;},reportValidity(){}}));
    return {fields, querySelectorAll: () => fields, querySelector: sel =>
      fields.find(i=>sel.includes(i.name)) || {textContent:''}};
  }
  const rows = [row(),row()];
  const ids = {};
  const byId = id => ids[id] || (ids[id] = el(id === 'polist' ? {options: [{value: 'P1'}]} : {}));
  const document = {
    querySelectorAll: () => rows,
    getElementById: id => id === 'po-create' ? form : byId(id),
    createElement: () => el(),
  };
  const window = new EventTarget();
  const context = {
    document, window, form,
    URLSearchParams: class { constructor() { this.pairs = []; } append(k, v) { this.pairs.push([k, v]); } toString() { return this.pairs.map(([k, v]) => k + '=' + v).join('&'); } },
    fetch: fetchImpl || (() => Promise.resolve({ok: true, status: 201, url: '', text: () => Promise.resolve('')})),
  };
  runInNewContext(html.match(/<script>([\s\S]*?)<\/script>/)[1], context);
  const valid = () => form.dispatchEvent(new Event('submit', {cancelable: true}));
  const enter = (r, i, value) => {
    const field = rows[r].fields[i];
    field.value = value;
    field.dispatchEvent(new Event('input'));
    form.dispatchEvent(new Event('input'));
  };
  return {rows, form, byId, valid, enter, submits: () => submits};
}

test('new PO accepts part or description, ignores unused rows and flags incomplete lines', () => {
  assert.ok(html.includes('name="lineDescription"'));
  const h = harness();
  assert.equal(h.valid(), false);
  h.enter(1, 1, 'Freight');
  assert.equal(h.valid(), false);
  h.enter(1, 2, '1');
  assert.equal(h.valid(), true);
  h.enter(0, 3, '12');
  assert.equal(h.valid(), false);
  h.enter(0, 0, 'P1');
  h.enter(0, 2, '2');
  assert.equal(h.valid(), true);
});

test('unknown part number raises the kb/07 QA prompt instead of submitting', () => {
  const h = harness();
  h.enter(0, 0, 'NEW-PART');
  h.enter(0, 2, '1');
  assert.equal(h.valid(), false, 'submit is held for the prompt');
  assert.equal(h.byId('qa-part').hidden, false, 'dialog opens');
  assert.equal(h.byId('qa-part-number').textContent, 'NEW-PART');
  // Cancel closes without resolving: the next submit still prompts.
  h.byId('qa-part-cancel').dispatchEvent(new Event('click'));
  assert.equal(h.byId('qa-part').hidden, true);
  assert.equal(h.valid(), false);
  assert.equal(h.byId('qa-part').hidden, false);
});

test('Quick Add creates the part inline and returns to the form', async () => {
  const calls = [];
  const h = harness((url, opts) => {
    calls.push({url, opts});
    return Promise.resolve({
      ok: true, status: 201, url: '',
      text: () => Promise.resolve('{"error":"","message":""}'),
    });
  });
  h.enter(0, 0, 'NEW-PART');
  h.enter(0, 1, 'quick added part');
  h.enter(0, 2, '3');
  assert.equal(h.valid(), false);
  h.byId('qa-part-desc'); // description prefilled from the row
  assert.equal(h.byId('qa-part-desc').value, 'quick added part');
  h.byId('qa-part-quick').dispatchEvent(new Event('click'));
  await new Promise(r => setImmediate(r));
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, '/api/v1/parts');
  const body = JSON.parse(calls[0].opts.body);
  assert.equal(body.partNumber, 'NEW-PART');
  assert.equal(body.description, 'quick added part');
  assert.equal(h.byId('qa-part').hidden, true, 'dialog closes');
  assert.ok(h.submits() >= 1, 'form re-submits (return to origin)');
});

test('vendor Quick Add creates and selects the vendor inline', async () => {
  const h = harness(() => Promise.resolve({
    ok: true, status: 302, url: 'http://host/vendors/42',
    text: () => Promise.resolve(''),
  }));
  h.byId('vqa-open').dispatchEvent(new Event('click'));
  assert.equal(h.byId('qa-vendor').hidden, false);
  h.byId('qa-vendor-name').value = 'New Vendor Co';
  h.byId('qa-vendor-quick').dispatchEvent(new Event('click'));
  await new Promise(r => setImmediate(r));
  assert.equal(h.byId('po-vendor').value, '42');
  const kids = h.byId('po-vendor').children || [];
  assert.equal(kids.length, 1);
  assert.equal(kids[0].textContent, 'New Vendor Co');
  assert.equal(h.byId('qa-vendor').hidden, true);
});

test('mixed orders can receive only the outstanding quantity on a linked part', () => {
  const detail = readFileSync(new URL('../../main/resources/templates/internal/pages/purchasing/detail.html', import.meta.url),'utf8');
  assert.ok(detail.includes("po.bucket == 'open' and l.partId != null and l.remaining gt 0"));
  assert.ok(detail.includes('name="lineId" th:value="${l.id}"'));
  assert.ok(detail.includes('th:max="${l.remaining}"'));
  assert.ok(detail.includes('remaining gt 0 and partId == null'));
  assert.ok(detail.includes("ev.target.closest('input,button')"));
});
