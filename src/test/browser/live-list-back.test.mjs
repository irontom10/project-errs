// Run with node --test src/test/browser/live-list-back.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

const script = readFileSync(new URL('../../main/resources/static/scripts/errs-live-list.js', import.meta.url), 'utf8');

test('Back resumes a cancelled live search only when filters changed', () => {
  const window = new EventTarget();
  const document = new EventTarget();
  const form = {
    action: 'https://example.test/customers', elements: [], q: '',
    checkValidity: () => true, setAttribute() {}, removeAttribute() {}
  };
  document.querySelector = () => form;
  document.getElementById = () => ({});
  const requests = [];
  window.htmx = {ajax(method, url) { requests.push([method, url]); }};
  let pending;
  class Element { form = form; matches() { return true; } }
  runInNewContext(script, {
    Element, window, document, htmx: window.htmx, location: {href: form.action},
    URL, URLSearchParams, FormData: class extends URLSearchParams {
      constructor(form) { super({q: form.q}); }
    },
    setTimeout(fn) { pending = fn; return 1; },
    clearTimeout() { pending = null; }
  });

  function restore() {
    window.dispatchEvent(new Event('pagehide'));
    assert.ok(!pending);
    window.dispatchEvent(Object.assign(new Event('pageshow'), {persisted: true}));
    pending?.();
  }
  restore();
  assert.deepEqual(requests, []);
  form.q = 'Smith';
  const input = new Event("input");
  Object.defineProperty(input, "target", {value: new Element()});
  document.dispatchEvent(input);
  assert.ok(pending);
  restore();
  assert.deepEqual(requests, [['GET', form.action + '?q=Smith']]);
});
