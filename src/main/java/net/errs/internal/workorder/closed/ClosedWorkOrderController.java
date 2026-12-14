package net.errs.internal.workorder.closed;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.List;

@Controller
@RequestMapping("/api/v1/workorders")
public class ClosedWorkOrderController {

    private final ClosedWorkOrderService service;

    public ClosedWorkOrderController(ClosedWorkOrderService service) {
        this.service = service;
    }

    @GetMapping(value = "/closed", headers = "HX-Request=true", produces = MediaType.TEXT_HTML_VALUE)
    public String html(@RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "1") int page,
                       @RequestParam(defaultValue = "50") int size,
                       Model model) {
        model.addAttribute("orders", service.list(q, page, size));
        return "internal/pages/workorder/closed/rows :: rows";
    }

    @ResponseBody
    @GetMapping(value = "/closed", headers = "!HX-Request", produces = MediaType.APPLICATION_JSON_VALUE)
    public List<ClosedWorkOrderDto> json(@RequestParam(required = false) String q,
                                         @RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "50") int size) {
        return service.list(q, page, size);
    }
}
