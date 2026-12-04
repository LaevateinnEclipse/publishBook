package com.ghost.publishing.service;

import com.ghost.publishing.crypto.CryptoService;
import com.ghost.publishing.crypto.CryptoService.Algo;
import com.ghost.publishing.util.Page;
import com.ghost.publishing.util.Web;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AdminService {

    public record EventRow(long id, String level, String source, String message, String actor, String ip, LocalDateTime at) {}
    public record AuditRow(long id, Long userId, String user, String action, String entity, Long entityId,
                           String oldData, String newData, String ip, LocalDateTime at) {}
    public record Dash(long users, long manuscripts, long contracts, long projects, String dbSize, long connections,
                       long failed24, long denied24, long errors24, Map<String, Long> byRole, Map<String, Long> byStatus,
                       List<EventRow> recent, String algo) {}
    public record Sample(long id, String stored) {}
    public record CryptoInfo(String current, Map<String, Long> byTag, long bcrypt, long total, List<Sample> samples) {}

    private final JdbcClient db;
    private final CryptoService crypto;
    private final SettingsService settings;
    private final EventService events;

    public AdminService(JdbcClient db, CryptoService crypto, SettingsService settings, EventService events) {
        this.db = db;
        this.crypto = crypto;
        this.settings = settings;
        this.events = events;
    }

    private long count(String sql) {
        Long n = db.sql(sql).query(Long.class).single();
        return n == null ? 0 : n;
    }

    private EventRow event(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new EventRow(rs.getLong("event_id"), rs.getString("level"), rs.getString("source"), rs.getString("message"),
                rs.getString("actor"), rs.getString("ip"), rs.getObject("created_at", LocalDateTime.class));
    }

    public Dash dashboard() {
        Map<String, Long> byRole = new LinkedHashMap<>();
        db.sql("select r.name, count(u.user_id) from roles r left join users u on u.role_id = r.role_id group by r.role_id, r.name order by r.role_id")
                .query((rs, i) -> { byRole.put(rs.getString(1), rs.getLong(2)); return null; }).list();
        Map<String, Long> byStatus = new LinkedHashMap<>();
        db.sql("select status, count(*) from manuscripts group by status order by status")
                .query((rs, i) -> { byStatus.put(rs.getString(1), rs.getLong(2)); return null; }).list();
        List<EventRow> recent = db.sql("select * from system_events order by event_id desc limit 8").query(this::event).list();
        return new Dash(count("select count(*) from users"), count("select count(*) from manuscripts"),
                count("select count(*) from contracts"), count("select count(*) from projects"),
                db.sql("select pg_size_pretty(pg_database_size(current_database()))").query(String.class).single(),
                count("select count(*) from pg_stat_activity where datname = current_database()"),
                count("select count(*) from system_events where source = 'auth' and level = 'WARN' and created_at > now() - interval '24 hours'"),
                count("select count(*) from system_events where source = 'access' and created_at > now() - interval '24 hours'"),
                count("select count(*) from system_events where level = 'ERROR' and created_at > now() - interval '24 hours'"),
                byRole, byStatus, recent, crypto.current().title);
    }

    // ---------- журнал аудита ----------
    private String auditWhere(String entity, String action, Long userId, Map<String, Object> p) {
        StringBuilder w = new StringBuilder(" where 1 = 1");
        if (entity != null && !entity.isBlank()) { w.append(" and a.entity = :entity"); p.put("entity", entity); }
        if (action != null && !action.isBlank()) { w.append(" and a.action = :action"); p.put("action", action); }
        if (userId != null) { w.append(" and a.user_id = :uid"); p.put("uid", userId); }
        return w.toString();
    }

    private static final String AUDIT_SEL = """
            select a.audit_id, a.user_id, a.action, a.entity, a.entity_id,
                   a.old_data::text as old_data, a.new_data::text as new_data, a.ip, a.created_at
              from audit_log a
            """;

    private AuditRow audit(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        long uid = rs.getLong("user_id");
        boolean hasUser = !rs.wasNull();
        long eid = rs.getLong("entity_id");
        boolean hasEid = !rs.wasNull();
        String user = hasUser ? "пользователь № " + uid : "система";   // имена админу не показываем
        return new AuditRow(rs.getLong("audit_id"), hasUser ? uid : null, user, rs.getString("action"), rs.getString("entity"),
                hasEid ? eid : null, rs.getString("old_data"), rs.getString("new_data"), rs.getString("ip"),
                rs.getObject("created_at", LocalDateTime.class));
    }

    public Page<AuditRow> audit(String entity, String action, Long userId, int page, int size) {
        Map<String, Object> p = new HashMap<>();
        String w = auditWhere(entity, action, userId, p);
        long total = db.sql("select count(*) from audit_log a" + w).params(p).query(Long.class).single();
        List<AuditRow> rows = db.sql(AUDIT_SEL + w + " order by a.audit_id desc limit :lim offset :off")
                .params(p).param("lim", size).param("off", (page - 1) * size).query(this::audit).list();
        return new Page<>(rows, total, page, size);
    }

    public List<String> auditEntities() {
        return db.sql("select distinct entity from audit_log order by 1").query(String.class).list();
    }

    /** Выгрузка журнала в CSV: IP маскируется, ПД и тексты в журнал изначально не попадают. UTF-8 с BOM для Excel. */
    public byte[] auditCsv(String entity, String action, Long userId) {
        Map<String, Object> p = new HashMap<>();
        String w = auditWhere(entity, action, userId, p);
        List<AuditRow> rows = db.sql(AUDIT_SEL + w + " order by a.audit_id desc limit 10000").params(p).query(this::audit).list();
        StringBuilder sb = new StringBuilder("\uFEFFid;время;пользователь (id);действие;сущность;id записи;до;после;ip\n");
        for (AuditRow r : rows) {
            sb.append(r.id()).append(';').append(r.at()).append(';').append(r.userId() == null ? "" : r.userId()).append(';')
              .append(csv(r.action())).append(';').append(csv(r.entity())).append(';').append(r.entityId() == null ? "" : r.entityId()).append(';')
              .append(csv(r.oldData())).append(';').append(csv(r.newData())).append(';').append(csv(Web.maskIp(r.ip()))).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String csv(String s) {
        if (s == null) return "";
        String v = s.replace("\"", "\"\"");
        // защита от CSV-инъекции формул в Excel
        if (!v.isEmpty() && "=+-@".indexOf(v.charAt(0)) >= 0) v = "'" + v;
        return "\"" + v + "\"";
    }

    // ---------- события (мониторинг) ----------
    public Page<EventRow> events(String level, int page, int size) {
        Map<String, Object> p = new HashMap<>();
        String w = "";
        if (level != null && !level.isBlank()) { w = " where level = :lv"; p.put("lv", level); }
        long total = db.sql("select count(*) from system_events" + w).params(p).query(Long.class).single();
        List<EventRow> rows = db.sql("select * from system_events" + w + " order by event_id desc limit :lim offset :off")
                .params(p).param("lim", size).param("off", (page - 1) * size).query(this::event).list();
        return new Page<>(rows, total, page, size);
    }

    // ---------- защита данных: хеширование и шифрование ----------
    public CryptoInfo cryptoInfo() {
        Map<String, Long> byTag = new LinkedHashMap<>();
        db.sql("select left(email, 2) as tag, count(*) from users group by 1 order by 1")
                .query((rs, i) -> { byTag.put(rs.getString(1), rs.getLong(2)); return null; }).list();
        List<Sample> samples = db.sql("select user_id, email from users order by user_id limit 5").query((rs, i) -> {
            String stored = rs.getString(2);   // только то, что лежит в БД: расшифровка админу недоступна
            return new Sample(rs.getLong(1), stored.length() > 44 ? stored.substring(0, 44) + "…" : stored);
        }).list();
        return new CryptoInfo(crypto.current().name(), byTag, count("select count(*) from users where password_hash like '$2%'"),
                count("select count(*) from users"), samples);
    }

    /**
     * Смена алгоритма шифрования. Новые записи шифруются выбранным алгоритмом всегда;
     * при reencrypt все существующие ПД перешифровываются в ОДНОЙ транзакции (всё или ничего).
     */
    @Transactional
    public int changeAlgorithm(Algo algo, boolean reencrypt, String adminActor) {
        settings.set("crypto.algorithm", algo.name());
        int n = 0;
        if (reencrypt) {
            record Row(long id, String name, String surname, String middle, String phone, String email) {}
            List<Row> rows = db.sql("select user_id, name, surname, middle_name, phone, email from users")
                    .query((rs, i) -> new Row(rs.getLong(1), crypto.decrypt(rs.getString(2)), crypto.decrypt(rs.getString(3)),
                            crypto.decrypt(rs.getString(4)), crypto.decrypt(rs.getString(5)), crypto.decrypt(rs.getString(6)))).list();
            for (Row r : rows) {
                db.sql("update users set name = :n, surname = :s, middle_name = :m, phone = :p, email = :e where user_id = :id")
                        .param("n", crypto.encrypt(r.name(), algo)).param("s", crypto.encrypt(r.surname(), algo))
                        .param("m", crypto.encrypt(r.middle(), algo)).param("p", crypto.encrypt(r.phone(), algo))
                        .param("e", crypto.encrypt(r.email(), algo)).param("id", r.id()).update();
                n++;
            }
        }
        events.log("INFO", "crypto", "Алгоритм шифрования ПД: " + algo.title + (reencrypt ? ", перешифровано записей: " + n : ""), adminActor, null);
        return n;
    }
}
