-- Этап 3: финансовые правила на стороне БД

-- Выплата: только по действующему договору, не больше цены договора, не больше остатка по счёту;
-- проведённые операции неизменяемы (UPDATE/DELETE запрещены), автор операции фиксируется автоматически.
CREATE OR REPLACE FUNCTION trg_payment_guard() RETURNS trigger LANGUAGE plpgsql AS $$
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

-- Счёт: только по действующему договору, сумма всех счетов не превышает цену договора
CREATE OR REPLACE FUNCTION trg_invoice_issue_guard() RETURNS trigger LANGUAGE plpgsql AS $$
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
CREATE TRIGGER invoice_issue_guard BEFORE INSERT ON invoices FOR EACH ROW EXECUTE FUNCTION trg_invoice_issue_guard();

CREATE INDEX IF NOT EXISTS ix_invoices_contract ON invoices(contract_id);
CREATE INDEX IF NOT EXISTS ix_payments_date ON payments(payment_date);
