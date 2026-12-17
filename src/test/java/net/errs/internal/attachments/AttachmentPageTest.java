package net.errs.internal.attachments;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Page-level coverage for the frmAttachmentManagerOneFile surface
 *  (MockMvc: page render, multipart upload, byte-exact download,
 *  delete). Service-level proof lives in AttachmentTest. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class AttachmentPageTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    ShopContext shop;
    @Autowired
    AttachmentService attachments;

    private final List<Long> woIds = new ArrayList<>();
    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> attachmentIds = new ArrayList<>();
    private long auditFloor;

    @org.junit.jupiter.api.BeforeEach
    void captureAuditFloor() throws Exception {
        auditFloor = queryLong("SELECT COALESCE(MAX(event_id), 0)"
                + " FROM errs_audit_events");
    }

    @AfterEach
    void cleanUp() throws Exception {
        // upload/delete audit rows belong to this run only
        exec("DELETE FROM errs_audit_events WHERE event_id > ?",
                auditFloor);
        for (Long id : attachmentIds) {
            try {
                attachments.delete(id, 0);
            } catch (net.errs.engine.ErrsException.NotFound e) {
                // already gone
            }
        }
        for (Long id : woIds) {
            exec("DELETE FROM attachments WHERE shop_id = ? AND"
                    + " entity_type = 'workorder' AND entity_id = ?",
                    shop.shopId(), id);
            exec("DELETE FROM work_orders WHERE work_order_id = ?", id);
        }
        for (Long id : custIds) {
            exec("DELETE FROM customers WHERE customer_id = ?", id);
        }
    }

    private void exec(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ps.executeUpdate();
        }
    }

    private long queryLong(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private long plantWo() throws Exception {
        if (custIds.isEmpty()) {
            exec("INSERT INTO customers (customer_kind, company_name,"
                    + " created_at, updated_at) VALUES ('business',"
                    + " 'R8 Attachment Fixtures', NOW(6), NOW(6))");
            custIds.add(queryLong("SELECT MAX(customer_id) FROM customers"));
        }
        exec("INSERT INTO work_orders (work_order_number, shop_id,"
                + " customer_id, status, created_at, updated_at)"
                + " VALUES ('T8A1', ?, ?, 'open', NOW(6), NOW(6))",
                shop.shopId(), custIds.getFirst());
        long woId = queryLong("SELECT MAX(work_order_id) FROM work_orders"
                + " WHERE work_order_number = 'T8A1' AND shop_id = ?",
                shop.shopId());
        woIds.add(woId);
        return woId;
    }

    @Test
    void pageRendersAndUploadsDownloadsDeletes() throws Exception {
        long woId = plantWo();
        mvc.perform(get("/system/attachments"))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("Attachment Manager")));
        mvc.perform(get("/system/attachments")
                        .param("entityType", "workorder")
                        .param("entityId", String.valueOf(woId)))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("Attach File(s) to Record")));

        byte[] payload = "R8 attachment bytes".getBytes(StandardCharsets.UTF_8);
        String html = mvc.perform(multipart("/system/attachments")
                        .file(new MockMultipartFile("file", "proof.txt",
                                "text/plain", payload))
                        .param("entityType", "workorder")
                        .param("entityId", String.valueOf(woId)))
                .andExpect(status().is3xxRedirection())
                .andExpect(result -> assertTrue(
                        result.getResponse().getRedirectedUrl()
                                .contains("uploaded="),
                        result.getResponse().getRedirectedUrl()))
                .andReturn().getResponse().getRedirectedUrl();
        long id = Long.parseLong(html.substring(
                html.lastIndexOf('=') + 1));
        attachmentIds.add(id);

        // the listing shows the attachment for the record
        mvc.perform(get("/system/attachments")
                        .param("entityType", "workorder")
                        .param("entityId", String.valueOf(woId)))
                .andExpect(content().string(containsString("proof.txt")));

        // byte-exact download
        byte[] downloaded = mvc.perform(get(
                        "/system/attachments/" + id + "/file"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(
                        org.springframework.http.MediaType
                                .APPLICATION_OCTET_STREAM))
                .andReturn().getResponse().getContentAsByteArray();
        assertArrayEquals(payload, downloaded);

        // delete removes row + bytes
        mvc.perform(post("/system/attachments/" + id + "/delete"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/system/attachments?deleted=" + id));
        assertEquals(0, attachments.list("workorder", woId).size());
        attachmentIds.remove(id);
    }

    @Test
    void badUploadIsRejectedAtTheEdge() throws Exception {
        long woId = plantWo();
        mvc.perform(multipart("/system/attachments")
                        .file(new MockMultipartFile("file", "tool.exe",
                                "application/octet-stream", new byte[]{1}))
                        .param("entityType", "workorder")
                        .param("entityId", String.valueOf(woId)))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart("/system/attachments")
                        .file(new MockMultipartFile("file", "x.pdf",
                                "application/pdf", new byte[]{1}))
                        .param("entityType", "mystery")
                        .param("entityId", String.valueOf(woId)))
                .andExpect(status().isBadRequest());
    }
}
