(function () {
  'use strict';
  const form = document.querySelector('.errs-report-tools');
  const {from, to} = form.elements;
  function updateRange() {
    to.min = from.value;
  }
  from.addEventListener('input', updateRange);
  window.addEventListener('pageshow', updateRange);
  updateRange();
})();
