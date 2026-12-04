package com.ghost.publishing.service;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Перенос старых записей в архивные таблицы (логика — в функции fn_archive_old_records). */
@Service
public class ArchiveService {
    public record Moved(String entity, long moved) {}

    private final JdbcClient db;
    private final SettingsService settings;

    public ArchiveService(JdbcClient db, SettingsService settings) {
        this.db = db;
        this.settings = settings;
    }

    public int days() {
        return settings.getInt("retention.archive_days", 90);
    }

    @Transactional
    public List<Moved> run(int days) {
        return db.sql("select entity, moved from fn_archive_old_records(:d)").param("d", days)
                .query((rs, i) -> new Moved(rs.getString(1), rs.getLong(2))).list();
    }

    @Transactional
    public void saveDays(int days) {
        if (days < 1 || days > 3650) throw new IllegalArgumentException("Срок архивации: от 1 до 3650 дней");
        settings.set("retention.archive_days", String.valueOf(days));
    }

    @Scheduled(cron = "0 30 2 * * *")
    public void nightly() {
        run(days());
    }

    public Map<String, Long> counts() {
        Map<String, Long> m = new LinkedHashMap<>();
        for (String t : List.of("audit_log_archive", "system_events_archive", "manuscripts_archive",
                "manuscript_history_archive", "manuscript_messages_archive", "illustration_history_archive", "editions_archive")) {
            m.put(t, db.sql("select count(*) from " + t).query(Long.class).single());   // имена — из белого списка выше
        }
        return m;
    }
}
