package net.errs.internal.util.bookshelf;

import net.errs.engine.ErrsException;
import net.errs.internal.util.bookshelf.dto.BookDTO;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@Controller
@RequestMapping("/internal/util/books")
public class BookshelfController {

    private final BookshelfService bookshelfService;

    public BookshelfController(BookshelfService bookshelfService) {
        this.bookshelfService = bookshelfService;
    }

    @GetMapping
    public String browseBooks(@RequestParam(defaultValue = "") String path,
                              @RequestParam(name = "q", required = false) String query,
                              Model model) {
        boolean hasQuery = query != null && !query.isBlank();

        // Serve through the shared layout: the page is a bare
        // fragment, and without the layout it loads neither htmx
        // (the search box's hx-* attributes were inert) nor the
        // Tailwind runtime (its utility classes went unstyled).
        model.addAttribute("header", "internal/fragments/header");
        model.addAttribute("content",
                "internal/pages/system/util/bookshelf/menu :: content");
        model.addAttribute("footer", "internal/fragments/footer");
        model.addAttribute("title", "Bookshelf");

        // A browsing path that escapes the bookshelf root is bad
        // input (400), never an Invariant 500 — the same contract
        // the file route already carries (QA-probe D1).
        String parentPath;
        List<BookDTO> items;
        try {
            parentPath = bookshelfService.parentPath(path);
            items = bookshelfService.listFolder(path);
        } catch (IllegalArgumentException e) {
            throw new ErrsException.Validation(e.getMessage());
        }

        model.addAttribute("currentPath", path);
        model.addAttribute("parentPath", parentPath);
        model.addAttribute("items", items);
        model.addAttribute("searchQuery", hasQuery ? query : "");
        model.addAttribute("searchResults", hasQuery ? bookshelfService.search(query) : List.of());
        return "internal/layout/base";
    }
}
