package net.errs.internal.attachments;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

/**
 * frmAttachmentManagerOneFile parity (corpus 8897-8935 "EZ Attachment
 * Manager", 78010-78045 "Attachments successfully made."): record-scoped
 * uploads with local storage, allowlisted types/size, server-generated
 * storage names, sha256 integrity, audited upload/delete, shop
 * isolation and traversal-safe downloads.
 */
class AttachmentTest {

    private Env env;
    private final List<Env> extraEnvs = new ArrayList<>();
    private Handles h;
    private AttachmentService service;
    private long woId;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        env = TestEnv.newEnv();
        h = env.handles();
        service = new AttachmentService(TestEnv.dataSource(),
                new ShopContext(TestEnv.dataSource(), h.shopId()), tempDir);
        EngineAudit.bind(new EngineAudit.Actor(h.shopId(), 7L,
                "POST", "/system/attachments"));
        woId = env.engine().workOrders().createWo("ATT-1", h.customerId(),
                null, null, null, true, "diag", null);
    }

    private static byte[] sha(String s) throws Exception {
        return MessageDigest.getInstance("SHA-256")
                .digest(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String hex(byte[] digest) {
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private MockMultipartFile pdf(String name, String content) {
        return new MockMultipartFile("file", name, "application/pdf",
                content.getBytes(StandardCharsets.UTF_8));
    }

    // ---- happy path --------------------------------------------------------

    @Test
    void uploadStoresBytesRowAndAudit() throws Exception {
        String content = "legacy attachment payload";
        AttachmentService.Attachment a = service.upload(
                pdf("diagnostics.pdf", content), "workorder", woId, 7L);
        assertEquals("diagnostics.pdf", a.fileName());
        assertEquals("ATT-1", a.entityLabel());
        assertEquals(hex(sha(content)), a.sha256());
        assertEquals(content.getBytes(StandardCharsets.UTF_8).length,
                a.sizeBytes());
        // storage name, not the client name, is on disk
        Path stored = tempDir.resolve(String.valueOf(h.shopId()))
                .resolve(storageName(a.attachmentId()));
        assertTrue(Files.isRegularFile(stored));
        assertArrayEquals(content.getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(stored));
        assertEquals(1, auditCount("ATTACH_UPLOAD"));
        List<AttachmentService.Attachment> list =
                service.list("workorder", woId);
        assertEquals(1, list.size());
        assertEquals("ATT-1", list.getFirst().entityLabel());
    }

    private String storageName(long attachmentId) throws Exception {
        try (var c = TestEnv.dataSource().getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT storage_name FROM attachments WHERE"
                    + " attachment_id = ?", rs -> rs.getString(1),
                    attachmentId);
        }
    }

    private int auditCount(String action) throws Exception {
        try (var c = TestEnv.dataSource().getConnection()) {
            Long n = EngineDb.querySingle(c, "SELECT COUNT(*) FROM"
                    + " errs_audit_events WHERE shop_id = ? AND action = ?",
                    rs -> rs.getLong(1), h.shopId(), action);
            return n == null ? 0 : n.intValue();
        }
    }

    // ---- fail-closed guards ---------------------------------------------------

    @Test
    void typeSizeAndContentGuards() {
        assertThrows(ErrsException.Validation.class, () -> service.upload(
                new MockMultipartFile("file", "tool.exe",
                        "application/octet-stream", new byte[]{1}),
                "workorder", woId, 7L));
        assertThrows(ErrsException.Validation.class, () -> service.upload(
                new MockMultipartFile("file", "fake.pdf", "image/png",
                        new byte[]{1}),
                "workorder", woId, 7L));
        assertThrows(ErrsException.Validation.class, () -> service.upload(
                new MockMultipartFile("file", "empty.pdf",
                        "application/pdf", new byte[0]),
                "workorder", woId, 7L));
        byte[] big = new byte[(int) AttachmentService.MAX_BYTES + 1];
        assertThrows(ErrsException.Validation.class, () -> service.upload(
                new MockMultipartFile("file", "big.pdf",
                        "application/pdf", big),
                "workorder", woId, 7L));
        assertThrows(ErrsException.Validation.class, () -> service.upload(
                pdf("ok.pdf", "x"), "mystery", woId, 7L));
        assertThrows(ErrsException.NotFound.class, () -> service.upload(
                pdf("ok.pdf", "x"), "workorder", 987654321L, 7L));
    }

    @Test
    void badEntityLeavesNoOrphanFile() throws Exception {
        assertThrows(ErrsException.NotFound.class, () -> service.upload(
                pdf("orphan.pdf", "x"), "workorder", 987654321L, 7L));
        Path dir = tempDir.resolve(String.valueOf(h.shopId()));
        assertEquals(0, Files.exists(dir) ? Files.list(dir).count() : 0,
                "a bad entity id must never store a file");
    }

    @Test
    void duplicatesAreIndependentRows() throws Exception {
        service.upload(pdf("same.pdf", "identical"), "workorder", woId, 7L);
        service.upload(pdf("same.pdf", "identical"), "workorder", woId, 7L);
        assertEquals(2, service.list("workorder", woId).size());
        var files = Files.list(tempDir.resolve(String.valueOf(h.shopId())))
                .toList();
        assertEquals(2, files.size(), "one stored file per upload");
    }

    // ---- traversal + isolation -------------------------------------------------

    @Test
    void downloadIsTraversalSafeAndShopScoped() throws Exception {
        AttachmentService.Attachment a = service.upload(
                pdf("trav.pdf", "x"), "workorder", woId, 7L);
        assertTrue(Files.isRegularFile(service.file(a.attachmentId())));
        assertThrows(ErrsException.NotFound.class,
                () -> service.file(a.attachmentId() + 500));
        // corrupt the storage name -> rejected before touching disk
        try (var c = TestEnv.dataSource().getConnection()) {
            EngineDb.exec(c, "UPDATE attachments SET storage_name ="
                    + " '../../etc/passwd' WHERE attachment_id = ?",
                    a.attachmentId());
        }
        assertThrows(ErrsException.Validation.class,
                () -> service.file(a.attachmentId()));
        // another shop sees nothing
        Env other = TestEnv.newEnv();
        extraEnvs.add(other);
        AttachmentService otherService = new AttachmentService(
                TestEnv.dataSource(),
                new ShopContext(TestEnv.dataSource(),
                        other.handles().shopId()), tempDir);
        assertEquals(0, otherService.listAll().size());
        assertThrows(ErrsException.NotFound.class,
                () -> otherService.file(a.attachmentId()));
        assertEquals(1, service.listAll().size());
    }

    // ---- delete -----------------------------------------------------------------

    @Test
    void deleteRemovesRowAndBytes() throws Exception {
        AttachmentService.Attachment a = service.upload(
                pdf("del.pdf", "x"), "workorder", woId, 7L);
        Path stored = tempDir.resolve(String.valueOf(h.shopId()))
                .resolve(storageName(a.attachmentId()));
        service.delete(a.attachmentId(), 7L);
        assertEquals(0, service.list("workorder", woId).size());
        assertFalse(Files.exists(stored));
        assertEquals(1, auditCount("ATTACH_DELETE"));
        assertThrows(ErrsException.NotFound.class,
                () -> service.delete(a.attachmentId(), 7L));
    }

    @Test
    void declaredContentTypeIsCappedAtTheColumnWidth() throws Exception {
        // F4 probe (QA D2): the csv text/* exception passes any
        // text/* declared type through; a 101-char type overflowed
        // content_type VARCHAR(100) as a MySQL 1406 Invariant 500.
        // The stored type is capped at the column width (the same
        // text() shape file_name already uses).
        String wide = "text/" + "z".repeat(96); // 101 chars
        AttachmentService.Attachment a = service.upload(
                new MockMultipartFile("file", "wide.csv", wide,
                        "a,b\n1,2\n".getBytes(StandardCharsets.UTF_8)),
                "workorder", woId, 7L);
        assertEquals(wide.substring(0, 100), a.contentType());
        try (var c = TestEnv.dataSource().getConnection()) {
            String stored = EngineDb.querySingle(c,
                    "SELECT content_type FROM attachments WHERE"
                    + " attachment_id = ?", rs -> rs.getString(1),
                    a.attachmentId());
            assertEquals(100, stored.length(), "stored type fits the column");
        }
        assertEquals(1, service.list("workorder", woId).size());
    }

    @Test
    void entityLabelsResolveAcrossTheAllowlist() throws Exception {
        // customer/asset/part/vendor resolve without shop scoping
        AttachmentService.Attachment a = service.upload(
                pdf("cust.pdf", "x"), "customer", h.customerId(), 7L);
        assertFalse(a.entityLabel().isBlank());
        assertTrue(a.entityLabel().startsWith("TEST CUST"));
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
        TestEnv.closeAll(extraEnvs);
        extraEnvs.clear();
    }
}
