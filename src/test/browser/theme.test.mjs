import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

test('restored pages and other tabs follow the saved appearance', () => {
  const document = new EventTarget(), window = new EventTarget();
  let stored = 'legacy', mode, changes = 0;
  const localStorage = {getItem: () => stored};
  const buttons = ['native','legacy'].map(errsThemeChoice => ({
    dataset: {errsThemeChoice}, setAttribute(key, value) { this[key] = value; }
  }));
  document.documentElement = {setAttribute(key, value) { mode = value; }};
  document.querySelectorAll = () => buttons;
  document.addEventListener('errs:themechange', () => changes++);
  runInNewContext(readFileSync(new URL('../../main/resources/static/scripts/errs-theme.js', import.meta.url), 'utf8'),
    {document, window, localStorage, Event});
  assert.equal(mode, 'legacy');
  stored = 'native';
  window.dispatchEvent(Object.assign(new Event('pageshow'), {persisted:true}));
  assert.equal(mode, 'native');
  assert.deepEqual(buttons.map(b => b['aria-pressed']), ['true','false']);
  window.dispatchEvent(Object.assign(new Event('storage'), {key:'errs.theme'}));
  assert.equal(changes, 1);
  stored = null;
  window.dispatchEvent(Object.assign(new Event('storage'), {key:null}));
  assert.equal(mode, 'legacy');
  assert.equal(changes, 2);
  localStorage.getItem = () => { throw new Error('blocked'); };
  window.dispatchEvent(Object.assign(new Event('pageshow'), {persisted:true}));
  assert.equal(changes, 2);
});
