package com.ghost.publishing.web;

import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.FinanceService;
import com.ghost.publishing.service.UserService;
import com.ghost.publishing.util.Web;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.util.List;

/** Регистрация сотрудников в системе — функция бухгалтера (администратор БД пользователей не создаёт и данных не видит). */
@Controller
@RequestMapping("/accountant")
@PreAuthorize("hasRole('ACCOUNTANT')")
public class AccountantController {
    private static final List<String[]> ROLES = List.of(
            new String[]{"AUTHOR", "Автор"}, new String[]{"ARTIST", "Художник"}, new String[]{"EDITOR", "Редактор проекта"},
            new String[]{"LIT_EDITOR", "Литературный редактор"}, new String[]{"PRODUCTION", "Менеджер производства"},
            new String[]{"ANALYST", "Аналитик"}, new String[]{"ACCOUNTANT", "Бухгалтер"});

    private static final String FILTER_KEY = "acc_contracts";
    private final UserService users;
    private final FinanceService finance;

    public AccountantController(UserService users, FinanceService finance) {
        this.users = users;
        this.finance = finance;
    }

    @GetMapping
    public String home(Model m) {
        m.addAttribute("staff", users.staff());
        m.addAttribute("roles", ROLES);
        return "accountant/staff";
    }

    @PostMapping("/users")
    public String register(@RequestParam String role, @RequestParam String name, @RequestParam String surname,
                           @RequestParam(required = false) String middleName, @RequestParam(required = false) String phone,
                           @RequestParam String email, RedirectAttributes ra) {
        try {
            var r = users.register(role, name, surname, middleName, phone, email);
            ra.addFlashAttribute("ok", "Сотрудник зарегистрирован (№ " + r.id() + "). Временный пароль, передайте его лично: "
                    + r.password() + " — он показывается один раз, при первом входе его нужно сменить в профиле.");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/accountant";
    }

    // ---------- договоры, счета, выплаты ----------
    @GetMapping("/contracts")
    public String contracts(@RequestParam(required = false) String type, @RequestParam(required = false) String status,
                            @RequestParam(required = false) String q, @RequestParam(defaultValue = "date") String sort,
                            @RequestParam(defaultValue = "desc") String dir, @RequestParam(defaultValue = "1") int page,
                            @AuthenticationPrincipal GhostUser me, HttpServletRequest req, Model m) {
        if (req.getParameterMap().isEmpty()) {
            String saved = users.savedFilter(me.getId(), FILTER_KEY);
            if (saved != null && !saved.isBlank()) return "redirect:/accountant/contracts?" + saved;
        }
        int size = users.settings(me.getId()).pageSize();
        m.addAttribute("pg", finance.registry(type, status, q, sort, !"asc".equals(dir), Math.max(1, page), size));
        m.addAttribute("type", type);
        m.addAttribute("status", status);
        m.addAttribute("q", q);
        m.addAttribute("sort", sort);
        m.addAttribute("dir", dir);
        m.addAttribute("qs", Web.qs("type", type, "status", status, "q", q, "sort", sort, "dir", dir));
        return "accountant/contracts";
    }

    @PostMapping("/contracts/filter")
    public String saveFilter(@RequestParam(required = false) String type, @RequestParam(required = false) String status,
                             @RequestParam(required = false) String q, @RequestParam(required = false) String sort,
                             @RequestParam(required = false) String dir, @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        String qs = Web.qs("type", type, "status", status, "q", q, "sort", sort, "dir", dir);
        users.saveFilter(me.getId(), FILTER_KEY, qs);
        ra.addFlashAttribute("ok", "Фильтр сохранён как фильтр по умолчанию");
        return "redirect:/accountant/contracts?" + qs + "&saved=1";
    }

    @GetMapping("/contracts/{id}")
    public String contract(@PathVariable long id, Model m) {
        var c = finance.contract(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        m.addAttribute("c", c);
        m.addAttribute("invoices", finance.invoices(id));
        m.addAttribute("payments", finance.payments(id));
        return "accountant/contract";
    }

    @PostMapping("/contracts/{id}/invoices")
    public String invoice(@PathVariable long id, @RequestParam BigDecimal amount, RedirectAttributes ra) {
        try {
            finance.issueInvoice(id, amount);
            ra.addFlashAttribute("ok", "Счёт выставлен");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/accountant/contracts/" + id;
    }

    @PostMapping("/contracts/{id}/payments")
    public String pay(@PathVariable long id, @RequestParam BigDecimal amount, @RequestParam(required = false) Long invoice,
                      @AuthenticationPrincipal GhostUser me, RedirectAttributes ra) {
        try {
            finance.pay(id, invoice, amount, me.getId());
            ra.addFlashAttribute("ok", "Выплата проведена. Изменить или удалить её уже нельзя.");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/accountant/contracts/" + id;
    }
}
