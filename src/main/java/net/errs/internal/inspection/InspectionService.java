package net.errs.internal.inspection;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import org.springframework.stereotype.Service;

/**
 * Vehicle safety inspections — legacy frmWOSafeSub parity lane.
 *
 * <p>Legacy ground truth: tblWOSafe (kb/03-db-schema-raw.sql:1315) is
 * one flat row per work order holding the frmWOSafeSub datasheet
 * ("Safety Inspection", corpus 34710-34760): tire tread per position
 * (RFT/LFT/RRT/LRT/Spare, Text(50)), tire pressure per position
 * (RFPSI..SparePSI, Long Integer) and the fluid/battery/brake checks
 * (BrkF..Carwash, Text(50)). The shop MDB carries 4 rows
 * (WorkOrderID 4946, 9734, 17019, 17888).</p>
 *
 * <p>ERRS reproduces the surface over the baseline inspection schema
 * (portable-v1.sql: inspection_templates / inspection_template_items /
 * inspections / inspection_results): a template library (the legacy
 * form was hard-coded, so the library is the ERRS extension that makes
 * the column set editable) plus the recording workflow. The default
 * template SAFETY is seeded from the tblWOSafe column set with
 * item_code identical to the legacy column names, which is what makes
 * {@link #mapLegacyWOSafeRow} a column-for-column mapping.</p>
 *
 * <p>Shop scoping: work orders are scoped through the WO view service
 * (shop_id); assets/customers/employees are the shared historical
 * population (no shop_id of their own, like the vehicle detail page).
 * Templates follow the baseline schema, which has no shop_id (like
 * canned_jobs and the shared reference tables) — recorded as a
 * documented limitation in PARITY-WOSAFE.md.</p>
 */
@Service
public class InspectionService {

    /** One library entry (baseline inspection_templates row). */
    public record TemplateRow(long id, String code, String name,
                              boolean active, int itemCount) {}

    /** One template line (baseline inspection_template_items row). */
    public record ItemRow(long itemId, String code, String label,
                          String kind, String unit, int lineNumber) {}

    /** A template with its items in line order. */
    public record TemplateDetail(TemplateRow template, List<ItemRow> items) {}

    /** One recorded inspection header (baseline inspections row). */
    public record InspectionRow(long id, long templateId, String templateCode,
                                String templateName, Long workOrderId,
                                long assetId, String inspectedAt,
                                String notes) {}

    /** One recorded result (baseline inspection_results row). */
    public record ResultRow(String itemCode, String label, String kind,
                            String unit, Boolean booleanValue,
                            BigDecimal numberValue, String textValue,
                            String conditionCode) {}

    /** One inspection with its results. */
    public record InspectionDetail(InspectionRow header,
                                   List<ResultRow> results) {}

    /** One submitted template item line (editor form). */
    public record ItemForm(String code, String label, String kind,
                           String unit) {}

    /** The seeded default template code (legacy tblWOSafe surface). */
    public static final String DEFAULT_TEMPLATE_CODE = "SAFETY";

    /** Legacy tblWOSafe column names — the default template item codes. */
    private static final Set<String> TIRE_ITEM_CODES = Set.of(
            "RFTread", "LFTread", "RRTread", "LRTread", "SpareTread",
            "RFPSI", "LFPSI", "RRPSI", "LRPSI", "SparePSI");

