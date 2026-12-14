package net.errs.internal.util.bookshelf;

import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.nio.file.Files;
import java.nio.file.Path;


@RequestMapping("/internal")
@Controller
public class BookController {

    private final BookshelfService bookshelfService;

    public BookController(BookshelfService bookshelfService) {
        this.bookshelfService = bookshelfService;
    }

    @GetMapping("/util/books/file")
    public ResponseEntity<Resource> serveFile(@RequestParam String path) {
        Path file;
        try {
            file = bookshelfService.resolveFile(path);
        } catch (java.nio.file.NoSuchFileException e) {
            throw new net.errs.engine.ErrsException.NotFound(
                    "book file not found: " + path);
        } catch (IllegalArgumentException e) {
            throw new net.errs.engine.ErrsException.Validation(
                    e.getMessage());
        } catch (java.io.IOException e) {
            throw new net.errs.engine.ErrsException.Invariant(
                    "book file failed: " + path, e);
        }

        Resource resource;
        try {
            resource = new UrlResource(file.toUri());
        } catch (java.net.MalformedURLException e) {
            throw new net.errs.engine.ErrsException.Invariant(
                    "book file failed: " + path, e);
        }
        String contentType;
        try {
            contentType = Files.probeContentType(file);
        } catch (java.io.IOException e) {
            contentType = null;
        }
        if (contentType == null) {
            contentType = MediaType.APPLICATION_OCTET_STREAM_VALUE;
        }

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + file.getFileName() + "\"")
                .contentType(MediaType.parseMediaType(contentType))
                .body(resource);
    }
}