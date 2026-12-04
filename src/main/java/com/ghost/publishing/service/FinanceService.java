package com.ghost.publishing.service;

import com.ghost.publishing.crypto.CryptoService;
import com.ghost.publishing.util.Page;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Бухгалтерия: реестр договоров, счета, выплаты. Правила (лимиты, неизменяемость) дублируются триггерами БД. */
@Service
public class FinanceService {
    public record ContractRow(long id, String number, String type, String status, String party, String subject, BigDecimal price,
                              BigDecimal invoiced, BigDecimal paid, LocalDate signed) {}
    public record Invoice(long id, BigDecimal amount, LocalDate issued, String status, BigDecimal paid) {}
    public record Payment(long id, String contract, BigDecimal amount, LocalDateTime at, Long invoiceId) {}

    private static final String SEL = """
            select c.contract_id, c.contract_number, c.contract_type, c.validity_status, u.surname, u.name,
                   coalesce(m.name, '—') as subject, c.price, c.signing_date,
                   coalesce((select sum(i.amount) from invoices i where i.contract_id = c.contract_id), 0) as invoiced,
                   coalesce((select sum(p.amount) from payments p where p.contract_id = c.contract_id), 0) as paid
              from contracts c join users u on u.user_id = c.party_id
              left join projects pr on pr.project_id = c.project_id
              left join manuscripts m on m.manuscript_id = coalesce(c.manuscript_id, pr.manuscript_id)
            """;

    private final JdbcClient db;
    private final CryptoService crypto;

    public FinanceService(JdbcClient db, CryptoService crypto) {
        this.db = db;
        this.crypto = crypto;
    }

    private ContractRow map(ResultSet rs, int i) throws SQLException {
        return new ContractRow(rs.getLong("contract_id"), rs.getString("contract_number"), rs.getString("contract_type"),
                rs.getString("validity_status"), (crypto.decrypt(rs.getString("surname")) + " " + crypto.decrypt(rs.getString("name"))).trim(),
                rs.getString("subject"), rs.getBigDecimal("price"), rs.getBigDecimal("invoiced"), rs.getBigDecimal("paid"),
                rs.getObject("signing_date", LocalDate.class));
    }

    public Page<ContractRow> registry(String type, String status, String q, String sort, boolean desc, int page, int size) {
        StringBuilder where = new StringBuilder(" where 1 = 1");
        Map<String, Object> p = new HashMap<>();
        if (type != null && !type.isBlank()) { where.append(" and c.contract_type = :type"); p.put("type", type); }
        if (status != null && !status.isBlank()) { where.append(" and c.validity_status = :status"); p.put("status", status); }
        if (q != null && !q.isBlank()) {
            where.append(" and c.contract_number ilike :q escape '\\'");
            p.put("q", "%" + q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        String col = switch (sort == null ? "" : sort) {
            case "number" -> "c.contract_number";
            case "price" -> "c.price";
            case "status" -> "c.validity_status";
            default -> "c.created_at";
        };
        long total = db.sql("select count(*) from contracts c" + where).params(p).query(Long.class).single();
        List<ContractRow> rows = db.sql(SEL + where + " order by " + col + (desc ? " desc" : " asc") + ", c.contract_id desc limit :lim offset :off")
                .params(p).param("lim", size).param("off", (page - 1) * size).query(this::map).list();
        return new Page<>(rows, total, page, size);
    }

    public Optional<ContractRow> contract(long id) {
        return db.sql(SEL + " where c.contract_id = :id").param("id", id).query(this::map).optional();
    }

    public List<Invoice> invoices(long contractId) {
        return db.sql("""
                select i.invoice_id, i.amount, i.issued_date, i.status,
                       coalesce((select sum(p.amount) from payments p where p.invoice_id = i.invoice_id), 0)
                  from invoices i where i.contract_id = :c order by i.invoice_id
                """).param("c", contractId).query((rs, n) -> new Invoice(rs.getLong(1), rs.getBigDecimal(2),
                rs.getObject(3, LocalDate.class), rs.getString(4), rs.getBigDecimal(5))).list();
    }

    public List<Payment> payments(long contractId) {
        return db.sql("""
                select p.payment_id, c.contract_number, p.amount, p.payment_date, p.invoice_id
                  from payments p join contracts c on c.contract_id = p.contract_id where p.contract_id = :c order by p.payment_id
                """).param("c", contractId).query(this::payment).list();
    }

    /** Выплаты, полученные автором/художником по своим договорам. */
    public List<Payment> paymentsOfParty(long userId) {
        return db.sql("""
                select p.payment_id, c.contract_number, p.amount, p.payment_date, p.invoice_id
                  from payments p join contracts c on c.contract_id = p.contract_id where c.party_id = :u order by p.payment_id desc
                """).param("u", userId).query(this::payment).list();
    }

    public Map<Long, BigDecimal> paidByContract(long userId) {
        Map<Long, BigDecimal> m = new HashMap<>();
        db.sql("select c.contract_id, coalesce(sum(p.amount), 0) from contracts c left join payments p on p.contract_id = c.contract_id where c.party_id = :u group by c.contract_id")
                .param("u", userId).query((rs, i) -> { m.put(rs.getLong(1), rs.getBigDecimal(2)); return null; }).list();
        return m;
    }

    private Payment payment(ResultSet rs, int i) throws SQLException {
        long inv = rs.getLong(5);
        return new Payment(rs.getLong(1), rs.getString(2), rs.getBigDecimal(3), rs.getObject(4, LocalDateTime.class), rs.wasNull() ? null : inv);
    }

    @Transactional
    public long issueInvoice(long contractId, BigDecimal amount) {
        money(amount);
        return db.sql("insert into invoices(contract_id, amount) values (:c, :a) returning invoice_id")
                .param("c", contractId).param("a", amount).query(Long.class).single();
    }

    @Transactional
    public long pay(long contractId, Long invoiceId, BigDecimal amount, long userId) {
        money(amount);
        long id = db.sql("insert into payments(contract_id, invoice_id, amount, created_by) values (:c, :i, :a, :u) returning payment_id")
                .param("c", contractId).param("i", invoiceId).param("a", amount).param("u", userId).query(Long.class).single();
        if (invoiceId != null) {
            db.sql("""
                    update invoices set status = 'paid' where invoice_id = :i and contract_id = :c
                       and amount <= (select coalesce(sum(p.amount), 0) from payments p where p.invoice_id = :i)
                    """).param("i", invoiceId).param("c", contractId).update();
        }
        return id;
    }

    private static void money(BigDecimal a) {
        if (a == null || a.signum() <= 0) throw new IllegalArgumentException("Сумма должна быть положительной");
        if (a.scale() > 2 || a.compareTo(new BigDecimal("100000000")) >= 0) throw new IllegalArgumentException("Некорректная сумма (не более 2 знаков после запятой)");
    }
}
