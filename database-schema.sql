--
-- PostgreSQL database dump
--

\restrict jaCR3a5xk7RhuPfVHM2DPZbLWcZLKo5WuBjfc9yD66qkzMQQXUIvq6tuprwcNny

-- Dumped from database version 17.12 (Debian 17.12-0+deb13u1)
-- Dumped by pg_dump version 17.12 (Debian 17.12-0+deb13u1)

SET statement_timeout = 0;
SET lock_timeout = 0;
SET idle_in_transaction_session_timeout = 0;
SET transaction_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', false);
SET check_function_bodies = false;
SET xmloption = content;
SET client_min_messages = warning;
SET row_security = off;

--
-- Name: app_user_id(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.app_user_id() RETURNS bigint
    LANGUAGE sql STABLE
    AS $$ SELECT NULLIF(current_setting('app.user_id', true), '')::bigint $$;


--
-- Name: fn_archive_old_records(integer); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_archive_old_records(p_days integer DEFAULT 90) RETURNS TABLE(entity text, moved bigint)
    LANGUAGE plpgsql
    AS $$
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


--
-- Name: fn_calc_edition_cost(bigint, integer, integer); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_calc_edition_cost(p_layout bigint, p_printing integer, p_copies integer) RETURNS numeric
    LANGUAGE plpgsql STABLE
    AS $$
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


--
-- Name: fn_create_edition(bigint, integer, integer); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_create_edition(p_layout bigint, p_printing integer, p_copies integer) RETURNS bigint
    LANGUAGE plpgsql
    AS $$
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


--
-- Name: fn_finish_edition(bigint); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_finish_edition(p_edition bigint) RETURNS void
    LANGUAGE plpgsql
    AS $$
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


--
-- Name: fn_income_by_month(date, date); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_income_by_month(p_from date, p_to date) RETURNS TABLE(month date, accrued numeric, paid numeric)
    LANGUAGE sql STABLE
    AS $$
    SELECT gs::date,
           COALESCE((SELECT SUM(c.price)  FROM contracts c WHERE c.validity_status = 'active'
                       AND date_trunc('month', c.signing_date) = gs), 0),
           COALESCE((SELECT SUM(p.amount) FROM payments p WHERE date_trunc('month', p.payment_date) = gs), 0)
      FROM generate_series(date_trunc('month', p_from::timestamp), date_trunc('month', p_to::timestamp), interval '1 month') gs
$$;


--
-- Name: fn_sign_contract(bigint, bigint); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_sign_contract(p_contract bigint, p_user bigint) RETURNS bigint
    LANGUAGE plpgsql
    AS $$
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


--
-- Name: fn_start_edition(bigint); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_start_edition(p_edition bigint) RETURNS void
    LANGUAGE plpgsql
    AS $$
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


--
-- Name: trg_audit(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_audit() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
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


--
-- Name: trg_chapter_guard(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_chapter_guard() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
DECLARE v_status TEXT;
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.status = 'approved' THEN RAISE EXCEPTION 'Согласованную главу удалять нельзя'; END IF;
        RETURN OLD;
    END IF;
    IF TG_OP = 'INSERT' THEN
        SELECT status INTO v_status FROM projects WHERE manuscript_id = NEW.manuscript_id;
        IF v_status IS DISTINCT FROM 'editing' THEN
            RAISE EXCEPTION 'Главы можно добавлять только в проект на стадии редактуры';
        END IF;
        RETURN NEW;
    END IF;
    IF OLD.status = 'approved' AND (NEW.chapter_text <> OLD.chapter_text OR NEW.name <> OLD.name OR NEW.ordinal <> OLD.ordinal) THEN
        RAISE EXCEPTION 'Согласованную главу изменять нельзя';
    END IF;
    IF OLD.status = 'approved' AND NEW.status <> 'approved' THEN
        RAISE EXCEPTION 'Согласование главы отменить нельзя';
    END IF;
    NEW.change_date := now();
    RETURN NEW;
END $$;


--
-- Name: trg_contract_guard(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_contract_guard() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    IF NEW.contract_type = 'author' THEN
        IF TG_OP = 'INSERT' AND
           (SELECT status FROM manuscripts WHERE manuscript_id = NEW.manuscript_id) IS DISTINCT FROM 'approved' THEN
            RAISE EXCEPTION 'Договор нельзя создать для неодобренной или отклонённой рукописи';
        END IF;
        IF NOT EXISTS (SELECT 1 FROM manuscripts WHERE manuscript_id = NEW.manuscript_id AND author_id = NEW.party_id) THEN
            RAISE EXCEPTION 'Договор оформляется только на автора этой рукописи';
        END IF;
    ELSIF TG_OP = 'INSERT' THEN
        IF NOT EXISTS (SELECT 1 FROM project_artists WHERE project_id = NEW.project_id AND artist_id = NEW.party_id) THEN
            RAISE EXCEPTION 'Договор оформляется только с художником, назначенным на проект';
        END IF;
    END IF;
    IF TG_OP = 'UPDATE' AND OLD.validity_status = 'active'
       AND (NEW.price <> OLD.price OR NEW.conditions <> OLD.conditions OR NEW.contract_number <> OLD.contract_number) THEN
        RAISE EXCEPTION 'Условия действующего договора менять нельзя';
    END IF;
    RETURN NEW;
END $$;


--
-- Name: trg_edition_guard(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_edition_guard() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.status = 'printing' THEN RAISE EXCEPTION 'Тираж в печати удалять нельзя'; END IF;
        RETURN OLD;
    END IF;
    IF OLD.status <> 'planned' AND (NEW.copies <> OLD.copies OR NEW.price <> OLD.price
                                    OR NEW.printing_id <> OLD.printing_id OR NEW.layout_id <> OLD.layout_id) THEN
        RAISE EXCEPTION 'Параметры запущенного тиража изменять нельзя';
    END IF;
    RETURN NEW;
END $$;


--
-- Name: trg_illustration_guard(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_illustration_guard() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    IF OLD.status = 'approved' AND (NEW.image_path <> OLD.image_path OR NEW.status <> OLD.status) THEN
        RAISE EXCEPTION 'Согласованную иллюстрацию изменять нельзя';
    END IF;
    IF NEW.image_path <> OLD.image_path THEN
        INSERT INTO illustration_history(illustration_id, image_path) VALUES (OLD.illustration_id, OLD.image_path);
    END IF;
    RETURN NEW;
END $$;


--
-- Name: trg_invoice_guard(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_invoice_guard() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    IF OLD.status = 'paid' THEN RAISE EXCEPTION 'Оплаченный счёт изменять и удалять запрещено'; END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END $$;


--
-- Name: trg_invoice_issue_guard(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_invoice_issue_guard() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
DECLARE v_price NUMERIC; v_status TEXT; v_issued NUMERIC;
BEGIN
    SELECT price, validity_status INTO v_price, v_status FROM contracts WHERE contract_id = NEW.contract_id FOR UPDATE;
    IF v_status IS DISTINCT FROM 'active' THEN RAISE EXCEPTION 'Счёт можно выставить только по действующему договору'; END IF;
    SELECT COALESCE(SUM(amount), 0) INTO v_issued FROM invoices WHERE contract_id = NEW.contract_id;
    IF v_issued + NEW.amount > v_price THEN
        RAISE EXCEPTION 'Сумма счетов (%) превышает цену договора (%)', v_issued + NEW.amount, v_price;
    END IF;
    RETURN NEW;
END $$;


--
-- Name: trg_layout_guard(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_layout_guard() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF (SELECT status FROM projects WHERE project_id = NEW.project_id) IS DISTINCT FROM 'ready_for_production' THEN
            RAISE EXCEPTION 'Макет можно собирать только для проекта, переданного в производство';
        END IF;
        RETURN NEW;
    END IF;
    IF OLD.status = 'approved' AND (NEW.format <> OLD.format OR NEW.pages <> OLD.pages OR NEW.status <> 'approved') THEN
        RAISE EXCEPTION 'Согласованный макет изменять нельзя';
    END IF;
    RETURN NEW;
END $$;


--
-- Name: trg_layout_materials_guard(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_layout_materials_guard() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
DECLARE v_layout BIGINT := COALESCE(NEW.layout_id, OLD.layout_id);
BEGIN
    IF (SELECT status FROM layouts WHERE layout_id = v_layout) = 'approved' THEN
        RAISE EXCEPTION 'Состав материалов согласованного макета изменять нельзя';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END $$;


--
-- Name: trg_manuscript_guard(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_manuscript_guard() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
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


--
-- Name: trg_payment_guard(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_payment_guard() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
DECLARE
    v_price NUMERIC; v_status TEXT; v_paid NUMERIC;
    v_inv_contract BIGINT; v_inv_amount NUMERIC; v_inv_status TEXT; v_inv_paid NUMERIC;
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
    IF NEW.invoice_id IS NOT NULL THEN
        SELECT contract_id, amount, status INTO v_inv_contract, v_inv_amount, v_inv_status
          FROM invoices WHERE invoice_id = NEW.invoice_id FOR UPDATE;
        IF v_inv_contract IS DISTINCT FROM NEW.contract_id THEN RAISE EXCEPTION 'Счёт не относится к этому договору'; END IF;
        IF v_inv_status = 'paid' THEN RAISE EXCEPTION 'Счёт уже оплачен'; END IF;
        SELECT COALESCE(SUM(amount), 0) INTO v_inv_paid FROM payments WHERE invoice_id = NEW.invoice_id;
        IF v_inv_paid + NEW.amount > v_inv_amount THEN
            RAISE EXCEPTION 'Платёж превышает остаток по счёту (%)', v_inv_amount - v_inv_paid;
        END IF;
    END IF;
    NEW.created_by := COALESCE(NEW.created_by, app_user_id());
    RETURN NEW;
END $$;


--
-- Name: trg_project_guard(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_project_guard() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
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
    END IF;
    NEW.last_change_date := now();
    RETURN NEW;
END $$;


--
-- Name: trg_user_defaults(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.trg_user_defaults() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    INSERT INTO user_settings(user_id) VALUES (NEW.user_id);
    RETURN NEW;
END $$;


SET default_tablespace = '';

SET default_table_access_method = heap;

--
-- Name: app_settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.app_settings (
    setting_key character varying(50) NOT NULL,
    setting_value text NOT NULL,
    updated_at timestamp without time zone DEFAULT now() NOT NULL
);


--
-- Name: audit_log; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.audit_log (
    audit_id bigint NOT NULL,
    user_id bigint,
    action character varying(30) NOT NULL,
    entity character varying(40) NOT NULL,
    entity_id bigint,
    old_data jsonb,
    new_data jsonb,
    ip character varying(45),
    user_agent character varying(200),
    created_at timestamp without time zone DEFAULT now() NOT NULL
);


--
-- Name: audit_log_audit_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.audit_log_audit_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: audit_log_audit_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.audit_log_audit_id_seq OWNED BY public.audit_log.audit_id;


--
-- Name: audit_log_archive; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.audit_log_archive (
    audit_id bigint DEFAULT nextval('public.audit_log_audit_id_seq'::regclass) NOT NULL,
    user_id bigint,
    action character varying(30) NOT NULL,
    entity character varying(40) NOT NULL,
    entity_id bigint,
    old_data jsonb,
    new_data jsonb,
    ip character varying(45),
    user_agent character varying(200),
    created_at timestamp without time zone DEFAULT now() NOT NULL,
    archived_at timestamp without time zone DEFAULT now() NOT NULL
);


--
-- Name: author_books; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.author_books (
    book_id bigint NOT NULL,
    project_id bigint NOT NULL,
    author_id bigint NOT NULL,
    name character varying(120) NOT NULL,
    description text,
    number_of_pages integer,
    editions integer,
    year_of_publication integer,
    project_editor bigint
);


--
-- Name: author_books_book_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.author_books_book_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: author_books_book_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.author_books_book_id_seq OWNED BY public.author_books.book_id;


--
-- Name: chapters; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.chapters (
    chapter_id bigint NOT NULL,
    manuscript_id bigint NOT NULL,
    ordinal integer NOT NULL,
    name character varying(120) NOT NULL,
    chapter_text text NOT NULL,
    change_date timestamp without time zone DEFAULT now() NOT NULL,
    status character varying(10) DEFAULT 'draft'::character varying NOT NULL,
    CONSTRAINT chapters_ordinal_check CHECK ((ordinal > 0)),
    CONSTRAINT chapters_status_check CHECK (((status)::text = ANY ((ARRAY['draft'::character varying, 'approved'::character varying])::text[])))
);


--
-- Name: chapters_chapter_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.chapters_chapter_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: chapters_chapter_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.chapters_chapter_id_seq OWNED BY public.chapters.chapter_id;


--
-- Name: contract_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.contract_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: contracts; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.contracts (
    contract_id bigint NOT NULL,
    contract_number character varying(20) NOT NULL,
    contract_type character varying(10) NOT NULL,
    party_id bigint NOT NULL,
    editor_id bigint NOT NULL,
    manuscript_id bigint,
    project_id bigint,
    signing_date date,
    end_date date,
    conditions text NOT NULL,
    price numeric(12,2) NOT NULL,
    validity_status character varying(10) DEFAULT 'pending'::character varying NOT NULL,
    created_at timestamp without time zone DEFAULT now() NOT NULL,
    CONSTRAINT contracts_check CHECK (((end_date IS NULL) OR (signing_date IS NULL) OR (end_date >= signing_date))),
    CONSTRAINT contracts_check1 CHECK (((((contract_type)::text = 'author'::text) AND (manuscript_id IS NOT NULL)) OR (((contract_type)::text = 'artist'::text) AND (project_id IS NOT NULL)))),
    CONSTRAINT contracts_contract_type_check CHECK (((contract_type)::text = ANY ((ARRAY['author'::character varying, 'artist'::character varying])::text[]))),
    CONSTRAINT contracts_price_check CHECK ((price >= (0)::numeric)),
    CONSTRAINT contracts_validity_status_check CHECK (((validity_status)::text = ANY ((ARRAY['pending'::character varying, 'active'::character varying, 'invalid'::character varying])::text[])))
);


--
-- Name: contracts_contract_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.contracts_contract_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: contracts_contract_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.contracts_contract_id_seq OWNED BY public.contracts.contract_id;


--
-- Name: editions; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.editions (
    edition_id bigint NOT NULL,
    layout_id bigint NOT NULL,
    printing_id integer NOT NULL,
    copies integer NOT NULL,
    launch_date date,
    end_date date,
    price numeric(14,2) NOT NULL,
    status character varying(10) DEFAULT 'planned'::character varying NOT NULL,
    CONSTRAINT editions_check CHECK (((end_date IS NULL) OR (launch_date IS NULL) OR (end_date >= launch_date))),
    CONSTRAINT editions_copies_check CHECK ((copies > 0)),
    CONSTRAINT editions_price_check CHECK ((price >= (0)::numeric)),
    CONSTRAINT editions_status_check CHECK (((status)::text = ANY ((ARRAY['planned'::character varying, 'printing'::character varying, 'done'::character varying])::text[])))
);


--
-- Name: editions_edition_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.editions_edition_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: editions_edition_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.editions_edition_id_seq OWNED BY public.editions.edition_id;


--
-- Name: editions_archive; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.editions_archive (
    edition_id bigint DEFAULT nextval('public.editions_edition_id_seq'::regclass) NOT NULL,
    layout_id bigint NOT NULL,
    printing_id integer NOT NULL,
    copies integer NOT NULL,
    launch_date date,
    end_date date,
    price numeric(14,2) NOT NULL,
    status character varying(10) DEFAULT 'planned'::character varying NOT NULL,
    archived_at timestamp without time zone DEFAULT now() NOT NULL,
    CONSTRAINT editions_check CHECK (((end_date IS NULL) OR (launch_date IS NULL) OR (end_date >= launch_date))),
    CONSTRAINT editions_copies_check CHECK ((copies > 0)),
    CONSTRAINT editions_price_check CHECK ((price >= (0)::numeric)),
    CONSTRAINT editions_status_check CHECK (((status)::text = ANY ((ARRAY['planned'::character varying, 'printing'::character varying, 'done'::character varying])::text[])))
);


--
-- Name: flyway_schema_history; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.flyway_schema_history (
    installed_rank integer NOT NULL,
    version character varying(50),
    description character varying(200) NOT NULL,
    type character varying(20) NOT NULL,
    script character varying(1000) NOT NULL,
    checksum integer,
    installed_by character varying(100) NOT NULL,
    installed_on timestamp without time zone DEFAULT now() NOT NULL,
    execution_time integer NOT NULL,
    success boolean NOT NULL
);


--
-- Name: genres; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.genres (
    genre_id integer NOT NULL,
    name character varying(40) NOT NULL
);


--
-- Name: genres_genre_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.genres_genre_id_seq
    AS integer
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: genres_genre_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.genres_genre_id_seq OWNED BY public.genres.genre_id;


--
-- Name: illustration_history; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.illustration_history (
    history_id bigint NOT NULL,
    illustration_id bigint NOT NULL,
    image_path character varying(255) NOT NULL,
    add_date timestamp without time zone DEFAULT now() NOT NULL
);


--
-- Name: illustration_history_history_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.illustration_history_history_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: illustration_history_history_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.illustration_history_history_id_seq OWNED BY public.illustration_history.history_id;


--
-- Name: illustration_history_archive; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.illustration_history_archive (
    history_id bigint DEFAULT nextval('public.illustration_history_history_id_seq'::regclass) NOT NULL,
    illustration_id bigint NOT NULL,
    image_path character varying(255) NOT NULL,
    add_date timestamp without time zone DEFAULT now() NOT NULL,
    archived_at timestamp without time zone DEFAULT now() NOT NULL
);


--
-- Name: illustrations; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.illustrations (
    illustration_id bigint NOT NULL,
    artist_id bigint NOT NULL,
    image_path character varying(255) NOT NULL,
    purpose character varying(10) NOT NULL,
    status character varying(10) DEFAULT 'uploaded'::character varying NOT NULL,
    add_date timestamp without time zone DEFAULT now() NOT NULL,
    CONSTRAINT illustrations_purpose_check CHECK (((purpose)::text = ANY ((ARRAY['cover'::character varying, 'inner'::character varying])::text[]))),
    CONSTRAINT illustrations_status_check CHECK (((status)::text = ANY ((ARRAY['uploaded'::character varying, 'approved'::character varying, 'rejected'::character varying])::text[])))
);


--
-- Name: illustrations_illustration_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.illustrations_illustration_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: illustrations_illustration_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.illustrations_illustration_id_seq OWNED BY public.illustrations.illustration_id;


--
-- Name: invoices; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.invoices (
    invoice_id bigint NOT NULL,
    contract_id bigint NOT NULL,
    amount numeric(12,2) NOT NULL,
    issued_date date DEFAULT CURRENT_DATE NOT NULL,
    status character varying(10) DEFAULT 'issued'::character varying NOT NULL,
    CONSTRAINT invoices_amount_check CHECK ((amount > (0)::numeric)),
    CONSTRAINT invoices_status_check CHECK (((status)::text = ANY ((ARRAY['issued'::character varying, 'paid'::character varying])::text[])))
);


--
-- Name: invoices_invoice_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.invoices_invoice_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: invoices_invoice_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.invoices_invoice_id_seq OWNED BY public.invoices.invoice_id;


--
-- Name: layout_materials; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.layout_materials (
    layout_id bigint NOT NULL,
    material_id integer NOT NULL,
    qty_per_copy numeric(12,5) NOT NULL,
    CONSTRAINT layout_materials_qty_per_copy_check CHECK ((qty_per_copy > (0)::numeric))
);


--
-- Name: layouts; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.layouts (
    layout_id bigint NOT NULL,
    project_id bigint NOT NULL,
    format character varying(25) NOT NULL,
    pages integer NOT NULL,
    status character varying(10) DEFAULT 'draft'::character varying NOT NULL,
    CONSTRAINT layouts_pages_check CHECK ((pages > 0)),
    CONSTRAINT layouts_status_check CHECK (((status)::text = ANY ((ARRAY['draft'::character varying, 'approved'::character varying])::text[])))
);


--
-- Name: layouts_layout_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.layouts_layout_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: layouts_layout_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.layouts_layout_id_seq OWNED BY public.layouts.layout_id;


--
-- Name: manuscript_history; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.manuscript_history (
    history_id bigint NOT NULL,
    manuscript_id bigint NOT NULL,
    add_date timestamp without time zone DEFAULT now() NOT NULL,
    text_manuscript text NOT NULL,
    changed_by bigint
);


--
-- Name: manuscript_history_history_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.manuscript_history_history_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: manuscript_history_history_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.manuscript_history_history_id_seq OWNED BY public.manuscript_history.history_id;


--
-- Name: manuscript_history_archive; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.manuscript_history_archive (
    history_id bigint DEFAULT nextval('public.manuscript_history_history_id_seq'::regclass) NOT NULL,
    manuscript_id bigint NOT NULL,
    add_date timestamp without time zone DEFAULT now() NOT NULL,
    text_manuscript text NOT NULL,
    changed_by bigint,
    archived_at timestamp without time zone DEFAULT now() NOT NULL
);


--
-- Name: manuscript_messages; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.manuscript_messages (
    message_id bigint NOT NULL,
    manuscript_id bigint NOT NULL,
    sender_id bigint NOT NULL,
    body character varying(2000) NOT NULL,
    sent_at timestamp without time zone DEFAULT now() NOT NULL,
    CONSTRAINT manuscript_messages_body_check CHECK ((char_length(btrim((body)::text)) > 0))
);


--
-- Name: manuscript_messages_message_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.manuscript_messages_message_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: manuscript_messages_message_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.manuscript_messages_message_id_seq OWNED BY public.manuscript_messages.message_id;


--
-- Name: manuscript_messages_archive; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.manuscript_messages_archive (
    message_id bigint DEFAULT nextval('public.manuscript_messages_message_id_seq'::regclass) NOT NULL,
    manuscript_id bigint NOT NULL,
    sender_id bigint NOT NULL,
    body character varying(2000) NOT NULL,
    sent_at timestamp without time zone DEFAULT now() NOT NULL,
    archived_at timestamp without time zone DEFAULT now() NOT NULL,
    CONSTRAINT manuscript_messages_body_check CHECK ((char_length(btrim((body)::text)) > 0))
);


--
-- Name: manuscripts; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.manuscripts (
    manuscript_id bigint NOT NULL,
    author_id bigint NOT NULL,
    genre_id integer NOT NULL,
    name character varying(120) NOT NULL,
    manuscript_text text NOT NULL,
    addition_date timestamp without time zone DEFAULT now() NOT NULL,
    status character varying(10) DEFAULT 'submitted'::character varying NOT NULL,
    reviewed_by bigint,
    reviewed_at timestamp without time zone,
    CONSTRAINT manuscripts_status_check CHECK (((status)::text = ANY ((ARRAY['submitted'::character varying, 'approved'::character varying, 'rejected'::character varying])::text[])))
);


--
-- Name: manuscripts_manuscript_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.manuscripts_manuscript_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: manuscripts_manuscript_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.manuscripts_manuscript_id_seq OWNED BY public.manuscripts.manuscript_id;


--
-- Name: manuscripts_archive; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.manuscripts_archive (
    manuscript_id bigint DEFAULT nextval('public.manuscripts_manuscript_id_seq'::regclass) NOT NULL,
    author_id bigint NOT NULL,
    genre_id integer NOT NULL,
    name character varying(120) NOT NULL,
    manuscript_text text NOT NULL,
    addition_date timestamp without time zone DEFAULT now() NOT NULL,
    status character varying(10) DEFAULT 'submitted'::character varying NOT NULL,
    reviewed_by bigint,
    reviewed_at timestamp without time zone,
    archived_at timestamp without time zone DEFAULT now() NOT NULL,
    CONSTRAINT manuscripts_status_check CHECK (((status)::text = ANY ((ARRAY['submitted'::character varying, 'approved'::character varying, 'rejected'::character varying])::text[])))
);


--
-- Name: materials; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.materials (
    material_id integer NOT NULL,
    name character varying(60) NOT NULL,
    unit character varying(10) NOT NULL,
    stock_qty numeric(14,3) NOT NULL,
    unit_cost numeric(10,4) NOT NULL,
    CONSTRAINT materials_stock_qty_check CHECK ((stock_qty >= (0)::numeric)),
    CONSTRAINT materials_unit_cost_check CHECK ((unit_cost >= (0)::numeric))
);


--
-- Name: materials_material_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.materials_material_id_seq
    AS integer
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: materials_material_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.materials_material_id_seq OWNED BY public.materials.material_id;


--
-- Name: payments; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.payments (
    payment_id bigint NOT NULL,
    contract_id bigint NOT NULL,
    invoice_id bigint,
    amount numeric(12,2) NOT NULL,
    payment_date timestamp without time zone DEFAULT now() NOT NULL,
    created_by bigint,
    CONSTRAINT payments_amount_check CHECK ((amount > (0)::numeric))
);


--
-- Name: payments_payment_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.payments_payment_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: payments_payment_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.payments_payment_id_seq OWNED BY public.payments.payment_id;


--
-- Name: portfolio_elements; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.portfolio_elements (
    portfolio_id bigint NOT NULL,
    artist_id bigint NOT NULL,
    image_path character varying(255) NOT NULL,
    name character varying(60) NOT NULL,
    style_id integer NOT NULL,
    add_date timestamp without time zone DEFAULT now() NOT NULL
);


--
-- Name: portfolio_elements_portfolio_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.portfolio_elements_portfolio_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: portfolio_elements_portfolio_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.portfolio_elements_portfolio_id_seq OWNED BY public.portfolio_elements.portfolio_id;


--
-- Name: printing_houses; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.printing_houses (
    printing_id integer NOT NULL,
    name character varying(60) NOT NULL,
    email character varying(60) NOT NULL,
    price_per_page numeric(8,4) NOT NULL,
    CONSTRAINT printing_houses_price_per_page_check CHECK ((price_per_page >= (0)::numeric))
);


--
-- Name: printing_houses_printing_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.printing_houses_printing_id_seq
    AS integer
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: printing_houses_printing_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.printing_houses_printing_id_seq OWNED BY public.printing_houses.printing_id;


--
-- Name: project_artists; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.project_artists (
    project_id bigint NOT NULL,
    artist_id bigint NOT NULL
);


--
-- Name: project_illustrations; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.project_illustrations (
    project_id bigint NOT NULL,
    illustration_id bigint NOT NULL
);


--
-- Name: projects; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.projects (
    project_id bigint NOT NULL,
    manuscript_id bigint NOT NULL,
    editor_id bigint NOT NULL,
    literary_editor_id bigint,
    status character varying(20) DEFAULT 'editing'::character varying NOT NULL,
    created_at timestamp without time zone DEFAULT now() NOT NULL,
    public_date date,
    last_change_date timestamp without time zone DEFAULT now() NOT NULL,
    CONSTRAINT projects_status_check CHECK (((status)::text = ANY ((ARRAY['editing'::character varying, 'ready_for_production'::character varying, 'in_production'::character varying, 'published'::character varying])::text[])))
);


--
-- Name: projects_project_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.projects_project_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: projects_project_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.projects_project_id_seq OWNED BY public.projects.project_id;


--
-- Name: roles; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.roles (
    role_id smallint NOT NULL,
    code character varying(20) NOT NULL,
    name character varying(40) NOT NULL
);


--
-- Name: styles; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.styles (
    style_id integer NOT NULL,
    name character varying(40) NOT NULL
);


--
-- Name: styles_style_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.styles_style_id_seq
    AS integer
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: styles_style_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.styles_style_id_seq OWNED BY public.styles.style_id;


--
-- Name: system_events; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.system_events (
    event_id bigint NOT NULL,
    level character varying(5) NOT NULL,
    source character varying(20) NOT NULL,
    message character varying(500) NOT NULL,
    actor character varying(80),
    ip character varying(45),
    created_at timestamp without time zone DEFAULT now() NOT NULL,
    CONSTRAINT system_events_level_check CHECK (((level)::text = ANY ((ARRAY['INFO'::character varying, 'WARN'::character varying, 'ERROR'::character varying])::text[])))
);


--
-- Name: system_events_event_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.system_events_event_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: system_events_event_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.system_events_event_id_seq OWNED BY public.system_events.event_id;


--
-- Name: system_events_archive; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.system_events_archive (
    event_id bigint DEFAULT nextval('public.system_events_event_id_seq'::regclass) NOT NULL,
    level character varying(5) NOT NULL,
    source character varying(20) NOT NULL,
    message character varying(500) NOT NULL,
    actor character varying(80),
    ip character varying(45),
    created_at timestamp without time zone DEFAULT now() NOT NULL,
    archived_at timestamp without time zone DEFAULT now() NOT NULL,
    CONSTRAINT system_events_level_check CHECK (((level)::text = ANY ((ARRAY['INFO'::character varying, 'WARN'::character varying, 'ERROR'::character varying])::text[])))
);


--
-- Name: user_settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_settings (
    user_id bigint NOT NULL,
    theme character varying(5) DEFAULT 'light'::character varying NOT NULL,
    language character(2) DEFAULT 'RU'::bpchar NOT NULL,
    date_format character varying(12) DEFAULT 'dd.MM.yyyy'::character varying NOT NULL,
    currency character(3) DEFAULT 'RUB'::bpchar NOT NULL,
    page_size smallint DEFAULT 20 NOT NULL,
    default_filters jsonb DEFAULT '{}'::jsonb NOT NULL,
    CONSTRAINT user_settings_currency_check CHECK ((currency = ANY (ARRAY['RUB'::bpchar, 'USD'::bpchar, 'EUR'::bpchar]))),
    CONSTRAINT user_settings_date_format_check CHECK (((date_format)::text = ANY ((ARRAY['dd.MM.yyyy'::character varying, 'yyyy-MM-dd'::character varying, 'MM/dd/yyyy'::character varying, 'd MMMM yyyy'::character varying])::text[]))),
    CONSTRAINT user_settings_language_check CHECK ((language = ANY (ARRAY['RU'::bpchar, 'EN'::bpchar]))),
    CONSTRAINT user_settings_page_size_check CHECK (((page_size >= 5) AND (page_size <= 100))),
    CONSTRAINT user_settings_theme_check CHECK (((theme)::text = ANY ((ARRAY['light'::character varying, 'dark'::character varying])::text[])))
);


--
-- Name: users; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.users (
    user_id bigint NOT NULL,
    role_id smallint NOT NULL,
    name text NOT NULL,
    surname text NOT NULL,
    middle_name text,
    phone text,
    email text NOT NULL,
    email_hash character(64) NOT NULL,
    password_hash character varying(100) NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp without time zone DEFAULT now() NOT NULL
);


--
-- Name: users_user_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.users_user_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: users_user_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.users_user_id_seq OWNED BY public.users.user_id;


--
-- Name: audit_log audit_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_log ALTER COLUMN audit_id SET DEFAULT nextval('public.audit_log_audit_id_seq'::regclass);


--
-- Name: author_books book_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.author_books ALTER COLUMN book_id SET DEFAULT nextval('public.author_books_book_id_seq'::regclass);


--
-- Name: chapters chapter_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chapters ALTER COLUMN chapter_id SET DEFAULT nextval('public.chapters_chapter_id_seq'::regclass);


--
-- Name: contracts contract_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.contracts ALTER COLUMN contract_id SET DEFAULT nextval('public.contracts_contract_id_seq'::regclass);


--
-- Name: editions edition_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.editions ALTER COLUMN edition_id SET DEFAULT nextval('public.editions_edition_id_seq'::regclass);


--
-- Name: genres genre_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.genres ALTER COLUMN genre_id SET DEFAULT nextval('public.genres_genre_id_seq'::regclass);


--
-- Name: illustration_history history_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.illustration_history ALTER COLUMN history_id SET DEFAULT nextval('public.illustration_history_history_id_seq'::regclass);


--
-- Name: illustrations illustration_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.illustrations ALTER COLUMN illustration_id SET DEFAULT nextval('public.illustrations_illustration_id_seq'::regclass);


--
-- Name: invoices invoice_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.invoices ALTER COLUMN invoice_id SET DEFAULT nextval('public.invoices_invoice_id_seq'::regclass);


--
-- Name: layouts layout_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.layouts ALTER COLUMN layout_id SET DEFAULT nextval('public.layouts_layout_id_seq'::regclass);


--
-- Name: manuscript_history history_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscript_history ALTER COLUMN history_id SET DEFAULT nextval('public.manuscript_history_history_id_seq'::regclass);


--
-- Name: manuscript_messages message_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscript_messages ALTER COLUMN message_id SET DEFAULT nextval('public.manuscript_messages_message_id_seq'::regclass);


--
-- Name: manuscripts manuscript_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscripts ALTER COLUMN manuscript_id SET DEFAULT nextval('public.manuscripts_manuscript_id_seq'::regclass);


--
-- Name: materials material_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.materials ALTER COLUMN material_id SET DEFAULT nextval('public.materials_material_id_seq'::regclass);


--
-- Name: payments payment_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payments ALTER COLUMN payment_id SET DEFAULT nextval('public.payments_payment_id_seq'::regclass);


--
-- Name: portfolio_elements portfolio_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.portfolio_elements ALTER COLUMN portfolio_id SET DEFAULT nextval('public.portfolio_elements_portfolio_id_seq'::regclass);


--
-- Name: printing_houses printing_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.printing_houses ALTER COLUMN printing_id SET DEFAULT nextval('public.printing_houses_printing_id_seq'::regclass);


--
-- Name: projects project_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.projects ALTER COLUMN project_id SET DEFAULT nextval('public.projects_project_id_seq'::regclass);


--
-- Name: styles style_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.styles ALTER COLUMN style_id SET DEFAULT nextval('public.styles_style_id_seq'::regclass);


--
-- Name: system_events event_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.system_events ALTER COLUMN event_id SET DEFAULT nextval('public.system_events_event_id_seq'::regclass);


--
-- Name: users user_id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users ALTER COLUMN user_id SET DEFAULT nextval('public.users_user_id_seq'::regclass);


--
-- Name: app_settings app_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.app_settings
    ADD CONSTRAINT app_settings_pkey PRIMARY KEY (setting_key);


--
-- Name: audit_log_archive audit_log_archive_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_log_archive
    ADD CONSTRAINT audit_log_archive_pkey PRIMARY KEY (audit_id);


--
-- Name: audit_log audit_log_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_log
    ADD CONSTRAINT audit_log_pkey PRIMARY KEY (audit_id);


--
-- Name: author_books author_books_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.author_books
    ADD CONSTRAINT author_books_pkey PRIMARY KEY (book_id);


--
-- Name: author_books author_books_project_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.author_books
    ADD CONSTRAINT author_books_project_id_key UNIQUE (project_id);


--
-- Name: chapters chapters_manuscript_id_ordinal_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chapters
    ADD CONSTRAINT chapters_manuscript_id_ordinal_key UNIQUE (manuscript_id, ordinal);


--
-- Name: chapters chapters_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chapters
    ADD CONSTRAINT chapters_pkey PRIMARY KEY (chapter_id);


--
-- Name: contracts contracts_contract_number_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.contracts
    ADD CONSTRAINT contracts_contract_number_key UNIQUE (contract_number);


--
-- Name: contracts contracts_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.contracts
    ADD CONSTRAINT contracts_pkey PRIMARY KEY (contract_id);


--
-- Name: editions_archive editions_archive_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.editions_archive
    ADD CONSTRAINT editions_archive_pkey PRIMARY KEY (edition_id);


--
-- Name: editions editions_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.editions
    ADD CONSTRAINT editions_pkey PRIMARY KEY (edition_id);


--
-- Name: flyway_schema_history flyway_schema_history_pk; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.flyway_schema_history
    ADD CONSTRAINT flyway_schema_history_pk PRIMARY KEY (installed_rank);


--
-- Name: genres genres_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.genres
    ADD CONSTRAINT genres_name_key UNIQUE (name);


--
-- Name: genres genres_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.genres
    ADD CONSTRAINT genres_pkey PRIMARY KEY (genre_id);


--
-- Name: illustration_history_archive illustration_history_archive_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.illustration_history_archive
    ADD CONSTRAINT illustration_history_archive_pkey PRIMARY KEY (history_id);


--
-- Name: illustration_history illustration_history_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.illustration_history
    ADD CONSTRAINT illustration_history_pkey PRIMARY KEY (history_id);


--
-- Name: illustrations illustrations_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.illustrations
    ADD CONSTRAINT illustrations_pkey PRIMARY KEY (illustration_id);


--
-- Name: invoices invoices_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.invoices
    ADD CONSTRAINT invoices_pkey PRIMARY KEY (invoice_id);


--
-- Name: layout_materials layout_materials_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.layout_materials
    ADD CONSTRAINT layout_materials_pkey PRIMARY KEY (layout_id, material_id);


--
-- Name: layouts layouts_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.layouts
    ADD CONSTRAINT layouts_pkey PRIMARY KEY (layout_id);


--
-- Name: layouts layouts_project_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.layouts
    ADD CONSTRAINT layouts_project_id_key UNIQUE (project_id);


--
-- Name: manuscript_history_archive manuscript_history_archive_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscript_history_archive
    ADD CONSTRAINT manuscript_history_archive_pkey PRIMARY KEY (history_id);


--
-- Name: manuscript_history manuscript_history_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscript_history
    ADD CONSTRAINT manuscript_history_pkey PRIMARY KEY (history_id);


--
-- Name: manuscript_messages_archive manuscript_messages_archive_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscript_messages_archive
    ADD CONSTRAINT manuscript_messages_archive_pkey PRIMARY KEY (message_id);


--
-- Name: manuscript_messages manuscript_messages_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscript_messages
    ADD CONSTRAINT manuscript_messages_pkey PRIMARY KEY (message_id);


--
-- Name: manuscripts_archive manuscripts_archive_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscripts_archive
    ADD CONSTRAINT manuscripts_archive_pkey PRIMARY KEY (manuscript_id);


--
-- Name: manuscripts manuscripts_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscripts
    ADD CONSTRAINT manuscripts_pkey PRIMARY KEY (manuscript_id);


--
-- Name: materials materials_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.materials
    ADD CONSTRAINT materials_name_key UNIQUE (name);


--
-- Name: materials materials_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.materials
    ADD CONSTRAINT materials_pkey PRIMARY KEY (material_id);


--
-- Name: payments payments_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_pkey PRIMARY KEY (payment_id);


--
-- Name: portfolio_elements portfolio_elements_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.portfolio_elements
    ADD CONSTRAINT portfolio_elements_pkey PRIMARY KEY (portfolio_id);


--
-- Name: printing_houses printing_houses_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.printing_houses
    ADD CONSTRAINT printing_houses_name_key UNIQUE (name);


--
-- Name: printing_houses printing_houses_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.printing_houses
    ADD CONSTRAINT printing_houses_pkey PRIMARY KEY (printing_id);


--
-- Name: project_artists project_artists_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_artists
    ADD CONSTRAINT project_artists_pkey PRIMARY KEY (project_id, artist_id);


--
-- Name: project_illustrations project_illustrations_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_illustrations
    ADD CONSTRAINT project_illustrations_pkey PRIMARY KEY (project_id, illustration_id);


--
-- Name: projects projects_manuscript_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.projects
    ADD CONSTRAINT projects_manuscript_id_key UNIQUE (manuscript_id);


--
-- Name: projects projects_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.projects
    ADD CONSTRAINT projects_pkey PRIMARY KEY (project_id);


--
-- Name: roles roles_code_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.roles
    ADD CONSTRAINT roles_code_key UNIQUE (code);


--
-- Name: roles roles_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.roles
    ADD CONSTRAINT roles_pkey PRIMARY KEY (role_id);


--
-- Name: styles styles_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.styles
    ADD CONSTRAINT styles_name_key UNIQUE (name);


--
-- Name: styles styles_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.styles
    ADD CONSTRAINT styles_pkey PRIMARY KEY (style_id);


--
-- Name: system_events_archive system_events_archive_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.system_events_archive
    ADD CONSTRAINT system_events_archive_pkey PRIMARY KEY (event_id);


--
-- Name: system_events system_events_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.system_events
    ADD CONSTRAINT system_events_pkey PRIMARY KEY (event_id);


--
-- Name: user_settings user_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_settings
    ADD CONSTRAINT user_settings_pkey PRIMARY KEY (user_id);


--
-- Name: users users_email_hash_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_email_hash_key UNIQUE (email_hash);


--
-- Name: users users_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_pkey PRIMARY KEY (user_id);


--
-- Name: audit_log_archive_created_at_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX audit_log_archive_created_at_idx ON public.audit_log_archive USING btree (created_at);


--
-- Name: audit_log_archive_entity_entity_id_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX audit_log_archive_entity_entity_id_idx ON public.audit_log_archive USING btree (entity, entity_id);


--
-- Name: flyway_schema_history_s_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX flyway_schema_history_s_idx ON public.flyway_schema_history USING btree (success);


--
-- Name: ix_audit_created; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_audit_created ON public.audit_log USING btree (created_at);


--
-- Name: ix_audit_entity; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_audit_entity ON public.audit_log USING btree (entity, entity_id);


--
-- Name: ix_contracts_party; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_contracts_party ON public.contracts USING btree (party_id);


--
-- Name: ix_events_created; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_events_created ON public.system_events USING btree (created_at);


--
-- Name: ix_invoices_contract; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_invoices_contract ON public.invoices USING btree (contract_id);


--
-- Name: ix_manuscripts_author; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_manuscripts_author ON public.manuscripts USING btree (author_id);


--
-- Name: ix_manuscripts_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_manuscripts_status ON public.manuscripts USING btree (status, addition_date DESC);


--
-- Name: ix_mhist_manuscript; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_mhist_manuscript ON public.manuscript_history USING btree (manuscript_id);


--
-- Name: ix_mmsg_manuscript; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_mmsg_manuscript ON public.manuscript_messages USING btree (manuscript_id, sent_at);


--
-- Name: ix_payments_contract; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_payments_contract ON public.payments USING btree (contract_id);


--
-- Name: ix_payments_date; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_payments_date ON public.payments USING btree (payment_date);


--
-- Name: ix_portfolio_artist; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_portfolio_artist ON public.portfolio_elements USING btree (artist_id);


--
-- Name: ix_users_role; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_users_role ON public.users USING btree (role_id);


--
-- Name: manuscript_history_archive_manuscript_id_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX manuscript_history_archive_manuscript_id_idx ON public.manuscript_history_archive USING btree (manuscript_id);


--
-- Name: manuscript_messages_archive_manuscript_id_sent_at_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX manuscript_messages_archive_manuscript_id_sent_at_idx ON public.manuscript_messages_archive USING btree (manuscript_id, sent_at);


--
-- Name: manuscripts_archive_author_id_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX manuscripts_archive_author_id_idx ON public.manuscripts_archive USING btree (author_id);


--
-- Name: manuscripts_archive_status_addition_date_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX manuscripts_archive_status_addition_date_idx ON public.manuscripts_archive USING btree (status, addition_date DESC);


--
-- Name: system_events_archive_created_at_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX system_events_archive_created_at_idx ON public.system_events_archive USING btree (created_at);


--
-- Name: ux_contract_artist_project; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX ux_contract_artist_project ON public.contracts USING btree (project_id, party_id) WHERE (((contract_type)::text = 'artist'::text) AND ((validity_status)::text <> 'invalid'::text));


--
-- Name: ux_contract_author_manuscript; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX ux_contract_author_manuscript ON public.contracts USING btree (manuscript_id) WHERE (((contract_type)::text = 'author'::text) AND ((validity_status)::text <> 'invalid'::text));


--
-- Name: chapters audit_chapters; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER audit_chapters AFTER INSERT OR DELETE OR UPDATE ON public.chapters FOR EACH ROW EXECUTE FUNCTION public.trg_audit('chapter_id');


--
-- Name: contracts audit_contracts; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER audit_contracts AFTER INSERT OR DELETE OR UPDATE ON public.contracts FOR EACH ROW EXECUTE FUNCTION public.trg_audit('contract_id');


--
-- Name: editions audit_editions; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER audit_editions AFTER INSERT OR DELETE OR UPDATE ON public.editions FOR EACH ROW EXECUTE FUNCTION public.trg_audit('edition_id');


--
-- Name: illustrations audit_illustr; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER audit_illustr AFTER INSERT OR DELETE OR UPDATE ON public.illustrations FOR EACH ROW EXECUTE FUNCTION public.trg_audit('illustration_id');


--
-- Name: invoices audit_invoices; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER audit_invoices AFTER INSERT OR DELETE OR UPDATE ON public.invoices FOR EACH ROW EXECUTE FUNCTION public.trg_audit('invoice_id');


--
-- Name: layouts audit_layouts; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER audit_layouts AFTER INSERT OR DELETE OR UPDATE ON public.layouts FOR EACH ROW EXECUTE FUNCTION public.trg_audit('layout_id');


--
-- Name: manuscripts audit_manuscripts; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER audit_manuscripts AFTER INSERT OR DELETE OR UPDATE ON public.manuscripts FOR EACH ROW EXECUTE FUNCTION public.trg_audit('manuscript_id');


--
-- Name: materials audit_materials; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER audit_materials AFTER INSERT OR DELETE OR UPDATE ON public.materials FOR EACH ROW EXECUTE FUNCTION public.trg_audit('material_id');


--
-- Name: payments audit_payments; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER audit_payments AFTER INSERT OR DELETE OR UPDATE ON public.payments FOR EACH ROW EXECUTE FUNCTION public.trg_audit('payment_id');


--
-- Name: projects audit_projects; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER audit_projects AFTER INSERT OR DELETE OR UPDATE ON public.projects FOR EACH ROW EXECUTE FUNCTION public.trg_audit('project_id');


--
-- Name: users audit_users; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER audit_users AFTER INSERT OR DELETE OR UPDATE ON public.users FOR EACH ROW EXECUTE FUNCTION public.trg_audit('user_id');


--
-- Name: chapters chapter_guard; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER chapter_guard BEFORE INSERT OR DELETE OR UPDATE ON public.chapters FOR EACH ROW EXECUTE FUNCTION public.trg_chapter_guard();


--
-- Name: contracts contract_guard; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER contract_guard BEFORE INSERT OR UPDATE ON public.contracts FOR EACH ROW EXECUTE FUNCTION public.trg_contract_guard();


--
-- Name: editions edition_guard; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER edition_guard BEFORE DELETE OR UPDATE ON public.editions FOR EACH ROW EXECUTE FUNCTION public.trg_edition_guard();


--
-- Name: illustrations illustration_guard; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER illustration_guard BEFORE UPDATE ON public.illustrations FOR EACH ROW EXECUTE FUNCTION public.trg_illustration_guard();


--
-- Name: invoices invoice_guard; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER invoice_guard BEFORE DELETE OR UPDATE ON public.invoices FOR EACH ROW EXECUTE FUNCTION public.trg_invoice_guard();


--
-- Name: invoices invoice_issue_guard; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER invoice_issue_guard BEFORE INSERT ON public.invoices FOR EACH ROW EXECUTE FUNCTION public.trg_invoice_issue_guard();


--
-- Name: layouts layout_guard; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER layout_guard BEFORE INSERT OR UPDATE ON public.layouts FOR EACH ROW EXECUTE FUNCTION public.trg_layout_guard();


--
-- Name: layout_materials layout_materials_guard; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER layout_materials_guard BEFORE INSERT OR DELETE OR UPDATE ON public.layout_materials FOR EACH ROW EXECUTE FUNCTION public.trg_layout_materials_guard();


--
-- Name: manuscripts manuscript_guard; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER manuscript_guard BEFORE DELETE OR UPDATE ON public.manuscripts FOR EACH ROW EXECUTE FUNCTION public.trg_manuscript_guard();


--
-- Name: payments payment_guard; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER payment_guard BEFORE INSERT OR DELETE OR UPDATE ON public.payments FOR EACH ROW EXECUTE FUNCTION public.trg_payment_guard();


--
-- Name: projects project_guard; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER project_guard BEFORE UPDATE ON public.projects FOR EACH ROW EXECUTE FUNCTION public.trg_project_guard();


--
-- Name: users user_defaults; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER user_defaults AFTER INSERT ON public.users FOR EACH ROW EXECUTE FUNCTION public.trg_user_defaults();


--
-- Name: audit_log audit_log_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_log
    ADD CONSTRAINT audit_log_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(user_id) ON DELETE SET NULL;


--
-- Name: author_books author_books_author_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.author_books
    ADD CONSTRAINT author_books_author_id_fkey FOREIGN KEY (author_id) REFERENCES public.users(user_id);


--
-- Name: author_books author_books_project_editor_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.author_books
    ADD CONSTRAINT author_books_project_editor_fkey FOREIGN KEY (project_editor) REFERENCES public.users(user_id);


--
-- Name: author_books author_books_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.author_books
    ADD CONSTRAINT author_books_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(project_id);


--
-- Name: chapters chapters_manuscript_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chapters
    ADD CONSTRAINT chapters_manuscript_id_fkey FOREIGN KEY (manuscript_id) REFERENCES public.manuscripts(manuscript_id);


--
-- Name: contracts contracts_editor_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.contracts
    ADD CONSTRAINT contracts_editor_id_fkey FOREIGN KEY (editor_id) REFERENCES public.users(user_id);


--
-- Name: contracts contracts_manuscript_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.contracts
    ADD CONSTRAINT contracts_manuscript_id_fkey FOREIGN KEY (manuscript_id) REFERENCES public.manuscripts(manuscript_id);


--
-- Name: contracts contracts_party_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.contracts
    ADD CONSTRAINT contracts_party_id_fkey FOREIGN KEY (party_id) REFERENCES public.users(user_id);


--
-- Name: contracts contracts_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.contracts
    ADD CONSTRAINT contracts_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(project_id);


--
-- Name: editions editions_layout_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.editions
    ADD CONSTRAINT editions_layout_id_fkey FOREIGN KEY (layout_id) REFERENCES public.layouts(layout_id);


--
-- Name: editions editions_printing_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.editions
    ADD CONSTRAINT editions_printing_id_fkey FOREIGN KEY (printing_id) REFERENCES public.printing_houses(printing_id);


--
-- Name: illustration_history illustration_history_illustration_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.illustration_history
    ADD CONSTRAINT illustration_history_illustration_id_fkey FOREIGN KEY (illustration_id) REFERENCES public.illustrations(illustration_id) ON DELETE CASCADE;


--
-- Name: illustrations illustrations_artist_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.illustrations
    ADD CONSTRAINT illustrations_artist_id_fkey FOREIGN KEY (artist_id) REFERENCES public.users(user_id);


--
-- Name: invoices invoices_contract_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.invoices
    ADD CONSTRAINT invoices_contract_id_fkey FOREIGN KEY (contract_id) REFERENCES public.contracts(contract_id);


--
-- Name: layout_materials layout_materials_layout_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.layout_materials
    ADD CONSTRAINT layout_materials_layout_id_fkey FOREIGN KEY (layout_id) REFERENCES public.layouts(layout_id) ON DELETE CASCADE;


--
-- Name: layout_materials layout_materials_material_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.layout_materials
    ADD CONSTRAINT layout_materials_material_id_fkey FOREIGN KEY (material_id) REFERENCES public.materials(material_id);


--
-- Name: layouts layouts_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.layouts
    ADD CONSTRAINT layouts_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(project_id);


--
-- Name: manuscript_history manuscript_history_changed_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscript_history
    ADD CONSTRAINT manuscript_history_changed_by_fkey FOREIGN KEY (changed_by) REFERENCES public.users(user_id);


--
-- Name: manuscript_history manuscript_history_manuscript_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscript_history
    ADD CONSTRAINT manuscript_history_manuscript_id_fkey FOREIGN KEY (manuscript_id) REFERENCES public.manuscripts(manuscript_id) ON DELETE CASCADE;


--
-- Name: manuscript_messages manuscript_messages_manuscript_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscript_messages
    ADD CONSTRAINT manuscript_messages_manuscript_id_fkey FOREIGN KEY (manuscript_id) REFERENCES public.manuscripts(manuscript_id) ON DELETE CASCADE;


--
-- Name: manuscript_messages manuscript_messages_sender_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscript_messages
    ADD CONSTRAINT manuscript_messages_sender_id_fkey FOREIGN KEY (sender_id) REFERENCES public.users(user_id);


--
-- Name: manuscripts manuscripts_author_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscripts
    ADD CONSTRAINT manuscripts_author_id_fkey FOREIGN KEY (author_id) REFERENCES public.users(user_id);


--
-- Name: manuscripts manuscripts_genre_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscripts
    ADD CONSTRAINT manuscripts_genre_id_fkey FOREIGN KEY (genre_id) REFERENCES public.genres(genre_id);


--
-- Name: manuscripts manuscripts_reviewed_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.manuscripts
    ADD CONSTRAINT manuscripts_reviewed_by_fkey FOREIGN KEY (reviewed_by) REFERENCES public.users(user_id);


--
-- Name: payments payments_contract_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_contract_id_fkey FOREIGN KEY (contract_id) REFERENCES public.contracts(contract_id);


--
-- Name: payments payments_created_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_created_by_fkey FOREIGN KEY (created_by) REFERENCES public.users(user_id);


--
-- Name: payments payments_invoice_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_invoice_id_fkey FOREIGN KEY (invoice_id) REFERENCES public.invoices(invoice_id);


--
-- Name: portfolio_elements portfolio_elements_artist_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.portfolio_elements
    ADD CONSTRAINT portfolio_elements_artist_id_fkey FOREIGN KEY (artist_id) REFERENCES public.users(user_id);


--
-- Name: portfolio_elements portfolio_elements_style_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.portfolio_elements
    ADD CONSTRAINT portfolio_elements_style_id_fkey FOREIGN KEY (style_id) REFERENCES public.styles(style_id);


--
-- Name: project_artists project_artists_artist_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_artists
    ADD CONSTRAINT project_artists_artist_id_fkey FOREIGN KEY (artist_id) REFERENCES public.users(user_id);


--
-- Name: project_artists project_artists_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_artists
    ADD CONSTRAINT project_artists_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(project_id) ON DELETE CASCADE;


--
-- Name: project_illustrations project_illustrations_illustration_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_illustrations
    ADD CONSTRAINT project_illustrations_illustration_id_fkey FOREIGN KEY (illustration_id) REFERENCES public.illustrations(illustration_id);


--
-- Name: project_illustrations project_illustrations_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_illustrations
    ADD CONSTRAINT project_illustrations_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(project_id) ON DELETE CASCADE;


--
-- Name: projects projects_editor_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.projects
    ADD CONSTRAINT projects_editor_id_fkey FOREIGN KEY (editor_id) REFERENCES public.users(user_id);


--
-- Name: projects projects_literary_editor_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.projects
    ADD CONSTRAINT projects_literary_editor_id_fkey FOREIGN KEY (literary_editor_id) REFERENCES public.users(user_id);


--
-- Name: projects projects_manuscript_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.projects
    ADD CONSTRAINT projects_manuscript_id_fkey FOREIGN KEY (manuscript_id) REFERENCES public.manuscripts(manuscript_id);


--
-- Name: user_settings user_settings_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_settings
    ADD CONSTRAINT user_settings_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(user_id) ON DELETE CASCADE;


--
-- Name: users users_role_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_role_id_fkey FOREIGN KEY (role_id) REFERENCES public.roles(role_id);


--
-- PostgreSQL database dump complete
--

\unrestrict jaCR3a5xk7RhuPfVHM2DPZbLWcZLKo5WuBjfc9yD66qkzMQQXUIvq6tuprwcNny

