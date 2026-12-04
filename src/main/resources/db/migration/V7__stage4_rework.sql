-- =====================================================================
--  Этап 4 (доработка):
--   • у рукописи — желаемый стиль иллюстраций (фильтр у менеджера проектов);
--   • макет = формат + обложка + упорядоченные блоки «где какой текст / где какая иллюстрация»;
--   • тираж = типография + материалы (без единиц измерения) + число экземпляров; цена = прайс типографии за формат × тираж;
--   • менеджер производства: скачать макет, подтвердить запуск, подтвердить завершение и проверку качества.
--  Старые миграции V1–V6 не менялись (иначе Flyway не пустит на уже созданную БД).
-- =====================================================================

-- ---------- 1. стиль рукописи ----------
ALTER TABLE manuscripts ADD COLUMN style_id INT REFERENCES styles(style_id);
ALTER TABLE manuscripts_archive ADD COLUMN style_id INT;       -- в архиве столбец окажется после archived_at, поэтому ниже — явный список столбцов
CREATE INDEX ix_manuscripts_style ON manuscripts(style_id);
CREATE INDEX ix_portfolio_style   ON portfolio_elements(style_id);

CREATE OR REPLACE FUNCTION fn_archive_old_records(p_days INT DEFAULT 90)
RETURNS TABLE(entity TEXT, moved BIGINT) LANGUAGE plpgsql AS $$
DECLARE v_cut TIMESTAMP := now() - make_interval(days => p_days); n BIGINT;
BEGIN
    IF p_days < 1 THEN RAISE EXCEPTION 'Срок архивации должен быть не меньше 1 дня'; END IF;

    WITH m AS (DELETE FROM audit_log WHERE created_at < v_cut RETURNING *)
    INSERT INTO audit_log_archive SELECT m.*, now() FROM m;
    GET DIAGNOSTICS n = ROW_COUNT; entity := 'audit_log'; moved := n; RETURN NEXT;

    WITH m AS (DELETE FROM system_events WHERE created_at < v_cut RETURNING *)
    INSERT INTO system_events_archive SELECT m.*, now() FROM m;
    GET DIAGNOSTICS n = ROW_COUNT; entity := 'system_events'; moved := n; RETURN NEXT;

    INSERT INTO manuscript_history_archive
        SELECT h.*, now() FROM manuscript_history h JOIN manuscripts m USING (manuscript_id)
         WHERE m.status = 'rejected' AND m.reviewed_at < v_cut;
    INSERT INTO manuscript_messages_archive
        SELECT g.*, now() FROM manuscript_messages g JOIN manuscripts m USING (manuscript_id)
         WHERE m.status = 'rejected' AND m.reviewed_at < v_cut;
    WITH m AS (DELETE FROM manuscripts WHERE status = 'rejected' AND reviewed_at < v_cut RETURNING *)
    INSERT INTO manuscripts_archive(manuscript_id, author_id, genre_id, name, manuscript_text, addition_date, status,
                                    reviewed_by, reviewed_at, style_id, archived_at)
    SELECT m.manuscript_id, m.author_id, m.genre_id, m.name, m.manuscript_text, m.addition_date, m.status,
           m.reviewed_by, m.reviewed_at, m.style_id, now() FROM m;
    GET DIAGNOSTICS n = ROW_COUNT; entity := 'manuscripts'; moved := n; RETURN NEXT;

    WITH m AS (DELETE FROM illustration_history h
                WHERE h.add_date < v_cut
                  AND h.history_id NOT IN (SELECT max(history_id) FROM illustration_history GROUP BY illustration_id)
               RETURNING h.*)
    INSERT INTO illustration_history_archive SELECT m.*, now() FROM m;
    GET DIAGNOSTICS n = ROW_COUNT; entity := 'illustration_history'; moved := n; RETURN NEXT;

    WITH m AS (DELETE FROM editions WHERE status = 'done' AND end_date < v_cut::date RETURNING *)
    INSERT INTO editions_archive SELECT m.*, now() FROM m;
    GET DIAGNOSTICS n = ROW_COUNT; entity := 'editions'; moved := n; RETURN NEXT;

    INSERT INTO system_events(level, source, message) VALUES ('INFO', 'archive', 'Архивация записей старше ' || p_days || ' дн.');
