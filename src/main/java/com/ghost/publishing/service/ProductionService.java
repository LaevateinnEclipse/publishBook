package com.ghost.publishing.service;

import com.ghost.publishing.crypto.CryptoService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Тираж и производство. Тираж планирует редактор проекта (типография + материалы + число экземпляров; цену считает БД
 * как прайс типографии за формат × тираж). Менеджер производства скачивает макет, подтверждает начало производства
 * и подтверждает завершение с проверкой качества.
 */
@Service
public class ProductionService {
    public record ProdRow(long projectId, String title, String author, String status, Long layoutId, String layoutStatus, int editions) {}
    public record Material(long id, String name) {}
    public record PrintHouse(long id, String name, String email) {}
    public record Price(long printingId, String name, String email, BigDecimal pricePerCopy) {}
    public record PriceRow(String house, String email, String format, BigDecimal pricePerCopy) {}
    public record Edition(long id, long layoutId, long projectId, String title, String printing, String printingEmail,
                          int copies, BigDecimal price, String status, int pages, String format, LocalDate launch, LocalDate end,
                          String materials) {}

    private static final String ED_SEL = """
            select e.edition_id, e.layout_id, l.project_id, m.name as title, ph.name as printing, ph.email, e.copies, e.price,
                   e.status, l.pages, l.format, e.launch_date, e.end_date,
                   coalesce((select string_agg(mt.name, ', ' order by mt.name) from edition_materials em
                               join materials mt on mt.material_id = em.material_id where em.edition_id = e.edition_id), '') as materials
              from editions e join layouts l on l.layout_id = e.layout_id join projects p on p.project_id = l.project_id
              join manuscripts m on m.manuscript_id = p.manuscript_id join printing_houses ph on ph.printing_id = e.printing_id
            """;

    private final JdbcClient db;
    private final CryptoService crypto;

    public ProductionService(JdbcClient db, CryptoService crypto) {
        this.db = db;
        this.crypto = crypto;
    }

    /** Проекты, переданные в производство (и уже печатающиеся / изданные). */
    public List<ProdRow> projects() {
        return db.sql("""
                select p.project_id, m.name, a.surname, a.name, p.status, l.layout_id, l.status,
                       (select count(*) from editions e where e.layout_id = l.layout_id)
                  from projects p join manuscripts m on m.manuscript_id = p.manuscript_id join users a on a.user_id = m.author_id
                  left join layouts l on l.project_id = p.project_id
                 where p.status in ('ready_for_production', 'in_production', 'published') order by p.last_change_date desc
                """).query((rs, i) -> {
            long lid = rs.getLong(6);
            boolean has = !rs.wasNull();
            return new ProdRow(rs.getLong(1), rs.getString(2), (crypto.decrypt(rs.getString(3)) + " " + crypto.decrypt(rs.getString(4))).trim(),
                    rs.getString(5), has ? lid : null, rs.getString(7), rs.getInt(8));
        }).list();
    }

    public List<Material> materials() {
        return db.sql("select material_id, name from materials order by name")
                .query((rs, i) -> new Material(rs.getLong(1), rs.getString(2))).list();
    }

    public List<PrintHouse> printingHouses() {
        return db.sql("select printing_id, name, email from printing_houses order by name")
                .query((rs, i) -> new PrintHouse(rs.getLong(1), rs.getString(2), rs.getString(3))).list();
    }

