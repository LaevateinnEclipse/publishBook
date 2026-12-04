package com.ghost.publishing.service;

import com.ghost.publishing.crypto.CryptoService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ghost.publishing.report.ContractPdf;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Service
public class ContractService {

    public record Contract(long id, String number, String type, String status, String party, String title,
                           long manuscriptId, BigDecimal price, LocalDate signed, LocalDate end, String conditions) {}

    private static final String SEL = """
            select c.contract_id, c.contract_number, c.contract_type, c.validity_status, c.price, c.signing_date,
                   c.end_date, c.conditions, coalesce(c.manuscript_id, 0) as manuscript_id, u.surname, u.name,
                   coalesce(m.name, '—') as title
              from contracts c join users u on u.user_id = c.party_id
              left join projects pr on pr.project_id = c.project_id
              left join manuscripts m on m.manuscript_id = coalesce(c.manuscript_id, pr.manuscript_id)
            """;

    private final JdbcClient db;
    private final CryptoService crypto;

    public ContractService(JdbcClient db, CryptoService crypto) {
        this.db = db;
        this.crypto = crypto;
    }

    private Contract map(ResultSet rs, int i) throws SQLException {
        return new Contract(rs.getLong("contract_id"), rs.getString("contract_number"), rs.getString("contract_type"),
                rs.getString("validity_status"), (crypto.decrypt(rs.getString("surname")) + " " + crypto.decrypt(rs.getString("name"))).trim(),
                rs.getString("title"), rs.getLong("manuscript_id"), rs.getBigDecimal("price"),
                rs.getObject("signing_date", LocalDate.class), rs.getObject("end_date", LocalDate.class), rs.getString("conditions"));
    }

    public List<Contract> forParty(long userId) {
        return db.sql(SEL + " where c.party_id = :u order by c.created_at desc").param("u", userId).query(this::map).list();
    }

    public Optional<Contract> forManuscript(long manuscriptId) {
        return db.sql(SEL + " where c.manuscript_id = :m and c.contract_type = 'author' and c.validity_status <> 'invalid'")
                .param("m", manuscriptId).query(this::map).optional();
    }

    @Transactional
    public long createForManuscript(long editorId, long manuscriptId, BigDecimal price, String conditions, LocalDate end) {
        if (price == null || price.signum() <= 0) throw new IllegalArgumentException("Сумма договора должна быть положительной");
        if (price.scale() > 2 || price.compareTo(new BigDecimal("100000000")) >= 0) throw new IllegalArgumentException("Некорректная сумма договора");
        if (conditions == null || conditions.isBlank() || conditions.length() > 4000) throw new IllegalArgumentException("Условия договора: от 1 до 4000 символов");
        if (end != null && !end.isAfter(LocalDate.now())) throw new IllegalArgumentException("Дата окончания должна быть в будущем");
        Long authorId = db.sql("select author_id from manuscripts where manuscript_id = :m").param("m", manuscriptId)
                .query(Long.class).optional().orElseThrow(() -> new IllegalArgumentException("Рукопись не найдена"));
        // допустимость (рукопись принята, договор один) дополнительно гарантирует триггер и уникальный индекс в БД
        return db.sql("""
                insert into contracts(contract_number, contract_type, party_id, editor_id, manuscript_id, conditions, price, end_date)
                values ('GH-' || to_char(now(), 'YYYY') || '-' || lpad(nextval('contract_seq')::text, 4, '0'),
                        'author', :party, :editor, :m, :cond, :price, :end)
                returning contract_id
                """).param("party", authorId).param("editor", editorId).param("m", manuscriptId)
                .param("cond", conditions.trim()).param("price", price).param("end", end).query(Long.class).single();
    }

    public List<Contract> forProject(long projectId) {
        return db.sql(SEL + " where c.project_id = :p and c.contract_type = 'artist' order by c.created_at desc")
                .param("p", projectId).query(this::map).list();
    }

