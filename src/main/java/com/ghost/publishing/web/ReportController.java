package com.ghost.publishing.web;

import com.ghost.publishing.report.*;
import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.EventService;
import com.ghost.publishing.util.Web;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.Map;

/** Отчёты бухгалтерии и аналитики: просмотр и экспорт в Excel / CSV / PDF (экспорт пишется в журнал аудита). */
@Controller
@RequestMapping("/reports")
@PreAuthorize("hasAnyRole('ANALYST','ACCOUNTANT')")
public class ReportController {
    private final ReportService reports;
    private final EventService events;

    public ReportController(ReportService reports, EventService events) {
        this.reports = reports;
        this.events = events;
    }

    @GetMapping
    public String index(@RequestParam(required = false) String type,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                        @AuthenticationPrincipal GhostUser me, Model m) {
        Map<String, String> types = reports.typesFor(me.getRole());
        String t = type != null && types.containsKey(type) ? type : types.keySet().iterator().next();
        LocalDate f = from != null ? from : LocalDate.now().withDayOfYear(1);
        LocalDate e = to != null ? to : LocalDate.now();
        m.addAttribute("types", types);
        m.addAttribute("type", t);
        m.addAttribute("from", f);
        m.addAttribute("to", e);
        try {
            m.addAttribute("report", reports.build(me.getRole(), t, f, e));
        } catch (IllegalArgumentException ex) {
            m.addAttribute("err", ex.getMessage());
        }
        m.addAttribute("qs", Web.qs("type", t, "from", f, "to", e));
        return "reports/index";
    }

    @GetMapping("/export")
    public Object export(@RequestParam String type, @RequestParam String format,
                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                         @AuthenticationPrincipal GhostUser me, HttpServletRequest req, RedirectAttributes ra) {
        try {
            Report r = reports.build(me.getRole(), type, from, to);
            byte[] data;
            String ext, ct;
            switch (format) {
                case "xlsx" -> { data = XlsxExporter.render(r); ext = "xlsx"; ct = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"; }
                case "pdf" -> { data = PdfExporter.render(r); ext = "pdf"; ct = "application/pdf"; }
                case "csv" -> { data = CsvExporter.render(r); ext = "csv"; ct = "text/csv;charset=UTF-8"; }
                default -> throw new IllegalArgumentException("Неизвестный формат выгрузки");
            }
            events.audit(me.getId(), "EXPORT", "report", null, type + " " + format + " " + from + ".." + to, Web.ip(req), Web.ua(req));
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"ghost_" + type + "_" + from + "_" + to + "." + ext + "\"")
                    .contentType(MediaType.parseMediaType(ct)).body(data);
        } catch (IllegalArgumentException e) {
            ra.addFlashAttribute("err", e.getMessage());
            return "redirect:/reports";
        }
    }
}
