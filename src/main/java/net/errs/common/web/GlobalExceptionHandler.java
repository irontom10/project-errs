package net.errs.common.web;

import jakarta.servlet.http.HttpServletRequest;
import net.errs.common.nav.NavRegistry;
import net.errs.engine.ErrsException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.ModelAndView;

/**
 * Single error contract for the whole application:
 * /api/** -> JSON {error, message}; pages -> the legacy-style error
 * window. Engine business exceptions keep their subclass semantics.
 */
@ControllerAdvice
public class GlobalExceptionHandler {

    /** JSON body for API callers. */
    public record ApiError(String error, String message) {}

    private final NavRegistry nav;
    private final ShopContext shop;

    public GlobalExceptionHandler(NavRegistry nav, ShopContext shop) {
        this.nav = nav;
        this.shop = shop;
    }

    @ExceptionHandler(ErrsException.class)
    public Object handleErrs(ErrsException e, HttpServletRequest req) {
        HttpStatus status = switch (e.getClass().getSimpleName()) {
            case "NotFound" -> HttpStatus.NOT_FOUND;
            case "Validation" -> HttpStatus.BAD_REQUEST;
            case "Duplicate", "State" -> HttpStatus.CONFLICT;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        return render(e, status, req);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Object handleTypeMismatch(MethodArgumentTypeMismatchException e,
                                     HttpServletRequest req) {
        // Ordinary bad input (non-numeric path variable, bad enum value) is
        // a client error: 400 with the standard shape, never a 500.
        return render(new ErrsException.Validation(
                "Invalid value for '" + e.getName() + "': " + e.getValue()),
                HttpStatus.BAD_REQUEST, req);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Object handleUnreadableBody(HttpMessageNotReadableException e,
                                       HttpServletRequest req) {
        // Malformed JSON/body: same treatment as other bad input.
        return render(new ErrsException.Validation("Malformed request body"),
                HttpStatus.BAD_REQUEST, req);
    }

    @ExceptionHandler(Exception.class)
    public Object handleOther(Exception e, HttpServletRequest req) {
        // Framework exceptions (405 method-not-supported, 404 missing
        // handler, ResponseStatusException from controllers) carry their
        // own status — honor it instead of flattening everything to 500.
        HttpStatus status = e instanceof org.springframework.web.ErrorResponse er
                ? HttpStatus.resolve(((org.springframework.web.ErrorResponse) er)
                        .getStatusCode().value())
                : null;
        return render(e, status == null ? HttpStatus.INTERNAL_SERVER_ERROR
                : status, req);
    }

    private Object render(Exception e, HttpStatus status,
                          HttpServletRequest req) {
        String message = e.getMessage();
        if (status.is5xxServerError()) {
            String reference = java.util.UUID.randomUUID().toString();
            org.slf4j.LoggerFactory.getLogger(GlobalExceptionHandler.class)
                    .error("ERRS request failed; reference {}", reference, e);
            message = "Internal error. Reference: " + reference;
        }
        if (req.getRequestURI().startsWith("/api/")) {
            return ResponseEntity.status(status)
                    .body(new ApiError(e.getClass().getSimpleName(),
                            message));
        }
        ModelAndView mv = new ModelAndView("internal/pages/home/error");
        mv.setStatus(status);
        mv.addObject("kind", e.getClass().getSimpleName());
        mv.addObject("message", message == null ? "(no message)" : message);
        mv.addObject("status", status.value());
        mv.addObject("title", "ERRS Error");
        mv.addObject("menus", nav.all());
        mv.addObject("fileItems", HomeController.FILE_ITEMS);
        mv.addObject("shopName", safeShopName());
        mv.addObject("userId", "dev");
        mv.addObject("shopPhone", safePhone());
        return mv;
    }

    private String safeShopName() {
        try {
            return shop.shopName();
        } catch (RuntimeException ignored) {
            return "ERRS";
        }
    }

    private String safePhone() {
        try {
            return shop.phone();
        } catch (RuntimeException ignored) {
            return "";
        }
    }
}