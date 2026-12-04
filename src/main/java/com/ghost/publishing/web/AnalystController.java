package com.ghost.publishing.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ghost.publishing.report.ReportService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Дашборд аналитика: показатели и графики (рисуются в браузере, выгрузка графика в PNG). Данные обезличены, только чтение. */
@Controller
@RequestMapping("/analyst")
@PreAuthorize("hasRole('ANALYST')")
public class AnalystController {
    private final ReportService reports;
    private final ObjectMapper json;

    public AnalystController(ReportService reports, ObjectMapper json) {
        this.reports = reports;
        this.json = json;
    }

    @GetMapping
    public String dashboard(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, Model m) {
        LocalDate f = from != null ? from : LocalDate.now().minusMonths(5).withDayOfMonth(1);
        LocalDate e = to != null ? to : LocalDate.now();
        m.addAttribute("from", f);
        m.addAttribute("to", e);
        try {
            var d = reports.dashboard(f, e);
            m.addAttribute("d", d);
            m.addAttribute("chIncome", chart("bar", "Начислено и выплачено, ₽", d.months(),
                    List.of(Map.of("name", "начислено", "values", d.accrued()), Map.of("name", "выплачено", "values", d.paid()))));
            m.addAttribute("chFunnel", chart("hbar", "Путь рукописи", List.copyOf(d.funnel().keySet()),
                    List.of(Map.of("name", "рукописей", "values", d.funnel().values()))));
            m.addAttribute("chEditions", chart("donut", "Тиражи по статусам", List.copyOf(d.editions().keySet()),
                    List.of(Map.of("name", "тиражей", "values", d.editions().values()))));
            m.addAttribute("chContracts", chart("donut", "Договоры по статусам", List.copyOf(d.contracts().keySet()),
                    List.of(Map.of("name", "договоров", "values", d.contracts().values()))));
        } catch (IllegalArgumentException ex) {
            m.addAttribute("err", ex.getMessage());
        }
        return "analyst/dashboard";
    }

    private String chart(String type, String title, List<String> labels, List<Map<String, Object>> series) {
        try {
            return json.writeValueAsString(Map.of("type", type, "title", title, "labels", labels, "series", series));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
