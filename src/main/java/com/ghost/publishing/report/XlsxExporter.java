package com.ghost.publishing.report;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Минимальный .xlsx без сторонних библиотек: заголовок, числа как числа, ширина колонок, закрепление шапки. */
public final class XlsxExporter {
    private XlsxExporter() {}

    public static byte[] render(Report r) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(bos)) {
                put(z, "[Content_Types].xml", """
                        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                        <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                        <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                        <Default Extension="xml" ContentType="application/xml"/>
                        <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                        <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                        <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
                        </Types>""");
                put(z, "_rels/.rels", """
                        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                        <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                        </Relationships>""");
                put(z, "xl/workbook.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" "
                        + "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">"
                        + "<sheets><sheet name=\"" + esc(sheetName(r.title())) + "\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
                put(z, "xl/_rels/workbook.xml.rels", """
                        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                        <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                        <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                        </Relationships>""");
                // стили: 0 обычный, 1 шапка, 2 деньги, 3 целое, 4 итог (текст), 5 итог (деньги), 6 итог (целое)
                put(z, "xl/styles.xml", """
                        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                        <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                        <fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts>
                        <fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill>
                        <fill><patternFill patternType="solid"><fgColor rgb="FFE7DFCB"/><bgColor indexed="64"/></patternFill></fill></fills>
                        <borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
                        <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
                        <cellXfs count="7">
                        <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
                        <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"><alignment wrapText="1" vertical="center"/></xf>
                        <xf numFmtId="4" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
                        <xf numFmtId="1" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
                        <xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/>
                        <xf numFmtId="4" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1" applyNumberFormat="1"/>
                        <xf numFmtId="1" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1" applyNumberFormat="1"/>
                        </cellXfs>
                        <cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>""");
                put(z, "xl/worksheets/sheet1.xml", sheet(r));
            }
            return bos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось сформировать Excel", e);
        }
    }

    private static String sheet(Report r) {
        int n = r.columns().size();
        int[] w = new int[n];
        for (int i = 0; i < n; i++) w[i] = r.columns().get(i).length() + 2;
        for (var row : r.rows()) for (int i = 0; i < n && i < row.size(); i++) w[i] = Math.max(w[i], String.valueOf(row.get(i)).length() + 2);
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"
                + "<sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/></sheetView></sheetViews>"
                + "<cols>");
        for (int i = 0; i < n; i++) sb.append("<col min=\"").append(i + 1).append("\" max=\"").append(i + 1)
                .append("\" width=\"").append(Math.min(Math.max(w[i], 8), 60)).append("\" customWidth=\"1\"/>");
        sb.append("</cols><sheetData>");
        int rowNo = 1;
        sb.append("<row r=\"1\">");
        for (int i = 0; i < n; i++) sb.append(str(col(i) + 1, r.columns().get(i), 1));
        sb.append("</row>");
        for (var row : r.rows()) {
            rowNo++;
            sb.append("<row r=\"").append(rowNo).append("\">");
            for (int i = 0; i < row.size(); i++) sb.append(cell(col(i) + rowNo, row.get(i), false));
            sb.append("</row>");
        }
        if (r.totals() != null) {
            rowNo++;
            sb.append("<row r=\"").append(rowNo).append("\">");
            for (int i = 0; i < r.totals().size(); i++) sb.append(cell(col(i) + rowNo, r.totals().get(i), true));
            sb.append("</row>");
        }
        return sb.append("</sheetData></worksheet>").toString();
    }

    private static String cell(String ref, Object v, boolean total) {
        if (v == null) return "";
        if (v instanceof BigDecimal || v instanceof Double || v instanceof Float)
            return "<c r=\"" + ref + "\" s=\"" + (total ? 5 : 2) + "\"><v>" + new BigDecimal(v.toString()).toPlainString() + "</v></c>";
        if (v instanceof Number)
            return "<c r=\"" + ref + "\" s=\"" + (total ? 6 : 3) + "\"><v>" + v + "</v></c>";
        return str(ref, v.toString(), total ? 4 : 0);
    }

    private static String str(String ref, String s, int style) {
        return "<c r=\"" + ref + "\" s=\"" + style + "\" t=\"inlineStr\"><is><t xml:space=\"preserve\">" + esc(s) + "</t></is></c>";
    }

    private static String col(int i) {
        StringBuilder sb = new StringBuilder();
        for (i++; i > 0; i = (i - 1) / 26) sb.insert(0, (char) ('A' + (i - 1) % 26));
        return sb.toString();
    }

    private static String sheetName(String t) {
        String s = t.replaceAll("[\\[\\]:*?/\\\\]", " ").strip();
        return s.isEmpty() ? "Отчёт" : (s.length() > 31 ? s.substring(0, 31) : s);
    }

    private static String esc(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                default -> { if (c >= 0x20 || c == '\t' || c == '\n') sb.append(c); }   // управляющие символы недопустимы в XML
            }
        }
        return sb.toString();
    }

    private static void put(ZipOutputStream z, String name, String content) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(content.getBytes(StandardCharsets.UTF_8));
        z.closeEntry();
    }
}