    /** Договор с художником, назначенным на проект (создаёт редактор этого проекта). */
    @Transactional
    public long createForArtist(long editorId, long projectId, long artistId, BigDecimal price, String conditions, LocalDate end) {
        if (price == null || price.signum() <= 0) throw new IllegalArgumentException("Сумма договора должна быть положительной");
        if (price.scale() > 2 || price.compareTo(new BigDecimal("100000000")) >= 0) throw new IllegalArgumentException("Некорректная сумма договора");
        if (conditions == null || conditions.isBlank() || conditions.length() > 4000) throw new IllegalArgumentException("Условия договора: от 1 до 4000 символов");
        if (end != null && !end.isAfter(LocalDate.now())) throw new IllegalArgumentException("Дата окончания должна быть в будущем");
        return db.sql("""
                insert into contracts(contract_number, contract_type, party_id, editor_id, project_id, conditions, price, end_date)
                select 'GH-' || to_char(now(), 'YYYY') || '-' || lpad(nextval('contract_seq')::text, 4, '0'),
                       'artist', cast(:party as bigint), cast(:editor as bigint), p.project_id, cast(:cond as text),
                       cast(:price as numeric), cast(:end as date)
                  from projects p where p.project_id = :p and p.editor_id = :editor and p.status = 'editing'
                returning contract_id
                """).param("party", artistId).param("editor", editorId).param("p", projectId)
                .param("cond", conditions.trim()).param("price", price).param("end", end).query(Long.class).optional()
                .orElseThrow(() -> new IllegalArgumentException("Проект не найден или не принадлежит вам"));
    }

    /** Подписание: вся логика (подпись + создание проекта) выполняется одной транзакцией в БД. */
    @Transactional
    public Long sign(long contractId, long userId) {
        return db.sql("select fn_sign_contract(:c, :u)").param("c", contractId).param("u", userId)
                .query(Long.class).optional().orElse(null);
    }

    /** Данные для печатного договора. Доступ: бухгалтер, сам исполнитель (автор/художник) и редактор, оформивший договор. */
    public Optional<ContractPdf.Data> pdfData(long contractId, long viewerId, String role) {
        record Row(long partyId, long editorId, ContractPdf.Data data) {}
        return db.sql("""
                select c.contract_number, c.contract_type, c.validity_status, c.price, cast(c.created_at as date), c.signing_date, c.end_date,
                       c.conditions, coalesce(m.name, '—'), c.party_id, c.editor_id,
                       up.surname, up.name, up.email, up.phone, ue.surname, ue.name, ua.surname, ua.name
                  from contracts c join users up on up.user_id = c.party_id join users ue on ue.user_id = c.editor_id
                  left join projects pr on pr.project_id = c.project_id
                  left join manuscripts m on m.manuscript_id = coalesce(c.manuscript_id, pr.manuscript_id)
                  left join users ua on ua.user_id = m.author_id
                 where c.contract_id = :id
                """).param("id", contractId).query((rs, i) -> {
            String party = (crypto.decrypt(rs.getString(12)) + " " + crypto.decrypt(rs.getString(13))).trim();
            String editor = (crypto.decrypt(rs.getString(16)) + " " + crypto.decrypt(rs.getString(17))).trim();
            String author = rs.getString(18) == null ? party : (crypto.decrypt(rs.getString(18)) + " " + crypto.decrypt(rs.getString(19))).trim();
            return new Row(rs.getLong(10), rs.getLong(11), new ContractPdf.Data(rs.getString(1), rs.getString(2), rs.getString(3),
                    rs.getBigDecimal(4), rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class), rs.getObject(7, LocalDate.class),
                    rs.getString(8), rs.getString(9), author, party, crypto.decrypt(rs.getString(14)), crypto.decrypt(rs.getString(15)), editor));
        }).optional()
                .filter(r -> "ACCOUNTANT".equals(role) || r.partyId() == viewerId || r.editorId() == viewerId)
                .map(Row::data);
    }
}
