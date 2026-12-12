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
     // Only the report name, category and legacy IDs are searchable.
     row.hidden = !Array.prototype.some.call(row.cells, function (cell, index) {
       return index < 3 && cell.textContent.toLowerCase().includes(query);
     });
     if (!row.hidden) visible++;
   });
   count.textContent = visible + (visible === 1 ? ' report' : ' reports');
   empty.hidden = visible !== 0;
 }
 input.addEventListener('input', filter);
 filter();
}());
