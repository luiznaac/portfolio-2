-- A deterministic book for the dated-custody acceptance (issue #484). Idempotent: the ticket-scoped
-- runbook's ready probe re-applies it on every poll until the app is healthy, so each statement
-- starts from a clean set. ALUP11 is bought once before the snapshot date and once after it; a close
-- exists on the snapshot's own day and a much later one, so a dated missing buy can only be priced
-- at the earlier close. The committed posicao-custodia-2020.xlsx snapshot then reports ALUP11 at 150.
DELETE FROM gap;
DELETE FROM position;
DELETE FROM trade;
DELETE FROM attribution;
DELETE FROM ticker_catalog;
DELETE FROM quote;
DELETE FROM import_row;
DELETE FROM import_file;
DELETE FROM `import`;
DELETE FROM institution;

INSERT INTO institution (name, created_at) VALUES ('ACEITE', NOW());
SET @inst := LAST_INSERT_ID();

INSERT INTO trade (ticker, date, venue, quantity, unit_price, institution_id, created_at) VALUES
  ('ALUP11', '2020-01-10', 'VISTA', 100, 10, @inst, NOW()),
  ('ALUP11', '2020-03-10', 'VISTA', 50, 30, @inst, NOW());

INSERT INTO quote (ticker, date, close, source, created_at) VALUES
  ('ALUP11', '2020-02-27', 12, 'COTAHIST', NOW()),
  ('ALUP11', '2020-03-10', 99, 'COTAHIST', NOW());
