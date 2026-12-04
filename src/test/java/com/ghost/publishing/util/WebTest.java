package com.ghost.publishing.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WebTest {

    @Test
    void qsSkipsEmptyValuesAndEncodes() {
        assertEquals("status=approved&q=%D0%BA%D0%BD%D0%B8%D0%B3%D0%B0+%26+%D0%BC%D0%B8%D1%80",
                Web.qs("status", "approved", "genre", null, "x", " ", "q", "книга & мир"));
        assertEquals("", Web.qs());
    }

    @Test
    void maskingHidesPersonalData() {
        assertEquals("a***@ghost.pub", Web.maskEmail("alice@ghost.pub"));
        assertEquals("***", Web.maskEmail("nonsense"));
        assertEquals("—", Web.maskEmail(null));
        assertEquals("192.168.1.***", Web.maskIp("192.168.1.77"));
        assertEquals("", Web.maskIp(null));
    }

    @Test
    void userFacingErrorsShowOwnMessagesButHideDatabaseDetails() {
        assertEquals("Понятная ошибка", Web.err(new IllegalArgumentException("Понятная ошибка")));
        assertTrue(Web.err(new RuntimeException("duplicate key value violates unique constraint ...")).contains("нарушено ограничение"));
    }

    @Test
    void pageCountsAtLeastOnePage() {
        assertEquals(1, new Page<>(java.util.List.of(), 0, 1, 20).pages());
        assertEquals(3, new Page<>(java.util.List.of(), 41, 1, 20).pages());
    }
}
