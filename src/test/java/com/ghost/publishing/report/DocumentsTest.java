package com.ghost.publishing.report;

import com.ghost.publishing.util.MoneyWords;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentsTest {
    @Test
    void moneyInWords() {
        assertEquals("сто двадцать тысяч рублей 00 копеек", MoneyWords.words(new BigDecimal("120000")));
        assertEquals("одна тысяча рублей 00 копеек", MoneyWords.words(new BigDecimal("1000")));
        assertEquals("двадцать один рубль 50 копеек", MoneyWords.words(new BigDecimal("21.50")));
        assertEquals("два миллиона сто двадцать три тысячи четыреста пятьдесят шесть рублей 78 копеек", MoneyWords.words(new BigDecimal("2123456.78")));
    }

    @Test
    void contractPdfIsWellFormed() {
        var data = new ContractPdf.Data("GH-2026-0001", "author", "pending", new BigDecimal("120000.00"), LocalDate.of(2026, 12, 1), null, null,
                "Особые условия.", "Тихая типография", "Ирина Вербицкая", "Ирина Вербицкая", "a@b.cc", null, "Алексей Громов");
        String pdf = new String(ContractPdf.render(data), StandardCharsets.ISO_8859_1);
        assertTrue(pdf.startsWith("%PDF-1.4"));
        assertTrue(pdf.contains("%%EOF"));
    }

    @Test
    void layoutPdfHasCoverTitleAndBlocks() {
        var blocks = List.of(new LayoutPdf.Block("Глава 1", "Текст главы. ".repeat(300), null, "top"));
        var data = new LayoutPdf.Data("Книга", "Автор", "A5 (148×210)", 148, 210, null, 2026, blocks);
        String pdf = new String(LayoutPdf.render(data), StandardCharsets.ISO_8859_1);
        assertTrue(pdf.startsWith("%PDF-1.4"));
        assertTrue(pdf.contains("/Count 4") || pdf.contains("/Count 5") || pdf.contains("/Count 3"));
    }
}
