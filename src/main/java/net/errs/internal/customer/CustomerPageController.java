package net.errs.internal.customer;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineHolder;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Customer Maintenance pages (legacy Customer Maintenance module):
 * search grid, add/edit forms, contacts, addresses, balance and history
 * views. Balance is read from the engine (ArService.customerBalance).
 */
@Controller
public class CustomerPageController implements NavMenuContributor {

    private final CustomerService customers;
    private final net.errs.internal.vehicle.VehicleService vehicles;
    private final EngineHolder engines;
    private final DataSource ds;

    private final net.errs.internal.system.RecordNavService recordNav;

    public CustomerPageController(CustomerService customers,
                                  net.errs.internal.vehicle.VehicleService
                                          vehicles,
                                  EngineHolder engines, DataSource ds,
                                  net.errs.internal.system.RecordNavService recordNav) {
        this.recordNav = recordNav;
        this.customers = customers;
        this.vehicles = vehicles;
        this.engines = engines;
        this.ds = ds;
    }

    @Override
    public NavMenu menu() {
        return new NavMenu("Customers", List.of(
                new NavItem("Customer Maintenance", "/customers"),
                new NavItem("Vehicle Search", "/vehicles")));
    }

    @GetMapping("/customers")
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "1") int page,
                       @RequestParam(defaultValue = "50") int size,
                       @RequestParam Map<String,String> form, Model model) {
        // Accept old bookmarked sort names, but render only the shared grid contract.
        var filters = new LinkedHashMap<>(form);
        String legacy = filters.get("sort");
        if ("id:asc".equals(legacy) || "id:desc".equals(legacy)) filters.put("sort","last:asc");
        if ("id:asc".equals(filters.get("order")) || "id:desc".equals(filters.get("order"))) filters.remove("order");
        if (legacy != null && !legacy.contains(":")) {
            filters.put("sort", switch (legacy) {
                case "company" -> "company:asc";
                case "id" -> "last:asc";
                case "since" -> "since:desc";
                default -> "last:asc";
            });
            if (form.containsKey("page") && !form.containsKey("order")
                    && page >= 0 && page < Integer.MAX_VALUE) page++;
        }
        var columns = CustomerService.listColumns();
        var result = customers.gridPage(q,page,size,filters);
        model.addAttribute("rows",result.items());
        model.addAttribute("pagination",result);
        model.addAttribute("columns",columns);
        model.addAttribute("sort",net.errs.common.web.ListGrid.sort(filters,columns,"last"));
        model.addAttribute("form",filters);
        model.addAttribute("q",q == null ? "" : q);
        model.addAttribute("title","Customer Maintenance");
        return "internal/pages/customer/list";
    }

    @GetMapping("/customers/{id}")
    public String detail(@PathVariable long id, Model model) {
        // frmPrevRec parity: Previous/Next record navigation.
        var recNav = recordNav.nav("customers", id);
        model.addAttribute("recPrev", recNav.prevId());
        model.addAttribute("recNext", recNav.nextId());
        model.addAttribute("recBase", "/customers");
        var customer = customers.get(id);
        model.addAttribute("customer", customer);
        model.addAttribute("contacts", customers.contacts(id));
        model.addAttribute("alts", customers.alts(id));
        model.addAttribute("addresses", customers.addresses(id));
        model.addAttribute("vehicles",
                vehicles.byCustomer(id, 0, 100));
        model.addAttribute("balance", readBalance(id));
        model.addAttribute("workOrders", workOrders(id));
        model.addAttribute("payments", payments(id));
        // legacy dropdown values (tblCustomerTypes / tblSourceofCustomer);
        // ERRS has no catalog manager — documented delta, kb/13.
        model.addAttribute("customerTypes", List.of(
                "Charge Account", "Commercial", "Retail", "Wholesale"));
        model.addAttribute("customerSources", List.of(
                "Newspaper Flyer", "Catalog", "Magazine", "Referral",
                "Walk-In"));
        model.addAttribute("title", "Customer");
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/customer/detail";
    }

    /** Engine-owned AR balance (never recomputed here). */
    private BigDecimal readBalance(long customerId) {
        return engines.engine().readTx(
                c -> engines.engine().ar().customerBalance(c, customerId));
    }

    private List<Map<String, Object>> workOrders(long customerId) {
        try (var c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT work_order_id, work_order_number, status,"
                    + " COALESCE(CONCAT('', received_at), '') FROM work_orders"
                    + " WHERE customer_id = ? AND shop_id = ? AND deleted_at IS NULL"
                    + " ORDER BY work_order_id DESC LIMIT 100",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("status", rs.getString(3));
                        m.put("received", rs.getString(4));
                        return m;
                    }, customerId, engines.engine().config().shopId());
        } catch (java.sql.SQLException e) {
            throw new ErrsException.Invariant("WO list failed", e);
        }
    }

    private List<Map<String, Object>> payments(long customerId) {
        try (var c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT customer_payment_id, payment_method, amount,"
                    + " COALESCE(CONCAT('', received_at), ''), COALESCE(reference, '')"
                    + " FROM customer_payments WHERE customer_id = ? AND shop_id = ?"
                    + " ORDER BY customer_payment_id DESC LIMIT 100",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("method", rs.getString(2));
                        m.put("amount", rs.getBigDecimal(3));
                        m.put("received", rs.getString(4));
                        m.put("ref", rs.getString(5));
                        return m;
                    }, customerId, engines.engine().config().shopId());
        } catch (java.sql.SQLException e) {
            throw new ErrsException.Invariant("payment list failed", e);
        }
    }

    @PostMapping("/customers/{id}/delete")
    public String deleteCustomer(@PathVariable long id) {
        customers.softDelete(id);
        return "redirect:/customers";
    }

    @PostMapping("/customers")
    public String create(@RequestParam Map<String, String> form) {
        long id = customers.create(form);
        return "redirect:/customers/" + id;
    }

    @PostMapping("/customers/{id}")
    public String update(@PathVariable long id,
                         @RequestParam Map<String, String> form) {
        customers.update(id, form);
        return "redirect:/customers/" + id;
    }

    @PostMapping("/customers/{id}/contacts")
    public String addContact(@PathVariable long id,
                             @RequestParam Map<String, String> form) {
        customers.addContact(id, form);
        return "redirect:/customers/" + id;
    }

    @PostMapping("/customers/{id}/contacts/{contactId}/delete")
    public String deleteContact(@PathVariable long id,
                                @PathVariable long contactId) {
        customers.deleteContact(id, contactId);
        return "redirect:/customers/" + id;
    }

    @PostMapping("/customers/{id}/addresses")
    public String addAddress(@PathVariable long id,
                             @RequestParam Map<String, String> form) {
        customers.addAddress(id, form);
        return "redirect:/customers/" + id;
    }

    @PostMapping("/customers/{id}/addresses/{addressId}/delete")
    public String deleteAddress(@PathVariable long id,
                                @PathVariable long addressId) {
        customers.deleteAddress(id, addressId);
        return "redirect:/customers/" + id;
    }
}