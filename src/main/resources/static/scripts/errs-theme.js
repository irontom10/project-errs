/* Local browser preference; safe if loaded twice or after HTMX swaps. */
(function () {
    'use strict';
    if (window.errsThemeInitialized) return;
    window.errsThemeInitialized = true;
    var key = 'errs.theme';
    var root = document.documentElement;
    var mode = 'legacy';
    try { if (localStorage.getItem(key) === 'native') mode = 'native'; } catch (_) {}
    root.setAttribute('data-errs-theme', mode);

    function mount() {
        var nav = document.querySelector('.a2k-menubar');
        if (!nav) return;
        var group = nav.querySelector('[data-errs-theme-control]');
        document.querySelectorAll('.errs-theme-switch').forEach(function (old) {
            if (old !== group) old.remove();
        });
        if (group) return;
        group = document.createElement('div');
        group.className = 'errs-theme-switch';
        group.setAttribute('data-errs-theme-control', '');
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
            document.dispatchEvent(new Event('errs:themechange'));
        });
        refresh();
        group.appendChild(button);
        nav.appendChild(group);
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', mount, {once:true});
    } else {
        mount();
    }
    document.addEventListener('htmx:afterSwap', mount);
}());
