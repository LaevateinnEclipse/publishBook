package com.ghost.publishing.web;

import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.EditingService;
import com.ghost.publishing.service.ManuscriptService;
import com.ghost.publishing.service.ProjectService;
import com.ghost.publishing.util.Web;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/literary")
@PreAuthorize("hasRole('LIT_EDITOR')")
public class LiteraryController {
    private final ProjectService projects;
    private final EditingService editing;
    private final ManuscriptService manuscripts;

    public LiteraryController(ProjectService projects, EditingService editing, ManuscriptService manuscripts) {
        this.projects = projects;
        this.editing = editing;
        this.manuscripts = manuscripts;
    }

    @GetMapping
    public String home(@AuthenticationPrincipal GhostUser me, Model m) {
        m.addAttribute("items", projects.forLit(me.getId()));
        return "literary/home";
    }

    private ProjectService.Detail own(long id, GhostUser me) {
        var d = projects.detail(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (d.litEditorId() == null || d.litEditorId() != me.getId()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return d;
    }

    @GetMapping("/projects/{id}")
    public String project(@PathVariable long id, @AuthenticationPrincipal GhostUser me, Model m) {
        var d = own(id, me);
        m.addAttribute("p", d);
        m.addAttribute("text", manuscripts.get(d.manuscriptId()).orElseThrow().text());
        m.addAttribute("chapters", editing.chapters(d.manuscriptId()));
        m.addAttribute("history", editing.history(d.manuscriptId()));
        return "literary/project";
    }

    @PostMapping("/projects/{id}/text")
    public String saveText(@PathVariable long id, @RequestParam String text, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            ra.addFlashAttribute("ok", editing.saveText(id, me.getId(), text)
                    ? "Правки сохранены, предыдущая версия добавлена в историю" : "Изменений нет — текст совпадает с сохранённым");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/literary/projects/" + id;
    }

    @PostMapping("/projects/{id}/split")
    public String split(@PathVariable long id, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            ra.addFlashAttribute("ok", "Произведение разбито на главы: " + editing.splitAuto(id, me.getId()));
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/literary/projects/" + id + "#chapters";
    }

    @PostMapping("/projects/{id}/chapters")
    public String add(@PathVariable long id, @RequestParam String name, @RequestParam String text,
                      @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            editing.addChapter(id, me.getId(), name, text);
            ra.addFlashAttribute("ok", "Глава добавлена");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/literary/projects/" + id + "#chapters";
    }

    @PostMapping("/projects/{id}/chapters/{cid}")
    public String update(@PathVariable long id, @PathVariable long cid, @RequestParam String name, @RequestParam String text,
                         @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            editing.updateChapter(id, me.getId(), cid, name, text);
            ra.addFlashAttribute("ok", "Глава сохранена");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/literary/projects/" + id + "#chapters";
    }

    @PostMapping("/projects/{id}/chapters/{cid}/delete")
    public String delete(@PathVariable long id, @PathVariable long cid, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        own(id, me);
        try {
            editing.deleteChapter(id, me.getId(), cid);
            ra.addFlashAttribute("ok", "Глава удалена");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/literary/projects/" + id + "#chapters";
    }
}
