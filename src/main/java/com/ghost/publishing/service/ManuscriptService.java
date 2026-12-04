package com.ghost.publishing.service;

import com.ghost.publishing.crypto.CryptoService;
import com.ghost.publishing.util.Page;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class ManuscriptService {

    public record Manuscript(long id, long authorId, String author, String title, long genreId, String genre,
                             String status, String text, LocalDateTime addedAt, LocalDateTime reviewedAt, int versions,
                             Long styleId, String style) {}

    public record Genre(long id, String name) {}

    public record Message(long id, long senderId, String sender, String role, String body, LocalDateTime at) {}

    private static final String BASE = """
            select m.manuscript_id, m.author_id, m.genre_id, m.name as title, m.status, m.addition_date, m.reviewed_at,
                   g.name as genre, m.style_id, st.name as style, a.surname as a_s, a.name as a_n, %s as txt,
                   (select count(*) from manuscript_history h where h.manuscript_id = m.manuscript_id) as versions
              from manuscripts m
              join genres g on g.genre_id = m.genre_id
              left join styles st on st.style_id = m.style_id
              join users a on a.user_id = m.author_id
            """;

    private final JdbcClient db;
    private final CryptoService crypto;

    public ManuscriptService(JdbcClient db, CryptoService crypto) {
        this.db = db;
        this.crypto = crypto;
    }

    private Manuscript map(ResultSet rs, int i) throws SQLException {
        String author = (crypto.decrypt(rs.getString("a_s")) + " " + crypto.decrypt(rs.getString("a_n"))).trim();
        long sid = rs.getLong("style_id");
        Long styleId = rs.wasNull() ? null : sid;
        return new Manuscript(rs.getLong("manuscript_id"), rs.getLong("author_id"), author, rs.getString("title"),
                rs.getLong("genre_id"), rs.getString("genre"), rs.getString("status"), rs.getString("txt"),
                rs.getObject("addition_date", LocalDateTime.class), rs.getObject("reviewed_at", LocalDateTime.class),
                rs.getInt("versions"), styleId, rs.getString("style"));
    }

    public List<Genre> genres() {
        return db.sql("select genre_id, name from genres order by name")
                .query((rs, i) -> new Genre(rs.getLong(1), rs.getString(2))).list();
    }

    public List<Genre> styles() {
        return db.sql("select style_id, name from styles order by name")
                .query((rs, i) -> new Genre(rs.getLong(1), rs.getString(2))).list();
    }

    public Optional<Manuscript> get(long id) {
        return db.sql(BASE.formatted("m.manuscript_text") + " where m.manuscript_id = :id").param("id", id).query(this::map).optional();
    }

    public List<Manuscript> byAuthor(long authorId) {
        return db.sql(BASE.formatted("''") + " where m.author_id = :a order by m.addition_date desc")
                .param("a", authorId).query(this::map).list();
    }

    public long create(long authorId, String title, long genreId, String text) {
        return create(authorId, title, genreId, null, text);
    }

    @Transactional
    public long create(long authorId, String title, long genreId, Long styleId, String text) {
        if (title == null || title.isBlank() || title.trim().length() < 2 || title.length() > 120)
            throw new IllegalArgumentException("Название: от 2 до 120 символов");
        if (text == null || text.trim().length() < 100)
            throw new IllegalArgumentException("Рукопись слишком короткая: нужно не меньше 100 символов текста");
        if (text.length() > 2_000_000) throw new IllegalArgumentException("Рукопись слишком большая (максимум 2 000 000 символов)");
        return db.sql("""
                insert into manuscripts(author_id, genre_id, style_id, name, manuscript_text) values (:a, :g, cast(:s as int), :n, :t)
                returning manuscript_id
                """).param("a", authorId).param("g", genreId).param("s", styleId).param("n", title.trim()).param("t", text)
                .query(Long.class).single();
    }

    @Transactional
    public void delete(long id, long authorId) {
        // защита дублируется в БД (триггер): принятую рукопись удалить нельзя
        int n = db.sql("delete from manuscripts where manuscript_id = :id and author_id = :a and status <> 'approved'")
                .param("id", id).param("a", authorId).update();
        if (n == 0) throw new IllegalArgumentException("Рукопись нельзя удалить: она принята или не принадлежит вам");
    }

    @Transactional
    public void review(long id, long editorId, boolean approve) {
        int n = db.sql("""
                update manuscripts set status = :s, reviewed_by = :e, reviewed_at = now()
                 where manuscript_id = :id and status = 'submitted'
                """).param("s", approve ? "approved" : "rejected").param("e", editorId).param("id", id).update();
        if (n == 0) throw new IllegalArgumentException("Решение уже принято или рукопись не найдена");
    }

    /** Реестр рукописей: фильтры, сортировка, постраничная навигация (всё на сервере, параметры привязываются). */
    public Page<Manuscript> registry(String status, Long genreId, String q, String sort, boolean desc, int page, int size) {
        return registry(status, genreId, null, q, sort, desc, page, size);
    }

    public Page<Manuscript> registry(String status, Long genreId, Long styleId, String q, String sort, boolean desc, int page, int size) {
        StringBuilder where = new StringBuilder(" where 1 = 1");
        Map<String, Object> p = new HashMap<>();
        if (status != null && !status.isBlank()) { where.append(" and m.status = :status"); p.put("status", status); }
        if (genreId != null) { where.append(" and m.genre_id = :genre"); p.put("genre", genreId); }
        if (styleId != null) { where.append(" and m.style_id = :style"); p.put("style", styleId); }
        if (q != null && !q.isBlank()) {
            where.append(" and m.name ilike :q escape '\\'");
            p.put("q", "%" + q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        String col = switch (sort == null ? "" : sort) {
            case "title" -> "m.name";
            case "status" -> "m.status";
            case "genre" -> "g.name";
            case "style" -> "st.name";
            default -> "m.addition_date";
        };
        long total = db.sql("select count(*) from manuscripts m" + where).params(p).query(Long.class).single();
        List<Manuscript> items = db.sql(BASE.formatted("''") + where + " order by " + col + (desc ? " desc" : " asc")
                        + ", m.manuscript_id desc limit :lim offset :off")
                .params(p).param("lim", size).param("off", (page - 1) * size).query(this::map).list();
        return new Page<>(items, total, page, size);
    }

    public Map<String, Long> countsByStatus() {
        Map<String, Long> r = new java.util.LinkedHashMap<>();
        r.put("submitted", 0L); r.put("approved", 0L); r.put("rejected", 0L);
        db.sql("select status, count(*) from manuscripts group by status")
                .query((rs, i) -> { r.put(rs.getString(1), rs.getLong(2)); return null; }).list();
        return r;
    }

    // ---------- переписка автор ↔ редактор ----------
    public List<Message> messages(long manuscriptId) {
        return db.sql("""
                select g.message_id, g.sender_id, u.surname, u.name, r.code, g.body, g.sent_at
                  from manuscript_messages g join users u on u.user_id = g.sender_id join roles r on r.role_id = u.role_id
                 where g.manuscript_id = :m order by g.sent_at, g.message_id
                """).param("m", manuscriptId)
                .query((rs, i) -> new Message(rs.getLong(1), rs.getLong(2),
                        crypto.decrypt(rs.getString(3)) + " " + crypto.decrypt(rs.getString(4)), rs.getString(5),
                        rs.getString(6), rs.getObject(7, LocalDateTime.class))).list();
    }

    @Transactional
    public void post(long manuscriptId, long senderId, String body) {
        if (body == null || body.isBlank()) throw new IllegalArgumentException("Сообщение пустое");
        if (body.length() > 2000) throw new IllegalArgumentException("Сообщение длиннее 2000 символов");
        db.sql("insert into manuscript_messages(manuscript_id, sender_id, body) values (:m, :s, :b)")
                .param("m", manuscriptId).param("s", senderId).param("b", body.trim()).update();
    }
}
