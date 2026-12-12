package net.errs.internal.system;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;

/** Shop-scoped preference definitions. Reference-only entries are never
 * interpreted as engine configuration or external program commands. */
public final class ShopPreferences {
    private ShopPreferences() {}
    public record Field(String key, String label, String type, boolean live,
                        List<String> choices) {}
    public record Tab(String key, String label, List<Field> fields) {}
    public record Snapshot(boolean installed, Map<String, String> values) {}
    public static final List<Tab> TABS = List.of(
            new Tab("company", "Your Company Information", List.of(
                new Field("fax", "Fax number", "text", false, List.of()),
                new Field("salesTaxRate", "Sales tax rate (%)", "percent", true, List.of()),
                new Field("salesTaxRate2", "Sales tax rate 2 (%)", "percent", false, List.of()),
                new Field("laborTaxRate", "Labor tax rate (%)", "percent", false, List.of()),
                new Field("laborTaxRate2", "Labor tax rate 2 (%)", "percent", false, List.of()),
                new Field("epaNumber", "EPA number", "text", false, List.of()),
                new Field("barNumber", "BAR number", "text", false, List.of()),
                new Field("alternateBarLabelEnabled", "Use alternate label for BAR number", "yesno", false, List.of()),
                new Field("alternateBarLabel", "Alternate BAR label", "text", false, List.of()),
                new Field("useCashDrawer", "Use cash drawer", "yesno", false, List.of()),
                new Field("laborRateA", "Default labor rate A", "money", true, List.of()),
                new Field("laborRateB", "Default labor rate B", "money", false, List.of()),
                new Field("laborRateC", "Default labor rate C", "money", false, List.of()),
                new Field("laborRateD", "Default labor rate D", "money", false, List.of()),
                new Field("rotatingBackup", "Keep a rotating backup", "yesno", false, List.of()),
                new Field("backupLocation", "Default backup drive / location", "text", false, List.of()),
                new Field("customInvoice", "Have custom invoice", "yesno", false, List.of()),
                new Field("customInvoiceName", "Custom invoice name", "text", false, List.of()),
                new Field("multipleCompanyNames", "Have multiple company names", "yesno", false, List.of())
            )),
            new Tab("defaults", "Invoice Defaults", List.of(
                new Field("paymentTerms", "Payment terms code", "text", true, List.of()),
                new Field("invoiceDescription", "Invoice description", "textarea", true, List.of()),
                new Field("invoiceNumberType", "Invoice number type", "select", false, List.of("Auto number", "Manual number")),
                new Field("startWorkOrder", "Start work order #", "integer", false, List.of()),
                new Field("counterNumber", "Counter #", "integer", false, List.of()),
                new Field("startEstimate", "Start estimate #", "integer", false, List.of()),
                new Field("taxParts", "Tax parts", "yesno", true, List.of()),
                new Field("taxCores", "Tax cores", "yesno", false, List.of()),
                new Field("taxHazardousWaste", "Tax hazardous waste", "yesno", false, List.of()),
                new Field("taxLabor", "Tax labor", "yesno", true, List.of()),
                new Field("invoiceTemplate", "Select invoice", "text", false, List.of()),
                new Field("invoiceHeaderFont", "Invoice header font", "text", false, List.of()),
                new Field("headerFontSize", "Header font size", "integer", false, List.of()),
                new Field("disclaimerFont", "Disclaimer font", "text", false, List.of()),
                new Field("disclaimerFontSize", "Disclaimer font size", "integer", false, List.of()),
                new Field("printHeader", "Print header info", "yesno", true, List.of()),
                new Field("defaultPrintQuantity", "Default print quantity", "integer", false, List.of()),
                new Field("printEstimateRevisions", "Print estimate revisions", "yesno", false, List.of()),
                new Field("printHoursTotal", "Print hours total", "yesno", false, List.of()),
                new Field("inventoryUpdate", "Inventory update", "select", false, List.of("Pull when added to WO", "Pull when WO is completed")),
                new Field("quickEstimates", "Quick estimates", "yesno", false, List.of()),
                new Field("partsPricing", "Parts pricing", "select", false, List.of("Use retail price", "Use markup")),
                new Field("laborDisplay", "Show in labor", "select", false, List.of("Show just total", "Show hours and rate")),
                new Field("hazardDisplay", "Show hazard as", "select", false, List.of("Don't show at all", "Show separately")),
                new Field("printPayMethod", "Print payment method", "yesno", false, List.of()),
                new Field("useMileageOut", "Use mileage out", "yesno", false, List.of()),
                new Field("showEpa", "Show EPA number", "yesno", false, List.of()),
                new Field("showFet", "Show FET", "yesno", false, List.of()),
                new Field("useShopCharge", "Use shop charge", "yesno", false, List.of()),
                new Field("showBar", "Show BAR number", "yesno", false, List.of()),
                new Field("shopChargeType", "Shop charge type", "select", false, List.of("Percent", "Fixed")),
                new Field("shopChargePercent", "Charge percent (%)", "percent", false, List.of()),
                new Field("shopChargeAmount", "Fixed shop charge", "money", false, List.of()),
                new Field("shopChargeDisplay", "Show charge as", "select", false, List.of("Just in total", "Separate line")),
                new Field("shopChargeLimitEnabled", "Have charge limit", "yesno", false, List.of()),
                new Field("shopChargeLimit", "Charge limit", "money", false, List.of()),
                new Field("includePartsSubtotal", "Include parts subtotal", "yesno", false, List.of()),
                new Field("includeLaborSubtotal", "Include labor subtotal", "yesno", false, List.of()),
                new Field("taxShopCharge", "Tax shop charge", "yesno", false, List.of()),
                new Field("tireAlignment", "Tire alignment", "money", false, List.of()),
                new Field("tireBalance", "Tire balance", "money", false, List.of()),
                new Field("tireValveStems", "Tire valve stems", "money", false, List.of()),
                new Field("openOrderSort", "Sort open work orders", "select", false, List.of("Work order #", "Customer", "Received")),
                new Field("partMarkup", "Part markup option", "select", false, List.of("Use markup", "Use retail price")),
                new Field("printBackground", "Print background", "yesno", false, List.of()),
                new Field("useMultiplePrinters", "Use multiple printers", "yesno", false, List.of()),
                new Field("printSignature", "Print signature line", "yesno", true, List.of()),
                new Field("refundCoreTax", "Refund core tax", "yesno", false, List.of())
            )),
            new Tab("estimate", "Estimate Policy", List.of(
                new Field("estimatePolicy", "Default estimate policy", "textarea", true, List.of())
            )),
            new Tab("invoice", "Invoice Policy", List.of(
                new Field("invoicePolicy", "Default invoice policy", "textarea", true, List.of())
            )),
            new Tab("warranty", "Warranty Policy", List.of(
                new Field("warrantyTitle", "Warranty title / selection", "text", true, List.of()),
                new Field("warrantySubtitle", "Warranty subtitle", "text", true, List.of()),
                new Field("warrantyMiles", "Default miles", "integer", true, List.of()),
                new Field("warrantyMonths", "Default months", "integer", true, List.of()),
                new Field("warrantyPolicy", "Default warranty policy", "textarea", true, List.of())
            )),
            new Tab("counter", "Counter Policy", List.of(
                new Field("counterPolicy", "Counter sale disclaimer", "textarea", false, List.of())
            )),
            new Tab("more", "More Policies", List.of(
                new Field("partsDisclaimer", "Parts disclaimer", "textarea", true, List.of()),
                new Field("workOrderComments", "Extra comments on work order", "textarea", true, List.of()),
                new Field("declinedEstimate", "Work declined for estimate", "textarea", false, List.of()),
                new Field("declinedEstimateContinued", "Work declined for estimate continued", "textarea", false, List.of())
            )),
            new Tab("logo", "Company Logo", List.of(
                new Field("logoEnabled", "Include company logo on printed documents", "yesno", true, List.of())
            )),
            new Tab("interfaces", "Interfaces", List.of(
                new Field("quickQuotePath", "Location of Quick Quote", "text", false, List.of()),
                new Field("allDataPath", "Location of ALLDATA", "text", false, List.of()),
                new Field("asciiMatePath", "Location of ASCII Mate", "text", false, List.of()),
                new Field("useAllDataNotes", "Use ALLDATA notes", "yesno", false, List.of()),
                new Field("recordPartNumbers", "Record part numbers", "yesno", false, List.of()),
                new Field("qbChecking", "QuickBooks — Checking", "text", false, List.of()),
                new Field("qbAccountsReceivable", "QuickBooks — Accounts Receivable", "text", false, List.of()),
                new Field("qbInventoryAssets", "QuickBooks — Inventory Assets", "text", false, List.of()),
                new Field("qbLaborIncome", "QuickBooks — Labor Income", "text", false, List.of()),
                new Field("qbInventoryIncome", "QuickBooks — Inventory Income", "text", false, List.of()),
                new Field("qbSubletIncome", "QuickBooks — Sublet Income", "text", false, List.of()),
                new Field("qbHazmatIncome", "QuickBooks — Hazmat Income", "text", false, List.of()),
                new Field("qbShopIncome", "QuickBooks — Shop Income", "text", false, List.of()),
                new Field("qbOtherIncome", "QuickBooks — Other Income", "text", false, List.of()),
                new Field("qbLaborCosts", "QuickBooks — Labor Costs", "text", false, List.of()),
                new Field("qbInventoryCosts", "QuickBooks — Inventory Costs", "text", false, List.of()),
                new Field("qbSubletCosts", "QuickBooks — Sublet Costs", "text", false, List.of()),
                new Field("qbHazmatCosts", "QuickBooks — Hazmat Costs", "text", false, List.of()),
                new Field("qbShopCosts", "QuickBooks — Shop Costs", "text", false, List.of()),
                new Field("qbOtherCosts", "QuickBooks — Other Costs", "text", false, List.of()),
                new Field("qbTaxesPaid", "QuickBooks — Taxes Paid", "text", false, List.of())
            ))
    );

