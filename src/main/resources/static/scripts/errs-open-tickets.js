(function(){
  'use strict';
  function selected(){return document.querySelector('#errs-list-body tr.sel[data-href]');}
  var edit=document.getElementById('ticket-edit'), customer=document.getElementById('ticket-customer'),
      find=document.getElementById('ticket-find'), del=document.getElementById('ticket-delete'),
      form=document.getElementById('ticket-delete-form');
  function refresh(){
    var row=selected();
    edit.disabled=!row;
    if(customer) customer.disabled=!row;
    if(del) del.disabled=!row||!row.dataset.delete;
    if(form && row && row.dataset.delete) form.action=row.dataset.delete;
  }
  document.addEventListener('click',function(e){if(e.target.closest('#errs-list-body'))refresh();});
  edit.addEventListener('click',function(){var r=selected();if(r)location.href=r.dataset.href;});
  if(customer)customer.addEventListener('click',function(){var r=selected();if(r)location.href=r.dataset.customer;});
  if(find)find.addEventListener('click',function(){var input=document.querySelector('input[name=f_customer]');if(input)input.focus();});
  if(form)form.addEventListener('submit',function(e){
    var r=selected();
    if(!r||!r.dataset.delete){e.preventDefault();return;}
    if(!window.confirm(form.dataset.confirm||'Delete the selected ticket?')){e.preventDefault();return;}
    form.action=r.dataset.delete;
    // legacy "Reason for Deletion" free-text step (kb/07 WO delete);
    // cancel aborts, empty reason is allowed (the field is optional).
    if(form.dataset.reason!=null){
      var typed=window.prompt('Reason for Deletion:','');
      if(typed===null){e.preventDefault();return;}
      var reason=form.querySelector('input[name=reason]');
      if(reason)reason.value=typed;
    }
  });
  document.addEventListener('errs:list-updated',refresh);
  refresh();
})();
