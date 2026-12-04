package com.ghost.publishing.domain;

public enum Role {
    ADMIN("Администратор БД", "/admin"),
    AUTHOR("Автор", "/author"),
    ARTIST("Художник", "/artist"),
    EDITOR("Редактор проекта", "/editor"),
    LIT_EDITOR("Литературный редактор", "/literary"),
    PRODUCTION("Менеджер производства", "/production"),
    ANALYST("Аналитик", "/analyst"),
    ACCOUNTANT("Бухгалтер", "/accountant");

    public final String title;
    public final String home;

    Role(String title, String home) {
        this.title = title;
        this.home = home;
    }

    public static Role of(String code) {
        return Role.valueOf(code);
    }
}
