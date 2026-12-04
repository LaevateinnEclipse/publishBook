package com.ghost.publishing.web;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/** Помощник для шаблонов: деньги, проценты, разности (Thymeleaf 3.1 ограничивает T(...) и new в выражениях). */
@Component("fmt")
public class Fmt {

    public boolean isNumber(Object o) {
        return o instanceof Number;
    }

    /** Деньги в русском формате: 12 345,60. Для null — 0,00. */
    public String money(Object o) {
        BigDecimal v = o == null ? BigDecimal.ZERO : (o instanceof BigDecimal b ? b : new BigDecimal(o.toString()));
        return String.format(Locale.ROOT, "%,.2f", v).replace(',', ' ').replace('.', ',');
    }

    /** Ячейка отчёта: дробные числа — как деньги, целые и текст — как есть. */
    public String cell(Object o) {
        if (o == null) return "";
        if (o instanceof BigDecimal) return money(o);
        return o.toString();
    }

    public BigDecimal sub(BigDecimal a, BigDecimal b) {
        return a.subtract(b);
    }

    /** Доля part от whole в процентах, целое число 0..100. */
    public int percent(BigDecimal part, BigDecimal whole) {
        if (whole == null || whole.signum() == 0) return 0;
        return Math.min(100, part.multiply(BigDecimal.valueOf(100)).divide(whole, 0, RoundingMode.HALF_UP).intValue());
    }
}