    /** Default template derived 1:1 from the tblWOSafe columns
     *  (kb/03-db-schema-raw.sql:1315). WorkOrderID is the WO link,
     *  never an item. Labels: the corpus-captured frmWOSafeSub labels
     *  where the corpus has them (34739-34760: "Brakes-F", "Chassis Lb",
     *  "Diff Axel", "P.S. Fluid", ...); tread/PSI labels were not
     *  captured, so the legacy column names are expanded honestly. */
    private static final List<ItemForm> DEFAULT_ITEMS = List.of(
            new ItemForm("RFTread", "Right Front Tire Tread", "text", null),
            new ItemForm("LFTread", "Left Front Tire Tread", "text", null),
            new ItemForm("RRTread", "Right Rear Tire Tread", "text", null),
            new ItemForm("LRTread", "Left Rear Tire Tread", "text", null),
            new ItemForm("SpareTread", "Spare Tire Tread", "text", null),
            new ItemForm("RFPSI", "Right Front Tire Pressure", "number", "PSI"),
            new ItemForm("LFPSI", "Left Front Tire Pressure", "number", "PSI"),
            new ItemForm("RRPSI", "Right Rear Tire Pressure", "number", "PSI"),
            new ItemForm("LRPSI", "Left Rear Tire Pressure", "number", "PSI"),
            new ItemForm("SparePSI", "Spare Tire Pressure", "number", "PSI"),
            new ItemForm("BrkF", "Brakes-F", "text", null),
            new ItemForm("BrkR", "Brakes-R", "text", null),
            new ItemForm("Battery", "Battery", "text", null),
            new ItemForm("Coolant", "Coolant", "text", null),
            new ItemForm("ChassisLube", "Chassis Lb", "text", null),
            new ItemForm("AirFilter", "Air Filter", "text", null),
            new ItemForm("TransFluid", "Trans Fluid", "text", null),
            new ItemForm("DiffAxelFluid", "Diff Axel", "text", null),
            new ItemForm("PSFluid", "P.S. Fluid", "text", null),
            new ItemForm("WasherFluid", "Washer", "text", null),
            new ItemForm("BrkFluid", "Brk Fluid", "text", null),
            new ItemForm("BatteryWater", "Bat Water", "text", null),
            new ItemForm("Wipers", "Wipers", "text", null),
            new ItemForm("BeltsHoses", "Belts Hoses", "text", null),
            new ItemForm("Carwash", "Carwash", "text", null));

    private final DataSource dataSource;
    private final long shopId;
    private final EngineDb db;

    public InspectionService(DataSource dataSource, ShopContext shop) {
        this.dataSource = dataSource;
        this.shopId = shop.shopId();
        this.db = new EngineDb(dataSource);
    }

    // ------------------------------------------------------------------
    // Shared SQL (static so H2GridSqlCompatTest can execute the real
    // fragments against the portable H2 MODE=MySQL dialect).
    // ------------------------------------------------------------------

    /** Template library list with per-template item count and the
     *  frmStrdRecQL-style search box intent (code/name LIKE). */
    public static String templateListSql() {
        return "SELECT t.inspection_template_id, t.code, t.name, t.active,"
                + " (SELECT COUNT(*) FROM inspection_template_items i"
                + " WHERE i.inspection_template_id"
                + " = t.inspection_template_id) AS item_count"
                + " FROM inspection_templates t"
                + " WHERE (? = '' OR t.code LIKE ? OR t.name LIKE ?)"
                + " ORDER BY t.code, t.inspection_template_id";
    }

    /** Past-inspection list for one work order (newest first). */
    public static String inspectionListSql() {
        return "SELECT i.inspection_id, i.inspection_template_id,"
                + " t.code, t.name, i.work_order_id, i.asset_id,"
                + " i.inspected_at, i.notes"
                + " FROM inspections i"
                + " JOIN inspection_templates t ON t.inspection_template_id"
                + " = i.inspection_template_id"
                + " WHERE i.work_order_id = ?"
                + " ORDER BY i.inspected_at DESC, i.inspection_id DESC";
    }

    /** Past-inspection list for one asset (newest first). */
    public static String assetInspectionListSql() {
        return "SELECT i.inspection_id, i.inspection_template_id,"
                + " t.code, t.name, i.work_order_id, i.asset_id,"
                + " i.inspected_at, i.notes"
                + " FROM inspections i"
                + " JOIN inspection_templates t ON t.inspection_template_id"
                + " = i.inspection_template_id"
                + " WHERE i.asset_id = ?"
                + " ORDER BY i.inspected_at DESC, i.inspection_id DESC";
    }