END $$;

-- ---------- 2. форматы книг и прайс типографий ----------
CREATE TABLE book_formats (
    format_id SERIAL PRIMARY KEY,
    name      VARCHAR(25) NOT NULL UNIQUE,
    width_mm  SMALLINT    NOT NULL CHECK (width_mm  BETWEEN 50 AND 500),
    height_mm SMALLINT    NOT NULL CHECK (height_mm BETWEEN 50 AND 700)
);
INSERT INTO book_formats(name, width_mm, height_mm) VALUES
 ('A5 (148×210)', 148, 210), ('B5 (176×250)', 176, 250), ('A4 (210×297)', 210, 297), ('Покет (110×180)', 110, 180);

-- сколько стоит напечатать ОДИН экземпляр книги такого формата в этой типографии
CREATE TABLE printing_prices (
    printing_id    INT NOT NULL REFERENCES printing_houses(printing_id) ON DELETE CASCADE,
    format_id      INT NOT NULL REFERENCES book_formats(format_id),
    price_per_copy NUMERIC(10,2) NOT NULL CHECK (price_per_copy > 0),
    PRIMARY KEY (printing_id, format_id)
);
INSERT INTO printing_prices(printing_id, format_id, price_per_copy)
SELECT ph.printing_id, f.format_id, v.price
  FROM (VALUES
        ('Типография «Чернильный бор»', 'A5 (148×210)', 210.00), ('Типография «Чернильный бор»', 'B5 (176×250)', 255.00),
        ('Типография «Чернильный бор»', 'A4 (210×297)', 340.00), ('Типография «Чернильный бор»', 'Покет (110×180)', 170.00),
        ('Печатный двор «Север»',       'A5 (148×210)', 235.00), ('Печатный двор «Север»',       'B5 (176×250)', 280.00),
        ('Печатный двор «Север»',       'A4 (210×297)', 365.00), ('Печатный двор «Север»',       'Покет (110×180)', 185.00),
        ('ПолиграфЮг',                  'A5 (148×210)', 190.00), ('ПолиграфЮг',                  'B5 (176×250)', 240.00),
        ('ПолиграфЮг',                  'A4 (210×297)', 320.00)) AS v(ph, fmt, price)
  JOIN printing_houses ph ON ph.name = v.ph
  JOIN book_formats f ON f.name = v.fmt;
ALTER TABLE printing_houses DROP COLUMN price_per_page;

-- ---------- 3. материалы: только названия (без кг, метров и остатков склада) ----------
DROP TABLE layout_materials;
DROP FUNCTION IF EXISTS trg_layout_materials_guard();
ALTER TABLE materials DROP COLUMN unit, DROP COLUMN stock_qty, DROP COLUMN unit_cost;
DELETE FROM materials WHERE name IN ('Картон переплётный', 'Краска чёрная', 'Нить для шитья блока', 'Клей переплётный');
INSERT INTO materials(name) VALUES
 ('Бумага мелованная 115 г/м²'), ('Обложка мягкая (картон 250 г/м²)'), ('Обложка твёрдая (переплёт 7БЦ)'),
 ('Ламинация матовая'), ('Ламинация глянцевая')
ON CONFLICT (name) DO NOTHING;

CREATE TABLE edition_materials (                   -- M:N тираж ↔ материалы
    edition_id  BIGINT NOT NULL REFERENCES editions(edition_id) ON DELETE CASCADE,
    material_id INT    NOT NULL REFERENCES materials(material_id),
    PRIMARY KEY (edition_id, material_id)
);

CREATE OR REPLACE FUNCTION trg_edition_materials_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE v_status TEXT;
BEGIN
    SELECT status INTO v_status FROM editions WHERE edition_id = COALESCE(NEW.edition_id, OLD.edition_id);
    IF v_status IS NOT NULL AND v_status <> 'planned' THEN      -- NULL: тираж удаляется целиком (каскад)
        RAISE EXCEPTION 'Материалы запущенного тиража изменять нельзя';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER edition_materials_guard BEFORE INSERT OR UPDATE OR DELETE ON edition_materials
    FOR EACH ROW EXECUTE FUNCTION trg_edition_materials_guard();