    public static Tab tab(String key) {
        return TABS.stream().filter(t -> t.key().equals(key)).findFirst()
                .orElseThrow(() -> new ErrsException.Validation("Unknown settings tab"));
    }

    public static Snapshot read(Connection conn, long shopId, boolean includeLogo)
            throws SQLException {
        Map<String, String> values = new LinkedHashMap<>();
        try {
            EngineDb.queryList(conn, "SELECT pref_key, pref_value FROM shop_preferences"
                    + " WHERE shop_id = ?" + (includeLogo ? "" : " AND pref_key <> 'logoData'"),
                    rs -> { values.put(rs.getString(1), rs.getString(2)); return 0; },
                    shopId);
            return new Snapshot(true, values);
        } catch (SQLException e) {
            // A not-yet-applied additive migration must not break existing
            // pages. MySQL reports 1146; the portable H2 store reports the
            // same SQLState 42S02 for a missing base table.
            if (e.getErrorCode() == 1146 || "42S02".equals(e.getSQLState()))
                return new Snapshot(false, values);
            throw e;
        }
    }

    public static Map<String, String> validate(Tab tab, Map<String, String> form) {
        Map<String, String> values = new LinkedHashMap<>();
        for (Field field : tab.fields()) {
            if (!form.containsKey(field.key())) continue;
            String value = form.get(field.key()) == null ? "" : form.get(field.key());
            if (!field.type().equals("textarea")) value = value.trim();
            if (value.length() > (field.type().equals("textarea") ? 16000 : 512)) {
                throw new ErrsException.Validation(field.label() + " is too long");
            }
            if (!value.isEmpty()) {
                switch (field.type()) {
                    case "yesno" -> {
                        if (!List.of("true", "false").contains(value))
                            throw new ErrsException.Validation(field.label() + ": choose Yes or No");
                    }
                    case "select" -> {
                        if (!field.choices().contains(value))
                            throw new ErrsException.Validation(field.label() + ": unknown option");
                    }
                    case "percent", "money", "integer" -> {
                        try {
                            BigDecimal number = new BigDecimal(value);
                            if (number.signum() < 0 || number.precision() > 15
                                    || number.scale() > 4 || number.scale() < 0
                                    || (field.type().equals("integer") && number.scale() != 0)
                                    || (field.type().equals("percent") && number.compareTo(new BigDecimal("100")) > 0)) {
                                throw new NumberFormatException();
                            }
                            value = number.toPlainString();
                        } catch (NumberFormatException ex) {
                            throw new ErrsException.Validation(field.label() + ": invalid number");
                        }
                    }
                    default -> { }
                }
            }
            values.put(field.key(), value);
        }
        return values;
    }