    /** Recorded results of one inspection, in template line order. */
    public static String inspectionResultsSql() {
        return "SELECT r.boolean_value, r.number_value, r.text_value,"
                + " r.condition_code, it.item_code, it.label, it.value_kind,"
                + " it.unit"
                + " FROM inspection_results r"
                + " JOIN inspection_template_items it"
                + " ON it.inspection_item_id = r.inspection_item_id"
                + " WHERE r.inspection_id = ?"
                + " ORDER BY it.line_number, it.inspection_item_id";
    }

    // ------------------------------------------------------------------
    // Template library
    // ------------------------------------------------------------------

    /** Idempotent seed of the default SAFETY template derived from the
     *  tblWOSafe column set. Called when the library or the recording
     *  form opens so the workflow is usable out of the box; the unique
     *  code key plus the existence check make repeat calls no-ops. */
    public long ensureDefaultTemplate() {
        return db.inTx(conn -> {
            Long existing = EngineDb.querySingle(conn,
                    "SELECT inspection_template_id FROM inspection_templates"
                    + " WHERE code = ?",
                    rs -> rs.getLong(1), DEFAULT_TEMPLATE_CODE);
            if (existing != null) {
                return existing;
            }
            long id = insertTemplate(conn, DEFAULT_TEMPLATE_CODE,
                    "Vehicle Safety Inspection", true);
            insertItems(conn, id, DEFAULT_ITEMS);
            return id;
        });
    }

