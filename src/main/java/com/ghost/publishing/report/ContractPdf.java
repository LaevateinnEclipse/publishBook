package com.ghost.publishing.report;

import com.ghost.publishing.report.PdfDoc.Face;
import com.ghost.publishing.util.MoneyWords;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Договор автора или художника в виде печатного документа (A4, DejaVu Serif, выключка по ширине, реквизиты и подписи). */
public final class ContractPdf {
    private ContractPdf() {}

    /** Всё, что нужно для текста договора. Для договора художника author — автор книги, party — художник. */
    public record Data(String number, String type, String status, BigDecimal price, LocalDate created, LocalDate signed, LocalDate end,
                       String conditions, String title, String author, String party, String partyEmail, String partyPhone, String editor) {}

    private static final String[] MONTHS = {"января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря"};

    static String ruDate(LocalDate d) {
        return String.format("«%02d» %s %d г.", d.getDayOfMonth(), MONTHS[d.getMonthValue() - 1], d.getYear());
    }

    private static final double SIZE = 10.5, LEAD = 15, LEFT = 62, RIGHT = 50, TOP = 60, BOTTOM = 62;

    public static byte[] render(Data c) {
        boolean author = "author".equals(c.type());
        PdfDoc d = new PdfDoc(595.28, 841.89);
        PdfDoc.Flow fl = new PdfDoc.Flow(d, LEFT, RIGHT, TOP, BOTTOM, null);
        fl.newPage();

        fl.center(Face.BOLD, 15, 21, "ДОГОВОР № " + c.number());
        fl.center(Face.BOLD, 11, 16, author ? "об издании литературного произведения" : "на создание иллюстраций к изданию");
        fl.gap(6);
        double yDate = fl.y - 11;
        d.text(Face.REGULAR, SIZE, LEFT, yDate, "Дата составления: " + ruDate(c.created()));
        String st = switch (c.status()) {
            case "active" -> "Действует";
            case "pending" -> "Ожидает подписания";
            default -> "Недействителен";
        };
        d.text(Face.BOLD, SIZE, d.width() - RIGHT - d.textWidth(Face.BOLD, SIZE, st), yDate, st);
        fl.y -= 20;
        d.stroke(0.1, 0.09, 0.07);
        d.line(LEFT, fl.y, d.width() - RIGHT, fl.y, 0.7);
        fl.gap(14);

        String partyRole = author ? "Автор" : "Художник";
        fl.para(Face.REGULAR, SIZE, LEAD, "Издательство «ghost», именуемое в дальнейшем «Издательство», в лице редактора проекта " + c.editor()
                + ", действующего на основании своих должностных полномочий, с одной стороны, и " + c.party() + ", именуемый(ая) в дальнейшем «"
                + partyRole + "», с другой стороны, совместно именуемые «Стороны», заключили настоящий Договор о нижеследующем:", true, 22, 0);

        if (author) {
            section(fl, d, "1. ПРЕДМЕТ ДОГОВОРА");
            clause(fl, "1.1. Автор передаёт Издательству право на издание и распространение литературного произведения «" + c.title()
                    + "» (далее — Произведение) в объёме и на условиях, предусмотренных настоящим Договором.");
            clause(fl, "1.2. Издательство обязуется провести редакторскую и литературную правку Произведения, подготовить иллюстративный материал и макет,"
                    + " организовать печать тиража и выпуск Произведения в свет.");
            clause(fl, "1.3. Решения о принятии текста, согласовании глав, иллюстраций и макета принимает редактор проекта; "
                    + "Автор вправе знакомиться с ходом работ и вносить предложения через редакцию.");
            section(fl, d, "2. ПРАВА И ОБЯЗАННОСТИ СТОРОН");
            clause(fl, "2.1. Автор гарантирует, что является правообладателем Произведения, что оно не нарушает прав третьих лиц и ранее не передавалось "
                    + "другим издателям на условиях, противоречащих настоящему Договору.");
            clause(fl, "2.2. Автор обязуется предоставлять уточнения и согласовывать правки, предложенные редакцией, в разумные сроки.");
            clause(fl, "2.3. Издательство обязуется указывать имя Автора при издании Произведения, соблюдать неприкосновенность текста "
                    + "(изменения вносятся только после согласования) и выплатить вознаграждение в порядке, установленном разделом 3.");
            section(fl, d, "3. ВОЗНАГРАЖДЕНИЕ И ПОРЯДОК РАСЧЁТОВ");
            clause(fl, "3.1. Размер авторского вознаграждения по настоящему Договору составляет " + MoneyWords.full(c.price()) + ".");
        } else {
            section(fl, d, "1. ПРЕДМЕТ ДОГОВОРА");
            clause(fl, "1.1. Художник обязуется создать иллюстрации (обложку и внутренние иллюстрации) к изданию «" + c.title()
                    + "», автор текста — " + c.author() + ", а Издательство обязуется принять результат работы и выплатить вознаграждение.");
            clause(fl, "1.2. Работы передаются Издательству в электронном виде через информационную систему «ghost». Каждая работа проходит согласование "
                    + "редактором проекта; несогласованные работы возвращаются Художнику на доработку.");
            clause(fl, "1.3. С момента согласования работа не изменяется. Издательство получает право использовать согласованные работы при издании, "
                    + "тиражировании и продвижении книги.");
            section(fl, d, "2. ПРАВА И ОБЯЗАННОСТИ СТОРОН");
            clause(fl, "2.1. Художник гарантирует, что является автором передаваемых работ и что они не нарушают прав третьих лиц.");
            clause(fl, "2.2. Художник обязуется выполнять работы в согласованном стиле и передавать их в срок, а также вносить правки по замечаниям редактора проекта.");
            clause(fl, "2.3. Издательство обязуется своевременно рассматривать присланные работы, указывать имя Художника в выходных данных "
                    + "и выплатить вознаграждение в порядке, установленном разделом 3.");
            section(fl, d, "3. ВОЗНАГРАЖДЕНИЕ И ПОРЯДОК РАСЧЁТОВ");
            clause(fl, "3.1. Размер вознаграждения Художника по настоящему Договору составляет " + MoneyWords.full(c.price()) + ".");
        }
        clause(fl, "3.2. Выплаты производятся на основании счетов, выставленных бухгалтерией Издательства. Общая сумма выплат по Договору "
                + "не может превышать размер вознаграждения, указанный в пункте 3.1.");

        section(fl, d, "4. СРОК ДЕЙСТВИЯ ДОГОВОРА");
        String start = c.signed() != null ? "с даты подписания (" + ruDate(c.signed()) + ")" : "с даты подписания его " + partyRoleGenitive(author) + " в информационной системе";
        clause(fl, "4.1. Договор вступает в силу " + start + " и действует "
                + (c.end() != null ? "до " + ruDate(c.end()) : "до полного исполнения Сторонами своих обязательств."));
        clause(fl, "4.2. После подписания условия Договора (сумма, условия, номер) не подлежат одностороннему изменению; "
                + "изменения оформляются новым соглашением Сторон.");

        section(fl, d, "5. ОТВЕТСТВЕННОСТЬ СТОРОН И РАЗРЕШЕНИЕ СПОРОВ");
        clause(fl, "5.1. За неисполнение или ненадлежащее исполнение обязательств Стороны несут ответственность в соответствии с действующим законодательством.");
        clause(fl, "5.2. Споры разрешаются путём переговоров; при недостижении согласия — в установленном законом порядке.");

        section(fl, d, "6. ОСОБЫЕ УСЛОВИЯ");
        for (String line : c.conditions().split("\\R")) {
            if (!line.isBlank()) clause(fl, line.trim());
        }

        section(fl, d, "7. ЗАКЛЮЧИТЕЛЬНЫЕ ПОЛОЖЕНИЯ");
        clause(fl, "7.1. Договор составлен в электронной форме в информационной системе «ghost» и может быть выгружен в виде печатного документа. "
                + "Подписание Стороной в системе приравнивается к собственноручной подписи.");

        signatures(fl, d, c, partyRole);

        int total = d.pageCount();
        d.forEachPage(n -> {
            d.fill(0.35, 0.33, 0.30);
            d.text(Face.REGULAR, 8, LEFT, 36, "ghost · Договор № " + c.number());
            String pg = "Стр. " + n + " из " + total;
            d.text(Face.REGULAR, 8, d.width() - RIGHT - d.textWidth(Face.REGULAR, 8, pg), 36, pg);
            d.stroke(0.6, 0.58, 0.54);
            d.line(LEFT, 48, d.width() - RIGHT, 48, 0.4);
            d.fill(0.10, 0.09, 0.07);
        });
        return d.finish("Договор № " + c.number());
    }

