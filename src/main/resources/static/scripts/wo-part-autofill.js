// WO part-add auto-fill — legacy frmPartsSearchWO parity: committing a
// known part number on a part-add form pulls the catalog row onto the
// line (Parts Blow Up → Find Part → Continue filled the row from the
// parts master). Used by the WO detail parts-search pane and the
// expanded parts window; both post to /workorders/{id}/parts.
//
// Two lookups ride the same keystrokes:
//  1. the datalist suggestions (GET /api/v1/workorders/part-search,
//     WorkOrderViewService.partSearch — number/description/alias with
//     exact-match precedence; round-8 PARITY-PARTS handoff) so typing
//     an ALIAS offers the part's own number before submit;
//  2. the auto-fill (GET /api/v1/parts?q=, PartService.list) — no
//     parallel surface. The unit price input is never filled: the
//     engine prices WO lines per customer (contract price / markup
//     matrix via PricingService), and a typed price would bypass that,
//     the vendor-cost resolution and the pricing snapshot; any catalog
//     list price the shop maintains shows as a placeholder hint
//     instead. Unit is not carried: work_order_parts — like legacy
//     tblWOParts — has no unit column, and every imported part is
//     'each'.
(function () {
  'use strict';
  var num = document.querySelector('input[name="partNumber"]');
  if (!num || !num.form) return;
  var desc = num.form.elements.description;
  var price = num.form.elements.unitPrice;
  if (!desc || !price) return;
  var baseHint = price.placeholder;
  var list = num.getAttribute('list');
  var datalist = list ? document.getElementById(list) : null;
  var seq = 0, sseq = 0, timer = null;
  function restoreHint() {
    price.placeholder = baseHint;
    price.title = '';
  }
  function suggest() {
    if (!datalist) return;
    var q = num.value.trim(), my = ++sseq;
    fetch('/api/v1/workorders/part-search?q=' + encodeURIComponent(q))
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (page) {
        if (my !== sseq || !page) return;
        datalist.textContent = '';
        (page.rows || []).forEach(function (row) {
          var opt = document.createElement('option');
          opt.value = row.number;
          opt.label = row.desc;
          datalist.appendChild(opt);
        });
      })
      // suggestions are advisory: a failed lookup keeps the
      // server-rendered baseline options
      .catch(function () {});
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
    timer = setTimeout(function () { suggest(); lookup(); }, 250);
  });
  num.addEventListener('change', function () {
    clearTimeout(timer);
    suggest();
    lookup();
  });
})();
