-- #547 acceptance seed: a historical month whose attribution is only correct as of month-end.
-- PETR4 is held 50 units through Aug/26 (one trade) and the current attribution slice is 100,
-- because a 2:1 split was applied on 2026-09-15, after the month closed. The close must freeze the
-- as-of slice (50) beside the month-end holding (50); freezing today's 100 would break
-- Σ attributions ≤ Position.quantity. Idempotent: the ticket-scoped runbook's ready probe
-- re-applies it on every poll while the app boots.
SET FOREIGN_KEY_CHECKS = 0;
DELETE FROM snapshot WHERE month_id = 9701;
DELETE FROM target WHERE month_id = 9701;
DELETE FROM transfer_proposal WHERE month_id = 9701;
DELETE FROM suggested_order WHERE month_id = 9701;
DELETE FROM harvest_pair WHERE month_id = 9701;
DELETE FROM `month` WHERE id = 9701;
DELETE FROM attribution WHERE ticker = 'PETR4';
DELETE FROM corporate_action WHERE id = 9801;
DELETE FROM trade WHERE ticker = 'PETR4';
DELETE FROM quote WHERE ticker = 'PETR4';
DELETE FROM position WHERE ticker = 'PETR4';
DELETE FROM ticker_catalog WHERE ticker = 'PETR4';
DELETE FROM institution WHERE name = 'ACEITE ATRIBUICAO';
DELETE FROM strategy WHERE id = 9501;
SET FOREIGN_KEY_CHECKS = 1;

INSERT INTO strategy (id, name, asset_class, kind, created_at) VALUES
  (9501, 'Legado Ações', 'ACOES', 'MANUAL', NOW());

INSERT INTO ticker_catalog
  (ticker, short_name, bdi_type, isin, asset_kind, asset_class, first_seen, last_seen, created_at)
  VALUES ('PETR4', 'PETR4', '02', NULL, 'STOCK', 'ACOES', '2026-08-01', '2026-08-01', NOW());

INSERT INTO institution (name, created_at) VALUES ('ACEITE ATRIBUICAO', NOW());
SET @inst := LAST_INSERT_ID();

INSERT INTO trade
  (ticker, `date`, venue, quantity, unit_price, institution_id, `source`, confirmed_by_b3, ordinal, absorbed_quantity, created_at)
  VALUES ('PETR4', '2026-08-01', 'VISTA', 50, 40, @inst, 'MANUAL', FALSE, 1, 0, NOW());

INSERT INTO quote (ticker, `date`, `close`, `source`, created_at) VALUES
  ('PETR4', '2026-08-28', 40, 'COTAHIST', NOW());

-- Today's slice: already scaled by the Sep split.
INSERT INTO attribution (ticker, strategy_id, quantity) VALUES ('PETR4', 9501, 100);

INSERT INTO corporate_action
  (id, ticker, kind, ex_date, approval_date, ratio, declared_value_per_share, target_ticker, `source`,
   process_number, raw_type, ordinal, file_hash, status, created_at)
  VALUES (9801, 'PETR4', 'SPLIT', '2026-09-15', NULL, 2, NULL, NULL, 'B3_MOVEMENTS',
   NULL, 'DESDOBRAMENTO', 1, 'acceptance-547', 'APPLIED', NOW());

INSERT INTO `month` (id, period, capital, `floor`, aportes, status, created_at) VALUES
  (9701, '2026-08', 120000, 0, 0, 'OPEN', NOW());

INSERT INTO target (month_id, `level`, asset_class, strategy_id, sub_class, percentage, created_at) VALUES
  (9701, 'CLASS', 'ACOES', NULL, NULL, 100, NOW());
