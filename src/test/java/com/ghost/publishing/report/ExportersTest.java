package com.ghost.publishing.report;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;

class ExportersTest {

    private static Report sample(int n) {
        List<List<Object>> rows = new ArrayList<>();
        for (int i = 1; i <= n; i++)
            rows.add(Arrays.asList("GH-" + i, "Ирина Вербицкая", new BigDecimal("85000.50"), i));
        return new Report("t", "Договоры", "Период: тест", List.of("№", "Сторона", "Сумма, ₽", "Шт."), rows,
                Arrays.asList("Итого", null, new BigDecimal("1000"), n));
    }

    @Test
    void csvNeutralizesFormulasQuotesAndUsesDecimalComma() {
        Report r = new Report("x", "t", "s", List.of("a", "b"),
                List.of(Arrays.asList("=1+1", new BigDecimal("12.50")), Arrays.asList("O\"Brien; x", 5)), null);
        String csv = new String(CsvExporter.render(r), StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFF"));
        assertTrue(csv.contains("\"'=1+1\";12,50"));
        assertTrue(csv.contains("\"O\"\"Brien; x\";5"));
    }

    private static Map<String, String> unzip(byte[] data) throws Exception {
        Map<String, String> files = new HashMap<>();
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(data))) {
            for (ZipEntry e = z.getNextEntry(); e != null; e = z.getNextEntry())
                files.put(e.getName(), new String(z.readAllBytes(), StandardCharsets.UTF_8));
        }
        return files;
    }

    @Test
    void xlsxIsAZipWithWorkbookStylesAndTypedCells() throws Exception {
        Map<String, String> f = unzip(XlsxExporter.render(sample(3)));
        assertTrue(f.containsKey("[Content_Types].xml"));
        assertTrue(f.containsKey("xl/workbook.xml"));
        assertTrue(f.containsKey("xl/styles.xml"));
        String sheet = f.get("xl/worksheets/sheet1.xml");
        assertTrue(sheet.contains("Ирина Вербицкая"));
        assertTrue(sheet.contains("<v>85000.50</v>"));        // деньги — числом, а не текстом
        assertTrue(sheet.contains("state=\"frozen\""));       // шапка закреплена
    }

    @Test
    void xlsxEscapesXmlSpecialCharacters() throws Exception {
        Report r = new Report("x", "A/B:[C]", "", List.of("<h>"), List.of(List.of("a & b <c>")), null);
        Map<String, String> f = unzip(XlsxExporter.render(r));
        String sheet = f.get("xl/worksheets/sheet1.xml");
        assertTrue(sheet.contains("a &amp; b &lt;c&gt;"));
        assertFalse(f.get("xl/workbook.xml").contains("A/B"));   // недопустимые знаки убраны из имени листа
    }

    @Test
    void pdfHasValidFrameAndEmbeddedFont() {
        String pdf = new String(PdfExporter.render(sample(5)), StandardCharsets.ISO_8859_1);
        assertTrue(pdf.startsWith("%PDF-1.4"));
        assertTrue(pdf.contains("/FontFile2"));
        assertTrue(pdf.contains("/ToUnicode"));
        assertTrue(pdf.trim().endsWith("%%EOF"));
    }

    @Test
    void pdfSplitsLongTablesIntoSeveralPages() {
        String pdf = new String(PdfExporter.render(sample(200)), StandardCharsets.ISO_8859_1);
        int i = pdf.indexOf("/Count ");
        int pages = Integer.parseInt(pdf.substring(i + 7, pdf.indexOf(' ', i + 7)));
        assertTrue(pages >= 3);
    }

    @Test
    void pdfAcceptsEmptyReport() {
        byte[] pdf = PdfExporter.render(new Report("e", "Пустой", "нет данных", List.of("А", "Б"), List.of(), null));
        assertTrue(pdf.length > 1000);
    }
}
