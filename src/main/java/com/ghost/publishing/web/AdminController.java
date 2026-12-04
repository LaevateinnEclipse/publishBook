package com.ghost.publishing.web;

import com.ghost.publishing.crypto.CryptoService;
import com.ghost.publishing.domain.Role;
import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.*;
import com.ghost.publishing.util.Web;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminController {
    private final AdminService admin;
    private final UserService users;
    private final BackupService backups;
    private final ArchiveService archive;

    public AdminController(AdminService admin, UserService users, BackupService backups, ArchiveService archive) {
        this.admin = admin;
        this.users = users;
        this.backups = backups;
        this.archive = archive;
    }

    @GetMapping
    public String dashboard(Model m) {
        m.addAttribute("d", admin.dashboard());
        return "admin/dashboard";
    }

    // ---------- пользователи и роли ----------
    @GetMapping("/users")
    public String users(Model m) {
        m.addAttribute("list", users.encryptedList());
        m.addAttribute("roles", Role.values());
        return "admin/users";
    }

    @PostMapping("/users/{id}/role")
    public String role(@PathVariable long id, @RequestParam String role, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        if (id == me.getId()) {
            ra.addFlashAttribute("err", "Свою роль менять нельзя — вы потеряете доступ к админ-панели");
        } else {
            try {
                users.setRole(id, role);
                ra.addFlashAttribute("ok", "Роль изменена");
            } catch (Exception e) {
                ra.addFlashAttribute("err", Web.err(e));
            }
        }
        return "redirect:/admin/users";
    }

    @PostMapping("/users/{id}/toggle")
    public String toggle(@PathVariable long id, @RequestParam boolean active, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        if (id == me.getId()) {
            ra.addFlashAttribute("err", "Нельзя заблокировать самого себя");
        } else {
            users.setActive(id, active);
            ra.addFlashAttribute("ok", active ? "Доступ восстановлен" : "Пользователь заблокирован");
        }
        return "redirect:/admin/users";
    }

    // ---------- защита данных ----------
    @GetMapping("/security")
    public String security(Model m) {
        m.addAttribute("info", admin.cryptoInfo());
        m.addAttribute("algos", CryptoService.Algo.values());
        return "admin/security";
    }

    @PostMapping("/security/algorithm")
    public String algorithm(@RequestParam String algo, @RequestParam(defaultValue = "false") boolean reencrypt,
                            @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        try {
            int n = admin.changeAlgorithm(CryptoService.Algo.valueOf(algo), reencrypt, "user#" + me.getId());
            ra.addFlashAttribute("ok", reencrypt ? "Алгоритм изменён, перешифровано записей: " + n : "Алгоритм изменён: новые записи шифруются им");
        } catch (Exception e) {
            ra.addFlashAttribute("err", e instanceof IllegalArgumentException ? "Неизвестный алгоритм" : Web.err(e));
        }
        return "redirect:/admin/security";
    }

    // ---------- журнал аудита и события ----------
    @GetMapping("/audit")
    public String audit(@RequestParam(required = false) String entity, @RequestParam(required = false) String action,
                        @RequestParam(required = false) Long user, @RequestParam(required = false) String level,
                        @RequestParam(defaultValue = "1") int page, @AuthenticationPrincipal GhostUser me, Model m) {
        int size = users.settings(me.getId()).pageSize();
        page = Math.max(1, page);
        m.addAttribute("audit", admin.audit(entity, action, user, page, size));
        m.addAttribute("events", admin.events(level, 1, 10));
        m.addAttribute("entities", admin.auditEntities());
        m.addAttribute("entity", entity);
        m.addAttribute("action", action);
        m.addAttribute("user", user);
        m.addAttribute("level", level);
        m.addAttribute("qs", Web.qs("entity", entity, "action", action, "user", user, "level", level));
        return "admin/audit";
    }

    @GetMapping("/audit.csv")
    public ResponseEntity<byte[]> auditCsv(@RequestParam(required = false) String entity, @RequestParam(required = false) String action,
                                           @RequestParam(required = false) Long user) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"ghost_audit.csv\"")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(admin.auditCsv(entity, action, user));
    }

    // ---------- резервные копии и архив ----------
    @GetMapping("/data")
    public String data(Model m) {
        m.addAttribute("backups", backups.list());
        m.addAttribute("archiveCounts", archive.counts());
        m.addAttribute("archiveDays", archive.days());
        return "admin/data";
    }

    @PostMapping("/data/backup")
    public String backup(@AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        try {
            ra.addFlashAttribute("ok", "Создана резервная копия " + backups.create("user#" + me.getId()));
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/admin/data";
    }

    @PostMapping("/data/restore")
    public String restore(@RequestParam String name, @RequestParam String confirm, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        if (!"ВОССТАНОВИТЬ".equals(confirm.trim())) {
            ra.addFlashAttribute("err", "Для восстановления введите слово ВОССТАНОВИТЬ");
        } else {
            try {
                backups.restore(name, "user#" + me.getId());
                ra.addFlashAttribute("ok", "База восстановлена из " + name);
            } catch (Exception e) {
                ra.addFlashAttribute("err", Web.err(e));
            }
        }
        return "redirect:/admin/data";
    }

    @PostMapping("/data/archive")
    public String runArchive(@RequestParam int days, RedirectAttributes ra) {
        try {
            archive.saveDays(days);
            var moved = archive.run(days);
            long total = moved.stream().mapToLong(ArchiveService.Moved::moved).sum();
            ra.addFlashAttribute("ok", "Архивация выполнена, перенесено записей: " + total);
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/admin/data";
    }
}
