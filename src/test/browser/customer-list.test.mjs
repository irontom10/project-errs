import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

test('Customer Detail follows the current selection across live searches', () => {
  const document = new EventTarget();
  const detail = new EventTarget();
  const location = {href: 'https://example.test/customers'};
  const nodes = {'cl-detail': detail, 'cl-delete': new EventTarget(),
    'cl-delete-status': {}, 'cl-sort': {action: location.href}};
  let row = null;
  document.getElementById = id => nodes[id];
  document.querySelectorAll = () => [];
  document.querySelector = () => row;
  runInNewContext(readFileSync(new URL('../../main/resources/static/scripts/errs-customer-list.js', import.meta.url), 'utf8'),
    {document, location, URL});
  assert.equal(detail.disabled, true);
  row = {querySelector: () => ({href: '/customers/7'})};
  const click = new Event('click');
  Object.defineProperty(click, 'target', {value: {closest: () => row}});
  document.dispatchEvent(click);
  assert.equal(detail.disabled, false);
  detail.dispatchEvent(new Event('click'));
  assert.equal(location.href, '/customers/7');
  row = null;
  document.dispatchEvent(new Event('errs:list-updated'));
  assert.equal(detail.disabled, true);
});
