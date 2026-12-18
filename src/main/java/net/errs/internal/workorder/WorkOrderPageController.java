package net.errs.internal.workorder;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.engine.EngineHolder;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.internal.customer.CustomerService;
import net.errs.internal.util.Boundary;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Work Orders / Estimates pages (legacy Work Orders/Estimates menu). */
@Controller
public class WorkOrderPageController implements NavMenuContributor {

    private final WorkOrderViewService view;
    private final CustomerService customers;
    private final EngineHolder engines;
    private final net.errs.common.web.ShopContext shop;
    private final net.errs.internal.canned.CannedJobsService canned;
    private final net.errs.internal.employees.EmployeesService employees;
    private final net.errs.internal.reminders.ReminderService reminders;

    private final net.errs.internal.system.RecordNavService recordNav;
    private final net.errs.internal.parts.PartService parts;

    public WorkOrderPageController(WorkOrderViewService view,
                                   CustomerService customers,
                                   EngineHolder engines,
                                   net.errs.common.web.ShopContext shop,
                                   net.errs.internal.canned.CannedJobsService canned,
                                   net.errs.internal.employees.EmployeesService employees,
                                   net.errs.internal.reminders.ReminderService reminders,
                                   net.errs.internal.system.RecordNavService recordNav,
                                   net.errs.internal.parts.PartService parts) {
        this.recordNav = recordNav;
        this.parts = parts;
        this.view = view;
        this.customers = customers;
        this.engines = engines;
        this.shop = shop;
        this.canned = canned;
        this.employees = employees;
        this.reminders = reminders;
    }

    @Override
    public NavMenu menu() {
        // legacy Work Orders/Estimates menu (kb/07 live dropdown:
        // View Open Work Orders / Delete / View Closed / Add / Profit;
        // kb/15 captions add estimate/appointment/OC items)
        return new NavMenu("Work Orders/Estimates", List.of(
                new NavItem("View Open Work Orders", "/workorders"),
                new NavItem("Add", "/workorders/new"),
                new NavItem("View Closed", "/workorders/closed"),
                new NavItem("Closed WO's W/ Balance",
                        "/workorders/closed?paid=unpaid"),
                new NavItem("Delete Open Work Orders", "/workorders"),
                new NavItem("Profit", "/reports/Marketing"),
                new NavItem("Add Quick Estimate", "/estimates/new"),
                new NavItem("Open Quick Estimates", "/estimates"),
                new NavItem("View Appointments", "/appointments"),
                new NavItem("Add Appointment", "/appointments"),
                new NavItem("Over the Counter Sales",
                        "/workorders/tickets?tab=counter")));
    }

    /** Legacy Work Orders/Estimates menu opens the module splash
     *  (vm/shots/wosubmenu.png); the open-WO window lives at
     *  /workorders and the tabbed All Open Tickets window at
     *  /workorders/tickets. */
    @GetMapping("/workorders/splash")
    public String splash(Model model,
                         jakarta.servlet.http.HttpSession session) {
        model.addAttribute("shopName", shop.shopName());
        model.addAttribute("userId",
                session.getAttribute("errs.user") == null
                        ? "dev" : String.valueOf(
                                session.getAttribute("errs.user")));
        model.addAttribute("shopPhone", shop.phone());
        model.addAttribute("title", "Work Orders / Estimates");
        return "internal/pages/workorder/splash";
    }

