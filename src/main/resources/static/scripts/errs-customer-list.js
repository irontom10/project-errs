/* Customer list actions. Each delete request uses its own rendered form
 * and CSRF token. Existing deletes are independent transactions. */
(function () {
  'use strict';
  var detail = document.getElementById('cl-detail');
  var del = document.getElementById('cl-delete');
  var status = document.getElementById('cl-delete-status');
  if (!del || !status) return;
  var busy = false;
  var base = new URL(document.getElementById('cl-sort').action, location.href);
  function selected() {
    return Array.from(document.querySelectorAll('.delbox:checked'));
  }
  function detailLink() {
    var row = document.querySelector('#errs-list-body tr.sel[data-id]');
    return row && row.querySelector('a[href]');
  }
  function refresh() {
    if (detail) detail.disabled = busy || !detailLink();
    del.disabled = busy || !selected().length;
  }
  if (detail) detail.addEventListener('click', function () {
    var link = detailLink();
    if (link) location.href = link.href;
  });
  // a2k.js applies the row highlight before this click listener runs.
  document.addEventListener('click', function (event) {
    if (event.target.closest('#errs-list-body')) refresh();
  });
  document.addEventListener('change', function (event) {
    if (event.target.matches('.delbox')) refresh();
  });
  async function removeSelected() {
    var boxes = selected();
    if (busy || !boxes.length) return;
    if (!window.confirm('Delete ' + boxes.length + ' customer(s)?')) return;
    busy = true;
    document.dispatchEvent(new Event('errs:list-lock'));
    refresh();
    var done = 0;
    try {
      for (var box of boxes) {
        var form = box.closest('form');
        var response = await fetch(form.action, {
          method:'POST', body:new URLSearchParams(new FormData(form)),
          credentials:'same-origin'
        });
        if (!response.ok || !response.redirected ||
            new URL(response.url).pathname !== base.pathname) {
          throw new Error('Delete not confirmed (HTTP ' + response.status + ').');
        }
        done++;
        box.closest('tr').remove();
      }
      location.reload();
    } catch (error) {
      status.textContent = done + ' of ' + boxes.length +
          ' deletions confirmed. ' + error.message + ' Refresh before retrying.';
    } finally {
      busy = false;
      document.dispatchEvent(new Event('errs:list-unlock'));
      refresh();
    }
  }
  del.addEventListener('click', removeSelected);
  document.addEventListener('keydown', function (event) {
    if (event.key !== 'Delete' || event.repeat ||
        event.target.closest('input:not([type=checkbox]), textarea, select, [contenteditable]')) return;
    if (!selected().length) return;
    event.preventDefault();
    removeSelected();
  });
  document.addEventListener('errs:list-updated', refresh);
  refresh();
}());
