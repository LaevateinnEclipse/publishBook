-- =====================================================================
--  Серверная логика БД: только там, где она реально нужна
-- =====================================================================

-- Контекст пользователя/IP/UA: приложение выставляет в начале каждой транзакции (set_config ... true)
CREATE OR REPLACE FUNCTION app_user_id() RETURNS BIGINT LANGUAGE sql STABLE AS
$$ SELECT NULLIF(current_setting('app.user_id', true), '')::bigint $$;

-- ---------- 1:1 — настройки создаются вместе с пользователем ----------
CREATE OR REPLACE FUNCTION trg_user_defaults() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO user_settings(user_id) VALUES (NEW.user_id);
    RETURN NEW;
END $$;
CREATE TRIGGER user_defaults AFTER INSERT ON users FOR EACH ROW EXECUTE FUNCTION trg_user_defaults();

-- ---------- журнал аудита: кто / когда / что (до и после) ----------
-- ПД и тексты в журнал не попадают (маскирование): вырезаются из JSON.
CREATE OR REPLACE FUNCTION trg_audit() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    pk    text   := TG_ARGV[0];
    strip text[] := ARRAY['manuscript_text','chapter_text','text_manuscript'];
    o jsonb; n jsonb;
BEGIN
    IF TG_TABLE_NAME = 'users' THEN
        strip := strip || ARRAY['password_hash','email_hash','name','surname','middle_name','phone','email'];
    END IF;
    IF TG_OP IN ('UPDATE','DELETE') THEN o := to_jsonb(OLD) - strip; END IF;
    IF TG_OP IN ('INSERT','UPDATE') THEN n := to_jsonb(NEW) - strip; END IF;
    INSERT INTO audit_log(user_id, action, entity, entity_id, old_data, new_data, ip, user_agent)
    VALUES (app_user_id(), TG_OP, TG_TABLE_NAME, COALESCE(n->>pk, o->>pk)::bigint, o, n,
            NULLIF(current_setting('app.ip', true), ''), NULLIF(current_setting('app.ua', true), ''));
    RETURN NULL;
END $$;

CREATE TRIGGER audit_users       AFTER INSERT OR UPDATE OR DELETE ON users       FOR EACH ROW EXECUTE FUNCTION trg_audit('user_id');
CREATE TRIGGER audit_manuscripts AFTER INSERT OR UPDATE OR DELETE ON manuscripts FOR EACH ROW EXECUTE FUNCTION trg_audit('manuscript_id');
CREATE TRIGGER audit_contracts   AFTER INSERT OR UPDATE OR DELETE ON contracts   FOR EACH ROW EXECUTE FUNCTION trg_audit('contract_id');
CREATE TRIGGER audit_projects    AFTER INSERT OR UPDATE OR DELETE ON projects    FOR EACH ROW EXECUTE FUNCTION trg_audit('project_id');
CREATE TRIGGER audit_chapters    AFTER INSERT OR UPDATE OR DELETE ON chapters    FOR EACH ROW EXECUTE FUNCTION trg_audit('chapter_id');
CREATE TRIGGER audit_illustr     AFTER INSERT OR UPDATE OR DELETE ON illustrations FOR EACH ROW EXECUTE FUNCTION trg_audit('illustration_id');
CREATE TRIGGER audit_layouts     AFTER INSERT OR UPDATE OR DELETE ON layouts     FOR EACH ROW EXECUTE FUNCTION trg_audit('layout_id');
CREATE TRIGGER audit_editions    AFTER INSERT OR UPDATE OR DELETE ON editions    FOR EACH ROW EXECUTE FUNCTION trg_audit('edition_id');
CREATE TRIGGER audit_invoices    AFTER INSERT OR UPDATE OR DELETE ON invoices    FOR EACH ROW EXECUTE FUNCTION trg_audit('invoice_id');
CREATE TRIGGER audit_payments    AFTER INSERT OR UPDATE OR DELETE ON payments    FOR EACH ROW EXECUTE FUNCTION trg_audit('payment_id');
CREATE TRIGGER audit_materials   AFTER INSERT OR UPDATE OR DELETE ON materials   FOR EACH ROW EXECUTE FUNCTION trg_audit('material_id');

