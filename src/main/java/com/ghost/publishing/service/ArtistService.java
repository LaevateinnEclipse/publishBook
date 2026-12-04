package com.ghost.publishing.service;

import com.ghost.publishing.crypto.CryptoService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Service
public class ArtistService {
    public record Style(long id, String name) {}
    public record PortfolioItem(long id, String name, String style, LocalDateTime added) {}
    public record ArtistRow(long id, String name, int works) {}
    public record GalleryItem(long id, String name, String style, long artistId, String artist, LocalDateTime added) {}
    public record StyleCount(long id, String name, long works) {}
    public record Task(long projectId, String title, String author, String status) {}
    public record Illustration(long id, long artistId, String artist, String purpose, String status,
                               LocalDateTime added, int versions, long projectId) {}
    public record Version(long id, LocalDateTime at) {}

    private static final String ILL_SEL = """
            select i.illustration_id, i.artist_id, u.surname, u.name, i.purpose, i.status, i.add_date, pi.project_id,
                   (select count(*) from illustration_history h where h.illustration_id = i.illustration_id) as versions
              from illustrations i join project_illustrations pi on pi.illustration_id = i.illustration_id
              join users u on u.user_id = i.artist_id
            """;

    private final JdbcClient db;
    private final CryptoService crypto;

    public ArtistService(JdbcClient db, CryptoService crypto) {
        this.db = db;
        this.crypto = crypto;
    }

    private String fio(String surnameEnc, String nameEnc) {
        return (crypto.decrypt(surnameEnc) + " " + crypto.decrypt(nameEnc)).trim();
    }

    private Illustration ill(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new Illustration(rs.getLong("illustration_id"), rs.getLong("artist_id"), fio(rs.getString("surname"), rs.getString("name")),
                rs.getString("purpose"), rs.getString("status"), rs.getObject("add_date", LocalDateTime.class),
                rs.getInt("versions"), rs.getLong("project_id"));
    }

    public List<Style> styles() {
        return db.sql("select style_id, name from styles order by name").query((rs, i) -> new Style(rs.getLong(1), rs.getString(2))).list();
    }

    // ---------- «сток»: работы всех художников с фильтром по стилю ----------
    public List<StyleCount> styleCounts() {
        return db.sql("""
                select s.style_id, s.name, count(p.portfolio_id) from styles s
                  left join portfolio_elements p on p.style_id = s.style_id group by s.style_id, s.name order by s.name
                """).query((rs, i) -> new StyleCount(rs.getLong(1), rs.getString(2), rs.getLong(3))).list();
    }

    public com.ghost.publishing.util.Page<GalleryItem> gallery(Long styleId, Long artistId, int page, int size) {
        StringBuilder where = new StringBuilder(" where u.is_active");
        java.util.Map<String, Object> p = new java.util.HashMap<>();
        if (styleId != null) { where.append(" and pe.style_id = :style"); p.put("style", styleId); }
        if (artistId != null) { where.append(" and pe.artist_id = :artist"); p.put("artist", artistId); }
        String from = " from portfolio_elements pe join styles s on s.style_id = pe.style_id join users u on u.user_id = pe.artist_id";
        long total = db.sql("select count(*)" + from + where).params(p).query(Long.class).single();
        List<GalleryItem> items = db.sql("select pe.portfolio_id, pe.name, s.name, pe.artist_id, u.surname, u.name, pe.add_date" + from + where
                        + " order by pe.add_date desc, pe.portfolio_id desc limit :lim offset :off")
                .params(p).param("lim", size).param("off", (page - 1) * size)
                .query((rs, i) -> new GalleryItem(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                        fio(rs.getString(5), rs.getString(6)), rs.getObject(7, LocalDateTime.class))).list();
        return new com.ghost.publishing.util.Page<>(items, total, page, size);
    }