-- ---------- 4. макет: формат + обложка + блоки ----------
ALTER TABLE layouts ADD COLUMN format_id INT REFERENCES book_formats(format_id);
ALTER TABLE layouts ADD COLUMN cover_illustration_id BIGINT REFERENCES illustrations(illustration_id);
UPDATE layouts l SET format_id = f.format_id FROM book_formats f WHERE f.name = l.format;
UPDATE layouts SET format_id = (SELECT min(format_id) FROM book_formats) WHERE format_id IS NULL;
ALTER TABLE layouts ALTER COLUMN format_id SET NOT NULL;

CREATE TABLE layout_blocks (
    block_id        BIGSERIAL PRIMARY KEY,
    layout_id       BIGINT NOT NULL REFERENCES layouts(layout_id) ON DELETE CASCADE,
    position        INT    NOT NULL CHECK (position > 0),
    chapter_id      BIGINT REFERENCES chapters(chapter_id),          -- какой текст
    illustration_id BIGINT REFERENCES illustrations(illustration_id),-- какое изображение художника
    image_position  VARCHAR(10) NOT NULL DEFAULT 'top' CHECK (image_position IN ('top', 'bottom', 'full')),
    note            VARCHAR(200),
    CHECK (chapter_id IS NOT NULL OR illustration_id IS NOT NULL),
    CONSTRAINT ux_layout_block_pos UNIQUE (layout_id, position) DEFERRABLE INITIALLY DEFERRED   -- обмен местами внутри транзакции
);
CREATE INDEX ix_layout_blocks_layout ON layout_blocks(layout_id, position);
CREATE TRIGGER audit_layout_blocks AFTER INSERT OR UPDATE OR DELETE ON layout_blocks FOR EACH ROW EXECUTE FUNCTION trg_audit('block_id');

-- макет собирает редактор проекта на стадии редактуры; согласованный — неизменяем
CREATE OR REPLACE FUNCTION trg_layout_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF (SELECT status FROM projects WHERE project_id = NEW.project_id) IS DISTINCT FROM 'editing' THEN
            RAISE EXCEPTION 'Макет можно собирать только на стадии редактуры проекта';
        END IF;
        RETURN NEW;
    END IF;
    IF OLD.status = 'approved' AND (NEW.format_id <> OLD.format_id OR NEW.format <> OLD.format OR NEW.pages <> OLD.pages
                                    OR NEW.cover_illustration_id IS DISTINCT FROM OLD.cover_illustration_id
                                    OR NEW.status <> 'approved') THEN
        RAISE EXCEPTION 'Согласованный макет изменять нельзя';
    END IF;
    IF NEW.cover_illustration_id IS NOT NULL AND NEW.cover_illustration_id IS DISTINCT FROM OLD.cover_illustration_id THEN
        IF NOT EXISTS (SELECT 1 FROM project_illustrations pi JOIN illustrations i USING (illustration_id)
                        WHERE pi.project_id = NEW.project_id AND i.illustration_id = NEW.cover_illustration_id
                          AND i.purpose = 'cover' AND i.status = 'approved') THEN
            RAISE EXCEPTION 'Обложкой может быть только согласованная обложка этого проекта';
        END IF;
    END IF;
    RETURN NEW;
END $$;