-- ---------- рукописи: защита от удаления/правки + автоматическая история версий ----------
CREATE OR REPLACE FUNCTION trg_manuscript_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.status = 'approved' THEN
            RAISE EXCEPTION 'Принятую рукопись удалять нельзя';
        END IF;
        RETURN OLD;
    END IF;

    IF OLD.status IN ('approved','rejected') AND NEW.status IS DISTINCT FROM OLD.status THEN
        RAISE EXCEPTION 'Решение по рукописи уже принято и не может быть изменено';
    END IF;

    IF NEW.manuscript_text IS DISTINCT FROM OLD.manuscript_text THEN
        IF EXISTS (SELECT 1 FROM projects p WHERE p.manuscript_id = OLD.manuscript_id AND p.status <> 'editing') THEN
            RAISE EXCEPTION 'Рукопись согласована и не может быть изменена';
        END IF;
        INSERT INTO manuscript_history(manuscript_id, text_manuscript, changed_by)
        VALUES (OLD.manuscript_id, OLD.manuscript_text, app_user_id());   -- история не удаляется
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER manuscript_guard BEFORE UPDATE OR DELETE ON manuscripts
    FOR EACH ROW EXECUTE FUNCTION trg_manuscript_guard();

-- ---------- договоры ----------
CREATE OR REPLACE FUNCTION trg_contract_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.contract_type = 'author' THEN
        IF TG_OP = 'INSERT' AND
           (SELECT status FROM manuscripts WHERE manuscript_id = NEW.manuscript_id) IS DISTINCT FROM 'approved' THEN
            RAISE EXCEPTION 'Договор нельзя создать для неодобренной или отклонённой рукописи';
        END IF;
        IF NOT EXISTS (SELECT 1 FROM manuscripts WHERE manuscript_id = NEW.manuscript_id AND author_id = NEW.party_id) THEN
            RAISE EXCEPTION 'Договор оформляется только на автора этой рукописи';
        END IF;
    END IF;
    IF TG_OP = 'UPDATE' AND OLD.validity_status = 'active'
       AND (NEW.price <> OLD.price OR NEW.conditions <> OLD.conditions OR NEW.contract_number <> OLD.contract_number) THEN
        RAISE EXCEPTION 'Условия действующего договора менять нельзя';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER contract_guard BEFORE INSERT OR UPDATE ON contracts
    FOR EACH ROW EXECUTE FUNCTION trg_contract_guard();

-- Подписание договора: ТРАНЗАКЦИЯ из нескольких шагов (подпись + создание проекта) — всё или ничего
CREATE OR REPLACE FUNCTION fn_sign_contract(p_contract BIGINT, p_user BIGINT) RETURNS BIGINT
LANGUAGE plpgsql AS $$
DECLARE
    c         contracts%ROWTYPE;
    v_project BIGINT;
BEGIN
    SELECT * INTO c FROM contracts WHERE contract_id = p_contract FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Договор не найден'; END IF;
    IF c.party_id <> p_user THEN RAISE EXCEPTION 'Подписать договор может только его сторона'; END IF;
    IF c.validity_status <> 'pending' THEN RAISE EXCEPTION 'Договор уже подписан или недействителен'; END IF;

    UPDATE contracts SET validity_status = 'active', signing_date = CURRENT_DATE WHERE contract_id = p_contract;

    IF c.contract_type = 'author' THEN
        INSERT INTO projects(manuscript_id, editor_id) VALUES (c.manuscript_id, c.editor_id)
        ON CONFLICT (manuscript_id) DO NOTHING
        RETURNING project_id INTO v_project;
    ELSE
        v_project := c.project_id;
    END IF;
    RETURN v_project;
END $$;

-- ---------- проекты и главы ----------
CREATE OR REPLACE FUNCTION trg_project_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status = 'ready_for_production' AND OLD.status <> 'ready_for_production' THEN
        IF NOT EXISTS (SELECT 1 FROM chapters WHERE manuscript_id = NEW.manuscript_id)
           OR EXISTS (SELECT 1 FROM chapters WHERE manuscript_id = NEW.manuscript_id AND status <> 'approved') THEN
            RAISE EXCEPTION 'Нельзя передать в производство: не все главы согласованы';
        END IF;
        IF NOT EXISTS (SELECT 1 FROM project_illustrations pi JOIN illustrations i USING (illustration_id)
                        WHERE pi.project_id = NEW.project_id AND i.purpose = 'cover' AND i.status = 'approved') THEN
            RAISE EXCEPTION 'Нельзя передать в производство: нет согласованной обложки';
        END IF;
    END IF;
    NEW.last_change_date := now();
    RETURN NEW;
END $$;
CREATE TRIGGER project_guard BEFORE UPDATE ON projects FOR EACH ROW EXECUTE FUNCTION trg_project_guard();

CREATE OR REPLACE FUNCTION trg_chapter_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status = 'approved' AND (NEW.chapter_text <> OLD.chapter_text OR NEW.name <> OLD.name) THEN
        RAISE EXCEPTION 'Согласованную главу изменять нельзя';
    END IF;
    NEW.change_date := now();
    RETURN NEW;
