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

/* Conditional field groups (customer kind: a business has no first
 * name, an individual has no company). An element carrying
 * data-kind="X" is only visible while the form's
 * select[data-kind-select] reads X. Hidden fields stay submitted so
 * legacy imported rows keep their values; an explicit selector change
 * clears fields that just became hidden, so reclassifying a record
 * never carries the other kind's data across. Initial page load only
 * applies visibility — it never clears stored values. */
(function () {
  'use strict';
  document.querySelectorAll('form select[data-kind-select]').forEach(
      function (select) {
    var form = select.form;
    var groups = form.querySelectorAll('[data-kind]');
    function apply(clearedByUser) {
      groups.forEach(function (el) {
        var visible = el.dataset.kind === select.value;
        el.classList.toggle('a2k-hidden', !visible);
        if (clearedByUser && !visible && 'value' in el) el.value = '';
      });
    }
    select.addEventListener('change', function () { apply(true); });
    apply(false);
  });
})();
