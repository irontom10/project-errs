/* ERRS — legacy-faithful interaction helpers: menubar dropdowns,
   grid row selection, dialog open/close, keyboard shortcuts.
   No animations; behavior mirrors the desktop app. */
(function () {
  'use strict';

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
      var table=f.querySelector('table'), data=[];
      function quote(v){v=v.trim(); if(/^[=+@-]/.test(v))v="'"+v;return '"'+v.replace(/"/g,'""')+'"';}
      data.push(Array.from(table.tHead.rows[0].cells).map(c=>quote(c.innerText.replace(/ [▲▼]$/,''))).join(','));
      table.querySelectorAll('tbody tr[data-href]').forEach(r=>data.push(Array.from(r.cells).map(c=>quote(c.innerText)).join(',')));
      var url=URL.createObjectURL(new Blob([data.join('\r\n')],{type:'text/csv;charset=utf-8'}));
      var a=document.createElement('a');a.href=url;a.download='errs-list.csv';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);
    }
  });
  document.addEventListener('dblclick', function(e) {
    var r=e.target.closest('#errs-list tr[data-href]'); if(r) location.href=r.dataset.href;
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