END $$;
CREATE TRIGGER chapter_guard BEFORE UPDATE ON chapters FOR EACH ROW EXECUTE FUNCTION trg_chapter_guard();

-- ---------- иллюстрации: история версий, запрет правки согласованных ----------
CREATE OR REPLACE FUNCTION trg_illustration_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.image_path <> OLD.image_path THEN
        IF OLD.status = 'approved' THEN
            RAISE EXCEPTION 'Согласованную иллюстрацию изменять нельзя';
        END IF;
        INSERT INTO illustration_history(illustration_id, image_path) VALUES (OLD.illustration_id, OLD.image_path);
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER illustration_guard BEFORE UPDATE ON illustrations FOR EACH ROW EXECUTE FUNCTION trg_illustration_guard();

-- ---------- финансы: проведённые операции неизменяемы ----------
CREATE OR REPLACE FUNCTION trg_payment_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE v_price NUMERIC; v_status TEXT; v_paid NUMERIC;
BEGIN
    IF TG_OP <> 'INSERT' THEN
        RAISE EXCEPTION 'Проведённые финансовые операции изменять и удалять запрещено';
    END IF;
    SELECT price, validity_status INTO v_price, v_status FROM contracts WHERE contract_id = NEW.contract_id FOR UPDATE;
    IF v_status IS DISTINCT FROM 'active' THEN RAISE EXCEPTION 'Выплата возможна только по действующему договору'; END IF;
    SELECT COALESCE(SUM(amount), 0) INTO v_paid FROM payments WHERE contract_id = NEW.contract_id;
    IF v_paid + NEW.amount > v_price THEN
        RAISE EXCEPTION 'Сумма выплат (%) превышает цену договора (%)', v_paid + NEW.amount, v_price;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER payment_guard BEFORE INSERT OR UPDATE OR DELETE ON payments
    FOR EACH ROW EXECUTE FUNCTION trg_payment_guard();

CREATE OR REPLACE FUNCTION trg_invoice_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status = 'paid' THEN RAISE EXCEPTION 'Оплаченный счёт изменять и удалять запрещено'; END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER invoice_guard BEFORE UPDATE OR DELETE ON invoices FOR EACH ROW EXECUTE FUNCTION trg_invoice_guard();

-- ---------- производство ----------
-- Стоимость тиража считает сервер: (страницы × цена печати страницы + материалы на экземпляр) × тираж
CREATE OR REPLACE FUNCTION fn_calc_edition_cost(p_layout BIGINT, p_printing INT, p_copies INT) RETURNS NUMERIC
LANGUAGE plpgsql STABLE AS $$
DECLARE v_pages INT; v_ppp NUMERIC; v_mat NUMERIC;
BEGIN
    IF p_copies IS NULL OR p_copies <= 0 THEN RAISE EXCEPTION 'Тираж должен быть положительным числом экземпляров'; END IF;
    SELECT pages INTO v_pages FROM layouts WHERE layout_id = p_layout;
    SELECT price_per_page INTO v_ppp FROM printing_houses WHERE printing_id = p_printing;
    IF v_pages IS NULL OR v_ppp IS NULL THEN RAISE EXCEPTION 'Макет или типография не найдены'; END IF;
    SELECT COALESCE(SUM(lm.qty_per_copy * m.unit_cost), 0) INTO v_mat
      FROM layout_materials lm JOIN materials m USING (material_id) WHERE lm.layout_id = p_layout;
    RETURN ROUND((v_pages * v_ppp + v_mat) * p_copies, 2);
END $$;

CREATE OR REPLACE FUNCTION fn_create_edition(p_layout BIGINT, p_printing INT, p_copies INT) RETURNS BIGINT
LANGUAGE plpgsql AS $$
DECLARE v_id BIGINT;
BEGIN
    IF (SELECT status FROM layouts WHERE layout_id = p_layout) IS DISTINCT FROM 'approved' THEN
        RAISE EXCEPTION 'Невозможно планировать печать несогласованного макета';
    END IF;
    INSERT INTO editions(layout_id, printing_id, copies, price)
    VALUES (p_layout, p_printing, p_copies, fn_calc_edition_cost(p_layout, p_printing, p_copies))
    RETURNING edition_id INTO v_id;
    RETURN v_id;
END $$;

