/* Common list live search. No full-page swaps and no per-keystroke SQL.
 * Keep input nodes, focus and caret intact; results and pager are the only swaps. */
(function () {
  'use strict';
  var form = document.querySelector('form[data-live-list]');
  var source = document.getElementById('errs-list-live-source');
  if (!form || !source || !window.htmx || !document.getElementById('errs-list-body')) return;
  var timer = 0, version = 0, running = false, queued = false, locked = false;
  var requested = null, accepted = false, activeVersion = 0, activeXhr = null;
  function url() {
    var u = new URL(form.action,location.href);
    var values = new URLSearchParams(new FormData(form));
    values.delete('page'); values.delete('order'); values.delete('showValue');
    u.search = values.toString();
    return u;
  }
  var displayed = url().href;
  function valid() {
    for (var min of form.elements) {
      if (!min.name || !min.name.endsWith('Min')) continue;
      var max = form.elements.namedItem(min.name.slice(0,-3)+'Max');
      if (!max) continue;
      var date = min.type === 'date';
      var reversed = min.value && max.value &&
          (date ? min.value > max.value : Number(min.value) > Number(max.value));
      var message = reversed ? (date ? 'Start exceeds end' : 'Min exceeds max') : '';
      max.setCustomValidity(message);
      var hint = max.parentElement.querySelector('.errs-range-error');
      if (message && !hint) {
        hint = document.createElement('span');
        hint.className = 'errs-range-error';
        hint.setAttribute('role','alert');
        max.parentElement.appendChild(hint);
      }
      if (hint && hint.textContent !== message) {
        hint.textContent = message;
        hint.hidden = !message;
      }
    }
    return form.checkValidity();
  }
  function search() {
    timer = 0;
    if (locked || !valid()) return;
    var next = url();
    if (running) { queued = true; return; }
    if (next.href === displayed) return;
    running = true; queued = false; accepted = false;
    requested = next.href; activeVersion = version; activeXhr = null;
    form.setAttribute('aria-busy','true');
    // Source has no form values, so the serialized URL is not duplicated.
    Promise.resolve(htmx.ajax('GET',requested,{
      source:source,target:'#errs-list-body',select:'#errs-list-body',
      swap:'outerHTML ignoreTitle:true'
    })).catch(function () { /* shared HTMX status notifications handle errors */ })
      .finally(function () {
        running=false; activeXhr=null; form.removeAttribute('aria-busy');
        if (accepted) {
          displayed=requested;
          history.replaceState(history.state,'',requested);
          var valuation=document.getElementById('errs-inventory-value');
          if (valuation) valuation.remove();
          document.dispatchEvent(new Event('errs:list-updated'));
        }
        if (queued && !locked && !timer) { queued=false; search(); }
      });
  }
  function changed(delay) {
    version++; clearTimeout(timer); queued=false;
    if (!locked) timer=setTimeout(search,delay);
  }
  function control(e) {
    return e.target instanceof Element && e.target.form === form
      && e.target.matches('input:not([type=hidden]):not([type=submit]), select, textarea');
  }
  document.addEventListener('input',function(e){
    if (!control(e) || e.isComposing) return;
    if (e.target.type === 'date' || e.target.type === 'number') valid();
    changed(250);
  });
  document.addEventListener('compositionend',function(e){if(control(e))changed(250);});
  document.addEventListener('change',function(e){if(control(e))changed(250);});
  document.addEventListener('keydown',function(e){
    if (e.key==='Enter' && !e.isComposing && control(e) && e.target.matches('input')) {
      e.preventDefault();
      if (valid()) changed(0); else form.reportValidity();
    }
  });
  document.addEventListener('submit',function(e){
    if(e.target!==form) return;
    if (!valid()) {
      e.preventDefault();
      form.reportValidity();
      return;
    }
    if(!e.submitter || !e.submitter.name) {e.preventDefault(); changed(0);}
    else {clearTimeout(timer);version++;}
  });
  document.addEventListener('htmx:beforeRequest',function(e){
    if (e.detail && e.detail.elt===source) activeXhr=e.detail.xhr;
  });
  document.addEventListener('htmx:beforeSwap',function(e){
    var d=e.detail;
    // HTMX rewrites detail.elt to the swap target, not the requesting source.
    if (!d || !activeXhr || d.xhr!==activeXhr) return;
    if (locked || activeVersion!==version || requested!==url().href) {
      d.shouldSwap=false; return;
    }
    if (!d.shouldSwap) return;
    // A login/error page is not a list fragment. Never blank the result grid.
    var page=new DOMParser().parseFromString(d.serverResponse,'text/html');
    if (!page.getElementById('errs-list-body') || !page.getElementById('errs-list-pager')) {
      d.shouldSwap=false;
      if(window.a2k) window.a2k.setStatus('List refresh returned an unexpected page. Reload to continue.','error');
      return;
    }
    accepted=true;
  });
  document.addEventListener('errs:list-lock',function(){locked=true;version++;clearTimeout(timer);timer=0;queued=false;});
  document.addEventListener('errs:list-unlock',function(){
    locked=false;
    // Filters may have changed while a mutation blocked live requests, or
    // the lock may have cancelled a pending debounce. Reconcile the grid.
    // search() skips unchanged or invalid filters and queues behind in-flight work.
    changed(0);
  });
  window.addEventListener('pagehide',function(){locked=true;version++;clearTimeout(timer);timer=0;queued=false;});
  window.addEventListener('pageshow',function(e){
    if (!e.persisted) return;
    locked=false;
    // Back/Forward may restore filters whose debounce was cancelled on pagehide.
    changed(0);
  });
})();
