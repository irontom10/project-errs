package net.errs.common.web;

import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Exit-control target for the shared titlebar: the PARENT MENU of the
 *  current page, not the browser-history page. Depth-1 module pages
 *  (/workorders, /reports, /accounting, ...) exit to the A2K desktop;
 *  deeper pages (/workorders/18393, /system/settings,
 *  /reports/view/cust-history) exit to their module root
 *  (/workorders, /system, /reports). Every module root renders a page
 *  (verified: /workorders /estimates /canned /employees /customers
 *  /accounting /parts /inventory /vendors /labor /reports /system
 *  /reminders /ap /setup), so the first path segment is always a
 *  valid destination. */
@ControllerAdvice
public class ExitLinkAdvice {

    @ModelAttribute("exitHref")
    public String exitHref() {
        if (RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes sra) {
            String uri = sra.getRequest().getRequestURI();
            if (uri != null) {
                String[] parts = uri.split("/");
                // "/x"      -> ["", "x"]      depth 1 -> desktop
                // "/x/y..." -> ["", "x", ...] depth >1 -> /x
                if (parts.length > 2) return "/" + parts[1];
            }
        }
        return "/";
    }
}