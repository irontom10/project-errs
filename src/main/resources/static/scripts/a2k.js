/* ERRS — legacy-faithful interaction helpers: menubar dropdowns,
   grid row selection, dialog open/close, keyboard shortcuts.
   No animations; behavior mirrors the desktop app. */
(function () {
  'use strict';

  document.addEventListener('htmx:configRequest', function (event) {
    var token = document.querySelector('meta[name="csrf-token"]');
    if (token && new URL(event.detail.path, location.href).origin === location.origin) {
      event.detail.headers['X-CSRF-TOKEN'] = token.content;
    }
  });

  function closeMenus(except) {
    document.querySelectorAll('.a2k-menubar button.open').forEach(function (b) {
      if (b !== except) {
        b.classList.remove('open');
        var dd = b.parentElement.querySelector('.a2k-dropdown');
        if (dd) dd.classList.remove('open');
      }
    });
  }

  document.addEventListener('click', function (ev) {
    var btn = ev.target.closest('.a2k-menubar button');
    if (btn) {
      var wasOpen = btn.classList.contains('open');
      closeMenus(btn);
      var dd = btn.parentElement.querySelector('.a2k-dropdown');
      if (dd) {
        dd.classList.toggle('open', !wasOpen);
        btn.classList.toggle('open', !wasOpen);
      }
      ev.preventDefault();
      return;
    }
    var item = ev.target.closest('.a2k-dropdown a');
    if (item) { closeMenus(); return; }
    if (!ev.target.closest('.a2k-dropdown')) closeMenus();

    // grid row selection (single row highlight, legacy behavior)
    var row = ev.target.closest('.a2k-grid tbody tr');
    if (row && row.parentElement) {
      row.parentElement.querySelectorAll('tr.sel').forEach(function (r) { r.classList.remove('sel'); });
      row.classList.add('sel');
    }
  });

  document.addEventListener('keydown', function (ev) {
    if (ev.key === 'Escape') {
      closeMenus();
      var open = document.querySelectorAll('.a2k-dialog-backdrop');
      // only close dialogs explicitly marked closable
      open.forEach(function (d) {
        if (d.dataset.closable === '1') d.remove();
      });
    }
    if (ev.key === 'F10') { // legacy menubar focus
      var first = document.querySelector('.a2k-menubar button');
      if (first) { first.focus(); ev.preventDefault(); }
    }
  });

  // dialog helpers used by module pages
  window.a2k = {
    openDialog: function (id) {
      var el = document.getElementById(id);
      if (el) el.classList.remove('a2k-hidden');
    },
    closeDialog: function (id) {
      var el = document.getElementById(id);
      if (el) el.classList.add('a2k-hidden');
    },
    setStatus: function (text) {
      var cell = document.querySelector('.a2k-statusbar .cell.grow');
      if (cell) cell.textContent = text;
    },
    confirmAction: function (msg) { return window.confirm(msg); }
  };

  // htmx: surface engine errors into the status bar
  document.addEventListener('htmx:responseError', function (ev) {
    var xhr = ev.detail && ev.detail.xhr;
    var msg = 'request failed: HTTP ' + (xhr ? xhr.status : '?');
    try {
      var body = JSON.parse(xhr.responseText);
      if (body && body.message) msg = body.message;
    } catch (ignored) { /* non-JSON error body */ }
    window.a2k.setStatus(msg);
  });
})();