package com.ghost.publishing.service;

import com.ghost.publishing.crypto.CryptoService;
import com.ghost.publishing.domain.AppUser;
import com.ghost.publishing.domain.Role;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class UserService {

    public record Settings(String theme, String language, String dateFormat, String currency, int pageSize) {
        public static Settings defaults() {
            return new Settings("light", "RU", "dd.MM.yyyy", "RUB", 20);
        }
    }

    /** То, что видит администратор БД: только служебные поля и зашифрованные значения (без расшифровки). */
    public record Masked(long id, String roleCode, String roleName, boolean active, LocalDateTime createdAt,
                         String surnameEnc, String nameEnc, String emailEnc) {}

    public record Registered(long id, String password) {}

    /** Роли, которых бухгалтер зарегистрировать не может: администратора БД создаёт только стартовая настройка. */
    private static final Set<String> REGISTRABLE = Set.of("AUTHOR", "ARTIST", "EDITOR", "LIT_EDITOR", "PRODUCTION", "ANALYST", "ACCOUNTANT");

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]{1,120}\\.[^@\\s]{2,}$");
    private static final Set<String> DATE_FORMATS = Set.of("dd.MM.yyyy", "yyyy-MM-dd", "MM/dd/yyyy", "d MMMM yyyy");
    private static final String SEL = """
            select u.user_id, u.name, u.surname, u.middle_name, u.phone, u.email, u.is_active, u.created_at,
                   r.code as role_code, r.name as role_name
              from users u join roles r on r.role_id = u.role_id
            """;

    private final JdbcClient db;
    private final CryptoService crypto;
    private final PasswordEncoder encoder;

    public UserService(JdbcClient db, CryptoService crypto, PasswordEncoder encoder) {
        this.db = db;
        this.crypto = crypto;
        this.encoder = encoder;
    }

    private AppUser map(ResultSet rs, int i) throws SQLException {
        return new AppUser(rs.getLong("user_id"), rs.getString("role_code"), rs.getString("role_name"),
                crypto.decrypt(rs.getString("name")), crypto.decrypt(rs.getString("surname")),
                crypto.decrypt(rs.getString("middle_name")), crypto.decrypt(rs.getString("phone")),
                crypto.decrypt(rs.getString("email")), rs.getBoolean("is_active"),
                rs.getObject("created_at", LocalDateTime.class));
    }

    public Optional<AppUser> byId(long id) {
        return db.sql(SEL + " where u.user_id = :id").param("id", id).query(this::map).optional();
    }

    public List<AppUser> all() {
        return db.sql(SEL + " order by u.user_id").query(this::map).list();
    }

    public List<AppUser> byRole(String roleCode) {
        return db.sql(SEL + " where r.code = :c and u.is_active order by u.surname, u.user_id")
                .param("c", roleCode).query(this::map).list().stream()
                .sorted((a, b) -> a.fullName().compareToIgnoreCase(b.fullName())).toList();
    }

    /** Список для админ-панели: ПД не расшифровываются вообще. */
    public List<Masked> encryptedList() {
        return db.sql("""
                select u.user_id, r.code, r.name, u.is_active, u.created_at, u.surname, u.name, u.email
                  from users u join roles r on r.role_id = u.role_id order by u.user_id
                """).query((rs, i) -> new Masked(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                rs.getObject(5, LocalDateTime.class), cut(rs.getString(6)), cut(rs.getString(7)), cut(rs.getString(8)))).list();
    }

    private static String cut(String stored) {
        return stored == null ? "" : (stored.length() > 30 ? stored.substring(0, 30) + "…" : stored);
    }

    /** Реестр сотрудников для бухгалтера (расшифрованный; учётные записи администраторов не показываются). */
    public List<AppUser> staff() {
        return db.sql(SEL + " where r.code <> 'ADMIN' order by u.user_id desc").query(this::map).list();
    }

    /** Регистрация бухгалтером: пароль генерирует система и показывает один раз. */
    @Transactional
    public Registered register(String role, String name, String surname, String middle, String phone, String email) {
        if (!REGISTRABLE.contains(role)) throw new IllegalArgumentException("Эту роль регистрировать нельзя");
        String pw = com.ghost.publishing.util.Passwords.generate();
        long id = create(role, name, surname, middle, phone, email, pw);
        return new Registered(id, pw);
    }

    public boolean emailTaken(String email, long exceptId) {
        Long n = db.sql("select count(*) from users where email_hash = :h and user_id <> :id")
                .param("h", crypto.blindIndex(email)).param("id", exceptId).query(Long.class).single();
        return n != null && n > 0;
    }

    @Transactional
    public long create(String role, String name, String surname, String middle, String phone, String email, String password) {
        try {
            Role.valueOf(role);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Неизвестная роль");
        }
        validatePerson(name, surname, email, phone);
        validatePassword(password);
        String mail = email.trim().toLowerCase();
        if (emailTaken(mail, 0)) throw new IllegalArgumentException("Пользователь с такой почтой уже существует");
        var algo = crypto.current();
        return db.sql("""
                insert into users(role_id, name, surname, middle_name, phone, email, email_hash, password_hash)
                values ((select role_id from roles where code = :role), :n, :s, :m, :p, :e, :h, :ph)
                returning user_id
                """)
                .param("role", role)
                .param("n", crypto.encrypt(name.trim(), algo))
                .param("s", crypto.encrypt(surname.trim(), algo))
                .param("m", crypto.encrypt(blankToNull(middle), algo))
                .param("p", crypto.encrypt(blankToNull(phone), algo))
                .param("e", crypto.encrypt(mail, algo))
                .param("h", crypto.blindIndex(mail))
                .param("ph", encoder.encode(password))
                .query(Long.class).single();
    }

    @Transactional
    public void updateProfile(long id, String name, String surname, String middle, String phone, String email) {
        validatePerson(name, surname, email, phone);
        String mail = email.trim().toLowerCase();
        if (emailTaken(mail, id)) throw new IllegalArgumentException("Эта почта уже используется");
        var algo = crypto.current();
        db.sql("""
                update users set name = :n, surname = :s, middle_name = :m, phone = :p, email = :e, email_hash = :h
                 where user_id = :id
                """)
                .param("n", crypto.encrypt(name.trim(), algo)).param("s", crypto.encrypt(surname.trim(), algo))
                .param("m", crypto.encrypt(blankToNull(middle), algo)).param("p", crypto.encrypt(blankToNull(phone), algo))
                .param("e", crypto.encrypt(mail, algo)).param("h", crypto.blindIndex(mail)).param("id", id).update();
    }

    @Transactional
    public void changePassword(long id, String current, String next) {
        String hash = db.sql("select password_hash from users where user_id = :id").param("id", id)
                .query(String.class).single();
        if (!encoder.matches(current == null ? "" : current, hash)) throw new IllegalArgumentException("Текущий пароль указан неверно");
        validatePassword(next);
        db.sql("update users set password_hash = :h where user_id = :id").param("h", encoder.encode(next)).param("id", id).update();
    }

    @Transactional
    public void setRole(long id, String role) {
        try {
            Role.valueOf(role);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Неизвестная роль");
        }
        db.sql("update users set role_id = (select role_id from roles where code = :c) where user_id = :id")
                .param("c", role).param("id", id).update();
    }

    @Transactional
    public void setActive(long id, boolean active) {
        db.sql("update users set is_active = :a where user_id = :id").param("a", active).param("id", id).update();
    }

    // ---------- пользовательские настройки (1:1, хранятся на сервере) ----------
    public Settings settings(long userId) {
        return db.sql("select theme, language, date_format, currency, page_size from user_settings where user_id = :id")
                .param("id", userId)
                .query((rs, i) -> new Settings(rs.getString(1), rs.getString(2).trim(), rs.getString(3), rs.getString(4).trim(), rs.getInt(5)))
                .optional().orElse(Settings.defaults());
    }

    @Transactional
    public void saveSettings(long userId, Settings s) {
        if (!Set.of("light", "dark").contains(s.theme())) throw new IllegalArgumentException("Недопустимая тема");
        if (!Set.of("RU", "EN").contains(s.language())) throw new IllegalArgumentException("Недопустимый язык");
        if (!DATE_FORMATS.contains(s.dateFormat())) throw new IllegalArgumentException("Недопустимый формат даты");
        if (!Set.of("RUB", "USD", "EUR").contains(s.currency())) throw new IllegalArgumentException("Недопустимая валюта");
        if (s.pageSize() < 5 || s.pageSize() > 100) throw new IllegalArgumentException("Размер страницы: от 5 до 100");
        db.sql("""
                update user_settings set theme = :t, language = :l, date_format = :d, currency = :c, page_size = :p
                 where user_id = :id
                """).param("t", s.theme()).param("l", s.language()).param("d", s.dateFormat())
                .param("c", s.currency()).param("p", s.pageSize()).param("id", userId).update();
    }

    @Transactional
    public void setTheme(long userId, String theme) {
        if (!Set.of("light", "dark").contains(theme)) throw new IllegalArgumentException("Недопустимая тема");
        db.sql("update user_settings set theme = :t where user_id = :id").param("t", theme).param("id", userId).update();
    }

    /** Сохранённый фильтр реестра («дефолтные фильтры» пользователя). */
    public String savedFilter(long userId, String key) {
        return db.sql("select default_filters ->> cast(:k as text) from user_settings where user_id = :id")
                .param("k", key).param("id", userId).query(String.class).optional().orElse(null);
    }

    @Transactional
    public void saveFilter(long userId, String key, String qs) {
        db.sql("""
                update user_settings
                   set default_filters = jsonb_set(coalesce(default_filters, '{}'::jsonb),
                                                   array[cast(:k as text)], to_jsonb(cast(:v as text)))
                 where user_id = :id
                """).param("k", key).param("v", qs).param("id", userId).update();
    }

    // ---------- проверки на сервере ----------
    private static void validatePerson(String name, String surname, String email, String phone) {
        if (name == null || name.isBlank() || surname == null || surname.isBlank())
            throw new IllegalArgumentException("Укажите имя и фамилию");
        if (name.length() > 25 || surname.length() > 25) throw new IllegalArgumentException("Имя и фамилия — не длиннее 25 символов");
        if (email == null || !EMAIL.matcher(email.trim()).matches()) throw new IllegalArgumentException("Некорректный адрес почты");
        if (phone != null && !phone.isBlank() && !phone.matches("[+0-9() \\-]{10,18}"))
            throw new IllegalArgumentException("Телефон: от 10 до 18 символов — цифры, +, скобки, пробел, дефис");
    }

    public static void validatePassword(String p) {
        com.ghost.publishing.util.Passwords.validate(p);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
