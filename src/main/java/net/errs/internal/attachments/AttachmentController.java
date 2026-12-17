package net.errs.internal.attachments;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.errs.common.security.DbUserDetailsService.AuthUser;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import net.errs.engine.ErrsException;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

/**
 * frmAttachmentManagerOneFile pages (round-8 lane): the "EZ Attachment
 * Manager" equivalent — attach files to a record, list the current
 * attachments, download, delete. Legacy was a startup/shell file-attach
 * dialog (corpus 8897-8935); ERRS scopes attachments per shop record
 * with local storage (see AttachmentService).
 */
@Controller
public class AttachmentController {

    private final AttachmentService attachments;
    private final ShopContext shop;

    public AttachmentController(AttachmentService attachments,
                                ShopContext shop) {
        this.attachments = attachments;
        this.shop = shop;
    }

    @GetMapping("/system/attachments")
    public String page(@RequestParam(required = false) String entityType,
                       @RequestParam(required = false) Long entityId,
                       Model model) {
        model.addAttribute("title", "Attachment Manager");
        model.addAttribute("shop", shop);
        model.addAttribute("entities",
                AttachmentService.entityChoices());
        model.addAttribute("entityType", entityType);
        model.addAttribute("entityId", entityId);
        model.addAttribute("rows", entityId == null || entityId <= 0
                ? attachments.listAll()
                : attachments.list(entityType == null ? "workorder"
                        : entityType, entityId));
        model.addAttribute("scoped", entityId != null && entityId > 0);
        return "internal/pages/system/attachments";
    }

    @PostMapping("/system/attachments")
    public String upload(
            @AuthenticationPrincipal AuthUser user,
            @RequestParam("file") MultipartFile file,
            @RequestParam String entityType,
            @RequestParam(name = "entityId") long entityId) {
        long userId = user == null ? 0 : user.userId();
        EngineAudit.bind(new EngineAudit.Actor(shop.shopId(), userId,
                "POST", "/system/attachments"));
        AttachmentService.Attachment a =
                attachments.upload(file, entityType, entityId, userId);
        return "redirect:/system/attachments?entityType=" + entityType
                + "&entityId=" + entityId + "&uploaded="
                + a.attachmentId();
    }

    @GetMapping("/system/attachments/{id}/file")
    public ResponseEntity<Resource> download(@PathVariable("id") long id) {
        Path file = attachments.file(id);
        byte[] body;
        try {
            body = Files.readAllBytes(file);
        } catch (java.io.IOException e) {
            throw new ErrsException.State(
                    "Attachment file could not be read.");
        }
        String name = file.getFileName().toString();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(name,
                                StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(body.length)
                .body(new ByteArrayResource(body));
    }

    @PostMapping("/system/attachments/{id}/delete")
    public String delete(@AuthenticationPrincipal AuthUser user,
                         @PathVariable("id") long id) {
        long userId = user == null ? 0 : user.userId();
        EngineAudit.bind(new EngineAudit.Actor(shop.shopId(), userId,
                "POST", "/system/attachments/" + id + "/delete"));
        attachments.delete(id, userId);
        return "redirect:/system/attachments?deleted=" + id;
    }
}
