package com.ghost.publishing.service;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SettingsService {
    private final JdbcClient db;

    public SettingsService(JdbcClient db) {
        this.db = db;
    }

    public String get(String key, String def) {
        return db.sql("select setting_value from app_settings where setting_key = :k")
                .param("k", key).query(String.class).optional().orElse(def);
    }

    public int getInt(String key, int def) {
        try {
            return Integer.parseInt(get(key, String.valueOf(def)));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @Transactional
    public void set(String key, String value) {
        db.sql("""
                insert into app_settings(setting_key, setting_value, updated_at) values (:k, :v, now())
                on conflict (setting_key) do update set setting_value = excluded.setting_value, updated_at = now()
                """).param("k", key).param("v", value).update();
    }
}