-- в блок можно ставить только согласованные главы и иллюстрации этого же проекта; в утверждённом макете блоки не меняются
CREATE OR REPLACE FUNCTION trg_layout_block_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE v_layout BIGINT := COALESCE(NEW.layout_id, OLD.layout_id); v_status TEXT; v_project BIGINT; v_ms BIGINT;
BEGIN
    SELECT status, project_id INTO v_status, v_project FROM layouts WHERE layout_id = v_layout;
    IF v_status = 'approved' THEN
        RAISE EXCEPTION 'Состав согласованного макета изменять нельзя';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    SELECT manuscript_id INTO v_ms FROM projects WHERE project_id = v_project;
    IF NEW.chapter_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM chapters WHERE chapter_id = NEW.chapter_id AND manuscript_id = v_ms AND status = 'approved') THEN
        RAISE EXCEPTION 'В макет можно ставить только согласованные главы этого проекта';
    END IF;
    IF NEW.illustration_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM project_illustrations pi JOIN illustrations i USING (illustration_id)
         WHERE pi.project_id = v_project AND i.illustration_id = NEW.illustration_id AND i.status = 'approved') THEN
        RAISE EXCEPTION 'В макет можно ставить только согласованные иллюстрации этого проекта';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER layout_block_guard BEFORE INSERT OR UPDATE OR DELETE ON layout_blocks
    FOR EACH ROW EXECUTE FUNCTION trg_layout_block_guard();

-- Утверждение макета: ТРАНЗАКЦИЯ-проверка «всё ли на месте» + расчёт числа страниц
CREATE OR REPLACE FUNCTION fn_approve_layout(p_layout BIGINT, p_editor BIGINT) RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE lay layouts%ROWTYPE; v_ms BIGINT; v_chars BIGINT; v_img INT;
BEGIN
    SELECT * INTO lay FROM layouts WHERE layout_id = p_layout FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Макет не найден'; END IF;
    IF lay.status <> 'draft' THEN RAISE EXCEPTION 'Макет уже утверждён'; END IF;
    SELECT manuscript_id INTO v_ms FROM projects
     WHERE project_id = lay.project_id AND editor_id = p_editor AND status = 'editing';
    IF v_ms IS NULL THEN RAISE EXCEPTION 'Макет можно утвердить только в своём проекте на стадии редактуры'; END IF;
    IF lay.cover_illustration_id IS NULL THEN RAISE EXCEPTION 'В макете не выбрана обложка'; END IF;
    IF NOT EXISTS (SELECT 1 FROM layout_blocks WHERE layout_id = p_layout) THEN
        RAISE EXCEPTION 'В макете нет ни одного блока';
    END IF;
    IF EXISTS (SELECT 1 FROM chapters c WHERE c.manuscript_id = v_ms
                AND NOT EXISTS (SELECT 1 FROM layout_blocks b WHERE b.layout_id = p_layout AND b.chapter_id = c.chapter_id)) THEN
        RAISE EXCEPTION 'Не весь текст размещён в макете: есть главы без места';
    END IF;
    SELECT COALESCE(SUM(length(c.chapter_text)), 0) INTO v_chars FROM chapters c
     WHERE c.manuscript_id = v_ms
       AND c.chapter_id IN (SELECT chapter_id FROM layout_blocks WHERE layout_id = p_layout AND chapter_id IS NOT NULL);
    SELECT count(*) INTO v_img FROM layout_blocks WHERE layout_id = p_layout AND illustration_id IS NOT NULL;
    UPDATE layouts SET status = 'approved', pages = GREATEST(8, (v_chars / 1800)::int + v_img + 4) WHERE layout_id = p_layout;
END $$;

-- ---------- 5. тираж: цена = прайс типографии для формата макета × число экземпляров ----------
CREATE OR REPLACE FUNCTION fn_calc_edition_cost(p_layout BIGINT, p_printing INT, p_copies INT) RETURNS NUMERIC
LANGUAGE plpgsql STABLE AS $$
DECLARE v_price NUMERIC;
BEGIN
    IF p_copies IS NULL OR p_copies <= 0 THEN RAISE EXCEPTION 'Тираж должен быть положительным числом экземпляров'; END IF;
    SELECT pp.price_per_copy INTO v_price
      FROM layouts l JOIN printing_prices pp ON pp.format_id = l.format_id AND pp.printing_id = p_printing
     WHERE l.layout_id = p_layout;
    IF v_price IS NULL THEN RAISE EXCEPTION 'Эта типография не печатает книги выбранного формата'; END IF;
    RETURN ROUND(v_price * p_copies, 2);
END $$;

