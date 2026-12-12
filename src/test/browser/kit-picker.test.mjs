import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const read = path => readFileSync(new URL('../../main/' + path, import.meta.url), 'utf8');

test('kit component search excludes the kit and requires a deliberate choice', () => {
  const html = read('resources/templates/internal/pages/parts/detail.html');
  assert.ok(html.includes('name="componentSearch"'));
  assert.match(html, /<select[^>]+name="componentPartId"[^>]*>\s*<option value="">/);
  assert.match(html, /name="quantity"[^>]+min="0.0001"/);
  const service = read('java/net/errs/internal/parts/PartService.java');
  assert.ok(service.includes('WHERE part_id <> ?'));
  assert.ok(service.includes('kitId, pattern, pattern, query'));
});
