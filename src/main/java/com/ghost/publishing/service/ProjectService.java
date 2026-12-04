package com.ghost.publishing.service;

import com.ghost.publishing.crypto.CryptoService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class ProjectService {

    public record ProjectRow(long id, long manuscriptId, String title, String author, String status,
                             Long litEditorId, String litEditor, LocalDateTime changed) {}

    public record Detail(long id, long manuscriptId, String title, String author, long authorId, String genre, String status,
                         long editorId, Long litEditorId, String litEditor) {}
    public record LitRow(long id, long manuscriptId, String title, String author, String status, int chapters, int approved) {}
    public record Person(long id, String name) {}
    public record Book(long id, String title, int pages, int copies, int year) {}

    private final JdbcClient db;
    private final CryptoService crypto;

    public ProjectService(JdbcClient db, CryptoService crypto) {
        this.db = db;
        this.crypto = crypto;
    }

    public List<ProjectRow> forEditor(long editorId) {
        return db.sql("""
                select p.project_id, p.manuscript_id, m.name, a.surname as a_s, a.name as a_n, p.status,
                       p.literary_editor_id, l.surname as l_s, l.name as l_n, p.last_change_date
                  from projects p join manuscripts m on m.manuscript_id = p.manuscript_id
                  join users a on a.user_id = m.author_id
                  left join users l on l.user_id = p.literary_editor_id
                 where p.editor_id = :e order by p.last_change_date desc
                """).param("e", editorId)
                .query((rs, i) -> {
                    long le = rs.getLong("literary_editor_id");
                    boolean has = !rs.wasNull();
                    return new ProjectRow(rs.getLong("project_id"), rs.getLong("manuscript_id"), rs.getString("name"),
                            (crypto.decrypt(rs.getString("a_s")) + " " + crypto.decrypt(rs.getString("a_n"))).trim(),
                            rs.getString("status"), has ? le : null,
                            has ? (crypto.decrypt(rs.getString("l_s")) + " " + crypto.decrypt(rs.getString("l_n"))).trim() : null,
                            rs.getObject("last_change_date", LocalDateTime.class));
                }).list();
    }

    @Transactional
    public void assignLiteraryEditor(long projectId, long editorId, long litEditorId) {
        int n = db.sql("""
                update projects set literary_editor_id = :l
                 where project_id = :p and editor_id = :e and status = 'editing'
                   and exists (select 1 from users u join roles r on r.role_id = u.role_id
                                where u.user_id = :l and r.code = 'LIT_EDITOR' and u.is_active)
                """).param("l", litEditorId).param("p", projectId).param("e", editorId).update();
        if (n == 0) throw new IllegalArgumentException("Назначение невозможно: проверьте проект, стадию и роль выбранного сотрудника");
    }

    public java.util.Optional<Detail> detail(long id) {
        return db.sql("""
                select p.project_id, p.manuscript_id, m.name, a.surname as a_s, a.name as a_n, m.author_id, g.name as genre, p.status,
                       p.editor_id, p.literary_editor_id, l.surname as l_s, l.name as l_n
                  from projects p join manuscripts m on m.manuscript_id = p.manuscript_id
                  join genres g on g.genre_id = m.genre_id join users a on a.user_id = m.author_id
                  left join users l on l.user_id = p.literary_editor_id where p.project_id = :id
                """).param("id", id).query((rs, i) -> {
            long le = rs.getLong("literary_editor_id");
            boolean has = !rs.wasNull();
            return new Detail(rs.getLong("project_id"), rs.getLong("manuscript_id"), rs.getString("name"),
                    (crypto.decrypt(rs.getString("a_s")) + " " + crypto.decrypt(rs.getString("a_n"))).trim(), rs.getLong("author_id"),
                    rs.getString("genre"), rs.getString("status"), rs.getLong("editor_id"), has ? le : null,
                    has ? (crypto.decrypt(rs.getString("l_s")) + " " + crypto.decrypt(rs.getString("l_n"))).trim() : null);
        }).optional();
    }

    public List<LitRow> forLit(long litId) {
        return db.sql("""
                select p.project_id, p.manuscript_id, m.name, a.surname, a.name, p.status,
                       (select count(*) from chapters c where c.manuscript_id = p.manuscript_id),
                       (select count(*) from chapters c where c.manuscript_id = p.manuscript_id and c.status = 'approved')
                  from projects p join manuscripts m on m.manuscript_id = p.manuscript_id join users a on a.user_id = m.author_id
                 where p.literary_editor_id = :l order by p.last_change_date desc
                """).param("l", litId).query((rs, i) -> new LitRow(rs.getLong(1), rs.getLong(2), rs.getString(3),
                (crypto.decrypt(rs.getString(4)) + " " + crypto.decrypt(rs.getString(5))).trim(), rs.getString(6), rs.getInt(7), rs.getInt(8))).list();
    }

    public List<Person> projectArtists(long projectId) {
        return db.sql("""
                select u.user_id, u.surname, u.name from project_artists pa join users u on u.user_id = pa.artist_id
                 where pa.project_id = :p order by u.user_id
                """).param("p", projectId)
                .query((rs, i) -> new Person(rs.getLong(1), (crypto.decrypt(rs.getString(2)) + " " + crypto.decrypt(rs.getString(3))).trim())).list();
    }

    @Transactional
    public void assignArtist(long projectId, long editorId, long artistId) {
        int n = db.sql("""
                insert into project_artists(project_id, artist_id)
                select p.project_id, u.user_id from projects p, users u join roles r on r.role_id = u.role_id
                 where p.project_id = :p and p.editor_id = :e and p.status = 'editing'
                   and u.user_id = :a and r.code = 'ARTIST' and u.is_active
                on conflict do nothing
                """).param("p", projectId).param("e", editorId).param("a", artistId).update();
        if (n == 0) throw new IllegalArgumentException("Художник уже назначен либо назначение невозможно");
    }

    /** Передача материалов в производство. Полноту (главы и обложка согласованы) проверяет триггер БД. */
    @Transactional
    public void sendToProduction(long projectId, long editorId) {
        int n = db.sql("update projects set status = 'ready_for_production' where project_id = :p and editor_id = :e and status = 'editing'")
                .param("p", projectId).param("e", editorId).update();
        if (n == 0) throw new IllegalArgumentException("Проект не найден, не ваш или уже передан в производство");
    }

    public List<Book> booksOfAuthor(long authorId) {
        return db.sql("select book_id, name, coalesce(number_of_pages, 0), coalesce(editions, 0), coalesce(year_of_publication, 0) from author_books where author_id = :a order by book_id desc")
                .param("a", authorId).query((rs, i) -> new Book(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5))).list();
    }
}
