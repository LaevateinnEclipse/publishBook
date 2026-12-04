package com.ghost.publishing.service;

import com.ghost.publishing.config.GhostProps;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 1) Стартовый администратор БД — создаётся, только если администраторов нет (иначе в систему нельзя войти).
 * 2) Демо-данные (чтобы при защите не было «пустого экрана») — один раз, если в БД нет никого, кроме администратора.
 */
@Component
public class DemoDataLoader implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DemoDataLoader.class);

    private final GhostProps props;
    private final JdbcClient db;
    private final UserService users;
    private final ManuscriptService manuscripts;
    private final ContractService contracts;
    private final ProjectService projects;

    public DemoDataLoader(GhostProps props, JdbcClient db, UserService users, ManuscriptService manuscripts,
                          ContractService contracts, ProjectService projects) {
        this.props = props;
        this.db = db;
        this.users = users;
        this.manuscripts = manuscripts;
        this.contracts = contracts;
        this.projects = projects;
    }

    @Override
    public void run(ApplicationArguments args) {
        Long admins = db.sql("select count(*) from users u join roles r on r.role_id = u.role_id where r.code = 'ADMIN'")
                .query(Long.class).single();
        if (admins == null || admins == 0) {
            users.create("ADMIN", "Платон", "Системов", "Игоревич", null, props.adminEmail(), props.adminPassword());
            log.warn("Создан стартовый администратор БД: {}", props.adminEmail());
        }
        if (!props.demoData()) return;
        Long total = db.sql("select count(*) from users").query(Long.class).single();
        if (total != null && total > 1) return;
        String pw = props.demoPassword();

        long author = users.create("AUTHOR", "Ирина", "Вербицкая", "Олеговна", "+7 900 000-00-02", "author@ghost.pub", pw);
        long author2 = users.create("AUTHOR", "Тимур", "Нилов", null, "+7 900 000-00-12", "author2@ghost.pub", pw);
        long artist = users.create("ARTIST", "Мира", "Седова", "Андреевна", "+7 900 000-00-03", "artist@ghost.pub", pw);
        long editor = users.create("EDITOR", "Алексей", "Громов", "Павлович", "+7 900 000-00-04", "editor@ghost.pub", pw);
        long lit = users.create("LIT_EDITOR", "Софья", "Лаврова", "Дмитриевна", "+7 900 000-00-05", "literary@ghost.pub", pw);
        users.create("PRODUCTION", "Глеб", "Тарасов", "Сергеевич", "+7 900 000-00-06", "production@ghost.pub", pw);
        users.create("ANALYST", "Вера", "Кольцова", "Николаевна", "+7 900 000-00-07", "analyst@ghost.pub", pw);
        long accountant = users.create("ACCOUNTANT", "Лидия", "Маркова", "Петровна", "+7 900 000-00-08", "accountant@ghost.pub", pw);

        long gr = style("Графика"), wc = style("Акварель"), dg = style("Цифровая живопись");
        long novel = genre("Роман"), scifi = genre("Фантастика"), detective = genre("Детектив"), poetry = genre("Поэзия");

        long m1 = manuscripts.create(author, "Тихая типография", novel, wc, """
                Ноябрьский туман лежал на Ремесленной улице так плотно, что фонари казались бледными лунами, \
                подвешенными на ржавых цепях. Старая типография пахла свинцом, влажной бумагой и чем-то ещё — \
                тем особенным запахом, который остаётся в комнатах, где слишком долго говорили шёпотом. \
                Анна провела ладонью по станине, и на пальцах осталась тонкая серая пыль, похожая на пепел.""");
        long m2 = manuscripts.create(author, "Письма из подвала", detective, gr, """
                Глава 1. Конверт
                Первое письмо нашли в сыром углу, под стопкой пожелтевших корректурных оттисков. Конверт разбух от влаги, \
                чернила расплылись, но почерк оставался узнаваемым: острые, сердитые буквы, наклонённые влево. \
                Следователь долго держал бумагу на свету, пока за окном медленно темнело, и в комнате пахло чаем и мокрой шерстью.

                Глава 2. Подвал
                Лестница вниз была узкой и холодной, каждая ступень отзывалась сухим стуком, будто в стене кто-то отсчитывал время. \
                Внизу стояли стеллажи, заваленные бумагами, и свет единственной лампы не доставал до дальних углов, где темнота лежала густо, как смола.""");
        long m3 = manuscripts.create(author, "Забытый тираж", novel, """
                Весь тираж так и остался на складе: четыреста пачек, перевязанных бечёвкой, под потолком, \
                в котором давно протекала крыша. Каждую весну вода находила новую дорожку между балками, \
                и каждую весну сторож переставлял пачки подальше от капели, ворча на погоду и на издательство.""");
        manuscripts.create(author2, "Эхо седьмой станции", scifi, dg, """
                Станция «Седьмая» вращалась так медленно, что обитатели давно перестали замечать смену света и тени в иллюминаторах. \
                Только по утрам, когда включались насосы, по коридорам прокатывался низкий гул, и стаканы на полках тихонько звенели, \
                словно кто-то далеко-далеко касался струны.""");
        manuscripts.create(author2, "Маргиналии", poetry, """
                Я пишу на полях чужих книг карандашом, который легко стереть, и надеюсь, что читатель, \
                придя за ответом, найдёт вместо него новый вопрос, оставленный аккуратно, почти бесшумно, как след на свежем снегу.""");

        manuscripts.review(m1, editor, true);
        manuscripts.review(m2, editor, true);
        manuscripts.review(m3, editor, false);
        manuscripts.post(m1, editor, "Добрый день! Рукопись принята, подготовили договор. Подпишите его в разделе «Договоры».");
        manuscripts.post(m1, author, "Спасибо! Сегодня же подпишу.");

        contracts.createForManuscript(editor, m1, new BigDecimal("120000.00"),
                "Исключительные права на издание на срок 5 лет; авторский гонорар выплачивается тремя частями.", LocalDate.now().plusYears(5));
        long c2 = contracts.createForManuscript(editor, m2, new BigDecimal("85000.00"),
                "Право на издание тиражом до 3000 экземпляров; гонорар — единовременно после подписания.", LocalDate.now().plusYears(3));
        contracts.sign(c2, author);   // подписан -> создаётся проект (fn_sign_contract)

        // проект «Письма из подвала»: назначены литературный редактор и художник, оформлен договор с художником
        Long project = db.sql("select project_id from projects where manuscript_id = :m").param("m", m2).query(Long.class).single();
        projects.assignLiteraryEditor(project, editor, lit);
        projects.assignArtist(project, editor, artist);
        contracts.createForArtist(editor, project, artist, new BigDecimal("30000.00"),
                "Обложка и 6 внутренних иллюстраций в технике графики; срок сдачи — 45 дней.", LocalDate.now().plusMonths(3));

        // Финансы для демонстрации отчётов: договор подписан 70 дней назад, два счёта оплачены, третий выставлен
        db.sql("update contracts set signing_date = current_date - 70 where contract_id = :c").param("c", c2).update();
        long inv1 = invoice(c2, "40000.00");
        long inv2 = invoice(c2, "25000.00");
        invoice(c2, "20000.00");
        payment(c2, inv1, "40000.00", 60, accountant);
        payment(c2, inv2, "25000.00", 20, accountant);
        db.sql("update invoices set status = 'paid' where invoice_id in (:a, :b)").param("a", inv1).param("b", inv2).update();

        // «Старые» записи для демонстрации архивации (отклонённая рукопись и её журнал — полгода назад)
        db.sql("update manuscripts set reviewed_at = now() - interval '200 days', addition_date = now() - interval '210 days' where manuscript_id = :id")
                .param("id", m3).update();
        db.sql("update audit_log set created_at = created_at - interval '200 days' where entity = 'manuscripts' and entity_id = :id")
                .param("id", m3).update();
        log.info("Демо-данные созданы. Вход: author@ghost.pub, editor@ghost.pub, artist@ghost.pub … пароль — ghost.demo-password");
    }

    private long invoice(long contract, String amount) {
        return db.sql("insert into invoices(contract_id, amount) values (:c, cast(:a as numeric)) returning invoice_id")
                .param("c", contract).param("a", amount).query(Long.class).single();
    }

    private void payment(long contract, long invoice, String amount, int daysAgo, long by) {
        db.sql("""
                insert into payments(contract_id, invoice_id, amount, payment_date, created_by)
                values (:c, :i, cast(:a as numeric), now() - make_interval(days => :d), :u)
                """).param("c", contract).param("i", invoice).param("a", amount).param("d", daysAgo).param("u", by).update();
    }

    private long style(String name) {
        return db.sql("select style_id from styles where name = :n").param("n", name).query(Long.class).single();
    }

    private long genre(String name) {
        return db.sql("select genre_id from genres where name = :n").param("n", name).query(Long.class).single();
    }
}
