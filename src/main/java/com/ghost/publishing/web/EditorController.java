package com.ghost.publishing.web;

import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.*;
import com.ghost.publishing.util.Web;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Controller
@RequestMapping("/editor")
@PreAuthorize("hasRole('EDITOR')")
public class EditorController {
    private static final String FILTER_KEY = "editor_registry";

    private final ManuscriptService manuscripts;
    private final ContractService contracts;
    private final ProjectService projects;
    private final UserService users;
    private final ArtistService artists;
    private final EditingService editing;
    private final ProductionService production;
    private final LayoutService layouts;
    private final EventService events;

    public EditorController(ManuscriptService manuscripts, ContractService contracts, ProjectService projects, UserService users,
                            ArtistService artists, EditingService editing, ProductionService production,
                            LayoutService layouts, EventService events) {
        this.layouts = layouts;
        this.events = events;
        this.manuscripts = manuscripts;
        this.contracts = contracts;
        this.projects = projects;
        this.users = users;
        this.artists = artists;
        this.editing = editing;
        this.production = production;
    }

    // ---------- реестр рукописей: быстрые фильтры, сохранённый фильтр, сортировка, страницы ----------
    @GetMapping
    public String registry(@RequestParam(required = false) String status, @RequestParam(required = false) Long genre,
                           @RequestParam(required = false) Long style,
                           @RequestParam(required = false) String q, @RequestParam(defaultValue = "date") String sort,
                           @RequestParam(defaultValue = "desc") String dir, @RequestParam(defaultValue = "1") int page,
                           @AuthenticationPrincipal GhostUser me, HttpServletRequest req, Model m) {
        if (req.getParameterMap().isEmpty()) {
            String saved = users.savedFilter(me.getId(), FILTER_KEY);
            if (saved != null && !saved.isBlank()) return "redirect:/editor?" + saved;
        }
        int size = users.settings(me.getId()).pageSize();
        boolean desc = !"asc".equals(dir);
        m.addAttribute("pg", manuscripts.registry(status, genre, style, q, sort, desc, Math.max(1, page), size));
        m.addAttribute("genres", manuscripts.genres());
        m.addAttribute("styles", manuscripts.styles());
        m.addAttribute("style", style);
        m.addAttribute("counts", manuscripts.countsByStatus());
        m.addAttribute("status", status);
        m.addAttribute("genre", genre);
        m.addAttribute("q", q);
        m.addAttribute("sort", sort);
        m.addAttribute("dir", dir);
        m.addAttribute("qs", Web.qs("status", status, "genre", genre, "style", style, "q", q, "sort", sort, "dir", dir));
        return "editor/registry";
    }

    @PostMapping("/filter")
    public String saveFilter(@RequestParam(required = false) String status, @RequestParam(required = false) Long genre,
                             @RequestParam(required = false) Long style, @RequestParam(required = false) String q, @RequestParam(required = false) String sort,
                             @RequestParam(required = false) String dir, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        users.saveFilter(me.getId(), FILTER_KEY, Web.qs("status", status, "genre", genre, "style", style, "q", q, "sort", sort, "dir", dir));
        ra.addFlashAttribute("ok", "Фильтр сохранён как фильтр по умолчанию");
        return "redirect:/editor?" + Web.qs("status", status, "genre", genre, "style", style, "q", q, "sort", sort, "dir", dir) + "&saved=1";
    }

