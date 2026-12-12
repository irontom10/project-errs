import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

function input(page, name) {
  const html = readFileSync(new URL('../../main/resources/templates/internal/pages/workorder/' + page + '.html', import.meta.url), 'utf8');
  return html.match(/<input\b[^>]*>/g).find(t => t.includes('name="' + name + '"'));
}
for (const page of ['detail','parts-window']) {
  test(page + ' rejects zero part quantities but permits fractional returns', () => {
    const qty = input(page,'quantity');
    assert.match(qty,/required/);
    assert.match(qty,/step="0.0001"/);
    assert.doesNotMatch(qty,/min=/);
    const check = new Function(qty.match(/oninput="([^"]+)"/)[1]);
    for (const [value,valid] of [['0',false],['-0.00',false],['1',true],['-0.125',true],['0.0001',true]]) {
      let message;
      check.call({value,valueAsNumber:Number(value),setCustomValidity: s=>message=s});
      assert.equal(message === '',valid);
    }
    assert.doesNotMatch(input(page,'unitPrice'),/required/);
  });
}
test('hours, sublets and charges match required values and precision', () => {
  for (const [name,step] of Object.entries({hours:'0.001',salePrice:'0.0001',cost:'0.0001',amount:'0.01'})) {
    const tag = input('detail', name);
    assert.match(tag,/required/);
    assert.ok(tag.includes('step="' + step + '"'));
    assert.match(tag,/type="number"/);
  }
  assert.match(input('detail','hours'),/min="0"/);
  assert.doesNotMatch(input('detail','rate'),/required/);
});
