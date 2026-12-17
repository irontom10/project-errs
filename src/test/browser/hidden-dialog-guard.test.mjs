// Round-8 item 5: the shared hidden-dialog click-interception guard.
// The shared .a2k-dialog-backdrop rule sets display:flex, which
// outranks the UA [hidden] rule (author styles beat UA styles), so a
// "closed" backdrop marked with the hidden attribute still rendered
// and intercepted every click (real-browser finding on the purchasing
// PO datasheet Quick Add dialogs; the parts lane had to scope a local
// #qa-part[hidden] workaround in purchasing/form.html). The
// systematic fix lives in a2k.css: an attribute-qualified guard
// (.a2k-dialog-backdrop[hidden] — specificity 0,2,0 beats the class
// rule 0,1,0, no !important needed). This test pins the guard so the
// local workaround can never regress into a page-wide click trap.
import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

const css = readFileSync(
    new URL('../../main/resources/static/css/a2k.css', import.meta.url),
    'utf8');

test('a2k.css hides hidden-attribute dialog backdrops', () => {
  // The base rule still shows dialogs (flex) ...
  assert.match(css, /\.a2k-dialog-backdrop\s*{[^}]*display:\s*flex/);
  // ... and the hidden attribute beats it.
  const guard = css.match(
      /\.a2k-dialog-backdrop\[hidden\]\s*{([^}]*)}/);
  assert.ok(guard, 'a2k.css must guard .a2k-dialog-backdrop[hidden]');
  assert.match(guard[1], /display:\s*none/);
});
