import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

function menu() {
  const document = new EventTarget(), window = new EventTarget();
  document.closest = () => null;
  const trigger = {open:true, focus(){this.focused=true;},
    parentElement:{contains:node=>node===trigger,querySelector:()=>null},
    classList:{remove(){trigger.open=false;}},setAttribute(k,v){this[k]=v;}};
  const dialog = {dataset:{closable:'1'},remove(){this.removed=true;}};
  document.querySelector = q => q.startsWith('.a2k-menubar') && trigger.open ? trigger : null;
  document.querySelectorAll = q => q==='.a2k-dialog-backdrop' ? [dialog] : trigger.open ? [trigger] : [];
  const js = readFileSync(new URL('../../main/resources/static/scripts/a2k.js',import.meta.url),'utf8');
  runInNewContext(js, {document,window});
  return {trigger,dialog,document};
}

test('Escape returns focus to the open menu before dismissing a dialog', () => {
  const {trigger,dialog,document} = menu();
  const escape = () => document.dispatchEvent(Object.assign(new Event('keydown'),{key:'Escape'}));
  escape();
  assert.equal(trigger.focused,true);
  assert.equal(trigger['aria-expanded'],'false');
  assert.ok(!dialog.removed);
  escape();
  assert.ok(dialog.removed);
});
test('leaving a menu by keyboard closes it', () => {
  const {trigger,document} = menu();
  const focus = target => {
    const e = new Event('focusin');
    Object.defineProperty(e,'target',{value:target});
    document.dispatchEvent(e);
  };
  focus(trigger);
  assert.ok(trigger.open);
  focus({});
  assert.ok(!trigger.open);
});
