package com.ghost.publishing.report;

import java.util.List;

/** Готовый отчёт: заголовок, период, колонки, строки и (необязательно) итоговая строка. Только чтение. */
public record Report(String code, String title, String subtitle, List<String> columns,
                     List<List<Object>> rows, List<Object> totals) {
}
