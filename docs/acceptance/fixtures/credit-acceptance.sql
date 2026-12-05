-- The seed carries an accented Portuguese label (`Atualização`), the exact string the B3 export
-- prints; pin the connection charset so the mysql client does not double-encode it.
SET NAMES utf8mb4;

-- #522 acceptance seed: two held FIIs plus one parked quantity-bearing `Atualização` each. MXRF11
-- (9102) is the browser credit path (a free bonificação); HGLG11 (9101) is the HTTP paid-subscription
-- path (credit 10 units at R$ 4). Both start from a 100-unit holding so the app replays a real book.
-- Idempotent, so the ready probe may re-run it while the app boots.
DELETE FROM cash_movement WHERE corporate_action_id BETWEEN 9101 AND 9110;
DELETE FROM corporate_action WHERE id BETWEEN 9101 AND 9110;
DELETE FROM trade WHERE ticker IN ('MXRF11', 'HGLG11');
DELETE FROM position WHERE ticker IN ('MXRF11', 'HGLG11');
DELETE FROM institution WHERE name = 'XP ACCEPTANCE CREDIT';
INSERT INTO institution (name, created_at) VALUES ('XP ACCEPTANCE CREDIT', NOW());
SET @inst := LAST_INSERT_ID();
INSERT INTO trade (ticker, date, venue, quantity, unit_price, institution_id, source, confirmed_by_b3, ordinal, absorbed_quantity, created_at)
  VALUES ('MXRF11', '2025-11-01', 'VISTA', 100, 10, @inst, 'MANUAL', FALSE, 1, 0, NOW()),
         ('HGLG11', '2025-11-01', 'VISTA', 100, 100, @inst, 'MANUAL', FALSE, 1, 0, NOW());
INSERT INTO position (ticker, quantity, average_price) VALUES ('MXRF11', 100, 10), ('HGLG11', 100, 100);
INSERT INTO corporate_action (id, ticker, kind, ex_date, `source`, raw_type, ordinal, status, granted_quantity, file_hash, created_at) VALUES
  (9101, 'HGLG11', 'OTHER', '2025-12-22', 'B3_MOVEMENTS', 'Atualização', 1, 'NEEDS_REVIEW', 10, 'acceptance-credit', NOW()),
  (9102, 'MXRF11', 'OTHER', '2025-12-22', 'B3_MOVEMENTS', 'Atualização', 1, 'NEEDS_REVIEW', 30, 'acceptance-credit', NOW());
