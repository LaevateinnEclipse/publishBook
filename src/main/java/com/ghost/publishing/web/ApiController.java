package com.ghost.publishing.web;

import com.ghost.publishing.report.Report;
import com.ghost.publishing.report.ReportService;
import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.*;
import com.ghost.publishing.util.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST API (JSON, только чтение). Использует ту же сессию и те же правила доступа, что и сайт:
 * каждый метод закрыт @PreAuthorize, пользователь видит только то, что ему положено по роли.
 * Ошибки возвращаются единым JSON {"error": "...", "message": "..."} (см. ApiExceptionHandler).
 */
@RestController
@RequestMapping("/api")
public class ApiController {
    private final ManuscriptService manuscripts;
    private final ContractService contracts;
    private final FinanceService finance;
    private final ProductionService production;
    private final ReportService reports;
    private final UserService users;

    public ApiController(ManuscriptService manuscripts, ContractService contracts, FinanceService finance,
                         ProductionService production, ReportService reports, UserService users) {
        this.manuscripts = manuscripts;
        this.contracts = contracts;
        this.finance = finance;
        this.production = production;
        this.reports = reports;
        this.users = users;
    }

    /** Каталог методов, доступных текущей роли. */
    @GetMapping
    public Map<String, Object> index(@AuthenticationPrincipal GhostUser me) {
        Map<String, String> ep = new LinkedHashMap<>();
        ep.put("GET /api/me", "профиль текущего пользователя");
        switch (me.getRole()) {
            case "AUTHOR" -> { ep.put("GET /api/manuscripts", "ваши рукописи"); ep.put("GET /api/contracts", "ваши договоры"); ep.put("GET /api/payments", "полученные выплаты"); }
            case "ARTIST" -> { ep.put("GET /api/contracts", "ваши договоры"); ep.put("GET /api/payments", "полученные выплаты"); }
            case "EDITOR" -> ep.put("GET /api/manuscripts?status=&q=&page=&size=", "реестр рукописей");
            case "PRODUCTION" -> ep.put("GET /api/editions", "тиражи");
            case "ACCOUNTANT" -> {
                ep.put("GET /api/contracts?type=&status=&q=&page=&size=", "реестр договоров");
                ep.put("GET /api/reports/{income|contracts|payments}?from=&to=", "отчёты (даты в формате ГГГГ-ММ-ДД)");
            }
            case "ANALYST" -> {
                ep.put("GET /api/reports/{income|contracts|payments|manuscripts|editions}?from=&to=", "отчёты, данные обезличены");
                ep.put("GET /api/editions", "тиражи");
            }
            default -> { }
        }
        return Map.of("role", me.getRole(), "endpoints", ep);
    }

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal GhostUser me) {
        var u = users.byId(me.getId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return Map.of("id", u.id(), "role", u.role(), "roleName", u.roleName(), "name", u.fullName(), "email", u.email());
    }

    @GetMapping("/manuscripts")
    @PreAuthorize("hasAnyRole('AUTHOR','EDITOR')")
    public Object manuscripts(@AuthenticationPrincipal GhostUser me, @RequestParam(required = false) String status,
                              @RequestParam(required = false) String q, @RequestParam(defaultValue = "1") int page,
                              @RequestParam(defaultValue = "20") int size) {
        if ("AUTHOR".equals(me.getRole())) return manuscripts.byAuthor(me.getId());
        return manuscripts.registry(status, null, q, "date", true, Math.max(1, page), Math.min(Math.max(size, 1), 100));
    }

    @GetMapping("/contracts")
    @PreAuthorize("hasAnyRole('AUTHOR','ARTIST','ACCOUNTANT')")
    public Object contracts(@AuthenticationPrincipal GhostUser me, @RequestParam(required = false) String type,
                            @RequestParam(required = false) String status, @RequestParam(required = false) String q,
                            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        if ("ACCOUNTANT".equals(me.getRole()))
            return finance.registry(type, status, q, "date", true, Math.max(1, page), Math.min(Math.max(size, 1), 100));
        return contracts.forParty(me.getId());
    }

    @GetMapping("/payments")
    @PreAuthorize("hasAnyRole('AUTHOR','ARTIST')")
    public List<FinanceService.Payment> payments(@AuthenticationPrincipal GhostUser me) {
        return finance.paymentsOfParty(me.getId());
    }

    @GetMapping("/editions")
    @PreAuthorize("hasAnyRole('PRODUCTION','ANALYST')")
    public List<ProductionService.Edition> editions() {
        return production.editions();
    }

    @GetMapping("/reports/{type}")
    @PreAuthorize("hasAnyRole('ANALYST','ACCOUNTANT')")
    public Report report(@PathVariable String type, @AuthenticationPrincipal GhostUser me,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return reports.build(me.getRole(), type, from != null ? from : LocalDate.now().withDayOfYear(1), to != null ? to : LocalDate.now());
    }
}
