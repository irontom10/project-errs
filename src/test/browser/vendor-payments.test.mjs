import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

const html = readFileSync(new URL('../../main/resources/templates/internal/pages/ap/payform.html',import.meta.url),'utf8');
test('payment requires a checked bill for the currently loaded vendor', () => {
  const picker = Object.assign(new EventTarget(),{value:'7'});
  const check = Object.assign(new EventTarget(), {checked:false});
  const amount = {};
  const submit = {};
  const form = Object.assign(new EventTarget(), {elements:{vendorId:{value:'7'}},
    querySelector: () => submit, querySelectorAll: () => [check]});
  check.closest = () => ({querySelector:()=>amount});
  const document = {getElementById:id=>id==='vendor-picker'?picker:form};
  runInNewContext(html.match(/<script>([\s\S]*?)<\/script>/)[1],{document,window:new EventTarget()});
  assert.equal(submit.disabled,true);
  assert.equal(amount.disabled,true);
  check.checked = true;
  check.dispatchEvent(new Event('change'));
  assert.equal(submit.disabled,false);
  assert.equal(amount.disabled,false);
  picker.value='8';
  picker.dispatchEvent(new Event('change'));
  assert.equal(form.hidden,true);
  assert.equal(form.dispatchEvent(new Event('submit',{cancelable:true})),false);
  picker.value='7';
  picker.dispatchEvent(new Event('change'));
  assert.equal(form.hidden,false);
  assert.equal(form.dispatchEvent(new Event('submit',{cancelable:true})),true);
});