    @GetMapping("/manuscripts/{id}")
    public String view(@PathVariable long id, Model m) {
        var ms = manuscripts.get(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        m.addAttribute("m", ms);
        m.addAttribute("messages", manuscripts.messages(id));
        m.addAttribute("contract", contracts.forManuscript(id).orElse(null));
        m.addAttribute("books", projects.booksOfAuthor(ms.authorId()));
        return "editor/manuscript";
    }

    @PostMapping("/manuscripts/{id}/review")
    public String review(@PathVariable long id, @RequestParam String decision, @RequestParam(defaultValue = "detail") String back,
                         @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        try {
            manuscripts.review(id, me.getId(), "approve".equals(decision));
            ra.addFlashAttribute("ok", "approve".equals(decision) ? "Рукопись принята. Теперь можно подготовить договор." : "Рукопись отклонена");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "registry".equals(back) ? "redirect:/editor" : "redirect:/editor/manuscripts/" + id;
    }

    @PostMapping("/manuscripts/{id}/messages")
    public String message(@PathVariable long id, @RequestParam String body, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        try {
            manuscripts.post(id, me.getId(), body);
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/manuscripts/" + id + "#chat";
    }

    @PostMapping("/manuscripts/{id}/contract")
    public String contract(@PathVariable long id, @RequestParam BigDecimal price, @RequestParam String conditions,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
                           @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        try {
            contracts.createForManuscript(me.getId(), id, price, conditions, end);
            ra.addFlashAttribute("ok", "Договор оформлен и отправлен автору на подпись");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/manuscripts/" + id;
    }

    // ---------- проекты в работе ----------
    @GetMapping("/projects")
    public String projects(@AuthenticationPrincipal GhostUser me, Model m) {
        m.addAttribute("items", projects.forEditor(me.getId()));
        m.addAttribute("litEditors", users.byRole("LIT_EDITOR"));
        return "editor/projects";
    }

    @PostMapping("/projects/{id}/assign")
    public String assign(@PathVariable long id, @RequestParam long litEditorId, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        try {
            projects.assignLiteraryEditor(id, me.getId(), litEditorId);
            ra.addFlashAttribute("ok", "Литературный редактор назначен");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects";
    }

    // ---------- хаб проекта: редактура, иллюстрации, макет, передача в производство ----------
    private ProjectService.Detail own(long id, GhostUser me) {
        var d = projects.detail(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (d.editorId() != me.getId()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return d;
    }

    @GetMapping("/projects/{id}")
    public String hub(@PathVariable long id, @AuthenticationPrincipal GhostUser me, Model m) {
        var d = own(id, me);
        var layout = layouts.byProject(id).orElse(null);
        m.addAttribute("p", d);
        m.addAttribute("chapters", editing.chapters(d.manuscriptId()));
        m.addAttribute("history", editing.history(d.manuscriptId()));
        m.addAttribute("ills", artists.illustrationsForProject(id));
        m.addAttribute("artistsOnProject", projects.projectArtists(id));
        m.addAttribute("allArtists", artists.artists());
        m.addAttribute("artistContracts", contracts.forProject(id));
        m.addAttribute("litEditors", users.byRole("LIT_EDITOR"));
        m.addAttribute("layout", layout);
        m.addAttribute("editions", production.editionsOfProject(id));
        return "editor/project";
    }

    @PostMapping("/projects/{id}/artists")
    public String assignArtist(@PathVariable long id, @RequestParam long artistId, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            projects.assignArtist(id, me.getId(), artistId);
            ra.addFlashAttribute("ok", "Художник назначен на проект. Теперь оформите с ним договор.");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id;
    }

    @PostMapping("/projects/{id}/artist-contract")
    public String artistContract(@PathVariable long id, @RequestParam long artistId, @RequestParam BigDecimal price,
                                 @RequestParam String conditions,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
                                 @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            contracts.createForArtist(me.getId(), id, artistId, price, conditions, end);
            ra.addFlashAttribute("ok", "Договор отправлен художнику на подпись");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id;
    }

    @PostMapping("/projects/{id}/chapters/{cid}/approve")
    public String approveChapter(@PathVariable long id, @PathVariable long cid, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            editing.approveChapter(cid, me.getId());
            ra.addFlashAttribute("ok", "Глава согласована и закрыта для правок");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id + "#chapters";
    }

    @PostMapping("/projects/{id}/chapters/approve-all")
    public String approveAll(@PathVariable long id, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            ra.addFlashAttribute("ok", "Согласовано глав: " + editing.approveAll(id, me.getId()));
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id + "#chapters";
    }

    @PostMapping("/projects/{id}/illustrations/{iid}/review")
    public String reviewIllustration(@PathVariable long id, @PathVariable long iid, @RequestParam String decision,
                                     @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            artists.review(iid, me.getId(), "approve".equals(decision));
            ra.addFlashAttribute("ok", "approve".equals(decision) ? "Иллюстрация согласована" : "Иллюстрация возвращена художнику");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id + "#ills";
    }

    @PostMapping("/projects/{id}/to-production")
    public String toProduction(@PathVariable long id, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            projects.sendToProduction(id, me.getId());
            ra.addFlashAttribute("ok", "Материалы переданы в производство");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id;
    }

    // ---------- макет-конструктор ----------
    @GetMapping("/projects/{id}/layout")
    public String layoutPage(@PathVariable long id, @AuthenticationPrincipal GhostUser me, Model m) {
        var d = own(id, me);
        var layout = layouts.byProject(id).orElse(null);
        m.addAttribute("p", d);
        m.addAttribute("formats", layouts.formats());
        m.addAttribute("layout", layout);
        if (layout != null) {
            var blocks = layouts.blocks(layout.id());
            var chapters = editing.chapters(d.manuscriptId());
            var ills = artists.illustrationsForProject(id).stream().filter(i -> "approved".equals(i.status())).toList();
            var placed = new java.util.HashSet<Long>();
            blocks.forEach(b -> { if (b.chapterId() != null) placed.add(b.chapterId()); });
            m.addAttribute("blocks", blocks);
            m.addAttribute("chapters", chapters.stream().filter(c -> "approved".equals(c.status())).toList());
            m.addAttribute("unplaced", chapters.stream().filter(c -> !placed.contains(c.id())).toList());
            m.addAttribute("covers", ills.stream().filter(i -> "cover".equals(i.purpose())).toList());
            m.addAttribute("inner", ills.stream().filter(i -> "inner".equals(i.purpose())).toList());
            m.addAttribute("estimate", LayoutService.estimatePages(blocks));
        }
        return "editor/layout";
    }

    @PostMapping("/projects/{id}/layout")
    public String createLayout(@PathVariable long id, @RequestParam long formatId, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            layouts.create(id, me.getId(), formatId);
            ra.addFlashAttribute("ok", "Макет создан. Выберите обложку и расставьте текст и иллюстрации.");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id + "/layout";
    }

    @PostMapping("/projects/{id}/layout/format")
    public String setFormat(@PathVariable long id, @RequestParam long layoutId, @RequestParam long formatId,
                            @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            layouts.setFormat(layoutId, me.getId(), formatId);
            ra.addFlashAttribute("ok", "Формат изменён");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id + "/layout";
    }

    @PostMapping("/projects/{id}/layout/cover")
    public String setCover(@PathVariable long id, @RequestParam long layoutId, @RequestParam long illustrationId,
                           @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            layouts.setCover(layoutId, me.getId(), illustrationId);
            ra.addFlashAttribute("ok", "Обложка выбрана");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id + "/layout";
    }

    @PostMapping("/projects/{id}/layout/blocks")
    public String addBlock(@PathVariable long id, @RequestParam long layoutId, @RequestParam(required = false) Long chapterId,
                           @RequestParam(required = false) Long illustrationId, @RequestParam(defaultValue = "top") String imagePosition,
                           @RequestParam(required = false) String note, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            layouts.addBlock(layoutId, me.getId(), chapterId, illustrationId, imagePosition, note);
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id + "/layout#blocks";
    }

    @PostMapping("/projects/{id}/layout/blocks/{bid}/delete")
    public String removeBlock(@PathVariable long id, @PathVariable long bid, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            layouts.removeBlock(bid, me.getId());
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id + "/layout#blocks";
    }

    @PostMapping("/projects/{id}/layout/blocks/{bid}/move")
    public String moveBlock(@PathVariable long id, @PathVariable long bid, @RequestParam int dir,
                            @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            layouts.moveBlock(bid, me.getId(), dir < 0 ? -1 : 1);
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id + "/layout#blocks";
    }

    @PostMapping("/projects/{id}/layout/approve")
    public String approveLayout(@PathVariable long id, @RequestParam long layoutId, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            layouts.approve(layoutId, me.getId());
            ra.addFlashAttribute("ok", "Макет утверждён — теперь можно планировать тираж");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id + "/layout";
    }

    @GetMapping("/layouts/{lid}/pdf")
    public ResponseEntity<byte[]> layoutPdf(@PathVariable long lid, @AuthenticationPrincipal GhostUser me, HttpServletRequest req) {
        if (!layouts.ownedByEditor(lid, me.getId())) {
            events.audit(me.getId(), "ACCESS_DENIED", "layouts", lid, req.getRequestURI(), Web.ip(req), Web.ua(req));
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var layout = layouts.byId(lid).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        byte[] data = layouts.pdf(lid);
        events.audit(me.getId(), "EXPORT", "layouts", lid, "pdf", Web.ip(req), Web.ua(req));
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + layouts.pdfFileName(layout) + "\"")
                .contentType(MediaType.APPLICATION_PDF).body(data);
    }

    // ---------- тираж: типография, материалы, число экземпляров ----------
    @GetMapping("/projects/{id}/edition")
    public String editionPage(@PathVariable long id, @RequestParam(required = false) Long printing,
                              @RequestParam(required = false) Integer copies, @AuthenticationPrincipal GhostUser me, Model m) {
        var d = own(id, me);
        var layout = layouts.byProject(id).orElse(null);
        m.addAttribute("p", d);
        m.addAttribute("layout", layout);
        if (layout != null && "approved".equals(layout.status())) {
            m.addAttribute("prices", production.pricesForFormat(layout.formatId()));
            m.addAttribute("materials", production.materials());
            m.addAttribute("editions", production.editionsOfLayout(layout.id()));
            if (printing != null && copies != null) {
                m.addAttribute("selPrinting", printing);
                m.addAttribute("selCopies", copies);
                try {
                    m.addAttribute("cost", production.calcCost(layout.id(), printing, copies));
                } catch (Exception e) {
                    m.addAttribute("err", Web.err(e));
                }
            }
        }
        return "editor/edition";
    }

    @PostMapping("/projects/{id}/edition")
    public String createEdition(@PathVariable long id, @RequestParam long layoutId, @RequestParam long printing, @RequestParam int copies,
                                @RequestParam(required = false) List<Long> material, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            production.createEdition(layoutId, me.getId(), printing, copies, material);
            ra.addFlashAttribute("ok", "Тираж запланирован, стоимость рассчитана");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id + "/edition";
    }

    @PostMapping("/projects/{id}/edition/{eid}/delete")
    public String deleteEdition(@PathVariable long id, @PathVariable long eid, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            production.deleteEdition(eid, me.getId());
            ra.addFlashAttribute("ok", "Тираж удалён");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/editor/projects/" + id + "/edition";
    }

    // ---------- галерея работ художников («сток») ----------
    @GetMapping("/gallery")
    public String gallery(@RequestParam(required = false) Long style, @RequestParam(required = false) Long artist,
                          @RequestParam(defaultValue = "1") int page, @AuthenticationPrincipal GhostUser me, Model m) {
        int size = Math.max(12, users.settings(me.getId()).pageSize());
        m.addAttribute("pg", artists.gallery(style, artist, Math.max(1, page), size));
        m.addAttribute("styleCounts", artists.styleCounts());
        m.addAttribute("artistList", artists.artists());
        m.addAttribute("style", style);
        m.addAttribute("artist", artist);
        m.addAttribute("qs", Web.qs("style", style, "artist", artist));
        return "editor/gallery";
    }

    // ---------- портфолио художников ----------
    @GetMapping("/artists")
    public String artistList(Model m) {
        m.addAttribute("items", artists.artists());
        return "editor/artists";
    }

    @GetMapping("/artists/{id}")
    public String portfolio(@PathVariable long id, Model m) {
        m.addAttribute("a", artists.artist(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
        m.addAttribute("items", artists.portfolio(id));
        return "editor/portfolio";
    }
}
