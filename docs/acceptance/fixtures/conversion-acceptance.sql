-- The seed carries an accented Portuguese label (`Atualização`), the exact string the B3 export
-- prints; pin the connection charset so the mysql client does not double-encode it.
SET NAMES utf8mb4;

-- #517 acceptance seed: a source holding (CPLE5, 100 @ R$ 10) plus the two restatement rows the B3
-- Movimentação export leaves for a multi-outcome class conversion — the CPLE3 survivor and the CPLE7
-- redeemable class, both dated 2025-12-22 under one file. Idempotent, so the ready probe may re-run
-- it while the app boots. Chameidor is not booted; the app only needs its token to start.
DELETE FROM cash_movement WHERE corporate_action_id BETWEEN 9001 AND 9010;
DELETE FROM corporate_action WHERE id BETWEEN 9001 AND 9010;
DELETE FROM ticker_alias WHERE old_ticker IN ('CPLE5');
DELETE FROM trade WHERE ticker IN ('CPLE5', 'CPLE3', 'CPLE7');
DELETE FROM position WHERE ticker IN ('CPLE5', 'CPLE3', 'CPLE7');
DELETE FROM institution WHERE name = 'XP ACCEPTANCE';
INSERT INTO institution (name, created_at) VALUES ('XP ACCEPTANCE', NOW());
SET @inst := LAST_INSERT_ID();
INSERT INTO trade (ticker, date, venue, quantity, unit_price, institution_id, source, confirmed_by_b3, ordinal, absorbed_quantity, created_at)
  VALUES ('CPLE5', '2025-11-01', 'VISTA', 100, 10, @inst, 'MANUAL', FALSE, 1, 0, NOW());
INSERT INTO position (ticker, quantity, average_price) VALUES ('CPLE5', 100, 10);
INSERT INTO corporate_action (id, ticker, kind, ex_date, `source`, raw_type, ordinal, status, granted_quantity, file_hash, created_at) VALUES
  (9001, 'CPLE3', 'OTHER', '2025-12-22', 'B3_MOVEMENTS', 'Atualização', 1, 'NEEDS_REVIEW', 100, 'acceptance-conversion', NOW()),
  (9002, 'CPLE7', 'OTHER', '2025-12-22', 'B3_MOVEMENTS', 'Atualização', 1, 'NEEDS_REVIEW', 100, 'acceptance-conversion', NOW());
