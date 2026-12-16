// WO part-add auto-fill — legacy frmPartsSearchWO parity: committing a
// known part number on a part-add form pulls the catalog row onto the
// line (Parts Blow Up → Find Part → Continue filled the row from the
// parts master). Used by the WO detail parts-search pane and the
// expanded parts window; both post to /workorders/{id}/parts.
//
// The lookup reuses the existing capped parts search
// (GET /api/v1/parts?q=, PartService.list) — no parallel surface. The
// unit price input is never filled: the engine prices WO lines per
// customer (contract price / markup matrix via PricingService), and a
// typed price would bypass that, the vendor-cost resolution and the
// pricing snapshot; any catalog list price the shop maintains shows as
// a placeholder hint instead. Unit is not carried: work_order_parts —
// like legacy tblWOParts — has no unit column, and every imported part
// is 'each'.
(function () {
  'use strict';
  var num = document.querySelector('input[name="partNumber"]');
  if (!num || !num.form) return;
  var desc = num.form.elements.description;
  var price = num.form.elements.unitPrice;
  if (!desc || !price) return;
  var baseHint = price.placeholder;
  var seq = 0, timer = null;
  function restoreHint() {
    price.placeholder = baseHint;
    price.title = '';
  }
  function lookup() {
    var q = num.value.trim(), my = ++seq;
    if (!q) { restoreHint(); return; }
    fetch('/api/v1/parts?q=' + encodeURIComponent(q) + '&size=500')
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (page) {
        if (my !== seq || !page) return;
        var want = q.toLowerCase(), hit = null;
        (page.items || []).forEach(function (it) {
          if (hit === null
              && String(it.partNumber).toLowerCase() === want) hit = it;
        });
        if (hit === null) { restoreHint(); return; }
        desc.value = hit.description;
        var codes = Object.keys(hit.prices || {});
        if (codes.length) {
          price.placeholder = baseHint + ' — list ' + codes[0]
            + ': $' + Number(hit.prices[codes[0]]).toFixed(2);
          price.title = price.placeholder;
        } else {
          restoreHint();
        }
      })
      // the lookup is advisory: a failed search must never block the
      // form post (manual/non-catalog lines stay typeable)
      .catch(function () {});
  }
  num.addEventListener('input', function () {
    clearTimeout(timer);
    timer = setTimeout(lookup, 250);
  });
  num.addEventListener('change', function () {
    clearTimeout(timer);
    lookup();
  });
})();