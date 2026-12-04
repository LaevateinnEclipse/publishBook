package com.ghost.publishing.service;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Журнал системных событий (мониторинг) и явные записи аудита (вход, отказ в доступе). */
@Service
public class EventService {
    private final JdbcClient db;

    public EventService(JdbcClient db) {
        this.db = db;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void log(String level, String source, String message, String actor, String ip) {
        db.sql("insert into system_events(level, source, message, actor, ip) values (:l, :s, :m, :a, :i)")
                .param("l", level).param("s", source)
                .param("m", message.length() > 480 ? message.substring(0, 480) : message)
                .param("a", actor).param("i", ip).update();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void audit(Long userId, String action, String entity, Long entityId, String path, String ip, String ua) {
        db.sql("""
                insert into audit_log(user_id, action, entity, entity_id, new_data, ip, user_agent)
                values (:u, :a, :e, :id, case when cast(:p as text) is null then null
                                              else jsonb_build_object('path', cast(:p as text)) end, :ip, :ua)
                """).param("u", userId).param("a", action).param("e", entity).param("id", entityId)
                .param("p", path).param("ip", ip).param("ua", ua).update();
    }
}
