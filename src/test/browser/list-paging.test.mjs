import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

for (const page of ['inventory/history','labor/codes','labor/prices']) {
  test(page + ' retains page size on search and both pager links', () => {
    const html=readFileSync(new URL('../../main/resources/templates/internal/pages/' + page + '.html', import.meta.url),'utf8');
    const links=html.match(/th:href="[^"]*page=[^"]+"/g) || [];
    assert.equal(links.length,2);
    assert.ok(links.every(link=>link.includes('size=') && link.includes('q=')));
    const forms=html.match(/<form[^>]+method="get"[\s\S]*?<\/form>/g);
    assert.ok(forms.every(form=>form.includes('name="size"')));
  });
}
