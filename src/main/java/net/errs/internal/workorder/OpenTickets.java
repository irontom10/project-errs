package net.errs.internal.workorder;

import java.util.List;
import net.errs.common.web.ListGrid;

/** The three All Open Tickets tabs share one row shape and grid contract.
 * Database identifiers are navigation keys, not displayed columns. */
public final class OpenTickets {
    private OpenTickets() {}
    public record Row(long id, long customerId, String number, String customer,
                      String company, String received, String model, String status,
                      String vehicle, String phone, String completed) {}
    /** Effective customer name (FIXES-WONEW handoff; same company-preferred
     *  expression as customerSearch, round-7 item 1): company name when
     *  present, else TRIM(first + ' ' + last). Aliased to `c`. */
    public static final String CUSTOMER = "COALESCE(NULLIF(c.company_name, ''),"
            + " TRIM(CONCAT(COALESCE(c.first_name, ''), ' ',"
            + " COALESCE(c.last_name, ''))))";
    public static final String COMPANY = "COALESCE(c.company_name,'')";
    public static final String PHONE = "COALESCE((SELECT cc.phone FROM customer_contacts cc WHERE cc.customer_id=c.customer_id ORDER BY cc.is_primary DESC,cc.contact_id LIMIT 1),'')";
    public static final String VEHICLE = "COALESCE(NULLIF(a.unit_number,''),a.vin,'')";
    public static List<ListGrid.Column> columns(String tab) {
        String number = "estimates".equals(tab) ? "e.estimate_number" : "w.work_order_number";
        var n = new ListGrid.Column("number","estimates".equals(tab)?"Estimate #":"WO #","text",number);
        var customer = new ListGrid.Column("customer","Customer","text",CUSTOMER);
        var company = new ListGrid.Column("company","Company","text",COMPANY);
        var model = new ListGrid.Column("model","Model","text","COALESCE(a.model,'')");
        return switch(tab) {
            case "estimates" -> List.of(n,customer,company,
                    new ListGrid.Column("received","Received","date","e.created_at"),model);
            case "counter" -> List.of(n,customer,company,
                    new ListGrid.Column("phone","Phone","text",PHONE),
                    new ListGrid.Column("completed","Date Completed","date","w.completed_at"));
            default -> List.of(n,customer,company,
                    new ListGrid.Column("received","Received","date","w.received_at"),model,
                    new ListGrid.Column("status","Status","text",
                            WoStatusLabels.sqlExpr("w.status")),
                    new ListGrid.Column("vehicle","Vehicle","text",VEHICLE));
        };
    }
    public static ListGrid.Sort sort(java.util.Map<String,String> form,String tab) {
        var f=new java.util.LinkedHashMap<>(form);
        f.putIfAbsent("sort","number:desc");
        return ListGrid.sort(f,columns(tab),"number");
    }
    public static void model(org.springframework.ui.Model model,String tab,
            String q,java.util.Map<String,String> form,ListGrid.Page<Row> page) {
        model.addAttribute("tab",tab);
        model.addAttribute("rows",page.items());
        model.addAttribute("pagination",page);
        model.addAttribute("columns",columns(tab));
        model.addAttribute("sort",sort(form,tab));
        model.addAttribute("form",form);
        model.addAttribute("q",q==null?"":q);
        model.addAttribute("title","All Open Tickets");
    }
}
