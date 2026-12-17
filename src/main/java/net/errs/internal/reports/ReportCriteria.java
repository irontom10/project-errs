package net.errs.internal.reports;

import java.util.List;

/** Presentation metadata only: criteria actually consumed by report families.
 * Request values remain validated and bound by the report implementation. */
public final class ReportCriteria {
    private ReportCriteria() {}

    public record Choice(String value, String label) {}
    public record Field(String key, String label, String type,
                        String defaultValue, List<Choice> options) {}

    private static Field text(String key, String label) {
        return new Field(key, label, "text", "", List.of());
    }
    private static Field number(String key, String label) {
        return new Field(key, label, "number", "", List.of());
    }
    private static Choice choice(String value, String label) {
        return new Choice(value, label);
    }
    private static Field select(String key, String label, String defaultValue,
                                Choice... choices) {
        return new Field(key, label, "select", defaultValue, List.of(choices));
    }

    public static List<Field> forReport(String reportId) {
        return switch (reportId) {
            case "inventory-complete-list" -> List.of(
                    select("scope", "Catalog scope", "stock",
                            choice("stock", "Stock items"), choice("all", "All parts")),
                    text("q", "Description"));
            case "inventory-worksheet" -> List.of(
                    text("location", "Location code"), text("q", "Part number"));
            case "inventory-part-history" -> List.of(
                    text("part", "Part ID / number"), text("q", "Reference / WO"));
            case "inventory-single-ro" -> List.of(
                    text("part", "Part ID or nonnumeric part number"),
                    text("wo", "Work order ID or nonnumeric order number"));
            case "inventory-onorder" -> List.of(
                    text("vendor", "Vendor ID / name"), text("part", "Part ID / number"));
            case "parts-list" -> List.of(
                    text("category", "Group name / code"),
                    select("mode", "Group membership", "with",
                            choice("with", "In group"), choice("without", "Outside group")),
                    text("q", "Part number / description"));
            case "inventory-selector" -> List.of(
                    text("q", "Part search"), text("category", "Category"),
                    select("stockOnly", "Stock scope", "0",
                            choice("0", "All parts"), choice("1", "Stock only")));
            // legacy frmPLGroups: cboPartGroup/cboLaborGroup + the
            // finished-date range (the generic From/To fields) feed
            // rptPLGroups* (PartsSub/LaborSub/All variants = scope).
            case "pl-groups" -> List.of(
                    select("scope", "Section", "all",
                            choice("all", "Parts and Labor"),
                            choice("parts", "Parts (PartsSub)"),
                            choice("labor", "Labor (LaborSub)")),
                    text("group", "Group code / name"));
            // legacy frmSelectLabel (pCols/pStart label-sheet
            // selection) over the parts barcode/tag label feed.
            case "parts-barcode" -> List.of(
                    text("fromPart", "Part # from"),
                    text("toPart", "Part # to"),
                    text("category", "Category name / code"),
                    text("q", "Part # / SKU search"),
                    number("pCols", "Labels per row"),
                    number("pStart", "First label #"));
            case "ar-aging-detail" -> List.of(
                    text("customer", "Customer ID / name"),
                    select("bucket", "Age bucket", "", choice("", "All buckets"),
                            choice("0-30", "0–30 days"), choice("31-60", "31–60 days"),
                            choice("61-90", "61–90 days"), choice("90+", "90+ days")));
            case "ar-statements" -> List.of(text("customer", "Customer ID / name"));
            case "ap-payments" -> List.of(number("vendor", "Vendor ID"));
            case "gl-general-journal", "gl-balance-sheet", "gl-income-statement" ->
                    List.of(number("account", "Account ID"));
            case "gl-trial-balance" -> List.of(
                    select("rollup", "Account grouping", "detail",
                            choice("detail", "Detail"), choice("parent", "Parent account"),
                            choice("type", "Account type")));
            // Customer Source Of / Customer Type Of criteria (kb/16):
            // both families group by source/type; the only filter is
            // q (numeric customer id, otherwise name search).
            case "cust-source", "cust-type" -> List.of(
                    text("q", "Customer ID / name"));
            // Repair Order selector paths (kb/16 rep_ro1): the
            // criteria below are exactly the filters the WO families
            // consume (WoReportSupport filterEqId/filterEq).
            case "service-writer" -> List.of(
                    number("writerId", "Writer (employee ID)"),
                    number("customerId", "Customer ID"));
            case "ro-totals" -> List.of(
                    number("customerId", "Customer ID"),
                    number("writerId", "Writer (employee ID)"),
                    select("status", "WO status", "",
                            choice("", "Any status"),
                            choice("open", "Open"),
                            choice("in_progress", "In progress"),
                            choice("waiting", "Waiting"),
                            choice("completed", "Completed"),
                            choice("invoiced", "Invoiced"),
                            choice("closed", "Closed"),
                            choice("void", "Void")));
            case "qe-labor-sub", "warranty", "wo-deleted" -> List.of(
                    number("customerId", "Customer ID"));
            case "sublet-detail" -> List.of(
                    number("customerId", "Customer ID"),
                    number("vendorId", "Vendor ID"));
            // Profit Producer selector paths (Marketing families).
            case "profit-detail" -> List.of(
                    select("scope", "Scope", "all",
                            choice("all", "Parts and labor"),
                            choice("parts", "Parts only")),
                    text("customer", "Customer ID / name"));
            case "profit-cust-list" -> List.of(
                    select("segment", "Segment", "all",
                            choice("all", "All customers"),
                            choice("com", "Commercial"),
                            choice("labor", "Labor")));
            // Vehicle selector paths.
            case "vehicle-targeting" -> List.of(
                    text("q", "Search"),
                    text("make", "Make"),
                    text("model", "Model"),
                    text("trans", "Transmission"),
                    text("axle", "Axle"),
                    text("air", "Air condition"),
                    text("manFrom", "Model year from"),
                    text("manTo", "Model year to"),
                    text("zipFrom", "ZIP from"),
                    text("zipTo", "ZIP to"));
            case "vehicle-service-due" -> List.of(
                    text("q", "Search"),
                    number("mileageFrom", "Mileage from"),
                    number("mileageTo", "Mileage to"));
            case "vehicle-custom-sub" -> List.of(
                    number("asset", "Vehicle ID"),
                    number("customer", "Customer ID"),
                    text("wo", "WO number"),
                    text("q", "Search"));
            default -> List.of();
        };
    }
}
