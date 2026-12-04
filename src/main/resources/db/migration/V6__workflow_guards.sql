-- Сквозной workflow: передача в производство возможна только после
-- подписания авторского договора, назначения литературного редактора,
-- согласования всех глав/иллюстраций и активных договоров художников.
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
    END IF;
    NEW.last_change_date := now();
    RETURN NEW;
END $$;
