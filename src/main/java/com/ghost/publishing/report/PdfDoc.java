package com.ghost.publishing.report;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.IntConsumer;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/**
 * Небольшой PDF-«писатель» без сторонних библиотек: страницы произвольного размера, два начертания шрифта
 * (DejaVu Serif обычный и полужирный, встраиваются целиком — кириллица копируется как текст), прямые линии,
 * изображения (любые, которые читает ImageIO, пересжимаются в JPEG) и простой «поток» текста с переносами и выключкой.
 * Используется для договоров и для скачиваемого макета книги.
 */
public final class PdfDoc {
    static { System.setProperty("java.awt.headless", "true"); }

    public enum Face { REGULAR, BOLD }

    public static final double MM = 72.0 / 25.4;

    // ---------------------------------------------------------------- шрифт
    static final class TtfFont {
        final byte[] bytes;
        final String name;
        private final Map<Integer, Integer> cmap = new TreeMap<>();
        private final int upm, xMin, yMin, xMax, yMax, asc, desc, numHm;
        private final int hmtxOff;

        TtfFont(byte[] f, String name) {
            this.bytes = f;
            this.name = name;
            int tables = u16(f, 4);
            int cmapOff = -1, headOff = -1, hheaOff = -1, hmtx = -1;
            for (int i = 0; i < tables; i++) {
                int rec = 12 + 16 * i;
                String tag = new String(f, rec, 4, StandardCharsets.ISO_8859_1);
                int off = (int) u32(f, rec + 8);
                switch (tag) {
                    case "cmap" -> cmapOff = off;
                    case "head" -> headOff = off;
                    case "hhea" -> hheaOff = off;
                    case "hmtx" -> hmtx = off;
                    default -> { }
                }
            }
            if (cmapOff < 0 || headOff < 0 || hheaOff < 0 || hmtx < 0) throw new IllegalStateException("Неподдерживаемый шрифт");
            upm = u16(f, headOff + 18);
            xMin = s16(f, headOff + 36); yMin = s16(f, headOff + 38); xMax = s16(f, headOff + 40); yMax = s16(f, headOff + 42);
            asc = s16(f, hheaOff + 4); desc = s16(f, hheaOff + 6);
            numHm = u16(f, hheaOff + 34);
            hmtxOff = hmtx;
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

        /** Ширина глифа в тысячных долях em. */
        int advance(int gid) {
            int i = Math.min(gid, numHm - 1);
            return Math.round(u16(bytes, hmtxOff + 4 * i) * 1000f / upm);
        }

        String bbox() { return scale(xMin) + " " + scale(yMin) + " " + scale(xMax) + " " + scale(yMax); }
        int ascent() { return scale(asc); }
        int descent() { return scale(desc); }
        private int scale(int v) { return Math.round(v * 1000f / upm); }

        private static int u16(byte[] b, int o) { return ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF); }
        private static int s16(byte[] b, int o) { return (short) u16(b, o); }
        private static long u32(byte[] b, int o) { return ((long) u16(b, o) << 16) | u16(b, o + 2); }
    }

    private static TtfFont regular, bold;

    private static synchronized void loadFonts() {
        if (regular != null) return;
        regular = load("/fonts/DejaVuSerif.ttf", "DejaVuSerif");
        bold = load("/fonts/DejaVuSerif-Bold.ttf", "DejaVuSerif-Bold");
    }

    private static TtfFont load(String res, String name) {
        try (InputStream in = PdfDoc.class.getResourceAsStream(res)) {
            if (in == null) throw new IllegalStateException("Не найден шрифт " + res);
            return new TtfFont(in.readAllBytes(), name);
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось прочитать шрифт " + res, e);
        }
    }

    private static TtfFont font(Face f) { return f == Face.BOLD ? bold : regular; }

    // ---------------------------------------------------------------- страницы
    private static final class Page {
        final StringBuilder c = new StringBuilder();
        final Set<Integer> imgs = new LinkedHashSet<>();
    }

    private final double w, h;
    private final List<Page> pages = new ArrayList<>();
    private final List<byte[]> images = new ArrayList<>();
    private final List<int[]> imageSize = new ArrayList<>();
    private final TreeMap<Integer, Integer> usedReg = new TreeMap<>(), usedBold = new TreeMap<>();
    private Page cur;

    public PdfDoc(double widthPt, double heightPt) {
        loadFonts();
        this.w = widthPt;
        this.h = heightPt;
    }

    public double width() { return w; }
    public double height() { return h; }

    public void newPage() {
        cur = new Page();
        pages.add(cur);
    }

    public int pageCount() { return pages.size(); }

    /** Дорисовать что-то на каждой странице (номера, колонтитулы): вызывается с номером страницы, начиная с 1. */
    public void forEachPage(IntConsumer painter) {
        Page keep = cur;
        for (int i = 0; i < pages.size(); i++) {
            cur = pages.get(i);
            painter.accept(i + 1);
        }
        cur = keep;
    }

