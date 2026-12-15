/* Legacy frmZipCodes autofill parity: typing a zip suggests city/state
   on the address form (System -> Zip Codes is the editable source; the
   vendored US seed loads it at startup). Non-destructive: fills empty
   City/Region fields only; unknown zips leave the form untouched. */
(function () {
  'use strict';
  document.querySelectorAll('input[data-zip-autocomplete]').forEach(function (input) {
    input.addEventListener('change', function () {
      var zip = input.value.trim();
      if (!/^[0-9]{5}$/.test(zip)) return;
      var form = input.closest('form');
      fetch('/api/v1/zip-codes/lookup/' + encodeURIComponent(zip),
            { headers: { Accept: 'application/json' } })
        .then(function (r) { return r.ok ? r.json() : null; })
        .then(function (row) {
          if (!row || !form) return;
          var city = form.elements.namedItem(input.dataset.zipCity || 'city');
          var region = form.elements.namedItem(input.dataset.zipRegion || 'region');
          if (city && !city.value.trim() && row.city) city.value = row.city;
          if (region && !region.value.trim() && row.state) region.value = row.state;
        })
        .catch(function () { /* offline or unknown zip: leave fields */ });
    });
  });
})();
