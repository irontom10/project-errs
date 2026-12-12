import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

const html = readFileSync(new URL('../../main/resources/templates/internal/pages/estimate/detail.html', import.meta.url), 'utf8');
const field = name => html.match(/<input\b[^>]*>/g).find(tag => tag.includes('name="' + name + '"'));

test('only editable estimates offer conversion and line entry', () => {
  const posts = html.match(/<form\b[^>]*method="post"[^>]*>/g);
  assert.equal(posts.length, 3);
  for (const form of posts) assert.ok(form.includes("status == 'draft' or status == 'sent'"));
});
test('estimate quantity must be positive and automatic pricing stays optional', () => {
  assert.match(field('quantity'), /required/);
  assert.match(field('quantity'), /min="0.0001"/);
  assert.match(field('unitPrice'), /min="0"/);
  assert.doesNotMatch(field('unitPrice'), /required/);
  assert.match(field('woNumber'), /placeholder="Automatic"/);
});
