package com.ghost.publishing.report;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/**
 * PDF-отчёт без сторонних библиотек. Встраивается моноширинный шрифт DejaVu Sans Mono (поддерживает кириллицу, ₽, №),
 * поэтому выравнивание колонок считается по числу знаков. A4 альбомная, шапка таблицы повторяется на каждой странице.
 */
public final class PdfExporter {
    private PdfExporter() {}

    private static final double W = 841.89, H = 595.28, MARGIN = 34, FS = 8.2, TITLE_FS = 15, LEADING = 11.4;
    private static final int DW = 602;                                      // ширина знака в 1/1000 em (1233/2048)
    private static final double CW = FS * DW / 1000.0;                      // ширина знака в pt
    private static final int MAX_CHARS = (int) ((W - 2 * MARGIN) / CW);

    private static byte[] fontBytes;
    private static Ttf ttf;

    private static synchronized void load() {
        if (ttf != null) return;
        try (InputStream in = PdfExporter.class.getResourceAsStream("/fonts/DejaVuSansMono.ttf")) {
            if (in == null) throw new IllegalStateException("Не найден шрифт /fonts/DejaVuSansMono.ttf");
            fontBytes = in.readAllBytes();
            ttf = new Ttf(fontBytes);
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось прочитать шрифт", e);
        }
    }

    public static byte[] render(Report r) {
        load();
        List<String> head = new ArrayList<>(r.columns());
        int n = head.size();
        // ширина колонок в знаках
        int[] w = new int[n];
        boolean[] right = new boolean[n];
        for (int i = 0; i < n; i++) w[i] = head.get(i).length();
        for (var row : r.rows()) for (int i = 0; i < n && i < row.size(); i++) {
            w[i] = Math.max(w[i], text(row.get(i)).length());
            if (row.get(i) instanceof Number) right[i] = true;
        }
        if (r.totals() != null) for (int i = 0; i < n && i < r.totals().size(); i++) w[i] = Math.max(w[i], text(r.totals().get(i)).length());
        for (int i = 0; i < n; i++) w[i] = Math.min(w[i], 46);
        int gaps = 2 * (n - 1);
        int total = gaps;
        for (int x : w) total += x;
        while (total > MAX_CHARS) {                         // ужимаем самые широкие колонки
            int k = 0;
            for (int i = 1; i < n; i++) if (w[i] > w[k]) k = i;
            if (w[k] <= 6) break;
            w[k]--; total--;
        }

        List<String> lines = new ArrayList<>();             // «сетка» строк таблицы
        for (var row : r.rows()) lines.add(format(row, w, right));
        String headLine = format(new ArrayList<Object>(head), w, right);
        String totalLine = r.totals() == null ? null : format(r.totals(), w, right);

        double top = H - MARGIN;
        double bodyTop = top - 52;                          // под заголовком
        int perPage = (int) ((bodyTop - MARGIN - 40) / LEADING);
        int pages = Math.max(1, (lines.size() + (totalLine != null ? 2 : 0) + perPage - 1) / perPage);

        TreeMap<Integer, Integer> used = new TreeMap<>();   // код символа -> glyph id (для ToUnicode)
        List<byte[]> contents = new ArrayList<>();
        String stamp = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", Locale.ROOT).format(LocalDateTime.now());
        int idx = 0;
        for (int p = 1; p <= pages; p++) {
            StringBuilder c = new StringBuilder();
            c.append("0.10 0.09 0.07 rg\nBT\n");
            text(c, used, MARGIN, top - TITLE_FS, TITLE_FS, r.title());
            if (r.subtitle() != null && !r.subtitle().isBlank()) text(c, used, MARGIN, top - TITLE_FS - 15, 9, r.subtitle());
            c.append("ET\n");
            double y = bodyTop;
            c.append("0.91 0.87 0.80 rg ").append(f(MARGIN - 3)).append(' ').append(f(y - 3)).append(' ')
                    .append(f(W - 2 * MARGIN + 6)).append(' ').append(f(LEADING + 2)).append(" re f\n0.10 0.09 0.07 rg\nBT\n");
            text(c, used, MARGIN, y, FS, headLine);
            y -= LEADING + 3;
            int onPage = 0;
            while (idx < lines.size() && onPage < perPage - 1) {
                text(c, used, MARGIN, y, FS, lines.get(idx++));
                y -= LEADING;
                onPage++;
            }
            if (idx >= lines.size() && totalLine != null && p == pages) {
                y -= 3;
                text(c, used, MARGIN, y, FS, totalLine);
            }
            text(c, used, MARGIN, MARGIN - 8, 7, "ghost · сформировано " + stamp + " · стр. " + p + " из " + pages);
            c.append("ET\n0.1 0.09 0.07 RG 0.4 w ").append(f(MARGIN - 3)).append(' ').append(f(bodyTop - 5)).append(" m ")
                    .append(f(W - MARGIN + 3)).append(' ').append(f(bodyTop - 5)).append(" l S\n");
            contents.add(deflate(c.toString().getBytes(StandardCharsets.ISO_8859_1)));
        }
        return assemble(contents, used);
    }

