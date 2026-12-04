package com.ghost.publishing.util;

import java.security.SecureRandom;

/** Правила паролей: политика сложности и генерация временного пароля (для регистрации сотрудников бухгалтером). */
public final class Passwords {
    private Passwords() {}

    private static final String ALPHABET = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";   // без похожих знаков 0/O, 1/l/I
    private static final SecureRandom RND = new SecureRandom();

    /** Не короче 8 знаков, минимум одна буква и одна цифра. */
    public static void validate(String p) {
        if (p == null || p.length() < 8 || !p.matches(".*[A-Za-zА-Яа-я].*") || !p.matches(".*\\d.*"))
            throw new IllegalArgumentException("Пароль: не короче 8 символов, минимум одна буква и одна цифра");
    }

    /** 12 знаков из криптостойкого генератора; буква и цифра гарантированы. */
    public static String generate() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) sb.append(ALPHABET.charAt(RND.nextInt(ALPHABET.length())));
        sb.setCharAt(RND.nextInt(6), (char) ('2' + RND.nextInt(8)));
        sb.setCharAt(6 + RND.nextInt(6), (char) ('a' + RND.nextInt(8)));
        return sb.toString();
    }
}