    private static String partyRoleGenitive(boolean author) { return author ? "Автором" : "Художником"; }

    private static void section(PdfDoc.Flow fl, PdfDoc d, String title) {
        fl.ensure(70);
        fl.gap(10);
        fl.para(Face.BOLD, 10.5, 16, title, false, 0, 0);
        fl.gap(2);
    }

    private static void clause(PdfDoc.Flow fl, String text) {
        fl.para(Face.REGULAR, SIZE, LEAD, text, true, 0, 0);
        fl.gap(3);
    }

    private static void signatures(PdfDoc.Flow fl, PdfDoc d, Data c, String partyRole) {
        fl.ensure(190);
        fl.gap(14);
        fl.para(Face.BOLD, 10.5, 16, "8. РЕКВИЗИТЫ И ПОДПИСИ СТОРОН", false, 0, 0);
        fl.gap(8);
        double col = (fl.width() - 30) / 2, x1 = LEFT, x2 = LEFT + col + 30;
        double y = fl.y;
        double[] ys = {y, y};
        double[] xs = {x1, x2};
        String[][] lines = {
                {"ИЗДАТЕЛЬСТВО", "«ghost»", "В лице редактора проекта:", c.editor()},
                {partyRole.toUpperCase(), c.party(), c.partyEmail() == null ? "" : "E-mail: " + c.partyEmail(), c.partyPhone() == null ? "" : "Тел.: " + c.partyPhone()}
        };
        for (int k = 0; k < 2; k++) {
            boolean first = true;
            for (String l : lines[k]) {
                if (l == null || l.isBlank()) continue;
                for (String w : d.wrap(first ? Face.BOLD : Face.REGULAR, SIZE, l, col)) {
                    d.text(first ? Face.BOLD : Face.REGULAR, SIZE, xs[k], ys[k] - SIZE, w);
                    ys[k] -= LEAD;
                }
                first = false;
            }
        }
        double yy = Math.min(ys[0], ys[1]) - 30;
        d.stroke(0.1, 0.09, 0.07);
        for (int k = 0; k < 2; k++) {
            d.line(xs[k], yy, xs[k] + col * 0.62, yy, 0.6);
            d.text(Face.REGULAR, 8, xs[k], yy - 11, "(подпись)");
        }
        // издательство подписывает при оформлении, сторона — в системе
        d.fill(0.35, 0.33, 0.30);
        d.text(Face.REGULAR, 8, xs[0], yy - 24, "оформлено " + ruDate(c.created()));
        if (c.signed() != null) d.text(Face.REGULAR, 8, xs[1], yy - 24, "подписано в системе " + ruDate(c.signed()));
        else d.text(Face.REGULAR, 8, xs[1], yy - 24, "ожидает подписания");
        d.fill(0.10, 0.09, 0.07);
        fl.y = yy - 40;
    }
}