    /** Типографии, которые печатают этот формат, и цена за экземпляр. */
    public List<Price> pricesForFormat(long formatId) {
        return db.sql("""
                select ph.printing_id, ph.name, ph.email, pp.price_per_copy from printing_prices pp
                  join printing_houses ph on ph.printing_id = pp.printing_id where pp.format_id = :f order by ph.name
                """).param("f", formatId)
                .query((rs, i) -> new Price(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4))).list();
    }

    /** Весь прайс: типография × формат. */
    public List<PriceRow> priceList() {
        return db.sql("""
                select ph.name, ph.email, f.name, pp.price_per_copy from printing_prices pp
                  join printing_houses ph on ph.printing_id = pp.printing_id join book_formats f on f.format_id = pp.format_id
                 order by ph.name, f.format_id
                """).query((rs, i) -> new PriceRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4))).list();
    }

    // ---------- тиражи ----------
    public BigDecimal calcCost(long layoutId, long printingId, int copies) {
        return db.sql("select fn_calc_edition_cost(cast(:l as bigint), cast(:p as int), cast(:c as int))")
                .param("l", layoutId).param("p", printingId).param("c", copies).query(BigDecimal.class).single();
    }

    /** Планирование тиража редактором проекта: стоимость и допустимость считает БД; материалы — в той же транзакции. */
    @Transactional
    public long createEdition(long layoutId, long editorId, long printingId, int copies, List<Long> materialIds) {
        Long own = db.sql("select count(*) from layouts l join projects p on p.project_id = l.project_id where l.layout_id = :l and p.editor_id = :e")
                .param("l", layoutId).param("e", editorId).query(Long.class).single();
        if (own == null || own == 0) throw new IllegalArgumentException("Макет не найден или принадлежит чужому проекту");
        Set<Long> ids = materialIds == null ? Set.of() : new LinkedHashSet<>(materialIds);
        if (ids.isEmpty()) throw new IllegalArgumentException("Выберите хотя бы один материал");
        long id = db.sql("select fn_create_edition(cast(:l as bigint), cast(:p as int), cast(:c as int))")
                .param("l", layoutId).param("p", printingId).param("c", copies).query(Long.class).single();
        for (long m : ids) {
            db.sql("insert into edition_materials(edition_id, material_id) values (:e, :m)").param("e", id).param("m", m).update();
        }
        return id;
    }

    @Transactional
    public void deleteEdition(long editionId, long editorId) {
        int n = db.sql("""
                delete from editions e using layouts l, projects p
                 where e.edition_id = :e and e.status = 'planned' and l.layout_id = e.layout_id
                   and p.project_id = l.project_id and p.editor_id = :u
                """).param("e", editionId).param("u", editorId).update();
        if (n == 0) throw new IllegalArgumentException("Удалить можно только запланированный тираж своего проекта");
    }

    /** Менеджер производства подтверждает начало производства. */
    @Transactional
    public void start(long editionId) {
        db.sql("select fn_start_edition(cast(:e as bigint))").param("e", editionId).query().listOfRows();
    }

    /** Менеджер производства подтверждает, что тираж готов и качество проверено. */
    @Transactional
    public void finish(long editionId, boolean qualityChecked) {
        if (!qualityChecked) throw new IllegalArgumentException("Подтвердите, что качество тиража проверено");
        db.sql("select fn_finish_edition(cast(:e as bigint))").param("e", editionId).query().listOfRows();
    }

    private Edition ed(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new Edition(rs.getLong("edition_id"), rs.getLong("layout_id"), rs.getLong("project_id"), rs.getString("title"),
                rs.getString("printing"), rs.getString("email"), rs.getInt("copies"), rs.getBigDecimal("price"), rs.getString("status"),
                rs.getInt("pages"), rs.getString("format"), rs.getObject("launch_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                rs.getString("materials"));
    }

    public List<Edition> editions() {
        return db.sql(ED_SEL + " where p.status <> 'editing' order by e.edition_id desc").query(this::ed).list();
    }

    public List<Edition> editionsOfLayout(long layoutId) {
        return db.sql(ED_SEL + " where e.layout_id = :l order by e.edition_id desc").param("l", layoutId).query(this::ed).list();
    }

    public List<Edition> editionsOfProject(long projectId) {
        return db.sql(ED_SEL + " where l.project_id = :p order by e.edition_id desc").param("p", projectId).query(this::ed).list();
    }

    public Optional<Edition> edition(long id) {
        return db.sql(ED_SEL + " where e.edition_id = :id").param("id", id).query(this::ed).optional();
    }
}
