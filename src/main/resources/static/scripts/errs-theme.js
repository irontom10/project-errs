/* Local browser preference only. No server state or external dependencies. */
(function () {
    'use strict';
    var key = 'errs.theme';
    var root = document.documentElement;
    var mode = 'legacy';
    try { if (localStorage.getItem(key) === 'native') mode = 'native'; } catch (_) {}
    root.setAttribute('data-errs-theme', mode);
    document.addEventListener('DOMContentLoaded', function () {
        var nav = document.querySelector('.a2k-menubar');
        if (!nav) return;
        var group = document.createElement('div');
        group.className = 'errs-theme-switch';
        var button = document.createElement('button');
        button.type = 'button';
        function refresh() {
            button.textContent = mode === 'native' ? 'Theme: ERRS' : 'Theme: Legacy';
            button.setAttribute('aria-pressed', mode === 'native' ? 'true' : 'false');
        }
        button.addEventListener('click', function () {
            mode = mode === 'native' ? 'legacy' : 'native';
            root.setAttribute('data-errs-theme', mode);
            try { localStorage.setItem(key, mode); } catch (_) {}
            refresh();
        });
        refresh();
        group.appendChild(button);
        nav.appendChild(group);
    });
}());
