package net.errs.internal.workorder;

import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Standard recommendations library pages (legacy frmStrdRec /
 *  frmStrdRecQL, corpus 29451-29520). Opened from the WO detail
 *  recommendations panel; the library maintenance datasheet (list +
 *  add + edit + delete) plus the search box standing in for the
 *  frmStrdRecQL convenience query (no form definition in the corpus). */
@Controller
public class StandardRecommendationsController {

    private final StandardRecommendationsService library;

    public StandardRecommendationsController(
            StandardRecommendationsService library) {
        this.library = library;
    }

    @GetMapping("/workorders/standard-recommendations")
    public String list(@RequestParam(required = false) String q,
                       Model model) {
        model.addAttribute("rows", library.list(q));
        model.addAttribute("q", q == null ? "" : q.trim());
        model.addAttribute("title", "Standard Recommendations");
        return "internal/pages/workorder/standard-recommendations";
    }

    @PostMapping("/workorders/standard-recommendations")
    public String create(@RequestParam Map<String, String> form) {
        library.create(form);
        return "redirect:/workorders/standard-recommendations";
    }

    @PostMapping("/workorders/standard-recommendations/{id}")
    public String update(@PathVariable long id,
                         @RequestParam Map<String, String> form) {
        library.update(id, form);
        return "redirect:/workorders/standard-recommendations";
    }

    @PostMapping("/workorders/standard-recommendations/{id}/delete")
    public String delete(@PathVariable long id) {
        library.delete(id);
        return "redirect:/workorders/standard-recommendations";
    }
}