    public List<TemplateRow> listTemplates(String q) {
        String needle = q == null ? "" : q.trim();
        String like = "%" + needle.replace("%", "\\%")
                .replace("_", "\\_") + "%";
        return db.inTx(conn -> EngineDb.queryList(conn, templateListSql(),
                rs -> new TemplateRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getBoolean(4), rs.getInt(5)),
                needle, like, like));
    }

    public TemplateDetail template(long id) {
        return db.inTx(conn -> {
            TemplateRow row = templateRow(conn, id);
            List<ItemRow> items = EngineDb.queryList(conn,
                    "SELECT inspection_item_id, item_code, label,"
                    + " value_kind, unit, line_number"
                    + " FROM inspection_template_items"
                    + " WHERE inspection_template_id = ?"
                    + " ORDER BY line_number, inspection_item_id",
                    rs -> new ItemRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getInt(6)),
                    id);
            return new TemplateDetail(row, items);
        });
    }

    public long createTemplate(String code, String name,
                               List<ItemForm> items) {
        String c = requireText(code, "template code", 100);
        String n = requireText(name, "template name", 200);
        List<ItemForm> clean = requireItems(items);
        return db.inTx(conn -> {
            Long dupe = EngineDb.querySingle(conn,
                    "SELECT inspection_template_id FROM inspection_templates"
                    + " WHERE code = ?", rs -> rs.getLong(1), c);
            if (dupe != null) {
                throw new ErrsException.Duplicate(
                        "inspection template code already exists: " + c);
            }
            long id = insertTemplate(conn, c, n, true);
            insertItems(conn, id, clean);
            return id;
        });
    }

    public void updateTemplate(long id, String code, String name,
                               boolean active, List<ItemForm> items) {
        String c = requireText(code, "template code", 100);
        String n = requireText(name, "template name", 200);
        List<ItemForm> clean = requireItems(items);
        db.inTx(conn -> {
            templateRow(conn, id);
            Long dupe = EngineDb.querySingle(conn,
                    "SELECT inspection_template_id FROM inspection_templates"
                    + " WHERE code = ? AND inspection_template_id <> ?",
                    rs -> rs.getLong(1), c, id);
            if (dupe != null) {
                throw new ErrsException.Duplicate(
                        "inspection template code already exists: " + c);
            }
            EngineDb.exec(conn,
                    "UPDATE inspection_templates SET code = ?, name = ?,"
                    + " active = ? WHERE inspection_template_id = ?",
                    c, n, active, id);
            replaceItems(conn, id, clean);
            return null;
        });
    }

    public void deleteTemplate(long id) {
        db.inTx(conn -> {
            templateRow(conn, id);
            long used = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM inspections"
                    + " WHERE inspection_template_id = ?",
                    rs -> rs.getLong(1), id);
            if (used > 0) {
                throw new ErrsException.State(
                        "template has " + used
                        + " recorded inspection(s) and cannot be deleted");
            }
            EngineDb.exec(conn,
                    "DELETE FROM inspection_template_items"
                    + " WHERE inspection_template_id = ?", id);
            EngineDb.exec(conn,
                    "DELETE FROM inspection_templates"
                    + " WHERE inspection_template_id = ?", id);
            return null;
        });
    }

    private TemplateRow templateRow(Connection conn, long id)
            throws SQLException {
        TemplateRow row = EngineDb.querySingle(conn,
                "SELECT t.inspection_template_id, t.code, t.name, t.active,"
                + " (SELECT COUNT(*) FROM inspection_template_items i"
                + " WHERE i.inspection_template_id"
                + " = t.inspection_template_id)"
                + " FROM inspection_templates t"
                + " WHERE t.inspection_template_id = ?",
                rs -> new TemplateRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getBoolean(4), rs.getInt(5)),
                id);
        if (row == null) {
            throw new ErrsException.NotFound(
                    "inspection template not found: " + id);
        }
        return row;
    }

    private static long insertTemplate(Connection conn, String code,
                                       String name, boolean active)
            throws SQLException {
        return EngineDb.insertReturnKey(conn,
                "INSERT INTO inspection_templates (code, name, active)"
                + " VALUES (?, ?, ?)", code, name, active);
    }

    private static void insertItems(Connection conn, long templateId,
                                    List<ItemForm> items)
            throws SQLException {
        int line = 0;
        for (ItemForm item : items) {
            EngineDb.exec(conn,
                    "INSERT INTO inspection_template_items"
                    + " (inspection_template_id, item_code, label,"
                    + " value_kind, unit, line_number)"
                    + " VALUES (?, ?, ?, ?, ?, ?)",
                    templateId, item.code(), item.label(), item.kind(),
                    item.unit(), ++line);
        }
    }

    /** Diff-and-replace the item set of a template. Items are matched
     *  by item_code so recorded results survive edits; removal of an
     *  item that carries recorded results is refused (409), never a
     *  silent FK cascade. Line numbers are renumbered through negative
     *  values so reordering cannot hit the (template, line) unique key
     *  mid-transaction. */
    private void replaceItems(Connection conn, long templateId,
                              List<ItemForm> items) throws SQLException {
        List<ItemRow> existing = EngineDb.queryList(conn,
                "SELECT inspection_item_id, item_code, label, value_kind,"
                + " unit, line_number FROM inspection_template_items"
                + " WHERE inspection_template_id = ?"
                + " ORDER BY line_number, inspection_item_id",
                rs -> new ItemRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getInt(6)),
                templateId);
        Set<String> keep = new LinkedHashSet<>();
        for (ItemForm item : items) {
            keep.add(item.code());
        }
        List<String> removedCodes = new ArrayList<>();
        for (ItemRow row : existing) {
            if (keep.contains(row.code())) {
                continue;
            }
            long used = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM inspection_results r"
                    + " JOIN inspection_template_items i"
                    + " ON i.inspection_item_id = r.inspection_item_id"
                    + " WHERE r.inspection_id IN (SELECT inspection_id"
                    + " FROM inspections WHERE inspection_template_id = ?)"
                    + " AND r.inspection_item_id = ?",
                    rs -> rs.getLong(1), templateId, row.itemId());
            if (used > 0) {
                removedCodes.add(row.code());
                continue;
            }
            EngineDb.exec(conn,
                    "DELETE FROM inspection_template_items"
                    + " WHERE inspection_item_id = ?", row.itemId());
        }
        if (!removedCodes.isEmpty()) {
            throw new ErrsException.State(
                    "item(s) still carry recorded results and cannot be"
                    + " removed: " + String.join(", ", removedCodes));
        }
        // Park surviving items above the final range, then assign the
        // final order; (template, line) stays unique at every step.
        // The dev database carries line_number as UNSIGNED, so the
        // park offset must stay positive (H2 portable is signed).
        EngineDb.exec(conn,
                "UPDATE inspection_template_items SET line_number ="
                + " line_number + 1000000 WHERE inspection_template_id = ?",
                templateId);
        int line = 0;
        for (ItemForm item : items) {
            Long existingId = EngineDb.querySingle(conn,
                    "SELECT inspection_item_id FROM inspection_template_items"
                    + " WHERE inspection_template_id = ? AND item_code = ?",
                    rs -> rs.getLong(1), templateId, item.code());
            if (existingId != null) {
                EngineDb.exec(conn,
                        "UPDATE inspection_template_items SET label = ?,"
                        + " value_kind = ?, unit = ?, line_number = ?"
                        + " WHERE inspection_item_id = ?",
                        item.label(), item.kind(), item.unit(), ++line,
                        existingId);
            } else {
                EngineDb.exec(conn,
                        "INSERT INTO inspection_template_items"
                        + " (inspection_template_id, item_code, label,"
                        + " value_kind, unit, line_number)"
                        + " VALUES (?, ?, ?, ?, ?, ?)",
                        templateId, item.code(), item.label(), item.kind(),
                        item.unit(), ++line);
            }
        }
    }

    // ------------------------------------------------------------------
    // Recording workflow
    // ------------------------------------------------------------------

    /** Record one inspection against a work order and/or asset.
     *  A missing template id is a caller error (400), never a raw
     *  NOT NULL failure. Only submitted (non-blank) values become
     *  result rows — blank cells stay blank exactly like the legacy
     *  tblWOSafe datasheet. */
    public long recordInspection(Long workOrderId, long assetId,
                                 Long templateId, String notes,
                                 Map<String, String> itemValues) {
        if (templateId == null) {
            throw new ErrsException.Validation(
                    "inspection template required");
        }
        String cleanNotes = optionalText(notes, 2000, "notes");
        Map<String, String> values = itemValues == null
                ? Map.of() : itemValues;
        return db.inTx(conn -> {
            templateRow(conn, templateId);
            Long resolvedAsset = assetId;
            if (workOrderId != null) {
                Long woExists = EngineDb.querySingle(conn,
                        "SELECT work_order_id FROM work_orders"
                        + " WHERE shop_id = ? AND work_order_id = ?"
                        + " AND deleted_at IS NULL",
                        rs -> rs.getLong(1), shopId, workOrderId);
                if (woExists == null) {
                    throw new ErrsException.NotFound(
                            "work order not found: " + workOrderId);
                }
                Long woAsset = EngineDb.querySingle(conn,
                        "SELECT asset_id FROM work_orders"
                        + " WHERE work_order_id = ?",
                        rs -> rs.getObject(1) == null
                                ? null : rs.getLong(1),
                        workOrderId);
                if (woAsset == null) {
                    throw new ErrsException.Validation(
                            "work order has no vehicle/asset to inspect");
                }
                if (assetId > 0 && assetId != woAsset) {
                    throw new ErrsException.Validation(
                            "asset does not belong to this work order");
                }
                resolvedAsset = woAsset;
            }
            if (resolvedAsset == null || resolvedAsset <= 0) {
                throw new ErrsException.Validation(
                        "inspection requires a vehicle/asset");
            }
            Long assetExists = EngineDb.querySingle(conn,
                    "SELECT asset_id FROM assets WHERE asset_id = ?",
                    rs -> rs.getLong(1), resolvedAsset);
            if (assetExists == null) {
                throw new ErrsException.NotFound(
                        "vehicle not found: " + resolvedAsset);
            }
            List<ItemRow> items = EngineDb.queryList(conn,
                    "SELECT inspection_item_id, item_code, label,"
                    + " value_kind, unit, line_number"
                    + " FROM inspection_template_items"
                    + " WHERE inspection_template_id = ?"
                    + " ORDER BY line_number, inspection_item_id",
                    rs -> new ItemRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getInt(6)),
                    templateId);
            long inspectionId = EngineDb.insertReturnKey(conn,
                    "INSERT INTO inspections (inspection_template_id,"
                    + " work_order_id, asset_id, employee_id, inspected_at,"
                    + " notes) VALUES (?, ?, ?, NULL, CURRENT_TIMESTAMP, ?)",
                    templateId, workOrderId, resolvedAsset, cleanNotes);
            for (ItemRow item : items) {
                insertResult(conn, inspectionId, item,
                        values.get(item.code()));
            }
            return inspectionId;
        });
    }

    private static void insertResult(Connection conn, long inspectionId,
                                     ItemRow item, String raw)
            throws SQLException {
        String value = raw == null ? null : raw.trim();
        Boolean bool = null;
        BigDecimal number = null;
        String text = null;
        String condition = null;
        switch (item.kind()) {
            case "boolean" -> {
                if (value == null || value.isEmpty()) {
                    return; // unchecked = not inspected (legacy blank)
                }
                bool = Boolean.TRUE;
            }
            case "number" -> {
                if (value == null || value.isEmpty()) {
                    return;
                }
                try {
                    // inspection_results.number_value is DECIMAL(20,5)
                    // (portable-v1.sql + errs_db_2, identical widths):
                    // exactly-at-width stays accepted; a value that
                    // overflows the column is a Validation 400, never
                    // the MySQL 1264 / H2 22001 Invariant 500. The
                    // fitted value is what both engines would have
                    // stored anyway (scale rounding is HALF_UP on both).
                    number = Money.fitWidth(new BigDecimal(value),
                            20, 5, "item " + item.code());
                } catch (NumberFormatException e) {
                    throw new ErrsException.Validation(
                            "item " + item.code()
                            + " expects a number: " + value);
                }
            }
            case "choice" -> {
                if (value == null || value.isEmpty()) {
                    return;
                }
                if (value.length() > 30) {
                    throw new ErrsException.Validation(
                            "item " + item.code()
                            + " condition too long (max 30 characters)");
                }
                condition = value;
            }
            default -> {
                if (value == null || value.isEmpty()) {
                    return;
                }
                if (value.length() > 255) {
                    throw new ErrsException.Validation(
                            "item " + item.code()
                            + " too long (max 255 characters)");
                }
                text = value;
            }
        }
        EngineDb.exec(conn,
                "INSERT INTO inspection_results (inspection_id,"
                + " inspection_item_id, boolean_value, number_value,"
                + " text_value, condition_code, notes)"
                + " VALUES (?, ?, ?, ?, ?, ?, NULL)",
                inspectionId, item.itemId(), bool, number, text, condition);
    }

    public List<InspectionRow> inspectionsForWorkOrder(long workOrderId) {
        return db.inTx(conn -> EngineDb.queryList(conn, inspectionListSql(),
                InspectionService::mapInspectionRow, workOrderId));
    }

    public List<InspectionRow> inspectionsForAsset(long assetId) {
        return db.inTx(conn -> EngineDb.queryList(conn,
                assetInspectionListSql(),
                InspectionService::mapInspectionRow, assetId));
    }

    /** One inspection with its results. Shop scoping: an inspection
     *  tied to a work order is only visible through that shop's WO;
     *  asset-only inspections follow the shared asset population. */
    public InspectionDetail inspection(long inspectionId,
                                       Long expectedWorkOrderId) {
        return db.inTx(conn -> {
            InspectionRow header = EngineDb.querySingle(conn,
                    "SELECT i.inspection_id, i.inspection_template_id,"
                    + " t.code, t.name, i.work_order_id, i.asset_id,"
                    + " i.inspected_at, i.notes"
                    + " FROM inspections i"
                    + " JOIN inspection_templates t"
                    + " ON t.inspection_template_id"
                    + " = i.inspection_template_id"
                    + " WHERE i.inspection_id = ?",
                    InspectionService::mapInspectionRow, inspectionId);
            if (header == null) {
                throw new ErrsException.NotFound(
                        "inspection not found: " + inspectionId);
            }
            if (expectedWorkOrderId != null
                    && !expectedWorkOrderId.equals(header.workOrderId())) {
                throw new ErrsException.NotFound(
                        "inspection not found: " + inspectionId);
            }
            if (header.workOrderId() != null) {
                Long scoped = EngineDb.querySingle(conn,
                        "SELECT work_order_id FROM work_orders"
                        + " WHERE shop_id = ? AND work_order_id = ?",
                        rs -> rs.getLong(1), shopId, header.workOrderId());
                if (scoped == null) {
                    throw new ErrsException.NotFound(
                            "inspection not found: " + inspectionId);
                }
            }
            List<ResultRow> results = EngineDb.queryList(conn,
                    inspectionResultsSql(),
                    rs -> new ResultRow(rs.getString(5), rs.getString(6),
                            rs.getString(7), rs.getString(8),
                            rs.getObject(1) == null
                                    ? null : rs.getBoolean(1),
                            rs.getBigDecimal(2), rs.getString(3),
                            rs.getString(4)),
                    inspectionId);
            return new InspectionDetail(header, results);
        });
    }

    private static InspectionRow mapInspectionRow(java.sql.ResultSet rs)
            throws SQLException {
        return new InspectionRow(rs.getLong(1), rs.getLong(2),
                rs.getString(3), rs.getString(4),
                rs.getObject(5) == null ? null : rs.getLong(5),
                rs.getLong(6), rs.getString(7), rs.getString(8));
    }

    // ------------------------------------------------------------------
    // Legacy tblWOSafe mapping (import path)
    // ------------------------------------------------------------------

    /** Map one legacy tblWOSafe row onto the default SAFETY template.
     *  The legacy columns ARE the default template item codes, so the
     *  mapping is column-for-column; WorkOrderID resolves the ERRS work
     *  order (shop-scoped) and blank legacy cells stay blank. tblWOSafe
     *  carries no inspection date, so the mapping time is recorded.
     *
     *  @param legacyWorkOrderNumber legacy tblWOSafe.WorkOrderID text
     *  @param legacyColumns column-name -> raw cell value (as exported
     *      from the MDB; e.g. tools/mdb.sh mdb-export ... tblWOSafe)
     *  @return the recorded inspection id */
    public long mapLegacyWOSafeRow(String legacyWorkOrderNumber,
                                   Map<String, String> legacyColumns) {
        String number = legacyWorkOrderNumber == null
                ? "" : legacyWorkOrderNumber.trim();
        if (number.isEmpty()) {
            throw new ErrsException.Validation(
                    "legacy work order number required");
        }
        Map<String, String> codes = new LinkedHashMap<>();
        for (ItemForm item : DEFAULT_ITEMS) {
            codes.put(item.code().toLowerCase(java.util.Locale.ROOT),
                    item.code());
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : legacyColumns.entrySet()) {
            String column = e.getKey() == null
                    ? "" : e.getKey().trim();
            if (column.isEmpty()) {
                continue;
            }
            if (column.equalsIgnoreCase("WorkOrderID")) {
                continue; // the WO link, resolved above
            }
            String code = codes.get(column.toLowerCase(
                    java.util.Locale.ROOT));
            if (code == null) {
                throw new ErrsException.Validation(
                        "unknown tblWOSafe column: " + column);
            }
            String value = e.getValue() == null ? "" : e.getValue().trim();
            if (!value.isEmpty()) {
                values.put(code, value);
            }
        }
        return db.inTx(conn -> {
            Long row = EngineDb.querySingle(conn,
                    "SELECT work_order_id, asset_id FROM work_orders"
                    + " WHERE shop_id = ? AND work_order_number = ?"
                    + " AND deleted_at IS NULL",
                    rs -> rs.getLong(1), shopId, number);
            if (row == null) {
                throw new ErrsException.NotFound(
                        "work order not found for legacy number: " + number);
            }
            long templateId = ensureDefaultTemplate();
            Long woAsset = EngineDb.querySingle(conn,
                    "SELECT asset_id FROM work_orders"
                    + " WHERE work_order_id = ?", rs -> rs.getObject(1)
                    == null ? null : rs.getLong(1), row);
            if (woAsset == null) {
                throw new ErrsException.Validation(
                        "work order " + number
                        + " has no vehicle/asset to inspect");
            }
            return recordInspection(row, woAsset, templateId, null, values);
        });
    }

    // ------------------------------------------------------------------
    // Validation helpers
    // ------------------------------------------------------------------

    private static String requireText(String value, String field, int max) {
        String v = value == null ? null : value.trim();
        if (v == null || v.isEmpty()) {
            throw new ErrsException.Validation(field + " required");
        }
        if (v.length() > max) {
            throw new ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
        return v;
    }

    private static String optionalText(String value, int max,
                                       String field) {
        String v = value == null ? null : value.trim();
        if (v == null || v.isEmpty()) {
            return null;
        }
        if (v.length() > max) {
            throw new ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
        return v;
    }

    /** Validate + normalise submitted template item lines: blank lines
     *  are dropped, codes must be unique, kinds must be known. */
    private static List<ItemForm> requireItems(List<ItemForm> items) {
        List<ItemForm> clean = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (ItemForm item : items == null ? List.<ItemForm>of() : items) {
            String code = item.code() == null ? "" : item.code().trim();
            String label = item.label() == null ? "" : item.label().trim();
            String kind = item.kind() == null ? "" : item.kind().trim();
            String unit = item.unit() == null ? null : item.unit().trim();
            if (code.isEmpty() && label.isEmpty() && (unit == null
                    || unit.isEmpty())) {
                continue; // fully blank editor row
            }
            if (code.isEmpty() || label.isEmpty()) {
                throw new ErrsException.Validation(
                        "item code and label required");
            }
            if (code.length() > 100) {
                throw new ErrsException.Validation(
                        "item code too long (max 100 characters)");
            }
            if (label.length() > 200) {
                throw new ErrsException.Validation(
                        "item label too long (max 200 characters)");
            }
            if (!List.of("boolean", "number", "text", "choice")
                    .contains(kind)) {
                throw new ErrsException.Validation(
                        "item kind must be boolean, number, text or choice");
            }
            if (unit != null && unit.isEmpty()) {
                unit = null;
            }
            if (unit != null && unit.length() > 30) {
                throw new ErrsException.Validation(
                        "item unit too long (max 30 characters)");
            }
            if (!seen.add(code)) {
                throw new ErrsException.Validation(
                        "duplicate item code: " + code);
            }
            clean.add(new ItemForm(code, label, kind, unit));
        }
        if (clean.isEmpty()) {
            throw new ErrsException.Validation(
                    "template requires at least one item");
        }
        return clean;
    }

    /** True when the item code belongs to the legacy tire grid. */
    public static boolean isTireItem(String code) {
        return TIRE_ITEM_CODES.contains(code);
    }
}