    // ---------- портфолио ----------
    public List<PortfolioItem> portfolio(long artistId) {
        return db.sql("""
                select p.portfolio_id, p.name, s.name, p.add_date from portfolio_elements p join styles s on s.style_id = p.style_id
                 where p.artist_id = :a order by p.add_date desc, p.portfolio_id desc
                """).param("a", artistId)
                .query((rs, i) -> new PortfolioItem(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDateTime.class))).list();
    }

    @Transactional
    public void addPortfolio(long artistId, String name, long styleId, String path) {
        if (name == null || name.isBlank() || name.trim().length() > 60) throw new IllegalArgumentException("Название работы: от 1 до 60 символов");
        db.sql("insert into portfolio_elements(artist_id, image_path, name, style_id) values (:a, :p, :n, :s)")
                .param("a", artistId).param("p", path).param("n", name.trim()).param("s", styleId).update();
    }

    /** Возвращает путь удалённого файла, чтобы контроллер убрал его с диска. */
    @Transactional
    public String deletePortfolio(long id, long artistId) {
        return db.sql("delete from portfolio_elements where portfolio_id = :id and artist_id = :a returning image_path")
                .param("id", id).param("a", artistId).query(String.class).optional()
                .orElseThrow(() -> new IllegalArgumentException("Работа не найдена"));
    }

    public Optional<String> portfolioPathFor(long id, long viewerId, String viewerRole) {
        return db.sql("select image_path, artist_id from portfolio_elements where portfolio_id = :id").param("id", id)
                .query((rs, i) -> new Object[]{rs.getString(1), rs.getLong(2)}).optional()
                .filter(r -> "EDITOR".equals(viewerRole) || ("ARTIST".equals(viewerRole) && (Long) r[1] == viewerId))
                .map(r -> (String) r[0]);
    }

    public List<ArtistRow> artists() {
        return db.sql("""
                select u.user_id, u.surname, u.name, (select count(*) from portfolio_elements p where p.artist_id = u.user_id)
                  from users u join roles r on r.role_id = u.role_id where r.code = 'ARTIST' and u.is_active
                """).query((rs, i) -> new ArtistRow(rs.getLong(1), fio(rs.getString(2), rs.getString(3)), rs.getInt(4))).list()
                .stream().sorted(Comparator.comparing(ArtistRow::name, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    public Optional<ArtistRow> artist(long id) {
        return artists().stream().filter(a -> a.id() == id).findFirst();
    }

    // ---------- задания и иллюстрации ----------
    public List<Task> tasks(long artistId) {
        return db.sql("""
                select p.project_id, m.name, a.surname, a.name, p.status
                  from project_artists pa join projects p on p.project_id = pa.project_id
                  join manuscripts m on m.manuscript_id = p.manuscript_id join users a on a.user_id = m.author_id
                 where pa.artist_id = :a order by p.project_id desc
                """).param("a", artistId)
                .query((rs, i) -> new Task(rs.getLong(1), rs.getString(2), fio(rs.getString(3), rs.getString(4)), rs.getString(5))).list();
    }

    public List<Illustration> illustrationsForProject(long projectId) {
        return db.sql(ILL_SEL + " where pi.project_id = :p order by i.illustration_id").param("p", projectId).query(this::ill).list();
    }

    public List<Illustration> illustrationsOf(long artistId, long projectId) {
        return db.sql(ILL_SEL + " where pi.project_id = :p and i.artist_id = :a order by i.illustration_id")
                .param("p", projectId).param("a", artistId).query(this::ill).list();
    }

    @Transactional
    public long addIllustration(long artistId, long projectId, String purpose, String path) {
        if (!"cover".equals(purpose) && !"inner".equals(purpose)) throw new IllegalArgumentException("Назначение: обложка или внутренняя иллюстрация");
        Long ok = db.sql("""
                select count(*) from project_artists pa join projects p on p.project_id = pa.project_id
                 where pa.artist_id = :a and pa.project_id = :p and p.status = 'editing'
                """).param("a", artistId).param("p", projectId).query(Long.class).single();
        if (ok == null || ok == 0) throw new IllegalArgumentException("Вы не назначены на этот проект, либо он уже передан в производство");
        if ("cover".equals(purpose)) {
            Long has = db.sql("""
                    select count(*) from illustrations i join project_illustrations pi on pi.illustration_id = i.illustration_id
                     where pi.project_id = :p and i.purpose = 'cover' and i.status = 'approved'
                    """).param("p", projectId).query(Long.class).single();
            if (has != null && has > 0) throw new IllegalArgumentException("Обложка уже согласована");
        }
        long id = db.sql("insert into illustrations(artist_id, image_path, purpose) values (:a, :path, :pu) returning illustration_id")
                .param("a", artistId).param("path", path).param("pu", purpose).query(Long.class).single();
        db.sql("insert into project_illustrations(project_id, illustration_id) values (:p, :i)").param("p", projectId).param("i", id).update();
        return id;
    }

    @Transactional
    public void replaceIllustration(long id, long artistId, String path) {
        int n = db.sql("""
                update illustrations set image_path = :p, status = 'uploaded', add_date = now()
                 where illustration_id = :id and artist_id = :a and status <> 'approved'
                """).param("p", path).param("id", id).param("a", artistId).update();
        if (n == 0) throw new IllegalArgumentException("Иллюстрацию нельзя заменить: она согласована или не ваша");
    }

    /** Согласование иллюстрации редактором проекта. */
    @Transactional
    public void review(long id, long editorId, boolean approve) {
        int n = db.sql("""
                update illustrations i set status = :s
                  from project_illustrations pi join projects p on p.project_id = pi.project_id
                 where pi.illustration_id = i.illustration_id and i.illustration_id = :id
                   and p.editor_id = :e and p.status = 'editing' and i.status = 'uploaded'
                """).param("s", approve ? "approved" : "rejected").param("id", id).param("e", editorId).update();
        if (n == 0) throw new IllegalArgumentException("Решение уже принято, либо иллюстрация не относится к вашему проекту");
    }

    public List<Version> versions(long illustrationId) {
        return db.sql("select history_id, add_date from illustration_history where illustration_id = :i order by history_id desc")
                .param("i", illustrationId).query((rs, i) -> new Version(rs.getLong(1), rs.getObject(2, LocalDateTime.class))).list();
    }

    /** Кто какую иллюстрацию вправе открыть: автор файла, редактор проекта, менеджер производства (для готовых проектов). */
    public Optional<String> illustrationPathFor(long id, long viewerId, String role) {
        return db.sql("""
                select i.image_path, i.artist_id, p.editor_id, p.status
                  from illustrations i left join project_illustrations pi on pi.illustration_id = i.illustration_id
                  left join projects p on p.project_id = pi.project_id where i.illustration_id = :id
                """).param("id", id).query((rs, n) -> new Object[]{rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getString(4)}).optional()
                .filter(r -> ("ARTIST".equals(role) && (Long) r[1] == viewerId) || ("EDITOR".equals(role) && (Long) r[2] == viewerId)
                        || ("PRODUCTION".equals(role) && r[3] != null && !"editing".equals(r[3])))
                .map(r -> (String) r[0]);
    }

    public Optional<String> versionPathFor(long historyId, long viewerId, String role) {
        return db.sql("""
                select h.image_path, i.artist_id, p.editor_id
                  from illustration_history h join illustrations i on i.illustration_id = h.illustration_id
                  left join project_illustrations pi on pi.illustration_id = i.illustration_id
                  left join projects p on p.project_id = pi.project_id where h.history_id = :id
                """).param("id", historyId).query((rs, n) -> new Object[]{rs.getString(1), rs.getLong(2), rs.getLong(3)}).optional()
                .filter(r -> ("ARTIST".equals(role) && (Long) r[1] == viewerId) || ("EDITOR".equals(role) && (Long) r[2] == viewerId))
                .map(r -> (String) r[0]);
    }
}
