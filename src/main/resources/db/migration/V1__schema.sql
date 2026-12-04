-- =====================================================================
--  ghost: схема БД (PostgreSQL 16)
--  Связи 1:1  — users↔user_settings, projects↔layouts
--  Связи 1:N  — manuscripts→chapters, manuscripts→manuscript_history, users→manuscripts и др.
--  Связи M:N  — layouts↔materials, projects↔illustrations, projects↔artists
--  Архив      — *_archive (см. fn_archive_old_records)
-- =====================================================================

CREATE TABLE roles (
    role_id SMALLINT    PRIMARY KEY,
    code    VARCHAR(20) NOT NULL UNIQUE,
    name    VARCHAR(40) NOT NULL
);
INSERT INTO roles VALUES
 (1,'ADMIN','Администратор БД'),(2,'AUTHOR','Автор'),(3,'ARTIST','Художник'),
 (4,'EDITOR','Редактор проекта'),(5,'LIT_EDITOR','Литературный редактор'),
 (6,'PRODUCTION','Менеджер производства'),(7,'ANALYST','Аналитик'),(8,'ACCOUNTANT','Бухгалтер');

-- ПД (ФИО, телефон, почта) хранятся ЗАШИФРОВАННЫМИ (поэтому TEXT), пароль — хеш bcrypt,
-- email_hash — HMAC «слепой индекс» для поиска по почте при входе.
CREATE TABLE users (
    user_id       BIGSERIAL PRIMARY KEY,
    role_id       SMALLINT     NOT NULL REFERENCES roles(role_id),
    name          TEXT         NOT NULL,
    surname       TEXT         NOT NULL,
    middle_name   TEXT,
    phone         TEXT,
    email         TEXT         NOT NULL,
    email_hash    CHAR(64)     NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    is_active     BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX ix_users_role ON users(role_id);

-- 1:1 с users
CREATE TABLE user_settings (
    user_id         BIGINT PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
    theme           VARCHAR(5)  NOT NULL DEFAULT 'light' CHECK (theme IN ('light','dark')),
    language        CHAR(2)     NOT NULL DEFAULT 'RU'    CHECK (language IN ('RU','EN')),
    date_format     VARCHAR(12) NOT NULL DEFAULT 'dd.MM.yyyy'
                    CHECK (date_format IN ('dd.MM.yyyy','yyyy-MM-dd','MM/dd/yyyy','d MMMM yyyy')),
    currency        CHAR(3)     NOT NULL DEFAULT 'RUB'   CHECK (currency IN ('RUB','USD','EUR')),
    page_size       SMALLINT    NOT NULL DEFAULT 20      CHECK (page_size BETWEEN 5 AND 100),
    default_filters JSONB       NOT NULL DEFAULT '{}'::jsonb
);

CREATE TABLE app_settings (
    setting_key   VARCHAR(50) PRIMARY KEY,
    setting_value TEXT        NOT NULL,
    updated_at    TIMESTAMP   NOT NULL DEFAULT now()
);
INSERT INTO app_settings(setting_key, setting_value) VALUES
 ('crypto.algorithm','AES_GCM'),     -- AES_GCM | CHACHA20 (меняет администратор)
 ('retention.archive_days','90'),    -- старше N дней -> в архивные таблицы
 ('retention.pd_years','5');         -- политика хранения ПД (описывается в ПЗ)

CREATE TABLE genres (genre_id SERIAL PRIMARY KEY, name VARCHAR(40) NOT NULL UNIQUE);
CREATE TABLE styles (style_id SERIAL PRIMARY KEY, name VARCHAR(40) NOT NULL UNIQUE);
INSERT INTO genres(name) VALUES ('Роман'),('Фантастика'),('Детектив'),('Поэзия'),('Нон-фикшн'),('Детская литература'),('Комикс');
INSERT INTO styles(name) VALUES ('Акварель'),('Графика'),('Цифровая живопись'),('Линогравюра'),('Коллаж'),('Комикс-арт');

-- ---------- рукописи ----------
CREATE TABLE manuscripts (
    manuscript_id   BIGSERIAL PRIMARY KEY,
    author_id       BIGINT       NOT NULL REFERENCES users(user_id),
    genre_id        INT          NOT NULL REFERENCES genres(genre_id),
    name            VARCHAR(120) NOT NULL,
    manuscript_text TEXT         NOT NULL,
    addition_date   TIMESTAMP    NOT NULL DEFAULT now(),
    status          VARCHAR(10)  NOT NULL DEFAULT 'submitted' CHECK (status IN ('submitted','approved','rejected')),
    reviewed_by     BIGINT REFERENCES users(user_id),
    reviewed_at     TIMESTAMP
);
CREATE INDEX ix_manuscripts_author ON manuscripts(author_id);
CREATE INDEX ix_manuscripts_status ON manuscripts(status, addition_date DESC);

CREATE TABLE manuscript_history (            -- 1:N к manuscripts
    history_id      BIGSERIAL PRIMARY KEY,
    manuscript_id   BIGINT    NOT NULL REFERENCES manuscripts(manuscript_id) ON DELETE CASCADE,
    add_date        TIMESTAMP NOT NULL DEFAULT now(),
    text_manuscript TEXT      NOT NULL,
    changed_by      BIGINT REFERENCES users(user_id)
);
CREATE INDEX ix_mhist_manuscript ON manuscript_history(manuscript_id);

CREATE TABLE manuscript_messages (           -- переписка автор ↔ редактор
    message_id    BIGSERIAL PRIMARY KEY,
    manuscript_id BIGINT    NOT NULL REFERENCES manuscripts(manuscript_id) ON DELETE CASCADE,
    sender_id     BIGINT    NOT NULL REFERENCES users(user_id),
    body          VARCHAR(2000) NOT NULL CHECK (char_length(btrim(body)) > 0),
    sent_at       TIMESTAMP NOT NULL DEFAULT now()
);
CREATE INDEX ix_mmsg_manuscript ON manuscript_messages(manuscript_id, sent_at);

-- ---------- проекты и договоры ----------
CREATE TABLE projects (
    project_id         BIGSERIAL PRIMARY KEY,
    manuscript_id      BIGINT NOT NULL UNIQUE REFERENCES manuscripts(manuscript_id),
    editor_id          BIGINT NOT NULL REFERENCES users(user_id),
    literary_editor_id BIGINT REFERENCES users(user_id),
    status             VARCHAR(20) NOT NULL DEFAULT 'editing'
                       CHECK (status IN ('editing','ready_for_production','in_production','published')),
    created_at         TIMESTAMP NOT NULL DEFAULT now(),
    public_date        DATE,
    last_change_date   TIMESTAMP NOT NULL DEFAULT now()
);

CREATE TABLE contracts (
    contract_id     BIGSERIAL PRIMARY KEY,
    contract_number VARCHAR(20) NOT NULL UNIQUE,
    contract_type   VARCHAR(10) NOT NULL CHECK (contract_type IN ('author','artist')),
    party_id        BIGINT NOT NULL REFERENCES users(user_id),       -- автор или художник
    editor_id       BIGINT NOT NULL REFERENCES users(user_id),
    manuscript_id   BIGINT REFERENCES manuscripts(manuscript_id),
    project_id      BIGINT REFERENCES projects(project_id),
    signing_date    DATE,
    end_date        DATE,
    conditions      TEXT NOT NULL,
    price           NUMERIC(12,2) NOT NULL CHECK (price >= 0),
    validity_status VARCHAR(10) NOT NULL DEFAULT 'pending' CHECK (validity_status IN ('pending','active','invalid')),
    created_at      TIMESTAMP NOT NULL DEFAULT now(),
    CHECK (end_date IS NULL OR signing_date IS NULL OR end_date >= signing_date),
    CHECK ((contract_type = 'author' AND manuscript_id IS NOT NULL)
        OR (contract_type = 'artist' AND project_id IS NOT NULL))
);
CREATE UNIQUE INDEX ux_contract_author_manuscript ON contracts(manuscript_id)
    WHERE contract_type = 'author' AND validity_status <> 'invalid';
CREATE INDEX ix_contracts_party ON contracts(party_id);
CREATE SEQUENCE contract_seq START 1;

CREATE TABLE project_artists (               -- M:N проект ↔ художник
    project_id BIGINT NOT NULL REFERENCES projects(project_id) ON DELETE CASCADE,
    artist_id  BIGINT NOT NULL REFERENCES users(user_id),
    PRIMARY KEY (project_id, artist_id)
);

CREATE TABLE chapters (                      -- 1:N к manuscripts
    chapter_id    BIGSERIAL PRIMARY KEY,
    manuscript_id BIGINT       NOT NULL REFERENCES manuscripts(manuscript_id),
    ordinal       INT          NOT NULL CHECK (ordinal > 0),
    name          VARCHAR(120) NOT NULL,
    chapter_text  TEXT         NOT NULL,
    change_date   TIMESTAMP    NOT NULL DEFAULT now(),
    status        VARCHAR(10)  NOT NULL DEFAULT 'draft' CHECK (status IN ('draft','approved')),
    UNIQUE (manuscript_id, ordinal)
);

-- ---------- художники ----------
CREATE TABLE portfolio_elements (
    portfolio_id BIGSERIAL PRIMARY KEY,
    artist_id    BIGINT       NOT NULL REFERENCES users(user_id),
    image_path   VARCHAR(255) NOT NULL,
    name         VARCHAR(60)  NOT NULL,
    style_id     INT          NOT NULL REFERENCES styles(style_id),
    add_date     TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX ix_portfolio_artist ON portfolio_elements(artist_id);

CREATE TABLE illustrations (
    illustration_id BIGSERIAL PRIMARY KEY,
    artist_id       BIGINT       NOT NULL REFERENCES users(user_id),
    image_path      VARCHAR(255) NOT NULL,
    purpose         VARCHAR(10)  NOT NULL CHECK (purpose IN ('cover','inner')),
    status          VARCHAR(10)  NOT NULL DEFAULT 'uploaded' CHECK (status IN ('uploaded','approved','rejected')),
    add_date        TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE TABLE illustration_history (          -- 1:N к illustrations
    history_id      BIGSERIAL PRIMARY KEY,
    illustration_id BIGINT       NOT NULL REFERENCES illustrations(illustration_id) ON DELETE CASCADE,
    image_path      VARCHAR(255) NOT NULL,
    add_date        TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE TABLE project_illustrations (         -- M:N проект ↔ иллюстрация
    project_id      BIGINT NOT NULL REFERENCES projects(project_id) ON DELETE CASCADE,
    illustration_id BIGINT NOT NULL REFERENCES illustrations(illustration_id),
    PRIMARY KEY (project_id, illustration_id)
);

-- ---------- производство ----------
CREATE TABLE printing_houses (
    printing_id    SERIAL PRIMARY KEY,
    name           VARCHAR(60) NOT NULL UNIQUE,
    email          VARCHAR(60) NOT NULL,
    price_per_page NUMERIC(8,4) NOT NULL CHECK (price_per_page >= 0)
);
CREATE TABLE materials (
    material_id SERIAL PRIMARY KEY,
    name        VARCHAR(60) NOT NULL UNIQUE,
    unit        VARCHAR(10) NOT NULL,
    stock_qty   NUMERIC(14,3) NOT NULL CHECK (stock_qty >= 0),      -- «не уходить в минус»
    unit_cost   NUMERIC(10,4) NOT NULL CHECK (unit_cost >= 0)
);
CREATE TABLE layouts (                       -- 1:1 с projects
    layout_id  BIGSERIAL PRIMARY KEY,
    project_id BIGINT NOT NULL UNIQUE REFERENCES projects(project_id),
    format     VARCHAR(25) NOT NULL,
    pages      INT NOT NULL CHECK (pages > 0),
    status     VARCHAR(10) NOT NULL DEFAULT 'draft' CHECK (status IN ('draft','approved'))
);
CREATE TABLE layout_materials (              -- M:N макет ↔ материалы
    layout_id    BIGINT NOT NULL REFERENCES layouts(layout_id) ON DELETE CASCADE,
    material_id  INT    NOT NULL REFERENCES materials(material_id),
    qty_per_copy NUMERIC(12,5) NOT NULL CHECK (qty_per_copy > 0),
    PRIMARY KEY (layout_id, material_id)
);
CREATE TABLE editions (                      -- тираж
    edition_id  BIGSERIAL PRIMARY KEY,
    layout_id   BIGINT NOT NULL REFERENCES layouts(layout_id),
    printing_id INT    NOT NULL REFERENCES printing_houses(printing_id),
    copies      INT    NOT NULL CHECK (copies > 0),
    launch_date DATE,
    end_date    DATE,
    price       NUMERIC(14,2) NOT NULL CHECK (price >= 0),
    status      VARCHAR(10) NOT NULL DEFAULT 'planned' CHECK (status IN ('planned','printing','done')),
    CHECK (end_date IS NULL OR launch_date IS NULL OR end_date >= launch_date)
);
CREATE TABLE author_books (                  -- «Произведения автора»: заполняется при выпуске тиража
    book_id             BIGSERIAL PRIMARY KEY,
    project_id          BIGINT NOT NULL UNIQUE REFERENCES projects(project_id),
    author_id           BIGINT NOT NULL REFERENCES users(user_id),
    name                VARCHAR(120) NOT NULL,
    description         TEXT,
    number_of_pages     INT,
    editions            INT,
    year_of_publication INT,
    project_editor      BIGINT REFERENCES users(user_id)
);

-- ---------- финансы ----------
CREATE TABLE invoices (
    invoice_id  BIGSERIAL PRIMARY KEY,
    contract_id BIGINT NOT NULL REFERENCES contracts(contract_id),
    amount      NUMERIC(12,2) NOT NULL CHECK (amount > 0),
    issued_date DATE NOT NULL DEFAULT CURRENT_DATE,
    status      VARCHAR(10) NOT NULL DEFAULT 'issued' CHECK (status IN ('issued','paid'))
);
CREATE TABLE payments (
    payment_id   BIGSERIAL PRIMARY KEY,
    contract_id  BIGINT NOT NULL REFERENCES contracts(contract_id),   -- выплата всегда по договору
    invoice_id   BIGINT REFERENCES invoices(invoice_id),
    amount       NUMERIC(12,2) NOT NULL CHECK (amount > 0),           -- не отрицательная
    payment_date TIMESTAMP NOT NULL DEFAULT now(),
    created_by   BIGINT REFERENCES users(user_id)
);
CREATE INDEX ix_payments_contract ON payments(contract_id);

-- ---------- журналы ----------
CREATE TABLE audit_log (
    audit_id   BIGSERIAL PRIMARY KEY,
    user_id    BIGINT REFERENCES users(user_id) ON DELETE SET NULL,
    action     VARCHAR(30) NOT NULL,
    entity     VARCHAR(40) NOT NULL,
    entity_id  BIGINT,
    old_data   JSONB,
    new_data   JSONB,
    ip         VARCHAR(45),
    user_agent VARCHAR(200),
    created_at TIMESTAMP NOT NULL DEFAULT now()
);
CREATE INDEX ix_audit_created ON audit_log(created_at);
CREATE INDEX ix_audit_entity  ON audit_log(entity, entity_id);

CREATE TABLE system_events (                 -- мониторинг аварийных операций
    event_id   BIGSERIAL PRIMARY KEY,
    level      VARCHAR(5)  NOT NULL CHECK (level IN ('INFO','WARN','ERROR')),
    source     VARCHAR(20) NOT NULL,
    message    VARCHAR(500) NOT NULL,
    actor      VARCHAR(80),
    ip         VARCHAR(45),
    created_at TIMESTAMP NOT NULL DEFAULT now()
);
CREATE INDEX ix_events_created ON system_events(created_at);

-- ---------- архивные таблицы ----------
CREATE TABLE audit_log_archive           (LIKE audit_log           INCLUDING ALL);
CREATE TABLE system_events_archive       (LIKE system_events       INCLUDING ALL);
CREATE TABLE manuscripts_archive         (LIKE manuscripts         INCLUDING ALL);
CREATE TABLE manuscript_history_archive  (LIKE manuscript_history  INCLUDING ALL);
CREATE TABLE manuscript_messages_archive (LIKE manuscript_messages INCLUDING ALL);
CREATE TABLE illustration_history_archive(LIKE illustration_history INCLUDING ALL);
CREATE TABLE editions_archive            (LIKE editions            INCLUDING ALL);
ALTER TABLE audit_log_archive            ADD COLUMN archived_at TIMESTAMP NOT NULL DEFAULT now();
ALTER TABLE system_events_archive        ADD COLUMN archived_at TIMESTAMP NOT NULL DEFAULT now();
ALTER TABLE manuscripts_archive          ADD COLUMN archived_at TIMESTAMP NOT NULL DEFAULT now();
ALTER TABLE manuscript_history_archive   ADD COLUMN archived_at TIMESTAMP NOT NULL DEFAULT now();
ALTER TABLE manuscript_messages_archive  ADD COLUMN archived_at TIMESTAMP NOT NULL DEFAULT now();
ALTER TABLE illustration_history_archive ADD COLUMN archived_at TIMESTAMP NOT NULL DEFAULT now();
ALTER TABLE editions_archive             ADD COLUMN archived_at TIMESTAMP NOT NULL DEFAULT now();