    public double textWidth(Face f, double size, String s) {
        TtfFont t = font(f);
        double sum = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            sum += t.advance(t.glyph(cp));
        }
        return sum * size / 1000.0;
    }

    public void fill(double r, double g, double b) { cur.c.append(f(r)).append(' ').append(f(g)).append(' ').append(f(b)).append(" rg\n"); }
    public void stroke(double r, double g, double b) { cur.c.append(f(r)).append(' ').append(f(g)).append(' ').append(f(b)).append(" RG\n"); }

    public void line(double x1, double y1, double x2, double y2, double lw) {
        cur.c.append(f(lw)).append(" w ").append(f(x1)).append(' ').append(f(y1)).append(" m ")
                .append(f(x2)).append(' ').append(f(y2)).append(" l S\n");
    }

    public void rect(double x, double y, double rw, double rh, boolean fillIt, boolean strokeIt, double lw) {
        cur.c.append(f(lw)).append(" w ").append(f(x)).append(' ').append(f(y)).append(' ').append(f(rw)).append(' ').append(f(rh)).append(" re ")
                .append(fillIt && strokeIt ? "B" : fillIt ? "f" : "S").append('\n');
        if (!fillIt && !strokeIt) cur.c.append("n\n");
    }

    /** Одна строка текста; y — базовая линия. */
    public void text(Face face, double size, double x, double y, String s) {
        if (s == null || s.isEmpty()) return;
        TtfFont t = font(face);
        TreeMap<Integer, Integer> used = face == Face.BOLD ? usedBold : usedReg;
        cur.c.append("BT /").append(face == Face.BOLD ? "F2 " : "F1 ").append(f(size)).append(" Tf 1 0 0 1 ")
                .append(f(x)).append(' ').append(f(y)).append(" Tm <");
        s.codePoints().forEach(cp -> {
            int gid = t.glyph(cp);
            used.put(cp, gid);
            cur.c.append(String.format("%04X", gid));
        });
        cur.c.append("> Tj ET\n");
    }

    // ---------------------------------------------------------------- изображения
    /** Регистрирует изображение; null/неподдерживаемый формат (например WEBP) → -1. Большие картинки уменьшаются. */
    public int addImage(byte[] file) {
        try {
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(file));
            if (src == null) return -1;
            int sw = src.getWidth(), sh = src.getHeight();
            double k = Math.min(1.0, 1800.0 / Math.max(sw, sh));
            int tw = Math.max(1, (int) Math.round(sw * k)), th = Math.max(1, (int) Math.round(sh * k));
            BufferedImage rgb = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, tw, th);
            g.drawImage(src, 0, 0, tw, th, null);
            g.dispose();
            ImageWriter wr = ImageIO.getImageWritersByFormatName("jpeg").next();
            ImageWriteParam p = wr.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(0.88f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(bos)) {
                wr.setOutput(ios);
                wr.write(null, new IIOImage(rgb, null, null), p);
            } finally {
                wr.dispose();
            }
            images.add(bos.toByteArray());
            imageSize.add(new int[]{tw, th});
            return images.size() - 1;
        } catch (IOException | RuntimeException e) {
            return -1;
        }
    }

    public int[] imageSize(int idx) { return imageSize.get(idx); }

    /** Рисует изображение в прямоугольнике (x, y — левый нижний угол) без сохранения пропорций. */
    public void drawImage(int idx, double x, double y, double iw, double ih) {
        cur.imgs.add(idx);
        cur.c.append("q ").append(f(iw)).append(" 0 0 ").append(f(ih)).append(' ').append(f(x)).append(' ').append(f(y))
                .append(" cm /Im").append(idx).append(" Do Q\n");
    }

    /** Заполняет прямоугольник целиком с обрезкой по краям («обложкой»). */
    public void drawImageCover(int idx, double x, double y, double bw, double bh) {
        int[] s = imageSize.get(idx);
        double k = Math.max(bw / s[0], bh / s[1]);
        double iw = s[0] * k, ih = s[1] * k;
        cur.c.append("q ").append(f(x)).append(' ').append(f(y)).append(' ').append(f(bw)).append(' ').append(f(bh)).append(" re W n\n");
        drawImage(idx, x + (bw - iw) / 2, y + (bh - ih) / 2, iw, ih);
        cur.c.append("Q\n");
    }

    // ---------------------------------------------------------------- поток текста
    /** Перенос по словам; слишком длинное слово режется по знакам. */
    public List<String> wrap(Face face, double size, String text, double maxW) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.replace('\t', ' ').trim().split("\\s+")) {
            if (word.isEmpty()) continue;
            while (textWidth(face, size, word) > maxW) {                  // очень длинное слово
                int cut = word.length();
                while (cut > 1 && textWidth(face, size, word.substring(0, cut)) > maxW) cut--;
                if (line.length() > 0) { lines.add(line.toString()); line.setLength(0); }
                lines.add(word.substring(0, cut));
                word = word.substring(cut);
            }
            String candidate = line.length() == 0 ? word : line + " " + word;
            if (line.length() > 0 && textWidth(face, size, candidate) > maxW) {
                lines.add(line.toString());
                line.setLength(0);
                line.append(word);
            } else {
                line.setLength(0);
                line.append(candidate);
            }
        }
        if (line.length() > 0) lines.add(line.toString());
        return lines;
    }

    /** Строка с выключкой по ширине: лишнее расстояние раскладывается по пробелам. */
    public void justified(Face face, double size, double x, double y, String line, double width) {
        String[] words = line.split(" ");
        if (words.length < 2) { text(face, size, x, y, line); return; }
        double sum = 0;
        for (String wd : words) sum += textWidth(face, size, wd);
        double gap = (width - sum) / (words.length - 1);
        if (gap > size * 1.2) { text(face, size, x, y, line); return; }   // слишком редкая строка — не растягиваем
        double cx = x;
        for (String wd : words) {
            text(face, size, cx, y, wd);
            cx += textWidth(face, size, wd) + gap;
        }
    }

    /** Вертикальный «курсор» с автоматическим переносом на новую страницу. */
    public static final class Flow {
        private final PdfDoc d;
        public final double left, right, top, bottom;
        public double y;
        private final Runnable onNewPage;

        public Flow(PdfDoc d, double left, double right, double top, double bottom, Runnable onNewPage) {
            this.d = d;
            this.left = left;
            this.right = right;
            this.top = top;
            this.bottom = bottom;
            this.onNewPage = onNewPage;
        }

        public double width() { return d.w - left - right; }

        public void newPage() {
            d.newPage();
            y = d.h - top;
            if (onNewPage != null) onNewPage.run();
        }

        public void ensure(double need) {
            if (y - need < bottom) newPage();
        }

        public void gap(double g) { y -= g; }

        /** Абзац: y — верх строки, база = y - size. */
        public void para(Face face, double size, double leading, String text, boolean justify, double firstIndent, double indent) {
            double maxW = width() - indent;
            List<String> lines = d.wrap(face, size, text, maxW - firstIndent);
            if (firstIndent != 0 && lines.size() > 1) {                    // пересчёт: после первой строки ширина больше
                lines = rewrap(face, size, text, maxW, firstIndent);
            }
            for (int i = 0; i < lines.size(); i++) {
                ensure(leading);
                double x = left + indent + (i == 0 ? firstIndent : 0);
                double lw = maxW - (i == 0 ? firstIndent : 0);
                boolean last = i == lines.size() - 1;
                if (justify && !last) d.justified(face, size, x, y - size, lines.get(i), lw);
                else d.text(face, size, x, y - size, lines.get(i));
                y -= leading;
            }
        }

        private List<String> rewrap(Face face, double size, String text, double maxW, double firstIndent) {
            List<String> out = new ArrayList<>();
            StringBuilder line = new StringBuilder();
            double avail = maxW - firstIndent;
            for (String word : text.replace('\t', ' ').trim().split("\\s+")) {
                if (word.isEmpty()) continue;
                String cand = line.length() == 0 ? word : line + " " + word;
                if (line.length() > 0 && d.textWidth(face, size, cand) > avail) {
                    out.add(line.toString());
                    line.setLength(0);
                    line.append(word);
                    avail = maxW;
                } else {
                    line.setLength(0);
                    line.append(cand);
                }
            }
            if (line.length() > 0) out.add(line.toString());
            return out;
        }

        public void center(Face face, double size, double leading, String text) {
            for (String l : d.wrap(face, size, text, width())) {
                ensure(leading);
                d.text(face, size, left + (width() - d.textWidth(face, size, l)) / 2, y - size, l);
                y -= leading;
            }
        }
    }

    // ---------------------------------------------------------------- сборка файла
    private static String f(double v) { return String.format(Locale.ROOT, "%.2f", v); }

    private static byte[] deflate(byte[] raw) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (DeflaterOutputStream d = new DeflaterOutputStream(bos, new Deflater(Deflater.BEST_COMPRESSION))) { d.write(raw); }
            return bos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] str(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    private static byte[] stream(String dict, byte[] data) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes(str("<< " + dict + " /Length " + data.length + " >>\nstream\n"));
        b.writeBytes(data);
        b.writeBytes(str("\nendstream"));
        return b.toByteArray();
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
                        ? String.format("%04X%04X", (int) Character.highSurrogate(cp), (int) Character.lowSurrogate(cp))
                        : String.format("%04X", cp);
                sb.append(String.format("<%04X> <%s>\n", e.getValue(), hex));
            }
            sb.append("endbfchar\n");
        }
        return sb.append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n").toString();
    }

    private void fontObjects(List<byte[]> objs, TtfFont t, TreeMap<Integer, Integer> used, int cidId, int descId, int fileId, int touId) {
        objs.add(str("<< /Type /Font /Subtype /Type0 /BaseFont /" + t.name + " /Encoding /Identity-H /DescendantFonts [" + cidId + " 0 R] /ToUnicode " + touId + " 0 R >>"));
        StringBuilder wArr = new StringBuilder();
        used.values().stream().sorted().distinct().forEach(g -> wArr.append(g).append(" [").append(t.advance(g)).append("] "));
        objs.add(str("<< /Type /Font /Subtype /CIDFontType2 /BaseFont /" + t.name + " /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> "
                + "/FontDescriptor " + descId + " 0 R /DW 600 /W [" + wArr + "] /CIDToGIDMap /Identity >>"));
        objs.add(str("<< /Type /FontDescriptor /FontName /" + t.name + " /Flags 34 /FontBBox [" + t.bbox() + "] /ItalicAngle 0 /Ascent "
                + t.ascent() + " /Descent " + t.descent() + " /CapHeight 729 /StemV 80 /FontFile2 " + fileId + " 0 R >>"));
        objs.add(stream("/Length1 " + t.bytes.length + " /Filter /FlateDecode", deflate(t.bytes)));
        objs.add(stream("/Filter /FlateDecode", deflate(str(toUnicode(used)))));
    }

    public byte[] finish(String title) {
        if (pages.isEmpty()) newPage();
        if (usedReg.isEmpty()) usedReg.put((int) ' ', regular.glyph(' '));
        if (usedBold.isEmpty()) usedBold.put((int) ' ', bold.glyph(' '));
        int nImg = images.size();
        int imgBase = 13, pageBase = 13 + nImg;
        List<byte[]> objs = new ArrayList<>();
        objs.add(str("<< /Type /Catalog /Pages 2 0 R >>"));
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pages.size(); i++) kids.append(pageBase + 2 * i).append(" 0 R ");
        objs.add(str("<< /Type /Pages /Kids [" + kids + "] /Count " + pages.size() + " >>"));
        fontObjects(objs, regular, usedReg, 4, 5, 6, 7);          // 3..7
        fontObjects(objs, bold, usedBold, 9, 10, 11, 12);         // 8..12
        for (int i = 0; i < nImg; i++) {
            int[] s = imageSize.get(i);
            objs.add(stream("/Type /XObject /Subtype /Image /Width " + s[0] + " /Height " + s[1]
                    + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode", images.get(i)));
        }
        for (int i = 0; i < pages.size(); i++) {
            Page p = pages.get(i);
            StringBuilder xo = new StringBuilder();
            for (int im : p.imgs) xo.append("/Im").append(im).append(' ').append(imgBase + im).append(" 0 R ");
            String res = "/Resources << /Font << /F1 3 0 R /F2 8 0 R >>" + (xo.length() > 0 ? " /XObject << " + xo + ">>" : "") + " >>";
            objs.add(str("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + f(w) + " " + f(h) + "] " + res + " /Contents " + (pageBase + 2 * i + 1) + " 0 R >>"));
            objs.add(stream("/Filter /FlateDecode", deflate(str(p.c.toString()))));
        }
        String infoTitle = pdfString(title == null ? "" : title);
        objs.add(str("<< /Title " + infoTitle + " /Producer (ghost) >>"));
        int infoId = objs.size();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(str("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n"));
        int[] off = new int[objs.size() + 1];
        for (int i = 0; i < objs.size(); i++) {
            off[i + 1] = out.size();
            out.writeBytes(str((i + 1) + " 0 obj\n"));
            out.writeBytes(objs.get(i));
            out.writeBytes(str("\nendobj\n"));
        }
        int xref = out.size();
        StringBuilder x = new StringBuilder("xref\n0 " + (objs.size() + 1) + "\n0000000000 65535 f \n");
        for (int i = 1; i <= objs.size(); i++) x.append(String.format("%010d 00000 n \n", off[i]));
        x.append("trailer\n<< /Size ").append(objs.size() + 1).append(" /Root 1 0 R /Info ").append(infoId).append(" 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.writeBytes(str(x.toString()));
        return out.toByteArray();
    }

    /** Строка PDF в UTF-16BE (для заголовка документа). */
    private static String pdfString(String s) {
        StringBuilder sb = new StringBuilder("<FEFF");
        for (char ch : s.toCharArray()) sb.append(String.format("%04X", (int) ch));
        return sb.append('>').toString();
    }
}