-- Начало производства подтверждает менеджер производства: материалы со склада больше не списываются
CREATE OR REPLACE FUNCTION fn_start_edition(p_edition BIGINT) RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE e editions%ROWTYPE; v_project BIGINT; v_pstatus TEXT;
BEGIN
    SELECT * INTO e FROM editions WHERE edition_id = p_edition FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Тираж не найден'; END IF;
    IF e.status <> 'planned' THEN RAISE EXCEPTION 'Производство по этому тиражу уже запущено или завершено'; END IF;
    IF (SELECT status FROM layouts WHERE layout_id = e.layout_id) <> 'approved' THEN
        RAISE EXCEPTION 'Невозможно начать производство: макет не утверждён';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM edition_materials WHERE edition_id = p_edition) THEN
        RAISE EXCEPTION 'В тираже не выбраны материалы';
    END IF;
    SELECT l.project_id, p.status INTO v_project, v_pstatus
      FROM layouts l JOIN projects p ON p.project_id = l.project_id WHERE l.layout_id = e.layout_id;
    IF v_pstatus NOT IN ('ready_for_production', 'in_production') THEN
        RAISE EXCEPTION 'Проект ещё не передан в производство';
    END IF;
    UPDATE editions SET status = 'printing', launch_date = CURRENT_DATE WHERE edition_id = p_edition;
    UPDATE projects SET status = 'in_production' WHERE project_id = v_project;
END $$;

-- ---------- 6. передача в производство: макет утверждён и тираж запланирован ----------
CREATE OR REPLACE FUNCTION trg_project_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status = 'ready_for_production' AND OLD.status <> 'ready_for_production' THEN
        IF NOT EXISTS (
            SELECT 1 FROM contracts c
             WHERE c.manuscript_id = NEW.manuscript_id
               AND c.contract_type = 'author' AND c.validity_status = 'active'
        ) THEN
            RAISE EXCEPTION 'Нельзя передать проект: авторский договор не подписан';
        END IF;
        IF NEW.literary_editor_id IS NULL THEN
            RAISE EXCEPTION 'Нельзя передать проект: не назначен литературный редактор';
        END IF;
        IF NOT EXISTS (SELECT 1 FROM chapters WHERE manuscript_id = NEW.manuscript_id)
           OR EXISTS (SELECT 1 FROM chapters WHERE manuscript_id = NEW.manuscript_id AND status <> 'approved') THEN
            RAISE EXCEPTION 'Нельзя передать проект: не все главы согласованы';
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM project_illustrations pi JOIN illustrations i USING (illustration_id)
             WHERE pi.project_id = NEW.project_id AND i.purpose = 'cover' AND i.status = 'approved'
        ) THEN
            RAISE EXCEPTION 'Нельзя передать проект: нет согласованной обложки';
        END IF;
        IF EXISTS (
            SELECT 1 FROM project_illustrations pi JOIN illustrations i USING (illustration_id)
             WHERE pi.project_id = NEW.project_id AND i.status <> 'approved'
        ) THEN
            RAISE EXCEPTION 'Нельзя передать проект: есть несогласованные иллюстрации';
        END IF;
        IF EXISTS (
            SELECT 1 FROM project_artists pa
             WHERE pa.project_id = NEW.project_id
               AND NOT EXISTS (SELECT 1 FROM contracts c WHERE c.project_id = pa.project_id
                               AND c.party_id = pa.artist_id AND c.contract_type = 'artist'
                               AND c.validity_status = 'active')
        ) THEN
            RAISE EXCEPTION 'Нельзя передать проект: договор одного или нескольких художников не подписан';
        END IF;
        IF NOT EXISTS (SELECT 1 FROM layouts WHERE project_id = NEW.project_id AND status = 'approved') THEN
            RAISE EXCEPTION 'Нельзя передать проект: макет не утверждён';
        END IF;
        IF NOT EXISTS (SELECT 1 FROM editions e JOIN layouts l ON l.layout_id = e.layout_id
                        WHERE l.project_id = NEW.project_id AND e.status = 'planned') THEN
            RAISE EXCEPTION 'Нельзя передать проект: не запланирован тираж';
        END IF;
    END IF;
    NEW.last_change_date := now();
    RETURN NEW;
END $$;