-- Запуск печати: ТРАНЗАКЦИЯ — списание материалов + смена статусов (при нехватке материалов откат всего)
CREATE OR REPLACE FUNCTION fn_start_edition(p_edition BIGINT) RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE e editions%ROWTYPE; r RECORD;
BEGIN
    SELECT * INTO e FROM editions WHERE edition_id = p_edition FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Тираж не найден'; END IF;
    IF e.status <> 'planned' THEN RAISE EXCEPTION 'Тираж уже запущен или завершён'; END IF;
    IF (SELECT status FROM layouts WHERE layout_id = e.layout_id) <> 'approved' THEN
        RAISE EXCEPTION 'Невозможно отправить в печать несогласованный макет';
    END IF;
    BEGIN
        FOR r IN SELECT lm.material_id, lm.qty_per_copy * e.copies AS need
                   FROM layout_materials lm WHERE lm.layout_id = e.layout_id ORDER BY lm.material_id
        LOOP
            UPDATE materials SET stock_qty = stock_qty - r.need WHERE material_id = r.material_id;
        END LOOP;
    EXCEPTION WHEN check_violation THEN
        RAISE EXCEPTION 'Недостаточно материалов на складе для запуска тиража';
    END;
    UPDATE editions SET status = 'printing', launch_date = CURRENT_DATE WHERE edition_id = p_edition;
    UPDATE projects SET status = 'in_production'
     WHERE project_id = (SELECT project_id FROM layouts WHERE layout_id = e.layout_id);
END $$;

-- Завершение печати: ТРАНЗАКЦИЯ — статусы + запись в «Произведения автора»
CREATE OR REPLACE FUNCTION fn_finish_edition(p_edition BIGINT) RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE e editions%ROWTYPE; v_project BIGINT;
BEGIN
    SELECT * INTO e FROM editions WHERE edition_id = p_edition FOR UPDATE;
    IF NOT FOUND OR e.status <> 'printing' THEN RAISE EXCEPTION 'Завершить можно только тираж, находящийся в печати'; END IF;
    SELECT project_id INTO v_project FROM layouts WHERE layout_id = e.layout_id;
    UPDATE editions SET status = 'done', end_date = CURRENT_DATE WHERE edition_id = p_edition;
    UPDATE projects SET status = 'published', public_date = CURRENT_DATE WHERE project_id = v_project;
    INSERT INTO author_books(project_id, author_id, name, description, number_of_pages, editions, year_of_publication, project_editor)
    SELECT p.project_id, m.author_id, m.name, left(m.manuscript_text, 280), l.pages, e.copies,
           EXTRACT(YEAR FROM CURRENT_DATE)::int, p.editor_id
      FROM projects p JOIN manuscripts m ON m.manuscript_id = p.manuscript_id
      JOIN layouts l ON l.project_id = p.project_id
     WHERE p.project_id = v_project
    ON CONFLICT (project_id) DO NOTHING;
END $$;

-- ---------- архивация: старые записи -> *_archive (перенос в одной транзакции) ----------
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

    -- отклонённые рукописи старше срока: сначала зависимые строки, затем сама рукопись
    INSERT INTO manuscript_history_archive
        SELECT h.*, now() FROM manuscript_history h JOIN manuscripts m USING (manuscript_id)
         WHERE m.status = 'rejected' AND m.reviewed_at < v_cut;
    INSERT INTO manuscript_messages_archive
        SELECT g.*, now() FROM manuscript_messages g JOIN manuscripts m USING (manuscript_id)
         WHERE m.status = 'rejected' AND m.reviewed_at < v_cut;
    WITH m AS (DELETE FROM manuscripts WHERE status = 'rejected' AND reviewed_at < v_cut RETURNING *)
    INSERT INTO manuscripts_archive SELECT m.*, now() FROM m;
    GET DIAGNOSTICS n = ROW_COUNT; entity := 'manuscripts'; moved := n; RETURN NEXT;

    -- старые версии иллюстраций (последняя версия каждой остаётся в основной таблице)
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

-- ---------- аналитика: «Доходы/Собираемость» (начислено/оплачено по месяцам) ----------
CREATE OR REPLACE FUNCTION fn_income_by_month(p_from DATE, p_to DATE)
RETURNS TABLE(month DATE, accrued NUMERIC, paid NUMERIC) LANGUAGE sql STABLE AS $$
    SELECT gs::date,
           COALESCE((SELECT SUM(c.price)  FROM contracts c WHERE c.validity_status = 'active'
                       AND date_trunc('month', c.signing_date) = gs), 0),
           COALESCE((SELECT SUM(p.amount) FROM payments p WHERE date_trunc('month', p.payment_date) = gs), 0)
      FROM generate_series(date_trunc('month', p_from::timestamp), date_trunc('month', p_to::timestamp), interval '1 month') gs
$$;
