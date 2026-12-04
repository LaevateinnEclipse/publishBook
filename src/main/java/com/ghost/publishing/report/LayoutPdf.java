package com.ghost.publishing.report;

import com.ghost.publishing.report.PdfDoc.Face;

import java.util.List;

/**
 * Макет книги для печати: страницы в формате издания — обложка, титул, затем блоки макета по порядку
 * (текст главы и/или иллюстрация). Номера страниц — со страницы после титула.
 */
public final class LayoutPdf {
    private LayoutPdf() {}

    /** Блок макета. imagePosition: top — картинка над текстом, bottom — под текстом, full — отдельная страница. */
    public record Block(String chapterName, String chapterText, byte[] image, String imagePosition) {}

    public record Data(String title, String author, String format, int widthMm, int heightMm, byte[] cover, int year, List<Block> blocks) {}

    public static byte[] render(Data data) {
        double w = data.widthMm() * PdfDoc.MM, h = data.heightMm() * PdfDoc.MM;
        PdfDoc d = new PdfDoc(w, h);
        double size = data.heightMm() >= 280 ? 12 : 10.5, lead = size * 1.45;
        double mx = Math.max(32, w * 0.10), top = h * 0.08 + 8, bottom = h * 0.09 + 12;
        PdfDoc.Flow fl = new PdfDoc.Flow(d, mx, mx, top, bottom, null);

        // --- обложка
        d.newPage();
        int cover = data.cover() == null ? -1 : d.addImage(data.cover());
        if (cover >= 0) d.drawImageCover(cover, 0, 0, w, h);
        else placeholder(d, 0, 0, w, h, data.cover() == null ? "обложка не выбрана" : "формат обложки не поддерживается в PDF (WEBP) — приложите PNG/JPEG");

        // --- титульный лист
        d.newPage();
        d.fill(0.10, 0.09, 0.07);
        double ty = h * 0.62;
        for (String l : d.wrap(Face.BOLD, size + 10, data.title(), w - 2 * mx)) {
            d.text(Face.BOLD, size + 10, (w - d.textWidth(Face.BOLD, size + 10, l)) / 2, ty, l);
            ty -= (size + 10) * 1.3;
        }
        ty -= size;
        for (String l : d.wrap(Face.REGULAR, size + 2, data.author(), w - 2 * mx)) {
            d.text(Face.REGULAR, size + 2, (w - d.textWidth(Face.REGULAR, size + 2, l)) / 2, ty, l);
            ty -= (size + 2) * 1.4;
        }
        String imprint = "Издательство «ghost», " + data.year();
        d.text(Face.REGULAR, size - 1, (w - d.textWidth(Face.REGULAR, size - 1, imprint)) / 2, h * 0.09, imprint);

        // --- блоки
        for (Block b : data.blocks()) {
            boolean hasText = b.chapterText() != null && !b.chapterText().isBlank();
            int img = b.image() == null ? -2 : d.addImage(b.image());
            String pos = b.imagePosition() == null ? "top" : b.imagePosition();
            if (!hasText) pos = "full";

            if (pos.equals("full") && img != -2) {
                fl.newPage();
                fullImage(d, fl, img, w, h);
                if (!hasText) continue;
            }
            fl.newPage();
            if (b.chapterName() != null && !b.chapterName().isBlank()) {
                fl.gap(h * 0.06);
                fl.center(Face.BOLD, size + 4, (size + 4) * 1.35, b.chapterName());
                fl.gap(size * 1.4);
            }
            if (pos.equals("top") && img != -2) inline(d, fl, img, w, h);
            if (hasText) {
                for (String p : b.chapterText().split("\\R")) {
                    if (p.isBlank()) continue;
                    fl.para(Face.REGULAR, size, lead, p.trim(), true, size * 1.4, 0);
                }
            }
            if (pos.equals("bottom") && img != -2) {
                fl.gap(size);
                inline(d, fl, img, w, h);
            }
        }

        d.forEachPage(n -> {
            if (n <= 2) return;                       // обложка и титул без номера
            String s = String.valueOf(n - 2);
            d.fill(0.30, 0.28, 0.25);
            d.text(Face.REGULAR, size - 1.5, (w - d.textWidth(Face.REGULAR, size - 1.5, s)) / 2, bottom * 0.45, s);
            d.fill(0.10, 0.09, 0.07);
        });
        return d.finish("Макет — " + data.title());
    }

    /** Картинка внутри потока: ширина — по полосе набора, высота не больше 45% страницы. */
    private static void inline(PdfDoc d, PdfDoc.Flow fl, int img, double w, double h) {
        double maxW = fl.width(), maxH = h * 0.45;
        if (img < 0) {
            fl.ensure(maxH * 0.6);
            placeholder(d, fl.left, fl.y - maxH * 0.6, maxW, maxH * 0.6, "изображение недоступно (WEBP)");
            fl.gap(maxH * 0.6 + 12);
            return;
        }
        int[] s = d.imageSize(img);
        double k = Math.min(maxW / s[0], maxH / s[1]);
        double iw = s[0] * k, ih = s[1] * k;
        fl.ensure(ih + 6);
        d.drawImage(img, fl.left + (maxW - iw) / 2, fl.y - ih, iw, ih);
        fl.gap(ih + 14);
    }

    private static void fullImage(PdfDoc d, PdfDoc.Flow fl, int img, double w, double h) {
        double maxW = w - 2 * fl.left, maxH = h - fl.top - fl.bottom;
        if (img < 0) {
            placeholder(d, fl.left, fl.bottom, maxW, maxH, "изображение недоступно (WEBP)");
            return;
        }
        int[] s = d.imageSize(img);
        double k = Math.min(maxW / s[0], maxH / s[1]);
        double iw = s[0] * k, ih = s[1] * k;
        d.drawImage(img, fl.left + (maxW - iw) / 2, fl.bottom + (maxH - ih) / 2, iw, ih);
    }

    private static void placeholder(PdfDoc d, double x, double y, double bw, double bh, String text) {
        d.stroke(0.6, 0.58, 0.54);
        d.rect(x + 1, y + 1, bw - 2, bh - 2, false, true, 0.8);
        d.line(x + 1, y + 1, x + bw - 1, y + bh - 1, 0.4);
        d.line(x + 1, y + bh - 1, x + bw - 1, y + 1, 0.4);
        d.fill(0.35, 0.33, 0.30);
        double fs = 9;
        d.text(Face.REGULAR, fs, x + (bw - d.textWidth(Face.REGULAR, fs, text)) / 2, y + bh / 2, text);
        d.fill(0.10, 0.09, 0.07);
    }
}
