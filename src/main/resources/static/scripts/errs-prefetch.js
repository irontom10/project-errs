/* Intent-based HTMX preload, with a bounded server-side response cache.
 * Full-document navigation remains native: no global hx-boost, no swapping
 * pages that depend on inline scripts or native form behavior. */
(function () {
  'use strict';
  if (window.errsPrefetchInitialized) return;
  window.errsPrefetchInitialized = true;
  var allowed = new RegExp("^(?:/|/about|/system(?:/data-utilities|/utilities-programs|/dropdown-lists|/settings|/pricing)?|/accounting|/reports|/workorders(?:/splash|/closed|/[0-9]+(?:/parts|/labor)?)?|/customers(?:/[0-9]+(?:/vehicles|/pricing)?)?|/vendors(?:/[0-9]+)?|/parts(?:/[0-9]+|/categories|/groups(?:/[0-9]+)?)?|/inventory(?:/history)?|/vehicles(?:/[0-9]+)?|/estimates(?:/[0-9]+)?|/labor(?:/[0-9]+|/tracks)?|/canned(?:/list|/[0-9]+)?|/purchasing(?:/[0-9]+)?|/reminders/internal)$");
  var recent = new Map();
  var budget = 16, last = 0, timer = 0, pending = null;
  var busy = 0, stopped = false;
  function eligible(url) {
    if (url.origin !== location.origin || url.hash || !allowed.test(url.pathname)) return false;
    var p = url.searchParams;
    if (url.search.length > 4096 || ['showValue','export','download','saved','error','order'].some(function(k){return p.has(k);})) return false;
    if (url.pathname === '/system/settings' && p.get('tab') === 'logo') return false;
    if (p.has('size') && (!/^\d+$/.test(p.get('size')) || +p.get('size') < 1 || +p.get('size') > 100)) return false;
    if (url.pathname === '/parts' || url.pathname === '/inventory') {
      if (p.has('sort') && !p.get('sort').startsWith('partNumber:')) return false;
      for (var entry of p) {
        if (entry[0].startsWith('f_') && !['f_partNumber','f_description'].includes(entry[0]) && entry[1].trim()) return false;
      }
    }
    return url.href !== location.href;
  }
  function destination(el) {
    if (!el || el.closest('[data-no-prefetch],[hx-boost="true"],[data-hx-boost="true"]')) return null;
    if (el.matches('a[href]')) {
      if (el.hasAttribute('download') || (el.target && el.target !== '_self')
          || el.hasAttribute('onclick') || el.hasAttribute('hx-get') || el.hasAttribute('data-hx-get')
          || el.hasAttribute('hx-post') || el.hasAttribute('data-hx-post')
          || el.hasAttribute('hx-delete') || el.hasAttribute('data-hx-delete')
          || el.hasAttribute('hx-put') || el.hasAttribute('data-hx-put')
          || el.hasAttribute('hx-patch') || el.hasAttribute('data-hx-patch')) return null;
      return new URL(el.href, location.href);
    }
    // Preserve the exact successful form controls and clicked submitter.
    // Do not preload search/sort buttons or arbitrary form submits.
    if (el.matches('.errs-list-pager button[name="page"]') && !el.disabled && el.form) {
      var form = el.form;
      if (form.method.toLowerCase() !== 'get' || form.hasAttribute('hx-get') || form.hasAttribute('data-hx-get')
          || el.hasAttribute('formaction') || el.hasAttribute('formmethod')) return null;
      var url = new URL(form.action,location.href);
      url.search = new URLSearchParams(new FormData(form,el)).toString();
      return url;
    }
    return null;
  }
  function cancel() { clearTimeout(timer); timer = 0; pending = null; }
  function schedule(el, delay) {
    cancel();
    if (stopped || budget <= 0 || document.visibilityState !== 'visible'
        || (navigator.connection && navigator.connection.saveData)) return;
    var url = destination(el);
    if (!url || !eligible(url)) return;
    pending = el;
    timer = setTimeout(function () {
      pending = null;
      if (!el.isConnected || stopped || budget <= 0 || busy >= 2 || document.visibilityState !== 'visible') return;
      // Re-read live controls after the dwell delay.
      var next = destination(el);
      if (!next || !eligible(next)) return;
      var now = Date.now(), prior = recent.get(next.href);
      if (now-last < 300 || (prior !== undefined && now-prior < 5000)) return;
      recent.set(next.href,now); last=now; budget--;
      // Use the vendored HTMX preload extension for plain anchors.
      // Its custom event is driven here, rather than preloading all links.
      if (el.matches('a[href]') && window.htmx && (el.preloadState === undefined || el.preloadState === 'READY')) {
        if (el.preloadState === undefined) {
          el.setAttribute('preload','errs:prefetch always');
          el.setAttribute('hx-ext','preload');
          window.htmx.process(el);
        }
        if (el.preloadState === 'READY') {
          window.htmx.trigger(el,'errs:prefetch');
          return;
        }
      }
      // External-form pagination needs the clicked submitter, which the
      // stock extension's form preloader does not include.
      busy++;
      fetch(next.href,{credentials:'same-origin',headers:{'HX-Preloaded':'true'},redirect:'error',cache:'no-store'})
        .then(function(r){return r.arrayBuffer();}).catch(function(){})
        .finally(function(){busy--;});
    },delay);
  }
  function candidate(e) {
    return e.target instanceof Element ? e.target.closest('a[href],.errs-list-pager button[name="page"]') : null;
  }
  document.addEventListener('pointerover',function(e){
    if (e.pointerType === 'touch') return;
    var el=candidate(e);
    if (el && !(e.relatedTarget instanceof Node && el.contains(e.relatedTarget))) schedule(el,160);
  },{passive:true});
  document.addEventListener('pointerout',function(e){
    var el=candidate(e);
    if (el && pending===el && !(e.relatedTarget instanceof Node && el.contains(e.relatedTarget))) cancel();
  },{passive:true});
  document.addEventListener('focusin',function(e){var el=candidate(e);if(el)schedule(el,160);});
  document.addEventListener('focusout',function(e){if(candidate(e)===pending)cancel();});
  document.addEventListener('pointerdown',function(e){if(e.pointerType==='touch'){var el=candidate(e);if(el)schedule(el,0);}}, {passive:true});
  document.addEventListener('submit',function(e){
    if (e.target instanceof HTMLFormElement && e.target.method.toLowerCase() !== 'get') {stopped=true;cancel();}
  },true);
  document.addEventListener('htmx:beforeRequest',function(e){
    var verb=e.detail && e.detail.requestConfig && e.detail.requestConfig.verb;
    if (verb && verb.toLowerCase()!=='get') {stopped=true;cancel();}
  });
  document.addEventListener('htmx:afterRequest',function(e){
    var verb=e.detail && e.detail.requestConfig && e.detail.requestConfig.verb;
    if (verb && verb.toLowerCase()!=='get') {recent.clear();stopped=false;}
  });
  window.addEventListener('pagehide',cancel);
  window.addEventListener('pageshow',function(e){if(e.persisted){recent.clear();stopped=false;budget=16;}});
})();
