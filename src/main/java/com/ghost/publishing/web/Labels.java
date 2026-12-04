package com.ghost.publishing.web;

import org.springframework.stereotype.Component;

import java.util.Map;

@Component("labels")
public class Labels {
    private static final Map<String, String> L = Map.ofEntries(
            Map.entry("submitted", "на рассмотрении"), Map.entry("approved", "принята"), Map.entry("rejected", "отклонена"),
            Map.entry("pending", "ждёт подписи"), Map.entry("active", "действует"), Map.entry("invalid", "недействителен"),
            Map.entry("editing", "редактура"), Map.entry("ready_for_production", "готов к печати"),
            Map.entry("in_production", "в производстве"), Map.entry("published", "издан"),
            Map.entry("uploaded", "загружена"), Map.entry("draft", "черновик"), Map.entry("planned", "запланирован"),
            Map.entry("printing", "в печати"), Map.entry("done", "завершён"), Map.entry("top", "над текстом"), Map.entry("bottom", "под текстом"), Map.entry("full", "на всю страницу"), Map.entry("cover", "обложка"), Map.entry("inner", "иллюстрация"),
            Map.entry("INFO", "инфо"), Map.entry("WARN", "внимание"), Map.entry("ERROR", "авария"));

    public String status(String code) {
        return L.getOrDefault(code, code);
    }
}
