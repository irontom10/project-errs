/* ERRS — legacy-faithful interaction helpers: menubar dropdowns,
   grid row selection, dialog open/close, keyboard shortcuts.
   No animations; behavior mirrors the desktop app. */
(function () {
  'use strict';
  if (window.errsA2kInitialized) return;
  window.errsA2kInitialized = true;

  function closeMenus(except) {
    document.querySelectorAll('.a2k-menubar button.open').forEach(function (b) {
      if (b !== except) {
        b.classList.remove('open');
        var dd = b.parentElement.querySelector('.a2k-dropdown');
        if (dd) {
          dd.classList.remove('open');
          dd.style.removeProperty('left');
          dd.style.removeProperty('right');
          dd.style.removeProperty('top');
          dd.style.removeProperty('max-height');
          dd.style.removeProperty('max-width');
        }
        b.setAttribute('aria-expanded', 'false');
      }
    });
  }

  // A fixed-position dropdown escapes the horizontally scrolling menu
  // strip. Clamp it to the visible viewport rather than clipping it.
  function placeMenu(btn, dd) {
    if (document.documentElement.getAttribute('data-errs-theme') !== 'native') return;
    var rect = btn.getBoundingClientRect();
    var viewportWidth = document.documentElement.clientWidth;
    var viewportHeight = document.documentElement.clientHeight;
    dd.style.maxWidth = Math.max(0, viewportWidth - 8) + 'px';
    dd.style.right = 'auto';
    dd.style.left = '4px';
    dd.style.top = '4px';
    var width = dd.getBoundingClientRect().width;
    var anchor = btn.classList.contains('errs-account-trigger') ? rect.right - width : rect.left;
    dd.style.left = Math.max(4, Math.min(anchor, viewportWidth - width - 4)) + 'px';
    var below = viewportHeight - rect.bottom - 4;
    var above = rect.top - 4;
    var natural = dd.scrollHeight + 2;
    var up = below < Math.min(natural, 160) && above > below;
    var room = Math.max(0, up ? above : below);
    dd.style.maxHeight = room + 'px';
    dd.style.top = (up ? Math.max(4, rect.top - Math.min(natural, room)) : rect.bottom) + 'px';
  }

  window.addEventListener('resize', function () { closeMenus(); });
  document.addEventListener('scroll', function (ev) {
    // Allow scrolling *inside* the open dropdown.
    if (ev.target === document ||
        (ev.target.matches && ev.target.matches('.a2k-menubar'))) closeMenus();
  }, true);
  document.addEventListener('errs:themechange', function () { closeMenus(); });
  function openMenuButton() {
    return document.querySelector('.a2k-menubar > div > button.open');
  }
  document.addEventListener('focusin', function (ev) {
    var button = openMenuButton();
    if (button && !button.parentElement.contains(ev.target)) closeMenus();
  });

  document.addEventListener('click', function (ev) {
    var btn = ev.target.closest('.a2k-menubar > div > button');
    if (btn) {
      var wasOpen = btn.classList.contains('open');
      closeMenus(btn);
      var dd = btn.parentElement.querySelector('.a2k-dropdown');
      if (dd) {
        dd.classList.toggle('open', !wasOpen);
        btn.classList.toggle('open', !wasOpen);
        btn.setAttribute('aria-expanded', String(!wasOpen));
        if (!wasOpen) placeMenu(btn, dd);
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
      var button = openMenuButton();
      if (button) {
        closeMenus();
        button.focus();
        ev.preventDefault();
        return;
      }
      var open = document.querySelectorAll('.a2k-dialog-backdrop');
      // only close dialogs explicitly marked closable
      open.forEach(function (d) {
        if (d.dataset.closable === '1') d.remove();
      });
    }
    if (ev.key === 'F10' && !ev.shiftKey && !ev.ctrlKey && !ev.altKey && !ev.metaKey) { // legacy menubar focus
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
    setStatus: function (text, kind) {
      var bar = document.querySelector('.a2k-statusbar');
      if (!bar) return;
      var cell = bar.querySelector('#status-message');
      if (!cell) return;
      var message = text == null ? '' : String(text);
      bar.classList.toggle('status-error', kind === 'error');
      cell.setAttribute('role', kind === 'error' ? 'alert' : 'status');
      cell.setAttribute('aria-live', kind === 'error' ? 'assertive' : 'polite');
      bar.hidden = !message.trim();
      cell.textContent = message;
    },
    confirmAction: function (msg) { return window.confirm(msg); }
  };

  // Dismiss explicitly; never auto-hide an error the operator must read.
  document.addEventListener('click', function (ev) {
    if (ev.target.closest('.a2k-status-dismiss')) window.a2k.setStatus('');
  });

  // HTMX response failures and transport failures share one message surface.
  document.addEventListener('htmx:responseError', function (ev) {
    var xhr = ev.detail && ev.detail.xhr;
    var msg = 'Request failed: HTTP ' + (xhr ? xhr.status : '?');
    if (xhr) {
      try {
        var body = JSON.parse(xhr.responseText);
        if (body && typeof body.message === 'string' && body.message.trim()) {
          msg += ' — ' + body.message;
        }
      } catch (ignored) { /* Keep the HTTP status for non-JSON bodies. */ }
    }
    window.a2k.setStatus(msg, 'error');
  });
  document.addEventListener('htmx:sendError', function () {
    window.a2k.setStatus('Network request failed. Check the connection and retry.', 'error');
  });
  document.addEventListener('htmx:timeout', function () {
    window.a2k.setStatus('Request timed out. Check the current record before retrying.', 'error');
  });
})();
/* Shared list behavior. All filters, sorting and pagination execute server-side. */
(function () {
  'use strict';
  function form() { return document.getElementById('errs-list-filter'); }
  function submit(f) { f.requestSubmit(); }
  document.addEventListener('input', function(e) {
    if (e.target.matches('#errs-list-filter [data-filter]')) form().elements.page.value = '0';
  });
  document.addEventListener('change', function(e) {
    if (e.target.matches('#errs-list-filter [data-filter]')) form().elements.page.value = '0';
  });
  document.addEventListener('click', function(e) {
    var btn=e.target.closest('#errs-list button');
    if (!btn) return;
    var f=form();
    if (btn.dataset.sort) {
      f.elements.dir.value = f.elements.sort.value === btn.dataset.sort && f.elements.dir.value === 'asc' ? 'desc' : 'asc';
      f.elements.sort.value = btn.dataset.sort; f.elements.page.value='0'; submit(f);
    } else if (btn.dataset.page) {
      f.elements.page.value=String(Math.max(0,Number(f.elements.page.value)+(btn.dataset.page==='next'?1:-1))); submit(f);
    } else if (btn.dataset.clear) {
      f.querySelectorAll('[data-filter],input[name=q]').forEach(function(el){el.value='';});
      f.elements.page.value='0'; submit(f);
     } else if (btn.dataset.print) window.print();
    else if (btn.dataset.export) {
      var query=new URLSearchParams(new FormData(f));
      query.set('export','csv');query.set('page','0');
      location.href=f.action+'?'+query.toString();
    }
  });
  document.addEventListener('dblclick', function(e) {
    var r=e.target.closest('#errs-list tr[data-href]'); if(r) location.href=r.dataset.href;
    else {
      // Additive (ERRS round 7): grid rows outside the shared list
      // opt into double-click advance — the row emits
      // errs:rowdblclick after its native clicks (which already ran
      // the row selection); page scripts decide the action (the
      // new-WO wizard: customer row -> Continue, vehicle row ->
      // create the work order). #errs-list rows keep their exact
      // prior behavior (no event).
      var row=e.target.closest('.a2k-grid tbody tr');
      if(row && !row.closest('#errs-list'))
        row.dispatchEvent(new CustomEvent('errs:rowdblclick',{bubbles:true,cancelable:true}));
    }
  });
  document.addEventListener('keydown', function(e) {
    var r=e.target.closest('#errs-list tr[data-href]'); if(!r) return;
    if(e.key==='Enter') {e.preventDefault();location.href=r.dataset.href;}
    if(e.key==='ArrowDown'||e.key==='ArrowUp') {
      var next=e.key==='ArrowDown'?r.nextElementSibling:r.previousElementSibling;
      if(next && next.dataset.href) {e.preventDefault();next.focus();next.click();}
    }
  });
  // Retain focus and caret when an HTMX response replaces the filter form.
  var focus;
  var requests=new WeakMap();
  document.addEventListener('htmx:beforeRequest',function(e){
    if(e.detail.elt===form()) requests.set(e.detail.xhr,new URLSearchParams(new FormData(form())).toString());
  });
  document.addEventListener('htmx:beforeSwap',function(e){
    var el=document.activeElement;
    if(e.detail.target.id==='errs-list' && form() && requests.has(e.detail.xhr) && requests.get(e.detail.xhr)!==new URLSearchParams(new FormData(form())).toString()) {
      e.detail.shouldSwap=false; return;
    }
    if(e.detail.target.id==='errs-list' && el && el.matches('[data-filter]')) {
      focus={name:el.name,start:el.selectionStart,end:el.selectionEnd};
    } else focus=null;
  });
  document.addEventListener('htmx:afterSwap',function(){
    if(focus && form()) {var el=form().elements.namedItem(focus.name);
      if(el){el.focus();if(focus.start!==null && el.setSelectionRange) try{el.setSelectionRange(focus.start,focus.end);}catch(ignored){}}
      focus=null;
    }
  });
  // CSRF for legacy literal-action forms and HTMX writes; never disable it in app profile.
  function csrf() {
    var token=document.querySelector('meta[name=csrf-token]');
    return token?{token:token.content,header:document.querySelector('meta[name=csrf-header]').content,param:document.querySelector('meta[name=csrf-param]').content}:null;
  }
  document.addEventListener('submit',function(e){
    var t=csrf(),f=e.target;
    if(t && f.method.toLowerCase()==='post' && !f.elements.namedItem(t.param) && new URL(f.action,location.href).origin===location.origin){
      var input=document.createElement('input');input.type='hidden';input.name=t.param;input.value=t.token;f.appendChild(input);
    }
  },true);
  document.addEventListener('htmx:configRequest',function(e){
    var t=csrf();if(t && !['get','head','options'].includes(e.detail.verb.toLowerCase()))e.detail.headers[t.header]=t.token;
  });
})();
