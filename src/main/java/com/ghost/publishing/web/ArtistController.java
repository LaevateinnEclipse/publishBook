package com.ghost.publishing.web;

import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.ArtistService;
import com.ghost.publishing.service.ContractService;
import com.ghost.publishing.service.FinanceService;
import com.ghost.publishing.service.FileStorage;
import com.ghost.publishing.util.Web;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Controller
@RequestMapping("/artist")
@PreAuthorize("hasRole('ARTIST')")
public class ArtistController {
    private final ArtistService artists;
    private final ContractService contracts;
    private final FileStorage files;
    private final FinanceService finance;

    public ArtistController(ArtistService artists, ContractService contracts, FileStorage files, FinanceService finance) {
        this.finance = finance;
        this.artists = artists;
        this.contracts = contracts;
        this.files = files;
    }

    @GetMapping
    public String portfolio(@AuthenticationPrincipal GhostUser me, Model m) {
        m.addAttribute("items", artists.portfolio(me.getId()));
        m.addAttribute("styles", artists.styles());
        return "artist/portfolio";
    }

    @PostMapping("/portfolio")
    public String add(@AuthenticationPrincipal GhostUser me, @RequestParam String name, @RequestParam long styleId,
                      @RequestParam MultipartFile file, RedirectAttributes ra) {
        String path = null;
        try {
            path = files.saveImage(file, "portfolio");
            artists.addPortfolio(me.getId(), name, styleId, path);
            ra.addFlashAttribute("ok", "Работа добавлена в портфолио");
        } catch (Exception e) {
            if (path != null) files.deleteQuietly(path);
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/artist";
    }

    @PostMapping("/portfolio/{id}/delete")
    public String delete(@PathVariable long id, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        try {
            files.deleteQuietly(artists.deletePortfolio(id, me.getId()));
            ra.addFlashAttribute("ok", "Работа удалена из портфолио");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/artist";
    }

    @GetMapping("/projects")
    public String projects(@AuthenticationPrincipal GhostUser me, Model m) {
        List<ArtistService.Task> tasks = artists.tasks(me.getId());
        Map<Long, List<ArtistService.Illustration>> ills = new LinkedHashMap<>();
        for (var t : tasks) ills.put(t.projectId(), artists.illustrationsOf(me.getId(), t.projectId()));
        m.addAttribute("tasks", tasks);
        m.addAttribute("ills", ills);
        return "artist/projects";
    }

    @PostMapping("/projects/{pid}/illustrations")
    public String upload(@PathVariable long pid, @RequestParam String purpose, @RequestParam MultipartFile file,
                         @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        String path = null;
        try {
            path = files.saveImage(file, "illustrations");
            artists.addIllustration(me.getId(), pid, purpose, path);
            ra.addFlashAttribute("ok", "Иллюстрация загружена и отправлена редактору на согласование");
        } catch (Exception e) {
            if (path != null) files.deleteQuietly(path);
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/artist/projects";
    }

    /** Замена файла: старая версия остаётся в истории (файл не удаляется с диска). */
    @PostMapping("/illustrations/{id}/replace")
    public String replace(@PathVariable long id, @RequestParam MultipartFile file, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        String path = null;
        try {
            path = files.saveImage(file, "illustrations");
            artists.replaceIllustration(id, me.getId(), path);
            ra.addFlashAttribute("ok", "Новая версия загружена, предыдущая сохранена в истории");
        } catch (Exception e) {
            if (path != null) files.deleteQuietly(path);
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/artist/projects";
    }

    @GetMapping("/contracts")
    public String contracts(@AuthenticationPrincipal GhostUser me, Model m) {
        m.addAttribute("items", contracts.forParty(me.getId()));
        m.addAttribute("paid", finance.paidByContract(me.getId()));
        m.addAttribute("payments", finance.paymentsOfParty(me.getId()));
        return "artist/contracts";
    }

    @PostMapping("/contracts/{id}/sign")
    public String sign(@PathVariable long id, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        try {
            contracts.sign(id, me.getId());
            ra.addFlashAttribute("ok", "Договор подписан");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/artist/contracts";
    }
}
