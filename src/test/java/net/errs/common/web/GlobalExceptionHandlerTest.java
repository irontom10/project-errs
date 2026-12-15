package net.errs.common.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Bad-input contract: ordinary malformed input (non-numeric path variables,
 * unparsable bodies) is a client error — 400 with the standard error shape,
 * never a 500. API-surface shape asserted here; page rendering shares the
 * same render() path.
 */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler(null, null);

    private HttpServletRequest apiRequest(String uri) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getRequestURI()).thenReturn(uri);
        return req;
    }

    @Test
    void typeMismatchOnApiPathIs400() {
        var tme = new MethodArgumentTypeMismatchException("abc", Long.class, "id", null,
                new NumberFormatException("For input string: \"abc\""));
        Object out = handler.handleTypeMismatch(tme, apiRequest("/api/v1/workorders/abc"));
        ResponseEntity<?> resp = (ResponseEntity<?>) out;
        assertEquals(400, resp.getStatusCode().value());
        var body = (GlobalExceptionHandler.ApiError) resp.getBody();
        assertEquals("Validation", body.error());
        assertTrue(body.message().contains("id"), body.message());
        assertTrue(body.message().contains("abc"), body.message());
    }

    @Test
    void unreadableBodyOnApiPathIs400() {
        Object out = handler.handleUnreadableBody(
                new HttpMessageNotReadableException("Malformed JSON",
                        mock(HttpInputMessage.class)),
                apiRequest("/api/v1/accounting/ar/1/payments"));
        ResponseEntity<?> resp = (ResponseEntity<?>) out;
        assertEquals(400, resp.getStatusCode().value());
        var body = (GlobalExceptionHandler.ApiError) resp.getBody();
        assertEquals("Validation", body.error());
    }
}