    /** Stored UI percentages are converted to the engine's fractional rate. */
    public static String taxFraction(Map<String, String> prefs) {
        String value = prefs.get("salesTaxRate");
        return value == null || value.isBlank() ? ""
                : new BigDecimal(value).movePointLeft(2).stripTrailingZeros().toPlainString();
    }

    public static void write(Connection conn, long shopId, Map<String, String> values)
            throws SQLException {
        for (var entry : values.entrySet()) {
            EngineDb.exec(conn, "INSERT INTO shop_preferences (shop_id, pref_key, pref_value)"
                    + " VALUES (?, ?, ?) ON DUPLICATE KEY UPDATE pref_value = VALUES(pref_value)",
                    shopId, entry.getKey(), entry.getValue());
        }
    }

    /** Only normalized, bounded PNG data is persisted, never an arbitrary
     * path, URL, SVG or executable content. */
    public static String normalizeLogo(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > 2_000_000)
            throw new ErrsException.Validation("Logo must be a PNG or JPEG under 2 MB");
        try (var input = javax.imageio.ImageIO.createImageInputStream(
                new java.io.ByteArrayInputStream(bytes))) {
            if (input == null) throw new ErrsException.Validation("Invalid logo");
            var readers = javax.imageio.ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new ErrsException.Validation("Invalid logo image");
            var reader = readers.next();
            try {
                String format = reader.getFormatName();
                if (!format.equalsIgnoreCase("PNG") && !format.equalsIgnoreCase("JPEG"))
                    throw new ErrsException.Validation("Logo must be PNG or JPEG");
                reader.setInput(input, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w < 1 || h < 1 || w > 2048 || h > 2048)
                    throw new ErrsException.Validation("Logo dimensions must not exceed 2048 x 2048");
                var decoded = reader.read(0);
                var clean = new java.awt.image.BufferedImage(w, h,
                        java.awt.image.BufferedImage.TYPE_INT_ARGB);
                var graphics = clean.createGraphics();
                try { graphics.drawImage(decoded, 0, 0, null); }
                finally { graphics.dispose(); }
                var out = new java.io.ByteArrayOutputStream();
                javax.imageio.ImageIO.write(clean, "PNG", out);
                if (out.size() > 4_000_000)
                    throw new ErrsException.Validation("Normalized logo is too large");
                return java.util.Base64.getEncoder().encodeToString(out.toByteArray());
            } finally { reader.dispose(); }
        } catch (java.io.IOException e) {
            throw new ErrsException.Validation("Invalid logo image");
        }
    }
}
