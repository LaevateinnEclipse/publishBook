package com.ghost.publishing.report;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** Правила доступа и проверки периода — без обращения к базе. */
class ReportRulesTest {
    private final ReportService reports = new ReportService(null, null);

    @Test
    void accountantSeesOnlyFinancialReports() {
        var t = reports.typesFor("ACCOUNTANT");
        assertTrue(t.containsKey("income"));
        assertTrue(t.containsKey("payments"));
        assertFalse(t.containsKey("manuscripts"));
        assertFalse(t.containsKey("editions"));
    }

    @Test
    void analystSeesAllReportsAndOtherRolesNone() {
        assertEquals(5, reports.typesFor("ANALYST").size());
        for (String role : new String[]{"AUTHOR", "ARTIST", "EDITOR", "ADMIN", "PRODUCTION", "UNKNOWN"})
            assertTrue(reports.typesFor(role).isEmpty());
    }

    @Test
    void unavailableReportIsRefusedBeforeAnyQuery() {
        assertThrows(IllegalArgumentException.class, () -> reports.build("AUTHOR", "income", LocalDate.now(), LocalDate.now()));
        assertThrows(IllegalArgumentException.class, () -> reports.build("ACCOUNTANT", "manuscripts", LocalDate.now(), LocalDate.now()));
    }

    @Test
    void periodIsValidated() {
        LocalDate d = LocalDate.of(2026, 6, 1);
        ReportService.checkPeriod(d, d);
        assertThrows(IllegalArgumentException.class, () -> ReportService.checkPeriod(d, d.minusDays(1)));
        assertThrows(IllegalArgumentException.class, () -> ReportService.checkPeriod(d, d.plusYears(6)));
        assertThrows(IllegalArgumentException.class, () -> ReportService.checkPeriod(null, d));
    }
}
