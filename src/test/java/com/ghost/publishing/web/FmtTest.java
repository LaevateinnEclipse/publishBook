package com.ghost.publishing.web;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class FmtTest {
    private final Fmt fmt = new Fmt();

    @Test
    void moneyUsesRussianFormat() {
        assertEquals("12 345,60", fmt.money(new BigDecimal("12345.6")));
        assertEquals("0,00", fmt.money(null));
        assertEquals("1 000 000,00", fmt.money(1000000));
    }

    @Test
    void percentIsClampedAndSafeForZero() {
        assertEquals(50, fmt.percent(new BigDecimal("50"), new BigDecimal("100")));
        assertEquals(100, fmt.percent(new BigDecimal("150"), new BigDecimal("100")));
        assertEquals(0, fmt.percent(new BigDecimal("5"), BigDecimal.ZERO));
    }

    @Test
    void reportCellsFormatOnlyDecimals() {
        assertEquals("1 234,50", fmt.cell(new BigDecimal("1234.5")));
        assertEquals("7", fmt.cell(7L));
        assertEquals("", fmt.cell(null));
        assertTrue(fmt.isNumber(3));
        assertFalse(fmt.isNumber("3"));
    }
}
