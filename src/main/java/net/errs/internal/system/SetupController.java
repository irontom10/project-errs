package net.errs.internal.system;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.ServletException;
import net.errs.internal.util.Boundary;
import net.errs.portable.ImportController;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * First-run account bootstrap (legacy has no equivalent: the installed
 * app shipped with seeded tblSecUsers credentials). ERRS imports no
 * credentials, so a fresh shop database has no account that can log in.
 *
 * <p>/setup is open ONLY while no active account of the served shop has
 * credentials set; creating the first account closes it permanently
 * (except when every account is later deactivated). The created account
 * is scoped to the served shop (errs.shop-id) like all /system/users
 * accounts.</p>
 */
@Controller
public class SetupController {

    private final SystemService system;
    private final org.springframework.core.env.Environment environment;
    private final boolean experiment;

    public SetupController(SystemService system,
                           org.springframework.core.env.Environment environment,
                           org.springframework.boot.ApplicationArguments args) {
        this.system = system;
        this.environment = environment;
        this.experiment = args.containsOption("experiment");
    }

    @GetMapping("/setup")
    public String setup(Model model) {
        if (!system.setupOpen()) {
            return "redirect:/login";
        }
        model.addAttribute("employees", system.employees());
        // QA-5/F6: the setup token is an operator lock, not a gate
        // that can brick a default install — the portable profile is
        // the DEFAULT and ships no token anywhere (no default, no
        // docs, no launch script), so a blank expected token used to
        // 403 every fresh install's setup POST. Enforce only when
        // configured; warn visibly when it is not.
        String setupToken = environment.getProperty("errs.setup-token", "");
        boolean dev = environment.matchesProfiles("dev");
        model.addAttribute("tokenRequired", !dev && !setupToken.isBlank());
        model.addAttribute("tokenUnsetWarning", !dev && setupToken.isBlank());
        if (experiment) {
            // Disposable in-memory shop: prefill the form so a tester can
            // click through. Never exposed outside experiment mode.
            model.addAttribute("demoUser", "admin");
            model.addAttribute("demoPassword", "password123");
            model.addAttribute("demoToken",
                    environment.getProperty("errs.setup-token", ""));
        }
        model.addAttribute("title", "First-Time Setup");
        return "internal/pages/system/setup";
    }

    @PostMapping("/setup")
    public String createFirstUser(@RequestParam Map<String, String> form, HttpServletRequest request,
                                  Model model) throws ServletException {
        if (!system.setupOpen()) {
            return "redirect:/login";
        }
        if (!environment.matchesProfiles("dev")) {
            String expected = environment.getProperty("errs.setup-token", "");
            String supplied = form.getOrDefault("setupToken", "");
            // QA-5/F6: blank expected token = lock not configured =
            // setup allowed; a configured token is enforced exactly
            // as before (constant-time compare).
            if (!expected.isBlank() && !java.security.MessageDigest.isEqual(
                    expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.FORBIDDEN, "Setup authorization required");
            }
        }
        String password = form.get("password");
        String confirm = form.get("confirm");
        if (password == null || !password.equals(confirm)) {
            return "redirect:/setup?error=confirm";
        }
        system.bootstrap(form.get("username"), password,
                Boundary.idOrNull(form.get("employeeId"),
                        "employeeId"),
                form.get("shopName"));
        if (Boolean.FALSE.equals(model.getAttribute("importedShop"))) {
            request.login(form.get("username").trim(), password);
            request.getSession().setAttribute(ImportController.PENDING, Boolean.TRUE);
            return "redirect:/setup/import";
        }
        return "redirect:/login?setup=done";
    }
}