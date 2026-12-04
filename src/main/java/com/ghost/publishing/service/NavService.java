package com.ghost.publishing.service;

import com.ghost.publishing.domain.Role;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class NavService {
    public record Item(String href, String label, String num, boolean prefix) {}

    private static final String[] ROMAN = {"I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};

    public List<Item> forRole(String code) {
        String[][] raw = switch (Role.of(code)) {
            case ADMIN -> new String[][]{{"/admin", "Обзор"}, {"/admin/users", "Пользователи"}, {"/admin/security", "Защита данных"},
                    {"/admin/audit", "Журнал и аудит"}, {"/admin/data", "Резервные копии и архив"}};
            case AUTHOR -> new String[][]{{"/author", "Мои рукописи"}, {"/author/manuscripts/new", "Загрузить рукопись"},
                    {"/author/contracts", "Договоры"}, {"/author/books", "Мои книги"}};
            case EDITOR -> new String[][]{{"/editor", "Рукописи"}, {"/editor/projects", "Проекты в работе"}, {"/editor/gallery", "Галерея работ"}, {"/editor/artists", "Художники"}};
            case ARTIST -> new String[][]{{"/artist", "Портфолио"}, {"/artist/projects", "Мои проекты"}, {"/artist/contracts", "Договоры"}};
            case LIT_EDITOR -> new String[][]{{"/literary", "Назначенные проекты"}};
            case PRODUCTION -> new String[][]{{"/production", "Проекты к печати"}, {"/production/editions", "Тиражи"}, {"/production/stock", "Типографии и цены"}};
            case ANALYST -> new String[][]{{"/analyst", "Показатели"}, {"/reports", "Отчёты и экспорт"}};
            case ACCOUNTANT -> new String[][]{{"/accountant", "Сотрудники"}, {"/accountant/contracts", "Договоры и выплаты"}, {"/reports", "Отчёты и экспорт"}};
        };
        List<Item> items = new ArrayList<>();
        for (String[] r : raw) items.add(new Item(r[0], r[1], ROMAN[items.size()], !items.isEmpty()));
        items.add(new Item("/profile", "Профиль и настройки", ROMAN[items.size()], false));
        return items;
    }
}
