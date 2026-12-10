package net.errs.internal.system;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** REST surface for System/Admin (CONVENTIONS §4). */
@RestController
@RequestMapping("/api/v1/system")
public class SystemApiController {

    private final SystemService system;

    public SystemApiController(SystemService system) {
        this.system = system;
    }

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        return system.shopSettings();
    }

    @PostMapping("/settings")
    public Map<String, Object> updateSettings(
            @RequestBody Map<String, String> b) {
        system.updateShopSettings(b);
        return Map.of("updated", true);
    }

    @GetMapping("/users")
    public Map<String, Object> users() {
        return Map.of("rows", system.users());
    }

    @PostMapping("/users")
    public Map<String, Object> createUser(@RequestBody Map<String, String> b) {
        long id = system.createUser(b.get("username"), b.get("password"),
                b.get("employeeId") == null ? null
                        : Long.valueOf(b.get("employeeId")));
        return Map.of("userId", id);
    }

    @PostMapping("/users/{id}")
    public Map<String, Object> updateUser(@PathVariable long id,
                                          @RequestBody Map<String, String> b) {
        system.updateUser(id,
                Boolean.parseBoolean(b.get("active")),
                b.get("employeeId") == null ? null
                        : Long.valueOf(b.get("employeeId")));
        return Map.of("updated", id);
    }

    @GetMapping("/employees")
    public Map<String, Object> employees() {
        return Map.of("rows", system.employees());
    }
}