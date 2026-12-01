-- The deterministic book the report-era acceptance ([issue #488](https://github.com/luiznaac/portfolio-2/issues/488)) starts from, before the editions and
-- the Aug handoff. Idempotent: the driver re-applies it at the start of every run, so each statement
-- starts from a clean set. It seeds the legacy pre-report book — custody, the pre-era ledger the
-- computed performance replays, the catalog classification and the two Manual buckets that own every
-- unit — the five Report Strategies, and an open Aug/26 month whose targets mirror the Aug Editions.
--
-- The handoff then runs live over the app: the order engine proposes moving the bucket units into the
-- report slices shaped by the Aug targets, the driver approves them, and a second seed freezes
-- Aug/Sep/Oct and opens Nov. Nothing here is a Snapshot; the close state is a later seed.
SET FOREIGN_KEY_CHECKS = 0;
DELETE FROM snapshot;
DELETE FROM transfer_proposal;
DELETE FROM suggested_order;
DELETE FROM target;
DELETE FROM month;
DELETE FROM harvest_pair;
DELETE FROM harvest_opt_out;
DELETE FROM tax_carry_bucket;
DELETE FROM edition_entry;
DELETE FROM edition;
DELETE FROM strategy;
DELETE FROM gap;
DELETE FROM position;
DELETE FROM trade;
DELETE FROM attribution;
DELETE FROM cash_movement;
DELETE FROM corporate_action;
DELETE FROM ticker_catalog;
DELETE FROM quote;
DELETE FROM broker_asset_alias;
DELETE FROM ticker_alias;
DELETE FROM import_row;
DELETE FROM import_file;
DELETE FROM `import`;
DELETE FROM institution;
SET FOREIGN_KEY_CHECKS = 1;

INSERT INTO institution (name, created_at) VALUES ('XP', NOW());
SET @inst := LAST_INSERT_ID();

-- Five Report Strategies (four Ações, one FII) and the two legacy buckets that own the pre-report era.
INSERT INTO strategy (id, name, asset_class, kind, created_at) VALUES
  (9411, 'Top Ações', 'ACOES', 'REPORT_DRIVEN', NOW()),
  (9412, 'Top Dividendos', 'ACOES', 'REPORT_DRIVEN', NOW()),
  (9413, 'Top Small Caps', 'ACOES', 'REPORT_DRIVEN', NOW()),
  (9414, 'Top Dividendos Plus', 'ACOES', 'REPORT_DRIVEN', NOW()),
  (9415, 'Fundamentalista FII', 'FIIS', 'REPORT_DRIVEN', NOW()),
  (9416, 'Legado Ações', 'ACOES', 'MANUAL', NOW()),
  (9417, 'Legado FIIs', 'FIIS', 'MANUAL', NOW());

-- Classification: every held paper (the Ações and FII names the five Aug editions weigh) plus the
-- three Nov-only names the Nov plan opens from cash (CXSE3, CSMG3, RBRR11).
INSERT INTO ticker_catalog
  (ticker, short_name, bdi_type, isin, asset_kind, asset_class, first_seen, last_seen, created_at) VALUES
  ('PETR4',  'PETROBRAS',   '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('VALE3',  'VALE',        '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('ITUB4',  'ITAUUNIBANCO','02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('B3SA3',  'B3',          '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('WEGE3',  'WEG',         '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('ITSA4',  'ITAUSA',      '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('BBAS3',  'BRASIL',      '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('TAEE11', 'TAESA',       '02', NULL, 'UNIT',  'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('CPLE6',  'COPEL',       '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('EGIE3',  'ENGIE',       '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('ALOS3',  'ALLOS',       '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('RENT3',  'LOCALIZA',    '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('TEND3',  'TENDA',       '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('CURY3',  'CURY',        '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('BBDC4',  'BRADESCO',    '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('DIRR3',  'DIRECIONAL',  '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('IGTI11', 'IGUATEMI',    '02', NULL, 'UNIT',  'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('ENGI11', 'ENERGISA',    '02', NULL, 'UNIT',  'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('CXSE3',  'CAIXA SEG',   '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('CSMG3',  'COPASA',      '02', NULL, 'STOCK', 'ACOES', '2026-01-01', '2026-12-31', NOW()),
  ('MCCI11', 'MAUA CAP',    '12', NULL, 'FII',   'FIIS',  '2026-01-01', '2026-12-31', NOW()),
  ('KNCR11', 'KINEA RENDA', '12', NULL, 'FII',   'FIIS',  '2026-01-01', '2026-12-31', NOW()),
  ('BTLG11', 'BTG LOG',     '12', NULL, 'FII',   'FIIS',  '2026-01-01', '2026-12-31', NOW()),
  ('HGLG11', 'CSHG LOG',    '12', NULL, 'FII',   'FIIS',  '2026-01-01', '2026-12-31', NOW()),
  ('XPML11', 'XP MALLS',    '12', NULL, 'FII',   'FIIS',  '2026-01-01', '2026-12-31', NOW()),
  ('VISC11', 'VINCI SC',    '12', NULL, 'FII',   'FIIS',  '2026-01-01', '2026-12-31', NOW()),
  ('RBRR11', 'PATRIA HG',   '12', NULL, 'FII',   'FIIS',  '2026-01-01', '2026-12-31', NOW());

-- Custody: every report ticker held with a deliberate leftover above the Aug target quantity, so the
-- handoff moves the target into the report slice and leaves the rest in the bucket. Ações average 40,
-- FIIs average 100.
INSERT INTO position (ticker, quantity, average_price) VALUES
  ('PETR4', 167, 40), ('VALE3', 140, 40), ('ITUB4', 113, 40), ('B3SA3', 113, 40), ('WEGE3', 59, 40),
  ('ITSA4', 140, 40), ('BBAS3', 113, 40), ('TAEE11', 113, 40), ('CPLE6', 113, 40), ('EGIE3', 113, 40),
  ('ALOS3', 144, 40), ('RENT3', 144, 40), ('TEND3', 144, 40), ('CURY3', 144, 40),
  ('BBDC4', 32, 40), ('DIRR3', 32, 40), ('IGTI11', 32, 40), ('ENGI11', 32, 40),
  ('MCCI11', 77, 100), ('KNCR11', 77, 100), ('BTLG11', 59, 100),
  ('HGLG11', 59, 100), ('XPML11', 59, 100), ('VISC11', 59, 100);

-- The pre-planning ledger the computed performance era replays: one adoption buy per held paper in
-- Jan/26, so the computed months run Jan–Jul and hand straight into the first Aug snapshot.
INSERT INTO trade (ticker, `date`, venue, quantity, unit_price, institution_id, fee, source, confirmed_by_b3, ordinal, created_at) VALUES
  ('PETR4', '2026-01-15', 'VISTA', 167, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('VALE3', '2026-01-15', 'VISTA', 140, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('ITUB4', '2026-01-15', 'VISTA', 113, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('B3SA3', '2026-01-15', 'VISTA', 113, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('WEGE3', '2026-01-15', 'VISTA', 59, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('ITSA4', '2026-01-15', 'VISTA', 140, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('BBAS3', '2026-01-15', 'VISTA', 113, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('TAEE11', '2026-01-15', 'VISTA', 113, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('CPLE6', '2026-01-15', 'VISTA', 113, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('EGIE3', '2026-01-15', 'VISTA', 113, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('ALOS3', '2026-01-15', 'VISTA', 144, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('RENT3', '2026-01-15', 'VISTA', 144, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('TEND3', '2026-01-15', 'VISTA', 144, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('CURY3', '2026-01-15', 'VISTA', 144, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('BBDC4', '2026-01-15', 'VISTA', 32, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('DIRR3', '2026-01-15', 'VISTA', 32, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('IGTI11', '2026-01-15', 'VISTA', 32, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('ENGI11', '2026-01-15', 'VISTA', 32, 40, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('MCCI11', '2026-01-15', 'VISTA', 77, 100, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('KNCR11', '2026-01-15', 'VISTA', 77, 100, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('BTLG11', '2026-01-15', 'VISTA', 59, 100, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('HGLG11', '2026-01-15', 'VISTA', 59, 100, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('XPML11', '2026-01-15', 'VISTA', 59, 100, @inst, NULL, 'MANUAL', FALSE, 1, NOW()),
  ('VISC11', '2026-01-15', 'VISTA', 59, 100, @inst, NULL, 'MANUAL', FALSE, 1, NOW());

-- The whole custody starts in its class's legacy bucket: the transfer engine's donor side.
INSERT INTO attribution (ticker, strategy_id, quantity) VALUES
  ('PETR4', 9416, 167), ('VALE3', 9416, 140), ('ITUB4', 9416, 113), ('B3SA3', 9416, 113), ('WEGE3', 9416, 59),
  ('ITSA4', 9416, 140), ('BBAS3', 9416, 113), ('TAEE11', 9416, 113), ('CPLE6', 9416, 113), ('EGIE3', 9416, 113),
  ('ALOS3', 9416, 144), ('RENT3', 9416, 144), ('TEND3', 9416, 144), ('CURY3', 9416, 144),
  ('BBDC4', 9416, 32), ('DIRR3', 9416, 32), ('IGTI11', 9416, 32), ('ENGI11', 9416, 32),
  ('MCCI11', 9417, 77), ('KNCR11', 9417, 77), ('BTLG11', 9417, 59),
  ('HGLG11', 9417, 59), ('XPML11', 9417, 59), ('VISC11', 9417, 59);

-- Closes: the computed era's month-end price (Jan/31, held flat through July) and the live/Nov-plan
-- price (Oct/31). The three Nov-only names are priced for the NEW_ENTRY candidates.
INSERT INTO quote (ticker, `date`, `close`, `source`, created_at) VALUES
  ('PETR4', '2026-01-31', 40, 'COTAHIST', NOW()), ('VALE3', '2026-01-31', 40, 'COTAHIST', NOW()),
  ('ITUB4', '2026-01-31', 40, 'COTAHIST', NOW()), ('B3SA3', '2026-01-31', 40, 'COTAHIST', NOW()),
  ('WEGE3', '2026-01-31', 40, 'COTAHIST', NOW()), ('ITSA4', '2026-01-31', 40, 'COTAHIST', NOW()),
  ('BBAS3', '2026-01-31', 40, 'COTAHIST', NOW()), ('TAEE11', '2026-01-31', 40, 'COTAHIST', NOW()),
  ('CPLE6', '2026-01-31', 40, 'COTAHIST', NOW()), ('EGIE3', '2026-01-31', 40, 'COTAHIST', NOW()),
  ('ALOS3', '2026-01-31', 40, 'COTAHIST', NOW()), ('RENT3', '2026-01-31', 40, 'COTAHIST', NOW()),
  ('TEND3', '2026-01-31', 40, 'COTAHIST', NOW()), ('CURY3', '2026-01-31', 40, 'COTAHIST', NOW()),
  ('BBDC4', '2026-01-31', 40, 'COTAHIST', NOW()), ('DIRR3', '2026-01-31', 40, 'COTAHIST', NOW()),
  ('IGTI11', '2026-01-31', 40, 'COTAHIST', NOW()), ('ENGI11', '2026-01-31', 40, 'COTAHIST', NOW()),
  ('MCCI11', '2026-01-31', 100, 'COTAHIST', NOW()), ('KNCR11', '2026-01-31', 100, 'COTAHIST', NOW()),
  ('BTLG11', '2026-01-31', 100, 'COTAHIST', NOW()), ('HGLG11', '2026-01-31', 100, 'COTAHIST', NOW()),
  ('XPML11', '2026-01-31', 100, 'COTAHIST', NOW()), ('VISC11', '2026-01-31', 100, 'COTAHIST', NOW()),
  ('PETR4', '2026-10-31', 40, 'COTAHIST', NOW()), ('VALE3', '2026-10-31', 40, 'COTAHIST', NOW()),
  ('ITUB4', '2026-10-31', 40, 'COTAHIST', NOW()), ('B3SA3', '2026-10-31', 40, 'COTAHIST', NOW()),
  ('WEGE3', '2026-10-31', 40, 'COTAHIST', NOW()), ('ITSA4', '2026-10-31', 40, 'COTAHIST', NOW()),
  ('BBAS3', '2026-10-31', 40, 'COTAHIST', NOW()), ('TAEE11', '2026-10-31', 40, 'COTAHIST', NOW()),
  ('CPLE6', '2026-10-31', 40, 'COTAHIST', NOW()), ('EGIE3', '2026-10-31', 40, 'COTAHIST', NOW()),
  ('ALOS3', '2026-10-31', 40, 'COTAHIST', NOW()), ('RENT3', '2026-10-31', 40, 'COTAHIST', NOW()),
  ('TEND3', '2026-10-31', 40, 'COTAHIST', NOW()), ('CURY3', '2026-10-31', 40, 'COTAHIST', NOW()),
  ('BBDC4', '2026-10-31', 40, 'COTAHIST', NOW()), ('DIRR3', '2026-10-31', 40, 'COTAHIST', NOW()),
  ('IGTI11', '2026-10-31', 40, 'COTAHIST', NOW()), ('ENGI11', '2026-10-31', 40, 'COTAHIST', NOW()),
  ('MCCI11', '2026-10-31', 100, 'COTAHIST', NOW()), ('KNCR11', '2026-10-31', 100, 'COTAHIST', NOW()),
  ('BTLG11', '2026-10-31', 100, 'COTAHIST', NOW()), ('HGLG11', '2026-10-31', 100, 'COTAHIST', NOW()),
  ('XPML11', '2026-10-31', 100, 'COTAHIST', NOW()), ('VISC11', '2026-10-31', 100, 'COTAHIST', NOW()),
  ('CXSE3', '2026-10-31', 20, 'COTAHIST', NOW()), ('CSMG3', '2026-10-31', 25, 'COTAHIST', NOW()),
  ('RBRR11', '2026-10-31', 74, 'COTAHIST', NOW());

-- The Aug/26 month the ritual starts on, with the Capital the owner plans against. Ações 60% + FIIs
-- 30% leave the rest in cash; the strategy shares sum to their class.
INSERT INTO `month` (id, period, capital, `floor`, aportes, status, created_at) VALUES
  (9501, '2026-08', 120000, 0, 0, 'OPEN', NOW());

INSERT INTO target (month_id, `level`, asset_class, strategy, sub_class, ticker, percentage, created_at) VALUES
  (9501, 'CLASS', 'ACOES', NULL, NULL, NULL, 60, NOW()),
  (9501, 'CLASS', 'FIIS', NULL, NULL, NULL, 30, NOW()),
  (9501, 'STRATEGY', 'ACOES', 'Top Ações', NULL, NULL, 30, NOW()),
  (9501, 'STRATEGY', 'ACOES', 'Top Dividendos', NULL, NULL, 30, NOW()),
  (9501, 'STRATEGY', 'ACOES', 'Top Small Caps', NULL, NULL, 25, NOW()),
  (9501, 'STRATEGY', 'ACOES', 'Top Dividendos Plus', NULL, NULL, 15, NOW()),
  (9501, 'STRATEGY', 'FIIS', 'Fundamentalista FII', NULL, NULL, 100, NOW()),
  -- Top Ações (Aug edition: PETR4 25, VALE3 25, ITUB4 20, B3SA3 20, WEGE3 10).
  (9501, 'TICKER', 'ACOES', 'Top Ações', NULL, 'PETR4', 25, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Ações', NULL, 'VALE3', 25, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Ações', NULL, 'ITUB4', 20, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Ações', NULL, 'B3SA3', 20, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Ações', NULL, 'WEGE3', 10, NOW()),
  -- Top Dividendos (Aug edition: 20% each).
  (9501, 'TICKER', 'ACOES', 'Top Dividendos', NULL, 'ITSA4', 20, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos', NULL, 'BBAS3', 20, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos', NULL, 'TAEE11', 20, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos', NULL, 'CPLE6', 20, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos', NULL, 'EGIE3', 20, NOW()),
  -- Top Small Caps (Aug edition: 25% each).
  (9501, 'TICKER', 'ACOES', 'Top Small Caps', NULL, 'ALOS3', 25, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Small Caps', NULL, 'RENT3', 25, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Small Caps', NULL, 'TEND3', 25, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Small Caps', NULL, 'CURY3', 25, NOW()),
  -- Top Dividendos Plus (Aug edition: 10 names at 10%).
  (9501, 'TICKER', 'ACOES', 'Top Dividendos Plus', NULL, 'ALOS3', 10, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos Plus', NULL, 'BBDC4', 10, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos Plus', NULL, 'CURY3', 10, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos Plus', NULL, 'DIRR3', 10, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos Plus', NULL, 'IGTI11', 10, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos Plus', NULL, 'ITSA4', 10, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos Plus', NULL, 'PETR4', 10, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos Plus', NULL, 'RENT3', 10, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos Plus', NULL, 'TEND3', 10, NOW()),
  (9501, 'TICKER', 'ACOES', 'Top Dividendos Plus', NULL, 'ENGI11', 10, NOW()),
  -- Fundamentalista FII (Aug edition: MCCI 20, KNCR 20, BTLG 15, HGLG 15, XPML 15, VISC 15).
  (9501, 'TICKER', 'FIIS', 'Fundamentalista FII', NULL, 'MCCI11', 20, NOW()),
  (9501, 'TICKER', 'FIIS', 'Fundamentalista FII', NULL, 'KNCR11', 20, NOW()),
  (9501, 'TICKER', 'FIIS', 'Fundamentalista FII', NULL, 'BTLG11', 15, NOW()),
  (9501, 'TICKER', 'FIIS', 'Fundamentalista FII', NULL, 'HGLG11', 15, NOW()),
  (9501, 'TICKER', 'FIIS', 'Fundamentalista FII', NULL, 'XPML11', 15, NOW()),
  (9501, 'TICKER', 'FIIS', 'Fundamentalista FII', NULL, 'VISC11', 15, NOW());
