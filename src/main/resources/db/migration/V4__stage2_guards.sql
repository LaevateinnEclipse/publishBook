-- Этап 2: серверные защиты для редактуры, иллюстраций, макетов и тиражей

-- договор художника — только с назначенным на проект; один действующий договор на пару «проект — художник»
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
CREATE UNIQUE INDEX ux_contract_artist_project ON contracts(project_id, party_id)
    WHERE contract_type = 'artist' AND validity_status <> 'invalid';

-- иллюстрации: согласованную менять нельзя; прежняя версия файла уходит в историю
CREATE OR REPLACE FUNCTION trg_illustration_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status = 'approved' AND (NEW.image_path <> OLD.image_path OR NEW.status <> OLD.status) THEN
        RAISE EXCEPTION 'Согласованную иллюстрацию изменять нельзя';
    END IF;
    IF NEW.image_path <> OLD.image_path THEN
        INSERT INTO illustration_history(illustration_id, image_path) VALUES (OLD.illustration_id, OLD.image_path);
    END IF;
    RETURN NEW;
END $$;

-- главы: добавлять только в проект на редактуре; согласованные не менять и не удалять
CREATE OR REPLACE FUNCTION trg_chapter_guard() RETURNS trigger LANGUAGE plpgsql AS $$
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
DROP TRIGGER chapter_guard ON chapters;
CREATE TRIGGER chapter_guard BEFORE INSERT OR UPDATE OR DELETE ON chapters
    FOR EACH ROW EXECUTE FUNCTION trg_chapter_guard();

-- макеты: собираются только для проекта, переданного в производство; согласованный — неизменяем
CREATE OR REPLACE FUNCTION trg_layout_guard() RETURNS trigger LANGUAGE plpgsql AS $$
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
CREATE TRIGGER layout_guard BEFORE INSERT OR UPDATE ON layouts FOR EACH ROW EXECUTE FUNCTION trg_layout_guard();

CREATE OR REPLACE FUNCTION trg_layout_materials_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE v_layout BIGINT := COALESCE(NEW.layout_id, OLD.layout_id);
BEGIN
    IF (SELECT status FROM layouts WHERE layout_id = v_layout) = 'approved' THEN
        RAISE EXCEPTION 'Состав материалов согласованного макета изменять нельзя';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER layout_materials_guard BEFORE INSERT OR UPDATE OR DELETE ON layout_materials
    FOR EACH ROW EXECUTE FUNCTION trg_layout_materials_guard();

-- тиражи: параметры запущенного не менять; тираж «в печати» не удалять (завершённые можно архивировать)
CREATE OR REPLACE FUNCTION trg_edition_guard() RETURNS trigger LANGUAGE plpgsql AS $$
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
CREATE TRIGGER edition_guard BEFORE UPDATE OR DELETE ON editions FOR EACH ROW EXECUTE FUNCTION trg_edition_guard();
