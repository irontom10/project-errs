import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

for (const [type, low, high] of [['number','2','10'], ['date','2026-01-01','2026-02-01']]) {
  test(type + ' ranges block invalid paging and recover on edit', () => {
    const document = new EventTarget(), window = new EventTarget();
    const form = {action:'https://example.test/list', elements: []};
    const message = {};
    class Element {
      form = form;
      matches() { return true; }
      setCustomValidity(text) { this.error = text; }
      parentElement = {querySelector: () => message};
    }
    const min = Object.assign(new Element(), {name:'f_xMin', value:high, type});
    const max = Object.assign(new Element(), {name:'f_xMax', value:low, type});
    form.elements.push(min, max);
    form.elements.namedItem = name => form.elements.find(el => el.name === name);
    form.checkValidity = () => !max.error;
    form.reportValidity = form.checkValidity;
    document.querySelector = () => form;
    document.getElementById = () => ({});
    window.htmx = {};
    runInNewContext(readFileSync(new URL('../../main/resources/static/scripts/errs-live-list.js', import.meta.url), 'utf8'),
      {document, window, URL, URLSearchParams, location:form, Element, FormData:class extends URLSearchParams {},
        setTimeout: () => 1, clearTimeout() {}});
    function emit(type, target) {
      const e = new Event(type, {cancelable:true});
      Object.defineProperty(e, 'target', {value:target});
      e.submitter = {name:'page'};
      document.dispatchEvent(e);
      return e.defaultPrevented;
    }
    emit('input', min);
    assert.ok(max.error && message.textContent);
    assert.equal(emit('submit', form), true);
    min.value = low;
    max.value = high;
    emit('input', max);
    assert.equal(max.error, '');
    assert.equal(message.textContent, '');
    assert.equal(emit('submit', form), false);
    min.value = high;
    emit('input', min);
    assert.equal(max.error, '');
    max.value = low;
    emit('input', max);
    min.value = '';
    emit('input', min);
    assert.equal(max.error, '');
  });
}
