package net.errs.internal.reminders;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST API for the Reminders module. */
@RestController
@RequestMapping("/api/v1/reminders")
public class ReminderApiController {

    private final ReminderService reminders;

    public ReminderApiController(ReminderService reminders) {
        this.reminders = reminders;
    }

    public record OkResponse(boolean ok) {}

    @GetMapping("/plans")
    public List<ReminderService.PlanRow> plans() {
        return reminders.plans();
    }

    @GetMapping
    public ReminderService.Page<ReminderService.ReminderRow> list(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        return reminders.reminders(status, page, size);
    }

    @GetMapping("/internal")
    public List<ReminderService.InternalRow> internal() {
        return reminders.internal();
    }

    /** Legacy "Sent" flag: status -> done, last_notified_at -> now. */
    @PostMapping("/{id}/sent")
    public OkResponse markSent(@PathVariable long id) {
        reminders.markSent(id);
        return new OkResponse(true);
    }
}