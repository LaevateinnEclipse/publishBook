package com.ghost.publishing.report;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

/** CSV для русского Excel: разделитель «;», десятичная запятая, UTF-8 с BOM, защита от CSV-инъекций. */
public final class CsvExporter {
    private CsvExporter() {}

    public static byte[] render(Report r) {
        StringBuilder sb = new StringBuilder("\uFEFF");
        line(sb, r.columns());
        for (var row : r.rows()) line(sb, row);
        if (r.totals() != null) line(sb, r.totals());
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void line(StringBuilder sb, java.util.List<?> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) sb.append(';');
            sb.append(cell(cells.get(i)));
        }
        sb.append("\r\n");
    }

    static String cell(Object v) {
        if (v == null) return "";
        if (v instanceof BigDecimal b) return b.toPlainString().replace('.', ',');
        if (v instanceof Double || v instanceof Float) return v.toString().replace('.', ',');
        if (v instanceof Number) return v.toString();
        String s = v.toString();
        // строки, начинающиеся с = + - @, Excel воспримет как формулу — нейтрализуем
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) s = "'" + s;
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }
}
