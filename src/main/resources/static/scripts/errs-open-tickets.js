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
  document.addEventListener('dblclick',function(e){
    var row=e.target.closest('#errs-list-body tr[data-href]');
    if(row && !e.target.closest('a,button,input'))location.href=row.dataset.href;
  });
  edit.addEventListener('click',function(){var r=selected();if(r)location.href=r.dataset.href;});
  if(customer)customer.addEventListener('click',function(){var r=selected();if(r)location.href=r.dataset.customer;});
  if(find)find.addEventListener('click',function(){var input=document.querySelector('input[name=f_customer]');if(input)input.focus();});
  if(form)form.addEventListener('submit',function(e){
    var r=selected();
    if(!r||!r.dataset.delete||!window.confirm('Delete the selected estimate?'))e.preventDefault();
    else form.action=r.dataset.delete;
  });
  document.addEventListener('errs:list-updated',refresh);
  refresh();
})();
