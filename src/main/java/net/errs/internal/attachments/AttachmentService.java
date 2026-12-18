package net.errs.internal.attachments;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * Legacy frmAttachmentManagerOneFile ("EZ Attachment Manager", corpus
 * 8897-8935 / 78010-78045): the shell attached linked tables to one
 * external data file ("Select the path and data file:", "Attach
 * Table(s) to File", "Current Attachments", "Attachments successfully
 * made."). The legacy bytes lived in the operator's file system and
 * only the link metadata was in the MDB.
 *
 * <p>ERRS equivalent (round-8 lane): record-scoped attachments stored
 * on local disk under the shop's data directory, with the metadata +
 * integrity hash in the {@code attachments} table (migration 0020).
 * Fail-closed rules: fixed entity allowlist with existence checks,
 * extension + declared-content-type allowlist, size cap, server-generated
 * storage names (no client path ever touches disk), sha256 recorded on
 * upload, audited upload/delete.</p>
 */
@Service
public class AttachmentService {

    /** One stored attachment row (+ resolved entity label). */
    public record Attachment(long attachmentId, String entityType,
                             long entityId, String fileName,
                             String contentType, long sizeBytes,
                             String sha256, long uploadedBy,
                             LocalDateTime createdAt, String entityLabel) {
    }

    /** Entity allowlist: key -> label SQL (label column resolved
     *  read-only from the owning module's table). */
    private static final Map<String, String[]> ENTITIES = new LinkedHashMap<>();
    static {
        ENTITIES.put("workorder", new String[]{
                "Work Order",
                "SELECT work_order_number FROM work_orders"
                + " WHERE work_order_id = ? AND shop_id = ?"});
        ENTITIES.put("estimate", new String[]{
                "Estimate",
                "SELECT estimate_number FROM estimates"
                + " WHERE estimate_id = ? AND shop_id = ?"});
        ENTITIES.put("customer", new String[]{
                "Customer",
                "SELECT COALESCE(NULLIF(company_name, ''),"
                + " TRIM(CONCAT(COALESCE(first_name, ''), ' ',"
                + " COALESCE(last_name, '')))) FROM customers"
                + " WHERE customer_id = ? AND deleted_at IS NULL"});
        ENTITIES.put("asset", new String[]{
                "Vehicle",
                "SELECT unit_number FROM assets WHERE asset_id = ?"});
        ENTITIES.put("invoice", new String[]{
                "Invoice",
                "SELECT invoice_number FROM invoices"
                + " WHERE invoice_id = ? AND shop_id = ?"});
        ENTITIES.put("part", new String[]{
                "Part",
                "SELECT part_number FROM parts WHERE part_id = ?"});
        ENTITIES.put("vendor", new String[]{
                "Vendor",
                "SELECT CONCAT(vendor_code, ' - ', name) FROM vendors"
                + " WHERE vendor_id = ?"});
        ENTITIES.put("purchaseOrder", new String[]{
                "Purchase Order",
                "SELECT purchase_order_number FROM purchase_orders"
                + " WHERE purchase_order_id = ? AND shop_id = ?"});
    }

    /** Extension -> required declared content type family. */
    private static final Map<String, String> ALLOWED = new LinkedHashMap<>();
    static {
        ALLOWED.put("pdf", "application/pdf");
        ALLOWED.put("png", "image/png");
        ALLOWED.put("jpg", "image/jpeg");
        ALLOWED.put("jpeg", "image/jpeg");
        ALLOWED.put("gif", "image/gif");
        ALLOWED.put("txt", "text/plain");
        ALLOWED.put("csv", "text/csv");
        ALLOWED.put("doc", "application/msword");
        ALLOWED.put("docx", "application/vnd.openxmlformats-officedocument"
                + ".wordprocessingml.document");
        ALLOWED.put("xls", "application/vnd.ms-excel");
        ALLOWED.put("xlsx", "application/vnd.openxmlformats-officedocument"
                + ".spreadsheetml.sheet");
    }

    /** 10 MB per file (legacy had no cap; ERRS fail-closed default). */
    public static final long MAX_BYTES = 10L * 1024 * 1024;

    private final DataSource ds;
    private final ShopContext shop;
    private final Path root;

    @org.springframework.beans.factory.annotation.Autowired
    public AttachmentService(DataSource ds, ShopContext shop) {
        this(ds, shop, Path.of(
                System.getProperty("errs.data-dir", "./data"),
                "attachments"));
    }

    AttachmentService(DataSource ds, ShopContext shop, Path root) {
        this.ds = ds;
        this.shop = shop;
        this.root = root;
    }

    /** The entity allowlist for the picker UI. */
    public static List<Map<String, String>> entityChoices() {
        List<Map<String, String>> out = new ArrayList<>();
        ENTITIES.forEach((key, v) -> {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("key", key);
            m.put("label", v[0]);
            out.add(m);
        });
        return out;
    }

    /** Resolve (and prove) one entity; returns its display label. */
    String entityLabel(Connection conn, String entityType, long entityId)
            throws SQLException {
        String[] def = ENTITIES.get(entityType);
        if (def == null || entityId <= 0) {
            throw new ErrsException.Validation(
                    "Choose a record type and enter a record number.");
        }
        Object[] args = def[1].contains("shop_id = ?")
                ? new Object[]{entityId, shop.shopId()}
                : new Object[]{entityId};
        String label = EngineDb.querySingle(conn, def[1],
                rs -> rs.getString(1), args);
        if (label == null || label.isBlank()) {
            throw new ErrsException.NotFound(
                    "No " + def[0].toLowerCase(Locale.ROOT) + " number "
                    + entityId + " in this shop.");
        }
        return label;
    }

    /**
     * Store one upload: validate, hash, write under
     * root/&lt;shopId&gt;/&lt;generated&gt;, record the row, audit.
     */
    public Attachment upload(MultipartFile file, String entityType,
                             long entityId, long userId) {
        requireEntityType(entityType);
        if (file == null || file.isEmpty()) {
            throw new ErrsException.Validation("Select a file to attach.");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ErrsException.Validation(
                    "Files must be " + (MAX_BYTES / (1024 * 1024))
                    + " MB or smaller.");
        }
        String original = file.getOriginalFilename() == null ? ""
                : Path.of(file.getOriginalFilename()).getFileName()
                        .toString();
        String ext = extOf(original);
        String expected = ALLOWED.get(ext);
        if (expected == null) {
            throw new ErrsException.Validation(
                    "File type not allowed. Allowed: "
                    + String.join(", ", ALLOWED.keySet()) + ".");
        }
        String declared = file.getContentType() == null ? ""
                : file.getContentType();
        if (!declared.equals(expected)
                && !(declared.startsWith("text/") && ext.equals("csv"))) {
            throw new ErrsException.Validation(
                    "File content does not match its extension (expected "
                    + expected + ").");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new ErrsException.State("The upload could not be read.");
        }
        if (bytes.length == 0) {
            throw new ErrsException.Validation("Select a file to attach.");
        }
        // The csv text/* exception passes any declared text/* type
        // through; cap it at the content_type column width (the same
        // text() shape file_name uses) so a fat header can never
        // reach the database as a truncation Invariant (QA D2).
        String contentType = text(declared, 100);
        // Prove the record exists before touching the disk: a bad
        // entity id must never orphan a stored file.
        String label;
        try (Connection conn = ds.getConnection()) {
            label = entityLabel(conn, entityType, entityId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "attachment lookup failed", e);
        }
        String sha = sha256(bytes);
        String storageName = UUID.randomUUID().toString() + "." + ext;
        Path dir = shopRoot();
        Path out = dir.resolve(storageName);
        try {
            Files.createDirectories(dir);
            Files.write(out, bytes);
        } catch (IOException e) {
            throw new ErrsException.State(
                    "The attachment could not be stored: "
                    + e.getMessage());
        }
        try (Connection conn = ds.getConnection()) {
            long id = EngineDb.insertReturnKey(conn,
                    "INSERT INTO attachments (shop_id, entity_type,"
                    + " entity_id, file_name, content_type, size_bytes,"
                    + " sha256, storage_name, uploaded_by)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    shop.shopId(), entityType, entityId,
                    text(original, 255), contentType, bytes.length, sha,
                    storageName, userId);
            EngineAudit.detail(conn, "ATTACH_UPLOAD",
                    entityType + "/" + entityId,
                    "file=" + original + "; sha256=" + sha,
                    "attachment=" + id);
            return new Attachment(id, entityType, entityId, original,
                    contentType, bytes.length, sha, userId,
                    LocalDateTime.now(), label);
        } catch (SQLException e) {
            try {
                Files.deleteIfExists(out);
            } catch (IOException ignored) {
                // best effort; the orphan is unreferenced
            }
            throw new ErrsException.Invariant("attachment failed", e);
        }
    }

    /** Attachments of one record (entity allowlist + existence proven). */
    public List<Attachment> list(String entityType, long entityId) {
        requireEntityType(entityType);
        try (Connection conn = ds.getConnection()) {
            String label = entityLabel(conn, entityType, entityId);
            List<Attachment> out = rows(conn,
                    "SELECT * FROM attachments WHERE shop_id = ?"
                    + " AND entity_type = ? AND entity_id = ?"
                    + " ORDER BY attachment_id DESC",
                    shop.shopId(), entityType, entityId);
            return out;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("attachment list failed", e);
        }
    }

    /** All attachments of the shop (newest first). */
    public List<Attachment> listAll() {
        try (Connection conn = ds.getConnection()) {
            return rows(conn,
                    "SELECT a.* FROM attachments a WHERE a.shop_id = ?"
                    + " ORDER BY a.attachment_id DESC",
                    shop.shopId(), null);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("attachment list failed", e);
        }
    }

    /**
     * The stored file of one attachment. The storage name was
     * server-generated; it is re-validated here (no traversal, no
     * absolute paths, must stay inside the shop directory).
     */
    public Path file(long attachmentId) {
        try (Connection conn = ds.getConnection()) {
            Map<String, Object> row = EngineDb.queryRow(conn,
                    "SELECT storage_name, file_name FROM attachments"
                    + " WHERE shop_id = ? AND attachment_id = ?",
                    shop.shopId(), attachmentId);
            if (row == null) {
                throw new ErrsException.NotFound(
                        "Attachment not found: " + attachmentId);
            }
            return resolve((String) row.get("storage_name"));
        } catch (SQLException e) {
            throw new ErrsException.Invariant("attachment lookup failed", e);
        }
    }

    /** Delete one attachment: row first (source of truth), then bytes. */
    public void delete(long attachmentId, long userId) {
        try (Connection conn = ds.getConnection()) {
            Map<String, Object> row = EngineDb.queryRow(conn,
                    "SELECT * FROM attachments WHERE shop_id = ?"
                    + " AND attachment_id = ?", shop.shopId(), attachmentId);
            if (row == null) {
                throw new ErrsException.NotFound(
                        "Attachment not found: " + attachmentId);
            }
            EngineDb.exec(conn, "DELETE FROM attachments WHERE shop_id = ?"
                    + " AND attachment_id = ?", shop.shopId(), attachmentId);
            EngineAudit.detail(conn, "ATTACH_DELETE",
                    row.get("entity_type") + "/" + row.get("entity_id"),
                    "file=" + row.get("file_name") + "; sha256="
                    + row.get("sha256"), "removed by=" + userId);
            try {
                Files.deleteIfExists(resolve((String) row.get("storage_name")));
            } catch (ErrsException | java.io.IOException e) {
                // row already gone; an orphaned file is harmless
            }
        } catch (SQLException e) {
            throw new ErrsException.Invariant("attachment delete failed", e);
        }
    }

    // ------------------------------------------------------------------
    // internals
    // ------------------------------------------------------------------

    private List<Attachment> rows(Connection conn, String sql,
                                  Object... args) throws SQLException {
        // label resolution per entity (best effort for listAll)
        List<Object> params = new ArrayList<>();
        for (Object a : args) if (a != null) params.add(a);
        List<Map<String, Object>> raw = EngineDb.queryList(conn, sql, rs -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("attachment_id", rs.getLong("attachment_id"));
            m.put("entity_type", rs.getString("entity_type"));
            m.put("entity_id", rs.getLong("entity_id"));
            m.put("file_name", rs.getString("file_name"));
            m.put("content_type", rs.getString("content_type"));
            m.put("size_bytes", rs.getLong("size_bytes"));
            m.put("sha256", rs.getString("sha256"));
            m.put("uploaded_by", rs.getLong("uploaded_by"));
            m.put("created_at", rs.getTimestamp("created_at"));
            return m;
        }, params.toArray());
        List<Attachment> out = new ArrayList<>();
        for (Map<String, Object> m : raw) {
            String label = "?";
            try {
                label = entityLabel(conn, (String) m.get("entity_type"),
                        ((Number) m.get("entity_id")).longValue());
            } catch (ErrsException e) {
                label = "(record deleted)";
            }
            Timestamp ts = (Timestamp) m.get("created_at");
            out.add(new Attachment(
                    ((Number) m.get("attachment_id")).longValue(),
                    (String) m.get("entity_type"),
                    ((Number) m.get("entity_id")).longValue(),
                    (String) m.get("file_name"),
                    (String) m.get("content_type"),
                    ((Number) m.get("size_bytes")).longValue(),
                    (String) m.get("sha256"),
                    ((Number) m.get("uploaded_by")).longValue(),
                    ts == null ? null : ts.toLocalDateTime(), label));
        }
        return out;
    }

    private Path shopRoot() {
        return root.resolve(String.valueOf(shop.shopId())).normalize();
    }

    private Path resolve(String storageName) {
        if (storageName == null
                || !storageName.matches("[0-9a-fA-F-]+\\.[A-Za-z0-9]+")) {
            throw new ErrsException.Validation("Unknown attachment file.");
        }
        Path resolved = shopRoot().resolve(storageName).normalize();
        if (!resolved.startsWith(shopRoot()) || !Files.isRegularFile(resolved)) {
            throw new ErrsException.NotFound(
                    "Attachment file no longer available.");
        }
        return resolved;
    }

    private static void requireEntityType(String entityType) {
        if (entityType == null || !ENTITIES.containsKey(entityType)) {
            throw new ErrsException.Validation(
                    "Choose a record type and enter a record number.");
        }
    }

    private static String extOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1 ? ""
                : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String sha256(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest(bytes)) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new ErrsException.Invariant("SHA-256 unavailable", e);
        }
    }

    private static String text(String s, int max) {
        if (s == null) return "";
        String t = s.replace("\t", " ").replace("\r", " ")
                .replace("\n", " ").trim();
        return t.length() > max ? t.substring(0, max) : t;
    }
}
