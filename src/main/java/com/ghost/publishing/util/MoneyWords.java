package com.ghost.publishing.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/** Сумма прописью по-русски (рубли и копейки) — для договоров. */
public final class MoneyWords {
    private MoneyWords() {}

    private static final String[] ONES_M = {"", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять"};
    private static final String[] ONES_F = {"", "одна", "две", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять"};
    private static final String[] TEENS = {"десять", "одиннадцать", "двенадцать", "тринадцать", "четырнадцать", "пятнадцать",
            "шестнадцать", "семнадцать", "восемнадцать", "девятнадцать"};
    private static final String[] TENS = {"", "", "двадцать", "тридцать", "сорок", "пятьдесят", "шестьдесят", "семьдесят", "восемьдесят", "девяносто"};
    private static final String[] HUNDREDS = {"", "сто", "двести", "триста", "четыреста", "пятьсот", "шестьсот", "семьсот", "восемьсот", "девятьсот"};

    /** Форма слова по числу: 1 рубль, 2 рубля, 5 рублей. */
    private static String plural(long n, String one, String few, String many) {
        long a = Math.abs(n) % 100, b = a % 10;
        if (a > 10 && a < 20) return many;
        if (b == 1) return one;
        if (b >= 2 && b <= 4) return few;
        return many;
    }

    private static void triple(StringBuilder sb, int n, boolean feminine) {
        if (n >= 100) sb.append(HUNDREDS[n / 100]).append(' ');
        int r = n % 100;
        if (r >= 10 && r < 20) {
            sb.append(TEENS[r - 10]).append(' ');
            return;
        }
        if (r >= 20) sb.append(TENS[r / 10]).append(' ');
        int o = r % 10;
        if (o > 0) sb.append((feminine ? ONES_F : ONES_M)[o]).append(' ');
    }

    /** Целое число прописью (мужской род), для 0 — «ноль». */
    public static String integer(long n) {
        if (n == 0) return "ноль";
        StringBuilder sb = new StringBuilder();
        long billions = n / 1_000_000_000L, millions = (n / 1_000_000L) % 1000, thousands = (n / 1000) % 1000, rest = n % 1000;
        if (billions > 0) { triple(sb, (int) billions, false); sb.append(plural(billions, "миллиард", "миллиарда", "миллиардов")).append(' '); }
        if (millions > 0) { triple(sb, (int) millions, false); sb.append(plural(millions, "миллион", "миллиона", "миллионов")).append(' '); }
        if (thousands > 0) { triple(sb, (int) thousands, true); sb.append(plural(thousands, "тысяча", "тысячи", "тысяч")).append(' '); }
        if (rest > 0) triple(sb, (int) rest, false);
        return sb.toString().trim();
    }

    /** «сто двадцать тысяч рублей 00 копеек». */
    public static String words(BigDecimal amount) {
        BigDecimal v = amount.setScale(2, RoundingMode.HALF_UP);
        long rub = v.toBigInteger().longValueExact();
        int kop = v.remainder(BigDecimal.ONE).movePointRight(2).abs().intValue();
        return integer(rub) + " " + plural(rub, "рубль", "рубля", "рублей") + " " + String.format("%02d", kop) + " "
                + plural(kop, "копейка", "копейки", "копеек");
    }

    /** «120 000,00 руб. (сто двадцать тысяч рублей 00 копеек)». */
    public static String full(BigDecimal amount) {
        String num = String.format(Locale.ROOT, "%,.2f", amount.setScale(2, RoundingMode.HALF_UP)).replace(',', '\u00A0').replace('.', ',');
        return num + " руб. (" + words(amount) + ")";
    }
}
