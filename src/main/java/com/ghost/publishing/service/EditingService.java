package com.ghost.publishing.service;

import com.ghost.publishing.crypto.CryptoService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Редактура: правка текста рукописи (версии пишет триггер БД), главы, согласование глав. */
@Service
public class EditingService {
    public record Chapter(long id, int ordinal, String name, String text, LocalDateTime changed, String status) {}
    public record Version(long id, LocalDateTime at, String by, int chars, String excerpt) {}

    private static final Pattern HEADING = Pattern.compile("(?m)^(?:#{1,3}\\s+.+|Глава\\s+.+)$");

    private final JdbcClient db;
    private final CryptoService crypto;

    public EditingService(JdbcClient db, CryptoService crypto) {
        this.db = db;
        this.crypto = crypto;
    }

    private long manuscriptOf(long projectId, long litId) {
        return db.sql("select manuscript_id from projects where project_id = :p and literary_editor_id = :l and status = 'editing'")
                .param("p", projectId).param("l", litId).query(Long.class).optional()
                .orElseThrow(() -> new IllegalArgumentException("Проект недоступен для редактирования: он не назначен вам или уже передан дальше"));
    }

    public List<Chapter> chapters(long manuscriptId) {
        return db.sql("select chapter_id, ordinal, name, chapter_text, change_date, status from chapters where manuscript_id = :m order by ordinal")
                .param("m", manuscriptId)
                .query((rs, i) -> new Chapter(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4),
                        rs.getObject(5, LocalDateTime.class), rs.getString(6))).list();
    }

    /** Сохранение правок: предыдущая версия автоматически уходит в manuscript_history (триггер), удалить её нельзя. */
    @Transactional
    public boolean saveText(long projectId, long litId, String text) {
        long m = manuscriptOf(projectId, litId);
        if (text == null || text.trim().length() < 100) throw new IllegalArgumentException("Текст слишком короткий (минимум 100 символов)");
        if (text.length() > 2_000_000) throw new IllegalArgumentException("Текст слишком большой");
        return db.sql("update manuscripts set manuscript_text = :t where manuscript_id = :m and manuscript_text <> :t")
                .param("t", text).param("m", m).update() > 0;
    }

    @Transactional
    public void addChapter(long projectId, long litId, String name, String text) {
        long m = manuscriptOf(projectId, litId);
        validateChapter(name, text);
        db.sql("""
                insert into chapters(manuscript_id, ordinal, name, chapter_text)
                values (:m, (select coalesce(max(ordinal), 0) + 1 from chapters where manuscript_id = :m), :n, :t)
                """).param("m", m).param("n", name.trim()).param("t", text).update();
    }

    @Transactional
    public void updateChapter(long projectId, long litId, long chapterId, String name, String text) {
        long m = manuscriptOf(projectId, litId);
        validateChapter(name, text);
        int n = db.sql("update chapters set name = :n, chapter_text = :t where chapter_id = :c and manuscript_id = :m and status = 'draft'")
                .param("n", name.trim()).param("t", text).param("c", chapterId).param("m", m).update();
        if (n == 0) throw new IllegalArgumentException("Главу нельзя изменить: она согласована или не найдена");
    }

    @Transactional
    public void deleteChapter(long projectId, long litId, long chapterId) {
        long m = manuscriptOf(projectId, litId);
        int n = db.sql("delete from chapters where chapter_id = :c and manuscript_id = :m and status = 'draft'")
                .param("c", chapterId).param("m", m).update();
        if (n == 0) throw new IllegalArgumentException("Главу нельзя удалить: она согласована или не найдена");
    }

    /** Автоматическое разбиение по заголовкам «Глава …» / «# …». Только пока глав ещё нет. */
    @Transactional
    public int splitAuto(long projectId, long litId) {
        long m = manuscriptOf(projectId, litId);
        Long existing = db.sql("select count(*) from chapters where manuscript_id = :m").param("m", m).query(Long.class).single();
        if (existing != null && existing > 0) throw new IllegalArgumentException("Главы уже созданы — правьте их по отдельности");
        String text = db.sql("select manuscript_text from manuscripts where manuscript_id = :m").param("m", m).query(String.class).single();
        List<String[]> parts = new ArrayList<>();
        Matcher mt = HEADING.matcher(text);
        int prevEnd = 0;
        String prevTitle = null;
        while (mt.find()) {
            String body = text.substring(prevEnd, mt.start()).strip();
            if (prevTitle != null) parts.add(new String[]{prevTitle, body});
            else if (!body.isBlank()) parts.add(new String[]{"Вступление", body});
            prevTitle = mt.group().replaceFirst("^#{1,3}\\s+", "").strip();
            prevEnd = mt.end();
        }
        if (prevTitle == null) parts.add(new String[]{"Глава 1", text.strip()});
        else parts.add(new String[]{prevTitle, text.substring(prevEnd).strip()});
        int n = 0;
        for (String[] p : parts) {
            if (p[1].isBlank()) continue;
            addChapter(projectId, litId, p[0].length() > 120 ? p[0].substring(0, 120) : p[0], p[1]);
            n++;
        }
        if (n == 0) throw new IllegalArgumentException("Не удалось выделить главы");
        return n;
    }

    /** Согласование главы редактором проекта (после согласования глава неизменяема). */
    @Transactional
    public void approveChapter(long chapterId, long editorId) {
        int n = db.sql("""
                update chapters c set status = 'approved' from projects p
                 where p.manuscript_id = c.manuscript_id and p.editor_id = :e and p.status = 'editing'
                   and c.chapter_id = :c and c.status = 'draft'
                """).param("e", editorId).param("c", chapterId).update();
        if (n == 0) throw new IllegalArgumentException("Главу нельзя согласовать: она уже согласована или не относится к вашему проекту");
    }

    @Transactional
    public int approveAll(long projectId, long editorId) {
        int n = db.sql("""
                update chapters c set status = 'approved' from projects p
                 where p.manuscript_id = c.manuscript_id and p.project_id = :p and p.editor_id = :e
                   and p.status = 'editing' and c.status = 'draft'
                """).param("p", projectId).param("e", editorId).update();
        if (n == 0) throw new IllegalArgumentException("Нет глав, ожидающих согласования");
        return n;
    }

    /** История версий текста: только просмотр, удаления нет ни в приложении, ни в БД-логике. */
    public List<Version> history(long manuscriptId) {
        return db.sql("""
                select h.history_id, h.add_date, u.surname, u.name, length(h.text_manuscript), left(h.text_manuscript, 500)
                  from manuscript_history h left join users u on u.user_id = h.changed_by
                 where h.manuscript_id = :m order by h.history_id desc
                """).param("m", manuscriptId)
                .query((rs, i) -> new Version(rs.getLong(1), rs.getObject(2, LocalDateTime.class),
                        rs.getString(3) == null ? "—" : (crypto.decrypt(rs.getString(3)) + " " + crypto.decrypt(rs.getString(4))).trim(),
                        rs.getInt(5), rs.getString(6))).list();
    }

    private static void validateChapter(String name, String text) {
        if (name == null || name.isBlank() || name.trim().length() > 120) throw new IllegalArgumentException("Название главы: от 1 до 120 символов");
        if (text == null || text.isBlank()) throw new IllegalArgumentException("Текст главы пуст");
        if (text.length() > 1_000_000) throw new IllegalArgumentException("Глава слишком большая");
    }
}