    // ---------- вспомогательные ----------
    private static String text(Object v) {
        if (v == null) return "";
        if (v instanceof BigDecimal b) return String.format(Locale.ROOT, "%,.2f", b).replace(',', ' ').replace('.', ',');
        if (v instanceof Number) return v.toString();
        return v.toString().replace('\n', ' ');
    }

    private static String format(List<Object> cells, int[] w, boolean[] right) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < w.length; i++) {
            String s = i < cells.size() ? text(cells.get(i)) : "";
            if (s.length() > w[i]) s = s.substring(0, Math.max(1, w[i] - 1)) + "…";
            String pad = " ".repeat(Math.max(0, w[i] - s.length()));
            if (i > 0) sb.append("  ");
            sb.append(right[i] ? pad + s : s + pad);
        }
        return sb.toString();
    }

    private static void text(StringBuilder c, Map<Integer, Integer> used, double x, double y, double size, String s) {
        c.append("/F1 ").append(f(size)).append(" Tf 1 0 0 1 ").append(f(x)).append(' ').append(f(y)).append(" Tm <");
        s.codePoints().forEach(cp -> {
            int gid = ttf.glyph(cp);
            used.put(cp, gid);
            c.append(String.format("%04X", gid));
        });
        c.append("> Tj\n");
    }

    private static String f(double d) {
        return String.format(Locale.ROOT, "%.2f", d);
    }

    private static byte[] deflate(byte[] raw) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (DeflaterOutputStream d = new DeflaterOutputStream(bos, new Deflater(Deflater.BEST_COMPRESSION))) { d.write(raw); }
            return bos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] assemble(List<byte[]> contents, TreeMap<Integer, Integer> used) {
        int pages = contents.size();
        // номера объектов: 1 каталог, 2 страницы, 3 шрифт Type0, 4 CIDFont, 5 дескриптор, 6 файл шрифта, 7 ToUnicode, далее пары (страница, содержимое)
        List<byte[]> objs = new ArrayList<>();
        objs.add(str("<< /Type /Catalog /Pages 2 0 R >>"));
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pages; i++) kids.append(8 + 2 * i).append(" 0 R ");
        objs.add(str("<< /Type /Pages /Kids [" + kids + "] /Count " + pages + " >>"));
        objs.add(str("<< /Type /Font /Subtype /Type0 /BaseFont /DejaVuSansMono /Encoding /Identity-H /DescendantFonts [4 0 R] /ToUnicode 7 0 R >>"));
        objs.add(str("<< /Type /Font /Subtype /CIDFontType2 /BaseFont /DejaVuSansMono /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> "
                + "/FontDescriptor 5 0 R /DW " + DW + " /CIDToGIDMap /Identity >>"));
        objs.add(str("<< /Type /FontDescriptor /FontName /DejaVuSansMono /Flags 33 /FontBBox [" + ttf.bbox() + "] /ItalicAngle 0 /Ascent "
                + ttf.ascent() + " /Descent " + ttf.descent() + " /CapHeight 729 /StemV 80 /FontFile2 6 0 R >>"));
        byte[] fontZ = deflate(fontBytes);
        objs.add(stream("/Length1 " + fontBytes.length + " /Filter /FlateDecode", fontZ));
        objs.add(stream("/Filter /FlateDecode", deflate(toUnicode(used).getBytes(StandardCharsets.ISO_8859_1))));
        for (int i = 0; i < pages; i++) {
            objs.add(str("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + f(W) + " " + f(H) + "] /Resources << /Font << /F1 3 0 R >> >> /Contents " + (9 + 2 * i) + " 0 R >>"));
            objs.add(stream("/Filter /FlateDecode", contents.get(i)));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, "%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n");
        int[] off = new int[objs.size() + 1];
        for (int i = 0; i < objs.size(); i++) {
            off[i + 1] = out.size();
            write(out, (i + 1) + " 0 obj\n");
            out.writeBytes(objs.get(i));
            write(out, "\nendobj\n");
        }
        int xref = out.size();
        StringBuilder x = new StringBuilder("xref\n0 " + (objs.size() + 1) + "\n0000000000 65535 f \n");
        for (int i = 1; i <= objs.size(); i++) x.append(String.format("%010d 00000 n \n", off[i]));
        x.append("trailer\n<< /Size ").append(objs.size() + 1).append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        write(out, x.toString());
        return out.toByteArray();
    }

    private static String toUnicode(TreeMap<Integer, Integer> used) {
        StringBuilder sb = new StringBuilder("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
                + "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n"
                + "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n");
        List<Map.Entry<Integer, Integer>> es = new ArrayList<>(used.entrySet());
        for (int i = 0; i < es.size(); i += 100) {
            List<Map.Entry<Integer, Integer>> part = es.subList(i, Math.min(i + 100, es.size()));
            sb.append(part.size()).append(" beginbfchar\n");
            for (var e : part) {
                int cp = e.getKey();
                String hex = cp > 0xFFFF
                        ? String.format("%04X%04X", Character.highSurrogate(cp) + 0, Character.lowSurrogate(cp) + 0)
                        : String.format("%04X", cp);
                sb.append(String.format("<%04X> <%s>\n", e.getValue(), hex));
            }
            sb.append("endbfchar\n");
        }
        return sb.append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n").toString();
    }

    private static byte[] str(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    private static byte[] stream(String dict, byte[] data) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        write(b, "<< " + dict + " /Length " + data.length + " >>\nstream\n");
        b.writeBytes(data);
        write(b, "\nendstream");
        return b.toByteArray();
    }

    private static void write(ByteArrayOutputStream o, String s) { o.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1)); }

    /** Минимальный разбор TrueType: cmap (формат 4), head (габариты), hhea (ascent/descent). */
    static final class Ttf {
        private final Map<Integer, Integer> cmap = new TreeMap<>();
        private final int upm, xMin, yMin, xMax, yMax, asc, desc;

        Ttf(byte[] f) {
            int tables = u16(f, 4);
            int cmapOff = -1, headOff = -1, hheaOff = -1;
            for (int i = 0; i < tables; i++) {
                int rec = 12 + 16 * i;
                String tag = new String(f, rec, 4, StandardCharsets.ISO_8859_1);
                int off = (int) u32(f, rec + 8);
                switch (tag) { case "cmap" -> cmapOff = off; case "head" -> headOff = off; case "hhea" -> hheaOff = off; default -> { } }
            }
            if (cmapOff < 0 || headOff < 0 || hheaOff < 0) throw new IllegalStateException("Неподдерживаемый шрифт");
            upm = u16(f, headOff + 18);
            xMin = s16(f, headOff + 36); yMin = s16(f, headOff + 38); xMax = s16(f, headOff + 40); yMax = s16(f, headOff + 42);
            asc = s16(f, hheaOff + 4); desc = s16(f, hheaOff + 6);
            int sub = -1;
            int num = u16(f, cmapOff + 2);
            for (int i = 0; i < num; i++) {
                int rec = cmapOff + 4 + 8 * i;
                int plat = u16(f, rec), enc = u16(f, rec + 2);
                int off = cmapOff + (int) u32(f, rec + 4);
                if (u16(f, off) == 4 && ((plat == 3 && enc == 1) || plat == 0)) { sub = off; break; }
            }
            if (sub < 0) throw new IllegalStateException("В шрифте нет Unicode-таблицы формата 4");
            int segX2 = u16(f, sub + 6), seg = segX2 / 2;
            int endP = sub + 14, startP = endP + segX2 + 2, deltaP = startP + segX2, rangeP = deltaP + segX2;
            for (int s = 0; s < seg; s++) {
                int end = u16(f, endP + 2 * s), start = u16(f, startP + 2 * s), delta = s16(f, deltaP + 2 * s), ro = u16(f, rangeP + 2 * s);
                for (int c = start; c <= end && c != 0xFFFF; c++) {
                    int gid;
                    if (ro == 0) gid = (c + delta) & 0xFFFF;
                    else {
                        gid = u16(f, rangeP + 2 * s + ro + 2 * (c - start));
                        if (gid != 0) gid = (gid + delta) & 0xFFFF;
                    }
                    if (gid != 0) cmap.put(c, gid);
                }
            }
        }

        int glyph(int cp) {
            Integer g = cmap.get(cp);
            if (g != null) return g;
            Integer q = cmap.get((int) '?');
            return q != null ? q : 0;
        }

        String bbox() { return scale(xMin) + " " + scale(yMin) + " " + scale(xMax) + " " + scale(yMax); }
        int ascent() { return scale(asc); }
        int descent() { return scale(desc); }
        private int scale(int v) { return Math.round(v * 1000f / upm); }

        private static int u16(byte[] b, int o) { return ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF); }
        private static int s16(byte[] b, int o) { return (short) u16(b, o); }
        private static long u32(byte[] b, int o) { return ((long) u16(b, o) << 16) | u16(b, o + 2); }
    }
}
