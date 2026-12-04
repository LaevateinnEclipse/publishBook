package com.ghost.publishing.web;

import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.EventService;
import com.ghost.publishing.service.LayoutService;
import com.ghost.publishing.service.ProductionService;
import com.ghost.publishing.service.ProjectService;
import com.ghost.publishing.util.Web;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** Менеджер производства: скачать макет, подтвердить начало производства, подтвердить завершение и проверку качества. */
@Controller
@RequestMapping("/production")
@PreAuthorize("hasRole('PRODUCTION')")
public class ProductionController {
    private final ProductionService production;
    private final ProjectService projects;
    private final LayoutService layouts;
    private final EventService events;

    public ProductionController(ProductionService production, ProjectService projects, LayoutService layouts, EventService events) {
        this.production = production;
        this.projects = projects;
        this.layouts = layouts;
        this.events = events;
    }

    @GetMapping
    public String home(Model m) {
        m.addAttribute("items", production.projects());
        return "production/home";
    }

    /** Карточка проекта: состав макета, скачивание макета, тиражи и действия по ним. */
    @GetMapping("/projects/{id}")
    public String project(@PathVariable long id, Model m) {
        var p = projects.detail(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if ("editing".equals(p.status())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);   // ещё не передан в производство
        var layout = layouts.byProject(id).orElse(null);
        m.addAttribute("p", p);
        m.addAttribute("layout", layout);
        if (layout != null) m.addAttribute("blocks", layouts.blocks(layout.id()));
        m.addAttribute("editions", production.editionsOfProject(id));
        return "production/project";
    }

    @GetMapping("/layouts/{lid}/pdf")
    public ResponseEntity<byte[]> layoutPdf(@PathVariable long lid, @AuthenticationPrincipal GhostUser me, HttpServletRequest req) {
        if (!layouts.visibleToProduction(lid)) {
            events.audit(me.getId(), "ACCESS_DENIED", "layouts", lid, req.getRequestURI(), Web.ip(req), Web.ua(req));
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var layout = layouts.byId(lid).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        byte[] data = layouts.pdf(lid);
        events.audit(me.getId(), "EXPORT", "layouts", lid, "pdf", Web.ip(req), Web.ua(req));
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + layouts.pdfFileName(layout) + "\"")
                .contentType(MediaType.APPLICATION_PDF).body(data);
    }

    @GetMapping("/editions")
    public String editions(Model m) {
        m.addAttribute("items", production.editions());
        return "production/editions";
    }

    private String back(Long project) {
        return project == null ? "redirect:/production/editions" : "redirect:/production/projects/" + project;
    }

    @PostMapping("/editions/{id}/start")
    public String start(@PathVariable long id, @RequestParam(required = false) Long project, RedirectAttributes ra) {
        try {
            production.start(id);
            ra.addFlashAttribute("ok", "Начало производства подтверждено");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return back(project);
    }

    @PostMapping("/editions/{id}/finish")
    public String finish(@PathVariable long id, @RequestParam(required = false) Long project,
                         @RequestParam(defaultValue = "false") boolean quality, RedirectAttributes ra) {
        try {
            production.finish(id, quality);
            ra.addFlashAttribute("ok", "Тираж завершён, качество проверено. Книга добавлена в произведения автора");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return back(project);
    }

    @GetMapping("/editions/{id}/order")
    public String order(@PathVariable long id, Model m) {
        m.addAttribute("e", production.edition(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
        return "production/order";
    }

    @GetMapping("/stock")
    public String stock(Model m) {
        m.addAttribute("prices", production.priceList());
        return "production/stock";
    }
}
