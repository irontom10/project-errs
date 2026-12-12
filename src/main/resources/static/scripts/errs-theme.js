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

    function refresh() {
        document.querySelectorAll('[data-errs-theme-choice]').forEach(function (button) {
            button.setAttribute('aria-pressed', String(button.dataset.errsThemeChoice === mode));
        });
    }

    function restorePreference() {
        var next;
        try { next = localStorage.getItem(key) === 'native' ? 'native' : 'legacy'; }
        catch (_) { return; }
        if (next === mode) return;
        mode = next;
        root.setAttribute('data-errs-theme', mode);
        refresh();
        document.dispatchEvent(new Event('errs:themechange'));
    }
    window.addEventListener('pageshow', function (event) {
        if (event.persisted) restorePreference();
    });
    window.addEventListener('storage', function (event) {
        if (event.key === key || event.key === null) restorePreference();
    });

    document.addEventListener('click', function (event) {
        var button = event.target.closest('[data-errs-theme-choice]');
        if (!button) return;
        var next = button.dataset.errsThemeChoice;
        if (next !== 'native' && next !== 'legacy') return;
        mode = next;
        root.setAttribute('data-errs-theme', mode);
        try { localStorage.setItem(key, mode); } catch (_) {}
        refresh();
        var trigger = button.closest('.errs-account').querySelector('.errs-account-trigger');
        if (trigger) trigger.focus();
        document.dispatchEvent(new Event('errs:themechange'));
    });

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', refresh, {once:true});
    } else {
        refresh();
    }
    document.addEventListener('htmx:afterSwap', refresh);
    document.addEventListener('htmx:historyRestore', refresh);
}());