    /** Legacy opened TWO separate windows (vm/shots owo*.png vs
     *  opentickets.png; kb/07): "Open Workorders" — the open-WO list,
     *  no tabs — and "All Open Tickets" — the tabbed three-category
     *  window. /workorders is the open-WO window; the tabbed window
     *  lives at /workorders/tickets. Old tab links redirect there. */
    @GetMapping("/workorders")
    public String open(@RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "workorders") String tab,
                       @RequestParam(defaultValue = "1") int page,
                       @RequestParam(defaultValue = "50") int size,
                       @RequestParam Map<String,String> form, Model model) {
        if (!List.of("workorders", "counter", "estimates").contains(tab)) {
            throw new ErrsException.Validation("Unknown ticket tab");
        }
        if (!"workorders".equals(tab)) {
            return "redirect:/workorders/tickets?tab=" + tab;
        }
        model.addAttribute("showTabs", false);
        OpenTickets.model(model, tab, q, form,
                view.tickets(q, tab, page, size, form));
        model.addAttribute("title", "Open Work Orders");
        return "internal/pages/workorder/open-tickets";
    }

    /** "All Open Tickets" window (opentickets.png): the three tabs
     *  Open Work Orders / Open Estimates / Unpaid Counter Sales. */
    @GetMapping("/workorders/tickets")
    public String tickets(@RequestParam(required = false) String q,
                          @RequestParam(defaultValue = "workorders") String tab,
                          @RequestParam(defaultValue = "1") int page,
                          @RequestParam(defaultValue = "50") int size,
                          @RequestParam Map<String,String> form, Model model) {
        if ("estimates".equals(tab)) return "redirect:/estimates";
        if (!List.of("workorders", "counter").contains(tab)) {
            throw new ErrsException.Validation("Unknown ticket tab");
        }
        OpenTickets.model(model, tab, q, form,
                view.tickets(q, tab, page, size, form));
        return "internal/pages/workorder/open-tickets";
    }

    @GetMapping("/workorders/closed")
    public String closed(@RequestParam Map<String, String> form,
                         Model model) {
        model.addAttribute("mode", "closed");
        var columns = view.closedColumns();
        // The closed list opens newest-first (legacy id DESC order);
        // an explicit sort wins.
        var f = new LinkedHashMap<>(form);
        f.putIfAbsent("order", "number:desc");
        var result = view.closedGridPage(pageNumber(f.get("page"), 1),
                pageNumber(f.get("size"), 50), f);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(f, columns, "number"));
        model.addAttribute("form", f);
        model.addAttribute("title", "Closed Workorders");
        return "internal/pages/workorder/list";
    }

    private static int pageNumber(String value, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation("Invalid page or page size");
        }
    }

    @GetMapping("/workorders/new")
    public String wizard(@RequestParam Map<String, String> params,
                         Model model) {
        String customerId = params.get("customerId");
        boolean counter = "counter".equals(params.get("ticket"));
        model.addAttribute("counter", counter);
        model.addAttribute("nextNumber", counter ? view.nextCounterNumber() : view.nextWoNumber());
        model.addAttribute("customers", view.customerSearch(params, 50));
        for (String k : new String[]{"q", "lastName", "company", "phone",
                "license", "vin", "make", "model"}) {
            model.addAttribute(k, params.get(k) == null ? "" : params.get(k));
        }
        model.addAttribute("makes", view.assetMakes());
        model.addAttribute("models", view.assetModels());
        if (customerId != null && !customerId.isBlank()) {
            var customer = customers.get(
                    Boundary.id(customerId, "customerId"));
            model.addAttribute("customerId", customer.id());
            model.addAttribute("customerName", customer.company().isBlank()
                    ? (customer.first() + " " + customer.last()).trim() : customer.company());
            model.addAttribute("vehicles", view.vehiclesOf(customer.id()));
        }
        model.addAttribute("title", counter ? "New Counter Sale" : "New Work Order");
        return "internal/pages/workorder/new";
    }

    @PostMapping("/workorders")
    public String create(@RequestParam Map<String, String> form,
                         Model model) {
        Long assetId = Boundary.idOrNull(form.get("assetId"),
                "assetId");
        Long odometerIn = Boundary.idOrNull(form.get("odometerIn"),
                "odometerIn");
        // legacy Check Mileage prompt (vm/shots/mileprompt.png): an
        // entered odometer below the asset's previous reading asks
        // for confirmation before the WO is created. Legacy carries
        // ONE VehicleMilage column per WO written at creation; ERRS
        // splits it into odometer_in (creation) and odometer_out
        // (completion), so the previous reading must consider BOTH
        // (an open past WO has a reading only in odometer_in — dev
        // data: 14 shop-363 WOs). Zero readings count ("including
        // 0"); soft-deleted (void) WOs do not — legacy hard-deletes
        // those. Shop+asset scoping per MileagePromptShopScopingTest.
        if (assetId != null && odometerIn != null
                && !"true".equals(form.get("confirmMileage"))) {
            Long prev = engines.engine().readTx(conn -> EngineDb.querySingle(
                    conn, previousMileageSql(),
                    rs -> rs.getObject(1) == null
                            ? null : rs.getLong(1),
                    assetId, engines.engine().config().shopId(),
                    assetId, engines.engine().config().shopId()));
            if (prev != null && odometerIn < prev) {
                model.addAttribute("form", form);
                model.addAttribute("prev", prev);
                model.addAttribute("odo", odometerIn);
                model.addAttribute("title", "Check Mileage");
                return "internal/pages/workorder/mileconfirm";
            }
        }
        boolean counter = "counter".equals(form.get("ticket"));
        String number = form.get("woNumber");
        if (number == null || number.isBlank()) {
            number = counter ? view.nextCounterNumber() : view.nextWoNumber();
        }
        if (counter && !number.toUpperCase(java.util.Locale.ROOT).contains("OC"))
            throw new ErrsException.Validation("Counter sale number must contain OC");
        long customerId = Boundary.id(form.get("customerId"), "customerId");
        // Round 7 item 3: the new-WO form carries no tax-exempt select
        // anymore. An ABSENT field inherits the customer's exempt
        // status — the wizard's old defaultTaxExempt pre-selection,
        // now server-side (imported history confirms the inheritance:
        // 8814 of the 10208 shop-363 WOs for exempt customers are
        // exempt, vs 25 of 4481 for non-exempt ones). A submitted
        // value still wins: the WO detail's Edit dialog and API
        // callers keep Boolean.parseBoolean semantics.
        String exemptIn = form.get("taxExempt");
        boolean taxExempt = false;
        if (exemptIn != null) {
            taxExempt = Boolean.parseBoolean(exemptIn);
        } else {
            try {
                taxExempt = customers.get(customerId).taxExempt();
            } catch (ErrsException.NotFound missing) {
                // FIXES-WONEW handoff: a nonexistent customerId must
                // keep the engine's canonical 400 Validation contract —
                // the inheritance lookup defers to requireRef instead
                // of pre-empting it with a 404 NotFound.
                taxExempt = false;
            }
        }
        long id = engines.engine().workOrders().createWo(
                number,
                customerId,
                assetId,
                Boundary.idOrNull(form.get("employeeId"),
                        "employeeId"),
                Boundary.moneyOrNull(form.get("taxRate"),
                        "taxRate"),
                taxExempt,
                form.get("complaint"), null, odometerIn);
        return "redirect:/workorders/" + id;
    }

    /** Previous-reading SQL for the legacy Check Mileage prompt
     *  (vm/shots/mileprompt.png, errs-night-vm-wo-created-direct.png):
     *  the highest non-void reading of the asset in the serving shop
     *  across BOTH odometer columns — legacy tblWorkorders carries one
     *  VehicleMilage column written at creation, ERRS splits it into
     *  odometer_in (creation) and odometer_out (completion), so an
     *  open past WO has a reading only in odometer_in and must still
     *  raise the prompt (79258c8). Typed binds only (asset, shop) x2;
     *  H2GridSqlCompatTest executes this fragment on portable
     *  H2 MODE=MySQL. */
    public static String previousMileageSql() {
        return "SELECT MAX(readings) FROM ("
                + " SELECT odometer_in AS readings FROM work_orders"
                + " WHERE asset_id = ? AND shop_id = ?"
                + " AND odometer_in IS NOT NULL AND deleted_at IS NULL"
                + " UNION ALL"
                + " SELECT odometer_out FROM work_orders"
                + " WHERE asset_id = ? AND shop_id = ?"
                + " AND odometer_out IS NOT NULL AND deleted_at IS NULL"
                + ") mileage";
    }

    /** Legacy OC customer dropdown value lists (tblCustomerTypes 4
     *  rows / tblSourceofCustomer 5 rows in the shop MDB). The
     *  customer-maintenance detail page hardcodes the same lists in
     *  CustomerPageController (read-only reference — that package is
     *  outside this lane's ownership); the OC dialog mirrors them
     *  here with the legacy row values. */
    private static final List<String> OC_CUSTOMER_TYPES = List.of(
            "Charge Account", "Commercial", "Retail", "Wholesale");
    private static final List<String> OC_CUSTOMER_SOURCES = List.of(
            "Newspaper Flyer", "Catalog", "Magazine", "Referral",
            "Walk-In");

    /** Legacy frmOCCustomerAdd (corpus 2645-2651 + 115771: ccboTypeID
     *  and ccboSourceID dropdowns; OCCustomerID/OCWorkOrderID
     *  context; "You must first select a Customer before
     *  continuing!"): the OC customer add dialog opened from the
     *  counter-sales context. Field-level dump is not in the corpus —
     *  the two dropdowns are the only evidenced OC-specific controls,
     *  so the dialog reuses the generic customer field set (the same
     *  fields the WO wizard's "Add Customer" opens) plus the legacy
     *  type/source selects. */
    @GetMapping("/workorders/oc/customers/new")
    public String ocCustomerAdd(Model model) {
        model.addAttribute("customerTypes", OC_CUSTOMER_TYPES);
        model.addAttribute("customerSources", OC_CUSTOMER_SOURCES);
        model.addAttribute("title", "Add OC Customer");
        return "internal/pages/workorder/oc-customer";
    }

    @PostMapping("/workorders/oc/customers")
    public String ocCustomerCreate(@RequestParam Map<String, String> form) {
        long id = customers.create(form);
        // legacy returns to the OC context (OCCustomerID selection);
        // the counter-sales list is the OC context home here.
        return "redirect:/workorders/tickets?tab=counter";
    }

    /** Legacy frmOCCustomerEdit (corpus 2645-2648: same ccboTypeID /
     *  ccboSourceID dropdowns): edit the OC customer. */
    @GetMapping("/workorders/oc/customers/{id}")
    public String ocCustomerEdit(@PathVariable long id, Model model) {
        model.addAttribute("customer", customers.get(id));
        model.addAttribute("customerTypes", OC_CUSTOMER_TYPES);
        model.addAttribute("customerSources", OC_CUSTOMER_SOURCES);
        model.addAttribute("title", "Edit OC Customer");
        return "internal/pages/workorder/oc-customer";
    }

    @PostMapping("/workorders/oc/customers/{id}")
    public String ocCustomerUpdate(@PathVariable long id,
                                   @RequestParam Map<String, String> form) {
        customers.update(id, form);
        return "redirect:/workorders/tickets?tab=counter";
    }

    /** Legacy frmWOLaborReminders (corpus 33425-33460: Labor Type
     *  combo, txtDueFrom/txtDueTo "Due Between"): the labor-scoped
     *  reminder window opened from the WO detail. The labor-line list
     *  filters by labor code (legacy cboLaborID); the customer
     *  reminder list is the legacy "Customer Reminders List" scoped by
     *  the WO's CustomerID/VehicleID (corpus 12411) with the Due
     *  Between predicate (corpus 81837). */
    @GetMapping("/workorders/{id}/labor-reminders")
    public String laborReminders(@PathVariable long id,
                                 @RequestParam(required = false) Long laborCode,
                                 @RequestParam(required = false) String dueFrom,
                                 @RequestParam(required = false) String dueTo,
                                 Model model) {
        Map<String, Object> detail = view.detail(id);
        java.time.LocalDate from = parseDueDate("dueFrom", dueFrom);
        java.time.LocalDate to = parseDueDate("dueTo", dueTo);
        if (from != null && to != null && from.isAfter(to)) {
            throw new ErrsException.Validation(
                    "Due Between: the from date is after the to date");
        }
        Long assetId = detail.get("assetId") == null ? null
                : ((Number) detail.get("assetId")).longValue();
        model.addAttribute("detail", detail);
        model.addAttribute("laborLines",
                view.woLaborReminders(id, laborCode));
        model.addAttribute("laborCodes", view.laborCodeOptions());
        model.addAttribute("laborCode", laborCode);
        model.addAttribute("dueFrom", dueFrom == null ? "" : dueFrom.trim());
        model.addAttribute("dueTo", dueTo == null ? "" : dueTo.trim());
        model.addAttribute("reminders",
                reminders.byCustomerAndAsset(
                        (Long) detail.get("customerId"), assetId, from, to));
        model.addAttribute("vehicleScoped", assetId != null);
        model.addAttribute("title", "Labor Reminders");
        return "internal/pages/workorder/labor-reminders";
    }

    private static java.time.LocalDate parseDueDate(String name,
            String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return java.time.LocalDate.parse(value.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new ErrsException.Validation(
                    name + " must be a YYYY-MM-DD date");
        }
    }

    private static boolean linesEditable(Object status) {
        return "open".equals(status) || "in_progress".equals(status) || "waiting".equals(status);
    }

    /** Editable-status gate BEFORE any side-effect-free-but-misleading
     *  step (pricing lookups, time entries): a closed WO must answer
     *  with the lock State (409), never a pricing Validation (400) or a
     *  silent write. The engine re-checks inside the transaction. */
    private void requireEditableWo(long id) {
        String status = view.lineWindowStatus(id);
        if (!linesEditable(status)) {
            throw new ErrsException.State(
                    "WO not editable in status " + status);
        }
    }

    @GetMapping("/workorders/{id}")
    public String detail(@PathVariable long id, Model model) {
        view.detail(id).forEach((k, v) -> model.addAttribute(k, v));
        // frmPrevRec parity: Previous/Next record navigation.
        var recNav = recordNav.nav("workorders", id);
        model.addAttribute("recPrev", recNav.prevId());
        model.addAttribute("recNext", recNav.nextId());
        model.addAttribute("recBase", "/workorders");

        model.addAttribute("linesEditable", linesEditable(model.asMap().get("status")));
        // legacy frmWorkOrderSub Status combo options (the status card
        // renders a dropdown of the available statuses).
        model.addAttribute("statusOptions",
                net.errs.engine.workorder.WorkOrderService.statusOptions());
        // legacy frmWOLaborPrintOrder / frmWOPartsPrintOrder panes:
        // per-WO print order lines, ordered by line_number.
        view.printOrders(id).forEach((k, v) -> model.addAttribute(k, v));
        model.addAttribute("invoice", view.invoiceSummary(id));
        model.addAttribute("woPayments", view.woPayments(id));
        // legacy frmRecSub via frmWODetail: the vehicle's previous
        // work-order recommendation notes (corpus 26521)
        model.addAttribute("previousRecs", view.previousRecommendations(id));
        Map<String, Object> odo = view.odometers(id);
        if (odo != null) {
            odo.forEach((k, v) -> model.addAttribute(k, v));
            Object te = odo.get("tax_exempt");
            model.addAttribute("tax_exempt",
                    te instanceof Boolean ? te
                            : te != null
                            && ((Number) te).intValue() != 0);
        }
        var preferences = view.companyPreferences();
        model.addAttribute("companyPrefs", preferences);
        model.addAttribute("terms", view.terms());
        model.addAttribute("employees", view.employees());
        // partCatalog feeds the datalist picker; "parts" stays the WO's
        // own parts lines (detail()) — the template iterates both.
        model.addAttribute("partCatalog", view.partSearch("", 20));
        model.addAttribute("title", "Work Order " + id);
        return "internal/pages/workorder/detail";
    }

    // legacy frmEmpClockInOutWO: punch an employee in/out against
    // this work order from the WO detail
    @PostMapping("/workorders/{id}/punch")
    public String punch(@PathVariable long id,
                        @RequestParam Map<String, String> form) {
        requireEditableWo(id);
        employees.punch(
                Boundary.id(form.get("employeeId"), "employeeId"),
                form.getOrDefault("kind", "in"), id);
        return "redirect:/workorders/" + id;
    }

    // legacy frmCannedSearchWO: apply a canned job to this WO
    @PostMapping("/workorders/{id}/canned")
    public String applyCanned(@PathVariable long id,
                              @RequestParam long cannedJobId) {
        canned.copyToWorkOrder(cannedJobId, id);
        return "redirect:/workorders/" + id;
    }

    // legacy frmWODetail txtCannedQC (corpus:32615/83226): the
    // Canned Job Quick Code field carries the canned job's code;
    // applying it copies the job's lines onto this WO through the
    // same surface the Select Canned Job window uses.
    @PostMapping("/workorders/{id}/canned-quick-code")
    public String applyCannedQuickCode(@PathVariable long id,
                                       @RequestParam(required = false)
                                       String code) {
        canned.applyByCode(id, code);
        return "redirect:/workorders/" + id;
    }

    @GetMapping("/workorders/{id}/parts")
    public String partsWindow(@PathVariable long id, Model model) {
        model.addAttribute("linesEditable", linesEditable(view.lineWindowStatus(id)));
        model.addAttribute("rows", view.partsWindow(id));
        model.addAttribute("woId", id);
        model.addAttribute("title", "Work Order Parts");
        return "internal/pages/workorder/parts-window";
    }

    @GetMapping("/workorders/{id}/labor")
    public String laborWindow(@PathVariable long id, Model model) {
        model.addAttribute("linesEditable", linesEditable(view.lineWindowStatus(id)));
        model.addAttribute("rows", view.laborWindow(id));
        model.addAttribute("woId", id);
        model.addAttribute("title", "Work Order Labor");
        return "internal/pages/workorder/labor-window";
    }

    @PostMapping("/workorders/{id}/labor")
    public String addLabor(@PathVariable long id,
                           @RequestParam Map<String, String> form) {
        requireEditableWo(id);
        var engine = engines.engine();
        engine.db().inTx(conn -> {
            Long code = blankId(form.get("laborCodeId"));
            BigDecimal rate = optionalMoney(form.get("rate"));
            net.errs.engine.pricing.PricingService.Quote quote = null;
            if (rate == null) {
                var pricing = engine.pricing();
                quote = pricing.labor(pricing.customerOf("wo", id), code);
                rate = quote.price();
            }
            long lineId = engine.workOrders().addLabor(id, form.get("description"),
                    net.errs.engine.Money.parse(form.get("hours")), rate,
                    Boolean.parseBoolean(form.get("taxable")), code,
                    blankId(form.get("employeeId")), Boolean.parseBoolean(form.get("warranty")));
            if (quote != null) engine.pricing().snapshot("wo_labor", lineId, quote);
            return null;
        });
        return "redirect:/workorders/" + id;
    }

    @PostMapping("/workorders/{id}/parts")
    public String addPart(@PathVariable long id,
                          @RequestParam Map<String, String> form) {
        requireEditableWo(id);
        // The UI picker submits a part NUMBER; resolve it to the id
        // (uq_parts_number makes part_number globally unique) so stock
        // parts decrement correctly. Blank partId + unresolvable number
        // stays a non-stock description line.
        Long partId = blankId(form.get("partId"));
        if (partId == null) {
            String num = form.get("partNumber");
            if (num != null && !num.isBlank()) {
                partId = view.resolvePartId(num.trim());
            }
        }
        // fx-wo-inline-part-create (legacy frmAddPartinLIst, kb/04 +
        // corpus ~77574): quickCreate=true with an UNRESOLVED number
        // writes a minimal catalog part (number, description, retail
        // price — the mission's field set; legacy also demanded group
        // + vendor, a HANDOFF product decision) and adds the WO line
        // in the SAME transaction. A resolved number never duplicates:
        // it takes the select-existing path with the existing part.
        final boolean quickCreate = "true".equals(form.get("quickCreate"));
        final Long resolved = partId;
        var engine = engines.engine();
        engine.db().inTx(conn -> {
            Long selectedPart = resolved;
            if (quickCreate && selectedPart == null) {
                String num = form.get("partNumber");
                if (num == null || num.isBlank()) {
                    // legacy: "You must enter a part number to continue."
                    throw new ErrsException.Validation(
                            "part number required");
                }
                selectedPart = parts.quickCreate(num.trim(),
                        form.get("description"),
                        optionalMoney(form.get("unitPrice")));
            }
            final Long linePart = selectedPart;
            Long vendor = net.errs.common.web.RecordNames.resolveOrInternal(conn, "vendor",
                    form.get("vendorName"), blankId(form.get("vendorId")));
            BigDecimal price = optionalMoney(form.get("unitPrice"));
            BigDecimal cost = optionalMoney(form.get("unitCost"));
            net.errs.engine.pricing.PricingService.Quote quote = null;
            if (price == null) {
                var pricing = engine.pricing();
                quote = pricing.part(pricing.customerOf("wo", id), linePart, vendor, cost);
                price = quote.price();
                cost = quote.cost();
                vendor = quote.vendorId();
            }
            long lineId = engine.workOrders().addPart(id, linePart, vendor,
                    form.get("description"), net.errs.engine.Money.parse(form.get("quantity")),
                    price, cost, null, null, null, Boolean.parseBoolean(form.get("taxable")),
                    Boolean.parseBoolean(form.get("warranty")));
            if (quote != null) engine.pricing().snapshot("wo_part", lineId, quote);
            return null;
        });
        return "redirect:/workorders/" + id;
    }

    @PostMapping("/workorders/{id}/sublets")
    public String addSublet(@PathVariable long id,
                            @RequestParam Map<String, String> form) {
        engines.engine().workOrders().addSublet(id,
                Boundary.idOrNull(form.get("vendorId"), "vendorId"),
                form.get("description"),
                Boundary.money(form.get("salePrice"), "salePrice"),
                Boundary.money(form.get("cost"), "cost"),
                Boolean.parseBoolean(form.get("taxable")));
        return "redirect:/workorders/" + id;
    }

    @PostMapping("/workorders/{id}/charges")
    public String addCharge(@PathVariable long id,
                            @RequestParam Map<String, String> form) {
        engines.engine().workOrders().addCharge(id, form.get("kind"),
                form.get("description"),
                Boundary.money(form.get("amount"), "amount"),
                Boolean.parseBoolean(form.get("taxable")));
        return "redirect:/workorders/" + id;
    }

    @PostMapping("/workorders/{id}/assign")
    public String assign(@PathVariable long id,
                         @RequestParam Map<String, String> form) {
        // legacy frmSelectEmployee: assign/unassign the WO technician
        engines.engine().workOrders().assignTechnician(id,
                blankId(form.get("employeeId")));
        return "redirect:/workorders/" + id;
    }

    // legacy frmWODetail Recommendation field (tblWorkorders
    // .Recomandation; report templates render the "Recommendations:"
    // cell — the standard-recommendations library is 0 legacy rows)
    @PostMapping("/workorders/{id}/recommendations")
    public String recommendations(@PathVariable long id,
                                  @RequestParam Map<String, String> form) {
        engines.engine().workOrders().updateRecommendations(id,
                form.get("recommendations"));
        return "redirect:/workorders/" + id;
    }

    // legacy frmWorkordersEdit (Edit Current Workorder, tax1.png):
    // the WO detail's Edit Work Order command (acEditWorkOrder,
    // corpus 56979-56980) opened the dialog as a separate window —
    // GET renders it as its own page carrying the schema-backed
    // field subset the detail panel used to host; POST below is the
    // dialog's Update (unchanged).
    @GetMapping("/workorders/{id}/edit")
    public String editPage(@PathVariable long id, Model model) {
        view.detail(id).forEach((k, v) -> model.addAttribute(k, v));
        Map<String, Object> odo = view.odometers(id);
        if (odo != null) {
            odo.forEach((k, v) -> model.addAttribute(k, v));
            Object te = odo.get("tax_exempt");
            model.addAttribute("tax_exempt",
                    te instanceof Boolean ? te
                            : te != null
                            && ((Number) te).intValue() != 0);
        }
        // frmPrevRec parity: Previous/Next record navigation.
        var recNav = recordNav.nav("workorders", id);
        model.addAttribute("recPrev", recNav.prevId());
        model.addAttribute("recNext", recNav.nextId());
        model.addAttribute("recBase", "/workorders");
        model.addAttribute("linesEditable",
                linesEditable(model.asMap().get("status")));
        model.addAttribute("title",
                "Edit Work Order " + model.asMap().get("number"));
        return "internal/pages/workorder/edit";
    }

    @PostMapping("/workorders/{id}/edit")
    public String edit(@PathVariable long id,
                       @RequestParam Map<String, String> form) {
        engines.engine().workOrders().updateWoEdit(id, form);
        return "redirect:/workorders/" + id;
    }

    // legacy frmPayments WO dialog (vm/shots/pay1.png): Payments
    // window scoped to the WO's invoices
    @GetMapping("/workorders/{id}/payment")
    public String paymentPage(@PathVariable long id, Model model) {
        model.addAttribute("woId", id);
        model.addAttribute("invoice", view.invoiceSummary(id));
        model.addAttribute("woNumber", view.detail(id).get("number"));
        model.addAttribute("title", "Payments");
        return "internal/pages/workorder/payment";
    }

    @PostMapping("/workorders/{id}/payment")
    public String postPayment(@PathVariable long id,
                              @RequestParam Map<String, String> form) {
        Map<String, Object> inv = view.invoiceSummary(id);
        if (inv == null) {
            throw new ErrsException.Validation(
                    "WO has no invoice to pay");
        }
        String ref = form.get("checkNumber");
        if (ref == null || ref.isBlank()) {
            throw new ErrsException.Validation(
                    "check/reference number required");
        }
        java.time.LocalDateTime receivedAt =
                Boundary.dateTime(form.get("paymentDate"),
                        "paymentDate");
        if (receivedAt == null) {
            receivedAt = java.time.LocalDateTime.now();
        }
        long customerId = ((Number) view.detail(id)
                .get("customerId")).longValue();
        String payment1 = Boundary.text(form.get("payment1"));
        if (payment1 == null) {
            throw new ErrsException.Validation(
                    "payment amount required");
        }
        // legacy frmPayments input may carry "$1,234.56" decorations
        BigDecimal amount = Boundary.money(
                payment1.replaceAll("[\\$,]", ""), "payment1");
        // ArService.allocateOne raises Invariant (500) when an
        // allocation exceeds the invoice balance — over-payment is a
        // caller error, so reject it here with the balance context
        // instead of letting the invariant escape.
        java.math.BigDecimal balance =
                (java.math.BigDecimal) inv.get("balance");
        // ArService rounds the allocation to cents before the ceiling
        // check; compare the same rounded value so the pre-check never
        // rejects (or accepts) a sub-cent edge differently.
        java.math.BigDecimal rounded = amount.setScale(2,
                java.math.RoundingMode.HALF_UP);
        if (balance != null && rounded.compareTo(balance) > 0) {
            throw new ErrsException.Validation(
                    "payment of " + rounded.toPlainString()
                    + " exceeds remaining balance "
                    + balance.toPlainString() + " of invoice "
                    + inv.get("number"));
        }
        engines.engine().ar().postPayment(customerId,
                amount,
                form.getOrDefault("payment1Method", "Check"),
                receivedAt, ref.trim(),
                List.of(new net.errs.engine.ar.ArService.Allocation(
                        ((Number) inv.get("id")).longValue(), amount)));
        return "redirect:/workorders/" + id;
    }

    // legacy frmWOProblem: complaint edit (tblWorkorders.Complaint)
    @PostMapping("/workorders/{id}/complaint")
    public String complaint(@PathVariable long id,
                            @RequestParam Map<String, String> form) {
        engines.engine().workOrders().updateComplaint(id,
                form.get("complaint"));
        return "redirect:/workorders/" + id;
    }

    // legacy frmWOChangeVehicle: re-point the WO vehicle
    @PostMapping("/workorders/{id}/vehicle")
    public String vehicle(@PathVariable long id,
                          @RequestParam Map<String, String> form) {
        engines.engine().workOrders().changeVehicle(id,
                blankId(form.get("assetId")));
        return "redirect:/workorders/" + id;
    }

    /** Legacy frmWorkOrderSub Status combo: the WO detail status
     *  card carries a dropdown of the available statuses; the POST
     *  sets the status directly. The complete/reclose forms remain
     *  the invoice-posting path. */
    @PostMapping("/workorders/{id}/status")
    public String status(@PathVariable long id,
                         @RequestParam Map<String, String> form) {
        engines.engine().workOrders().setStatus(id, form.get("status"));
        return "redirect:/workorders/" + id;
    }

    @PostMapping("/workorders/{id}/complete")
    public String complete(@PathVariable long id,
                           @RequestParam Map<String, String> form) {
        String terms = form.get("terms");
        boolean toAr = "13".equals(terms); // legacy T5: terms 13 -> AR
        engines.engine().workOrders().complete(id, toAr,
                form.getOrDefault("method", "CASH"), terms);
        return "redirect:/workorders/" + id;
    }

    @PostMapping("/workorders/{id}/reopen")
    public String reopen(@PathVariable long id,
                         @RequestParam String reason) {
        engines.engine().workOrders().reopen(id, reason);
        return "redirect:/workorders/" + id;
    }

    @PostMapping("/workorders/{id}/reclose")
    public String reclose(@PathVariable long id,
                          @RequestParam Map<String, String> form) {
        int seq = view.invoiceCount(id) + 1;
        String terms = form.get("terms");
        engines.engine().workOrders().reclose(id, "13".equals(terms),
                form.getOrDefault("method", "CASH"), terms, seq);
        return "redirect:/workorders/" + id;
    }

    @PostMapping("/workorders/{id}/delete")
    public String delete(@PathVariable long id,
                         @RequestParam String reason) {
        engines.engine().workOrders().deleteOpen(id, reason);
        return "redirect:/workorders";
    }

    /** Price-free mechanic worksheet for one shop-scoped work order. */
    @GetMapping("/workorders/{id}/worksheet")
    public String worksheet(@PathVariable long id,
                            @RequestParam(defaultValue = "true") boolean details,
                            Model model) {
        view.detail(id).forEach((k, v) -> model.addAttribute(k, v));
        model.addAttribute("worksheetParts", details ? view.partsWindow(id) : List.of());
        model.addAttribute("includeDetails", details);
        model.addAttribute("documentShop", view.documentShop());
        model.addAttribute("title", "Mechanic Worksheet");
        return "internal/pages/workorder/worksheet";
    }

    @GetMapping("/workorders/{id}/estimate")
    public String printEstimate(@PathVariable long id, Model model) {
        view.quote(id).forEach((k, v) -> model.addAttribute(k, v));
        model.addAttribute("documentShop", view.documentShop());
        model.addAttribute("title", "Work Order Estimate");
        return "internal/pages/workorder/estimate";
    }

    /** Legacy frmWOEstRev (corpus 32965-33096): the Estimate Revisions
     *  datasheet for one work order with the frmWOEstRevAdd form —
     *  persisted on work_order_authorizations (legacy tblWOEstRev). */
    @GetMapping("/workorders/{id}/estimate-revisions")
    public String estimateRevisions(@PathVariable long id, Model model) {
        Map<String, Object> detail = view.detail(id);
        model.addAttribute("detail", detail);
        model.addAttribute("revisions",
                engines.engine().workOrders().estRevisions(id));
        model.addAttribute("defaults", view.revisionDefaults(id));
        model.addAttribute("contactMethods",
                List.of("By Phone", "By Fax", "In Person", "By Mail"));
        model.addAttribute("title", "Estimate Revisions");
        return "internal/pages/workorder/estimate-revisions";
    }

    @PostMapping("/workorders/{id}/estimate-revisions")
    public String addEstimateRevision(@PathVariable long id,
            @RequestParam Map<String, String> form, Model model) {
        engines.engine().workOrders().authorizeEstimate(id,
                optionalMoney(form.get("revisedAmount")),
                form.get("approvedBy"), form.get("contactMethod"),
                form.get("phone"), form.get("reason"));
        return "redirect:/workorders/" + id + "/estimate-revisions";
    }

    /** Legacy frmWOPartsPrintOrder / frmWOLaborPrintOrder "Print Order"
     *  button (corpus 33425-33500): the per-WO print order as a
     *  printable page ("Work Order Print Order" caption). */
    @GetMapping("/workorders/{id}/print-order")
    public String printOrder(@PathVariable long id,
            @RequestParam(name = "kind", defaultValue = "parts") String kind,
            Model model) {
        if (!"parts".equals(kind) && !"labor".equals(kind)) {
            throw new ErrsException.Validation(
                    "print order kind must be parts or labor");
        }
        Map<String, Object> detail = view.detail(id);
        model.addAttribute("detail", detail);
        model.addAttribute("kind", kind);
        model.addAttribute("printOrders", view.printOrders(id));
        model.addAttribute("documentShop", view.documentShop());
        model.addAttribute("title", "Work Order Print Order");
        return "internal/pages/workorder/print-order";
    }

    /** Legacy frmWOProfit / frmWOProfitAll (corpus 33991-34160 +
     *  79800 "Profit For Work Order Number"): the per-WO profit
     *  window opened from the WO detail menu ("View Gross and Net
     *  Profit"). */
    @GetMapping("/workorders/{id}/profit")
    public String profit(@PathVariable long id, Model model) {
        Map<String, Object> detail = view.detail(id);
        model.addAttribute("detail", detail);
        model.addAttribute("profit", view.woProfit(id));
        model.addAttribute("documentShop", view.documentShop());
        model.addAttribute("title", "Work Order Profit");
        return "internal/pages/workorder/profit";
    }

    @GetMapping("/workorders/{id}/invoice")
    public String invoice(@PathVariable long id, Model model) {
        view.invoice(id).forEach((k, v) -> model.addAttribute(k, v));
        model.addAttribute("documentShop", view.documentShop());
        model.addAttribute("title", "Invoice");
        return "internal/pages/workorder/invoice";
    }

    private static BigDecimal optionalMoney(String s) {
        return s == null || s.isBlank() ? null : net.errs.engine.Money.parse(s);
    }

    private static Long blankId(String s) {
        return Boundary.idOrNull(s, "id");
    }
}