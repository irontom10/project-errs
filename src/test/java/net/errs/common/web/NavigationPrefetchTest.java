package net.errs.common.web;

import static org.junit.jupiter.api.Assertions.*;
import net.errs.common.security.DbUserDetailsService.AuthUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class NavigationPrefetchTest {
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    private MockHttpServletRequest request(String path, MockHttpSession session, boolean preload) {
        var request = new MockHttpServletRequest("GET",path);
        if (session != null) request.setSession(session);
        if (preload) request.addHeader("HX-Preloaded","true");
        return request;
    }
    private void auth(long id,long shop) {
        var user = AuthUser.of(id,"fixture",shop,"not-a-real-hash");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user,null,user.getAuthorities()));
    }

    @Test void excludesMutationsAndHeavyQueries() {
        for (String path : new String[]{"/logout","/login","/system/users","/workorders/new",
                "/workorders/1/payment","/workorders/1/invoice","/reports/print/parts-list",
                "/reports/view/parts-list","/parts/price-update","/api/v1/parts"}) {
            assertFalse(NavigationPrefetch.eligible(request(path,null,true)),path);
        }
        var r=request("/inventory",null,true);
        r.setParameter("showValue","true");
        assertFalse(NavigationPrefetch.eligible(r));
        var fragment=request("/customers",null,true);
        fragment.addHeader("HX-Request","true");
        assertFalse(NavigationPrefetch.eligible(fragment));
        var post=new MockHttpServletRequest("POST","/customers");
        assertFalse(NavigationPrefetch.eligible(post));
        assertTrue(NavigationPrefetch.eligible(request("/customers",null,true)));
    }

    private void preload(NavigationPrefetch filter,MockHttpSession session) throws Exception {
        var response=new MockHttpServletResponse();
        filter.doFilter(request("/customers",session,true),response,(req,res)->{
            res.setContentType("text/html");
            res.getWriter().write("<html>customers</html>");
        });
        assertEquals("no-store",response.getHeader("Cache-Control"));
    }

    @Test void cacheIsSessionBoundSingleUseAndNoStore() throws Exception {
        var filter=new NavigationPrefetch();
        var session=new MockHttpSession();
        auth(1,1);
        preload(filter,session);
        assertTrue(filter.preHandle(request("/customers",new MockHttpSession(),false),
                new MockHttpServletResponse(),new Object()));
        auth(2,1);
        assertTrue(filter.preHandle(request("/customers",session,false),
                new MockHttpServletResponse(),new Object()));
        auth(1,1);
        var response=new MockHttpServletResponse();
        assertFalse(filter.preHandle(request("/customers",session,false),response,new Object()));
        assertEquals("<html>customers</html>",response.getContentAsString());
        assertEquals("no-store",response.getHeader("Cache-Control"));
        assertTrue(filter.preHandle(request("/customers",session,false),
                new MockHttpServletResponse(),new Object()));
    }

    @Test void writeInvalidatesAllPreloadedPages() throws Exception {
        var filter=new NavigationPrefetch();
        var session=new MockHttpSession();
        auth(1,1); preload(filter,session);
        filter.doFilter(new MockHttpServletRequest("POST","/parts/new"),
                new MockHttpServletResponse(),(req,res)->{});
        assertTrue(filter.preHandle(request("/customers",session,false),
                new MockHttpServletResponse(),new Object()));
    }
}
