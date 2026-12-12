import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

for (const [page, fields] of Object.entries({
  'customer/list':['companyName','firstName','lastName'],
  'customer/detail':['companyName','firstName','lastName'],
  'vehicle/list':['unitNumber','vin','serialNumber']
})) {
  test(page + ' requires one identifier and accepts each alternative', () => {
    const html = readFileSync(new URL('../../main/resources/templates/internal/pages/' + page + '.html', import.meta.url), 'utf8');
    assert.ok(html.includes('/scripts/errs-entry.js'));
    const form = new EventTarget();
    form.dataset = {oneOf:html.match(/data-one-of="([^"]+)"/)[1], message:'Required'};
    form.elements = {};
    for (const name of fields) {
      assert.ok(html.includes('name="' + name + '"'));
      form.elements[name] = {value:'  ',setCustomValidity(s){this.message=s;},reportValidity(){}};
    }
    const document = {querySelectorAll: () => [form]};
    runInNewContext(readFileSync(new URL('../../main/resources/static/scripts/errs-entry.js', import.meta.url),'utf8'),{document});
    for (const name of fields) {
      assert.equal(form.dispatchEvent(new Event('submit',{cancelable:true})),false);
      assert.ok(form.elements[fields[0]].message);
      form.elements[name].value = 'ABC';
      form.dispatchEvent(new Event('input'));
      assert.equal(form.elements[fields[0]].message,'');
      assert.equal(form.dispatchEvent(new Event('submit',{cancelable:true})),true);
      form.elements[name].value = '';
    }
  });
}
