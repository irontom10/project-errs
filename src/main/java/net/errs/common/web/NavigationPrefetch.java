package net.errs.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import org.springframework.security.core.context.SecurityContextHolder;
import net.errs.common.security.DbUserDetailsService.AuthUser;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * HTMX preload protocol for existing full-document GET navigation.
 * Cache only a short-lived, session-bound rendered response in server RAM.
 * Real requests still pass Spring Security and PermissionInterceptor before
 * reuse. No browser caching, shared user cache, or global hx-boost.
 */
@Component
public final class NavigationPrefetch extends OncePerRequestFilter implements HandlerInterceptor {
    private static final Pattern PATH = Pattern.compile("^(?:/|/about|/system(?:/data-utilities|/utilities-programs|/dropdown-lists|/settings|/pricing)?|/accounting|/reports|/workorders(?:/splash|/closed|/[0-9]+(?:/parts|/labor)?)?|/customers(?:/[0-9]+(?:/vehicles|/pricing)?)?|/vendors(?:/[0-9]+)?|/parts(?:/[0-9]+|/categories|/groups(?:/[0-9]+)?)?|/inventory(?:/history)?|/vehicles(?:/[0-9]+)?|/estimates(?:/[0-9]+)?|/labor(?:/[0-9]+|/tracks)?|/canned(?:/list|/[0-9]+)?|/purchasing(?:/[0-9]+)?|/reminders/internal)$");
    private static final long TTL = 5_000_000_000L;
    private static final int MAX_ENTRIES = 32;
    private static final int MAX_BYTES = 512 * 1024;
    private final Semaphore permits = new Semaphore(2);
    private record Key(String session, long user, long shop, String uri,
                       String query, String language) {}
    private record Page(byte[] body, String contentType, String encoding,
                        long created) {}
    private final Map<Key,Page> cache = new LinkedHashMap<>();
    private long generation;
    private int writers;

    static boolean eligible(HttpServletRequest request) {
        if (!"GET".equals(request.getMethod()) || request.getHeader("HX-Request") != null)
            return false;
        String uri = request.getRequestURI(), context = request.getContextPath();
        if (!uri.startsWith(context)) return false;
        String path = uri.substring(context.length());
        if (!PATH.matcher(path).matches()) return false;
        String query = request.getQueryString();
        if (query != null && query.length() > 4096) return false;
        if (request.getParameter("showValue") != null
                || request.getParameter("export") != null
                || request.getParameter("download") != null
                || request.getParameter("saved") != null
                || request.getParameter("error") != null
                || request.getParameter("order") != null) return false;
        if ("/system/settings".equals(path) && "logo".equals(request.getParameter("tab")))
            return false;
        String size = request.getParameter("size");
        if (size != null) {
            try { if (Integer.parseInt(size) < 1 || Integer.parseInt(size) > 100) return false; }
            catch (NumberFormatException e) { return false; }
        }
        // Derived-column sorts/filters may require a full inventory ledger scan.
        if ("/inventory".equals(path) || "/parts".equals(path)) {
            String sort = request.getParameter("sort");
            if (sort != null && !sort.startsWith("partNumber:")) return false;
            for (String name : request.getParameterMap().keySet())
                if (name.startsWith("f_") && !name.equals("f_partNumber")
                        && !name.equals("f_description")
                        && request.getParameter(name) != null
                        && !request.getParameter(name).isBlank()) return false;
        }
        return true;
    }

    private static boolean preload(HttpServletRequest request) {
        return "true".equalsIgnoreCase(request.getHeader("HX-Preloaded"));
    }

    private static Key key(HttpServletRequest request) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        var session = request.getSession(false);
        if (session == null || auth == null || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof AuthUser user)) return null;
        return new Key(session.getId(),user.userId(),user.shopId(),request.getRequestURI(),
                request.getQueryString(),request.getHeader("Accept-Language"));
    }

    private synchronized void prune() {
        long now = System.nanoTime();
        cache.entrySet().removeIf(e -> now - e.getValue().created() >= TTL);
    }
    private synchronized Page take(Key key) {
        prune();
        return writers == 0 ? cache.remove(key) : null;
    }
    private synchronized long beginPreload(Key key) {
        prune();
        return writers == 0 && !cache.containsKey(key) ? generation : -1;
    }
    private synchronized void store(Key key, Page page, long started) {
        if (writers != 0 || generation != started) return;
        prune();
        while (cache.size() >= MAX_ENTRIES)
            cache.remove(cache.keySet().iterator().next());
        cache.put(key,page);
    }
    private synchronized void beginWrite() {
        writers++; generation++; cache.clear();
    }
    private synchronized void endWrite() {
        writers--; generation++; cache.clear();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        // Invalidate across sessions on application writes. Security-managed
        // logout/login also changes session identity; /logout is never preloaded.
        String method = request.getMethod();
        if (!"GET".equals(method) && !"HEAD".equals(method) && !"OPTIONS".equals(method)) {
            beginWrite();
            try { chain.doFilter(request,response); }
            finally { endWrite(); }
            return;
        }
        if (!preload(request)) {
            chain.doFilter(request,response);
            return;
        }
        if (!eligible(request)) {
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            response.setHeader("Cache-Control","no-store");
            return;
        }
        Key key = key(request);
        long started = key == null ? -1 : beginPreload(key);
        if (started < 0 || !permits.tryAcquire()) {
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            response.setHeader("Cache-Control","no-store");
            return;
        }
        try {
            var wrapped = new ContentCachingResponseWrapper(response);
            chain.doFilter(request,wrapped);
            byte[] body = wrapped.getContentAsByteArray();
            String type = wrapped.getContentType();
            // Never cache redirects, errors, cookies, partial responses or an
            // identity that changed while the page was being rendered.
            if (wrapped.getStatus() == 200 && type != null && type.startsWith("text/html")
                    && body.length > 0 && body.length <= MAX_BYTES
                    && !wrapped.containsHeader("Set-Cookie")
                    && key.equals(key(request))) {
                store(key,new Page(body,type,wrapped.getCharacterEncoding(),System.nanoTime()),started);
            }
            wrapped.setHeader("Cache-Control","no-store");
            wrapped.copyBodyToResponse();
        } finally { permits.release(); }
    }

    /** Registered AFTER module authorization. Cache hits are consumed once. */
    @Override
    public boolean preHandle(HttpServletRequest request,HttpServletResponse response,
                             Object handler) throws IOException {
        if (preload(request) || !eligible(request)) return true;
        Key key = key(request);
        if (key == null) return true;
        Page page = take(key);
        if (page == null) return true;
        response.setStatus(200);
        response.setCharacterEncoding(page.encoding());
        response.setContentType(page.contentType());
        response.setHeader("Cache-Control","no-store");
        response.setContentLength(page.body().length);
        response.getOutputStream().write(page.body());
        return false;
    }
}
