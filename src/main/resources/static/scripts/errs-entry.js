/* A single required attribute cannot express alternative identifiers. */
(function () {
  'use strict';
  document.querySelectorAll('form[data-one-of]').forEach(function (form) {
    var fields = form.dataset.oneOf.split(' ').map(function (name) {
      return form.elements[name];
    });
    function clearError() { fields[0].setCustomValidity(''); }
    form.addEventListener('input', clearError);
    form.addEventListener('reset', clearError);
    form.addEventListener('submit', function (event) {
      if (fields.some(function (field) { return field.value.trim(); })) return;
      event.preventDefault();
      fields[0].setCustomValidity(form.dataset.message);
      fields[0].reportValidity();
    });
  });
})();
