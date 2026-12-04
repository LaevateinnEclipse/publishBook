package com.ghost.publishing.util;

import jakarta.servlet.http.HttpServletRequest;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;

public final class Web {
    private Web() {}

    /** Собирает query-string из пар ключ/значение, пропуская пустые. */
    public static String qs(Object... kv) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            Object v = kv[i + 1];
            if (v == null || v.toString().isBlank()) continue;
            if (sb.length() > 0) sb.append('&');
            sb.append(kv[i]).append('=').append(URLEncoder.encode(v.toString(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    public static String ip(HttpServletRequest r) {
        return r.getRemoteAddr();
    }

    public static String ua(HttpServletRequest r) {
        String u = r.getHeader("User-Agent");
        return u == null ? null : (u.length() > 190 ? u.substring(0, 190) : u);
    }

    public static String maskEmail(String e) {
        if (e == null || e.isBlank()) return "—";
        int at = e.indexOf('@');
        if (at < 1) return "***";
        return e.charAt(0) + "***" + e.substring(at);
    }

    public static String maskIp(String ip) {
        return ip == null ? "" : ip.replaceFirst("(\\.|:)[^.:]+$", "$1***");
    }

    /** Текст ошибки для пользователя: наши проверки и RAISE EXCEPTION из БД показываем, остальное — обобщённо. */
    public static String err(Exception e) {
        if (e instanceof IllegalArgumentException) return e.getMessage();
        Throwable c = e;
        while (c.getCause() != null) c = c.getCause();
        if (c instanceof SQLException s && "P0001".equals(s.getSQLState())) {
            String m = s.getMessage();
            m = m.lines().findFirst().orElse(m);
            return m.replaceFirst("^ERROR:\\s*", "");
        }
        return "Операция отклонена базой данных (нарушено ограничение целостности)";
    }
}
