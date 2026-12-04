package com.ghost.publishing.report;

import com.ghost.publishing.crypto.CryptoService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Отчёты и показатели для аналитика и бухгалтера. Все запросы — только чтение.
 * Персональные данные (имена сторон договоров) подставляются только если вызывающая роль вправе их видеть (pii = true);
 * аналитик получает обезличенные данные: «автор № 12».
 */
@Service
public class ReportService {
    public record Kpi(String label, String value, String hint) {}
    public record Dash(List<Kpi> kpis, Map<String, Long> funnel, List<String> months, List<BigDecimal> accrued,
                       List<BigDecimal> paid, Map<String, Long> editions, Map<String, Long> contracts) {}

    public static final Map<String, String> TITLES = new LinkedHashMap<>();
    static {
        TITLES.put("income", "Доходы и собираемость");
        TITLES.put("contracts", "Договоры и выплаты");
        TITLES.put("payments", "Журнал выплат");
        TITLES.put("manuscripts", "Воронка рукописей по месяцам");
        TITLES.put("editions", "Тиражи и стоимость печати");
    }

    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "ACCOUNTANT", Set.of("income", "contracts", "payments"),
            "ANALYST", Set.of("income", "contracts", "payments", "manuscripts", "editions"));
    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final Map<String, String> STATUS = Map.of("pending", "ждёт подписи", "active", "действует", "invalid", "недействителен",
            "planned", "запланирован", "printing", "в печати", "done", "завершён");

    private final JdbcClient db;
    private final CryptoService crypto;

    public ReportService(JdbcClient db, CryptoService crypto) {
        this.db = db;
        this.crypto = crypto;
    }

    public Map<String, String> typesFor(String role) {
        Set<String> ok = ALLOWED.getOrDefault(role, Set.of());
        Map<String, String> r = new LinkedHashMap<>();
        TITLES.forEach((k, v) -> { if (ok.contains(k)) r.put(k, v); });
        return r;
    }

    public static void checkPeriod(LocalDate from, LocalDate to) {
        if (from == null || to == null) throw new IllegalArgumentException("Укажите период отчёта");
        if (to.isBefore(from)) throw new IllegalArgumentException("Дата «по» раньше даты «с»");
        if (from.plusYears(5).isBefore(to)) throw new IllegalArgumentException("Период не должен превышать 5 лет");
    }

    @Transactional(readOnly = true)
    public Report build(String role, String type, LocalDate from, LocalDate to) {
        if (!typesFor(role).containsKey(type)) throw new IllegalArgumentException("Этот отчёт вам недоступен");
        checkPeriod(from, to);
        boolean pii = "ACCOUNTANT".equals(role);
        String sub = "Период: " + D.format(from) + " — " + D.format(to) + (pii ? "" : " · данные обезличены");
        return switch (type) {
            case "income" -> income(from, to, sub);
            case "contracts" -> contracts(from, to, sub, pii);
            case "payments" -> payments(from, to, sub, pii);
            case "manuscripts" -> manuscripts(from, to, sub);
            default -> editions(from, to, sub);
        };
    }

    private Report income(LocalDate from, LocalDate to, String sub) {
        List<List<Object>> rows = new ArrayList<>();
        BigDecimal ta = BigDecimal.ZERO, tp = BigDecimal.ZERO;
        var list = db.sql("select to_char(month, 'YYYY-MM'), accrued, paid from fn_income_by_month(cast(:f as date), cast(:t as date)) order by month")
                .param("f", from).param("t", to).query((rs, i) -> new BigDecimal[]{rs.getBigDecimal(2), rs.getBigDecimal(3)}).list();
        List<String> labels = db.sql("select to_char(month, 'YYYY-MM') from fn_income_by_month(cast(:f as date), cast(:t as date)) order by month")
                .param("f", from).param("t", to).query(String.class).list();
        for (int i = 0; i < list.size(); i++) {
            BigDecimal a = list.get(i)[0], p = list.get(i)[1];
            rows.add(List.of(labels.get(i), a, p, a.subtract(p), pct(p, a)));
            ta = ta.add(a);
            tp = tp.add(p);
        }
        return new Report("income", TITLES.get("income"), sub + " · начислено — по дате подписания договора, выплачено — по дате платежа",
                List.of("Месяц", "Начислено, ₽", "Выплачено, ₽", "Не выплачено, ₽", "Собираемость, %"), rows,
                List.of("Итого", ta, tp, ta.subtract(tp), pct(tp, ta)));
    }

    private Report contracts(LocalDate from, LocalDate to, String sub, boolean pii) {
        var rows = db.sql("""
                select c.contract_number, c.contract_type, c.party_id, u.surname, u.name, coalesce(m.name, '—'), c.signing_date,
                       c.validity_status, c.price, coalesce((select sum(p.amount) from payments p where p.contract_id = c.contract_id), 0)
                  from contracts c join users u on u.user_id = c.party_id
                  left join projects pr on pr.project_id = c.project_id
                  left join manuscripts m on m.manuscript_id = coalesce(c.manuscript_id, pr.manuscript_id)
                 where coalesce(c.signing_date, c.created_at::date) between cast(:f as date) and cast(:t as date)
                 order by c.contract_id
                """).param("f", from).param("t", to).query((rs, i) -> {
            BigDecimal price = rs.getBigDecimal(9), paid = rs.getBigDecimal(10);
            boolean author = "author".equals(rs.getString(2));
            String party = pii ? (crypto.decrypt(rs.getString(4)) + " " + crypto.decrypt(rs.getString(5))).trim()
                    : (author ? "автор № " : "художник № ") + rs.getLong(3);
            LocalDate signed = rs.getObject(7, LocalDate.class);
            List<Object> row = new ArrayList<>();
            row.add(rs.getString(1)); row.add(author ? "автор" : "художник"); row.add(party); row.add(rs.getString(6));
            row.add(signed == null ? "" : D.format(signed)); row.add(STATUS.getOrDefault(rs.getString(8), rs.getString(8)));
            row.add(price); row.add(paid); row.add(price.subtract(paid));
            return row;
        }).list();
        BigDecimal tp = BigDecimal.ZERO, tpaid = BigDecimal.ZERO;
        for (var r : rows) { tp = tp.add((BigDecimal) r.get(6)); tpaid = tpaid.add((BigDecimal) r.get(7)); }
        return new Report("contracts", TITLES.get("contracts"), sub,
                List.of("Договор", "Тип", "Сторона", "Предмет", "Подписан", "Статус", "Сумма, ₽", "Выплачено, ₽", "Остаток, ₽"),
                new ArrayList<>(rows), java.util.Arrays.asList("Итого", null, null, null, null, null, tp, tpaid, tp.subtract(tpaid)));
    }

    private Report payments(LocalDate from, LocalDate to, String sub, boolean pii) {
        var rows = db.sql("""
                select p.payment_date, c.contract_number, c.contract_type, c.party_id, u.surname, u.name, p.amount, p.invoice_id
                  from payments p join contracts c on c.contract_id = p.contract_id join users u on u.user_id = c.party_id
                 where p.payment_date::date between cast(:f as date) and cast(:t as date) order by p.payment_id
                """).param("f", from).param("t", to).query((rs, i) -> {
            boolean author = "author".equals(rs.getString(3));
            String party = pii ? (crypto.decrypt(rs.getString(5)) + " " + crypto.decrypt(rs.getString(6))).trim()
                    : (author ? "автор № " : "художник № ") + rs.getLong(4);
            long inv = rs.getLong(8);
            boolean hasInv = !rs.wasNull();
            List<Object> row = new ArrayList<>();
            row.add(D.format(rs.getTimestamp(1).toLocalDateTime().toLocalDate())); row.add(rs.getString(2)); row.add(party);
            row.add(rs.getBigDecimal(7)); row.add(hasInv ? "счёт № " + inv : "—");
            return row;
        }).list();
        BigDecimal t = BigDecimal.ZERO;
        for (var r : rows) t = t.add((BigDecimal) r.get(3));
        return new Report("payments", TITLES.get("payments"), sub, List.of("Дата", "Договор", "Получатель", "Сумма, ₽", "Основание"),
                new ArrayList<>(rows), java.util.Arrays.asList("Итого", null, null, t, null));
    }

    private Report manuscripts(LocalDate from, LocalDate to, String sub) {
        var rows = db.sql("""
                select to_char(date_trunc('month', addition_date), 'YYYY-MM'), count(*),
                       count(*) filter (where status = 'approved'), count(*) filter (where status = 'rejected'),
                       count(*) filter (where status = 'submitted')
                  from manuscripts where addition_date::date between cast(:f as date) and cast(:t as date) group by 1 order by 1
                """).param("f", from).param("t", to).query((rs, i) -> {
            long app = rs.getLong(3), rej = rs.getLong(4);
            List<Object> row = new ArrayList<>();
            row.add(rs.getString(1)); row.add(rs.getLong(2)); row.add(app); row.add(rej); row.add(rs.getLong(5));
            row.add(app + rej == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(app * 100.0 / (app + rej)).setScale(1, RoundingMode.HALF_UP));
            return row;
        }).list();
        long a = 0, b = 0, c = 0, d = 0;
        for (var r : rows) { a += (Long) r.get(1); b += (Long) r.get(2); c += (Long) r.get(3); d += (Long) r.get(4); }
        return new Report("manuscripts", TITLES.get("manuscripts"), sub,
                List.of("Месяц", "Загружено", "Принято", "Отклонено", "На рассмотрении", "Принято от решённых, %"), new ArrayList<>(rows),
                List.of("Итого", a, b, c, d, b + c == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(b * 100.0 / (b + c)).setScale(1, RoundingMode.HALF_UP)));
    }

    private Report editions(LocalDate from, LocalDate to, String sub) {
        var rows = db.sql("""
                select e.edition_id, m.name, ph.name, e.copies, e.price, e.status, e.launch_date, e.end_date
                  from editions e join layouts l on l.layout_id = e.layout_id join projects p on p.project_id = l.project_id
                  join manuscripts m on m.manuscript_id = p.manuscript_id join printing_houses ph on ph.printing_id = e.printing_id
                 where e.launch_date is null or e.launch_date between cast(:f as date) and cast(:t as date) order by e.edition_id
                """).param("f", from).param("t", to).query((rs, i) -> {
            BigDecimal price = rs.getBigDecimal(5);
            int copies = rs.getInt(4);
            LocalDate ls = rs.getObject(7, LocalDate.class), en = rs.getObject(8, LocalDate.class);
            List<Object> row = new ArrayList<>();
            row.add(rs.getLong(1)); row.add(rs.getString(2)); row.add(rs.getString(3)); row.add(copies); row.add(price);
            row.add(price.divide(BigDecimal.valueOf(copies), 2, RoundingMode.HALF_UP));
            row.add(STATUS.getOrDefault(rs.getString(6), rs.getString(6))); row.add(ls == null ? "" : D.format(ls)); row.add(en == null ? "" : D.format(en));
            return row;
        }).list();
        long copies = 0;
        BigDecimal cost = BigDecimal.ZERO;
        for (var r : rows) { copies += (Integer) r.get(3); cost = cost.add((BigDecimal) r.get(4)); }
        return new Report("editions", TITLES.get("editions"), sub,
                List.of("№", "Издание", "Типография", "Экземпляров", "Стоимость, ₽", "₽ за экз.", "Статус", "Запуск", "Готов"), new ArrayList<>(rows),
                java.util.Arrays.asList("Итого", null, null, copies, cost, copies == 0 ? BigDecimal.ZERO : cost.divide(BigDecimal.valueOf(copies), 2, RoundingMode.HALF_UP), null, null, null));
    }

    // ---------- дашборд аналитика ----------
    @Transactional(readOnly = true)
    public Dash dashboard(LocalDate from, LocalDate to) {
        checkPeriod(from, to);
        var inc = income(from, to, "");
        List<String> months = new ArrayList<>();
        List<BigDecimal> accrued = new ArrayList<>(), paid = new ArrayList<>();
        for (var r : inc.rows()) { months.add((String) r.get(0)); accrued.add((BigDecimal) r.get(1)); paid.add((BigDecimal) r.get(2)); }
        BigDecimal ta = (BigDecimal) inc.totals().get(1), tp = (BigDecimal) inc.totals().get(2);

        long up = one("select count(*) from manuscripts"), ap = one("select count(*) from manuscripts where status = 'approved'"),
                rj = one("select count(*) from manuscripts where status = 'rejected'");
        long signed = one("select count(*) from contracts where contract_type = 'author' and validity_status = 'active'");
        long published = one("select count(*) from projects where status = 'published'");
        Map<String, Long> funnel = new LinkedHashMap<>();
        funnel.put("Загружено", up); funnel.put("Принято", ap); funnel.put("Договор подписан", signed); funnel.put("Издано", published);

        Map<String, Long> ed = new LinkedHashMap<>();
        ed.put("запланировано", one("select count(*) from editions where status = 'planned'"));
        ed.put("в печати", one("select count(*) from editions where status = 'printing'"));
        ed.put("завершено", one("select count(*) from editions where status = 'done'"));
        Map<String, Long> ct = new LinkedHashMap<>();
        ct.put("ждут подписи", one("select count(*) from contracts where validity_status = 'pending'"));
        ct.put("действуют", one("select count(*) from contracts where validity_status = 'active'"));

        Double days = db.sql("select avg(extract(epoch from (reviewed_at - addition_date))) / 86400 from manuscripts where reviewed_at is not null")
                .query(Double.class).optional().orElse(null);
        List<Kpi> k = new ArrayList<>();
        k.add(new Kpi("Начислено", money(ta), "за выбранный период"));
        k.add(new Kpi("Выплачено", money(tp), "за выбранный период"));
        k.add(new Kpi("Собираемость", pct(tp, ta) + " %", "выплачено / начислено"));
        k.add(new Kpi("Принято рукописей", ap + rj == 0 ? "—" : Math.round(ap * 100.0 / (ap + rj)) + " %", "от рассмотренных"));
        k.add(new Kpi("Срок решения", days == null ? "—" : String.format(java.util.Locale.ROOT, "%.1f дн.", days), "от загрузки до решения"));
        k.add(new Kpi("Выпущено экземпляров", String.valueOf(one("select coalesce(sum(copies), 0) from editions where status = 'done'")), "по завершённым тиражам"));
        return new Dash(k, funnel, months, accrued, paid, ed, ct);
    }

    private long one(String sql) {
        Long n = db.sql(sql).query(Long.class).single();
        return n == null ? 0 : n;
    }

    private static BigDecimal pct(BigDecimal part, BigDecimal whole) {
        return whole.signum() == 0 ? BigDecimal.ZERO : part.multiply(BigDecimal.valueOf(100)).divide(whole, 1, RoundingMode.HALF_UP);
    }

    private static String money(BigDecimal v) {
        return String.format(java.util.Locale.ROOT, "%,.0f ₽", v).replace(',', ' ');
    }
}
