(function () {
 'use strict';
 var input = document.getElementById('report-search');
 var body = document.getElementById('report-rows');
 if (!input || !body) return;
 var count = document.getElementById('report-count');
 var empty = document.getElementById('report-empty');
 function filter() {
   var query = input.value.trim().toLowerCase();
   var visible = 0;
   Array.prototype.forEach.call(body.rows, function (row) {
     row.hidden = row.textContent.toLowerCase().indexOf(query) === -1;
     if (!row.hidden) visible++;
   });
   count.textContent = visible + ' reports';
   empty.hidden = visible !== 0;
 }
 input.addEventListener('input', filter);
 filter();
}());
