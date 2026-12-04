package com.ghost.publishing.web;

import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.ContractService;
import com.ghost.publishing.service.FinanceService;
import com.ghost.publishing.service.EventService;
import com.ghost.publishing.service.ManuscriptService;
import com.ghost.publishing.service.ManuscriptService.Manuscript;
import com.ghost.publishing.service.ProjectService;
import com.ghost.publishing.util.Web;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.nio.charset.StandardCharsets;

@Controller
@RequestMapping("/author")
@PreAuthorize("hasRole('AUTHOR')")
public class AuthorController {
    private final ManuscriptService manuscripts;
    private final ContractService contracts;
    private final EventService events;
    private final ProjectService projects;
    private final FinanceService finance;

    public AuthorController(ManuscriptService manuscripts, ContractService contracts, EventService events, ProjectService projects,
                            FinanceService finance) {
        this.finance = finance;
        this.manuscripts = manuscripts;
        this.contracts = contracts;
        this.events = events;
        this.projects = projects;
    }

    @GetMapping("/books")
    public String books(@AuthenticationPrincipal GhostUser me, Model m) {
        m.addAttribute("items", projects.booksOfAuthor(me.getId()));
        return "author/books";
    }

    @GetMapping
    public String home(@AuthenticationPrincipal GhostUser me, Model m) {
        m.addAttribute("items", manuscripts.byAuthor(me.getId()));
        m.addAttribute("pendingContracts", contracts.forParty(me.getId()).stream().filter(c -> "pending".equals(c.status())).count());
        return "author/home";
    }

    @GetMapping("/manuscripts/new")
    public String form(Model m) {
        m.addAttribute("genres", manuscripts.genres());
        m.addAttribute("styles", manuscripts.styles());
        return "author/upload";
    }

    @PostMapping("/manuscripts")
    public String create(@AuthenticationPrincipal GhostUser me, @RequestParam String title, @RequestParam long genreId,
                         @RequestParam(required = false) Long styleId,
                         @RequestParam(required = false) String text, @RequestParam(required = false) MultipartFile file,
                         RedirectAttributes ra) {
        try {
            String body = text;
            if (file != null && !file.isEmpty()) {
                String fn = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
                if (!fn.endsWith(".txt") && !fn.endsWith(".md")) throw new IllegalArgumentException("Допустимы файлы .txt и .md");
                body = new String(file.getBytes(), StandardCharsets.UTF_8);
            }
            long id = manuscripts.create(me.getId(), title, genreId, styleId, body);
            ra.addFlashAttribute("ok", "Рукопись загружена и передана редактору");
            return "redirect:/author/manuscripts/" + id;
        } catch (Exception e) {
            ra.addFlashAttribute("err", e instanceof java.io.IOException ? "Не удалось прочитать файл" : Web.err(e));
            return "redirect:/author/manuscripts/new";
        }
    }

    /** Чужие рукописи не показываем: ответ 404, попытка пишется в аудит. */
    private Manuscript own(long id, GhostUser me, HttpServletRequest req) {
        Manuscript m = manuscripts.get(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (m.authorId() != me.getId()) {
            events.audit(me.getId(), "ACCESS_DENIED", "manuscripts", id, req.getRequestURI(), Web.ip(req), Web.ua(req));
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return m;
    }

    @GetMapping("/manuscripts/{id}")
    public String view(@PathVariable long id, @AuthenticationPrincipal GhostUser me, HttpServletRequest req, Model m) {
        m.addAttribute("m", own(id, me, req));
        m.addAttribute("messages", manuscripts.messages(id));
        m.addAttribute("contract", contracts.forManuscript(id).orElse(null));
        return "author/manuscript";
    }

    @PostMapping("/manuscripts/{id}/delete")
    public String delete(@PathVariable long id, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        try {
            manuscripts.delete(id, me.getId());
            ra.addFlashAttribute("ok", "Рукопись удалена");
            return "redirect:/author";
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
            return "redirect:/author/manuscripts/" + id;
        }
    }

    @PostMapping("/manuscripts/{id}/messages")
    public String message(@PathVariable long id, @RequestParam String body, @AuthenticationPrincipal GhostUser me,
                          HttpServletRequest req, RedirectAttributes ra) {
        own(id, me, req);
        try {
            manuscripts.post(id, me.getId(), body);
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/author/manuscripts/" + id + "#chat";
    }

    @GetMapping("/contracts")
    public String contracts(@AuthenticationPrincipal GhostUser me, Model m) {
        m.addAttribute("items", contracts.forParty(me.getId()));
        m.addAttribute("paid", finance.paidByContract(me.getId()));
        m.addAttribute("payments", finance.paymentsOfParty(me.getId()));
        return "author/contracts";
    }

    @PostMapping("/contracts/{id}/sign")
    public String sign(@PathVariable long id, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        try {
            contracts.sign(id, me.getId());
            ra.addFlashAttribute("ok", "Договор подписан. Рукопись передана в работу — создан проект.");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/author/contracts";
    }
}
