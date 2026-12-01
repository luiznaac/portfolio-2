-- The deterministic book the reconstruct-2018-to-today acceptance (issue #487) starts from.
-- Idempotent: the reconstruct driver (`tools/acceptance/reconstruct-487.sh`) re-applies it at the
-- start of every run, so each statement starts from a clean set. It seeds only what the import fixtures cannot:
-- the classification and closes the pricing/tax reads need, the two Rico descriptions the alias seed
-- does not cover, and one known missing sale the B3 Negociação fixture retires.
--
-- The custody snapshots are applied in-run at their own dates. Their printed closes are seeded here
-- as quotes on the day before each as-of, so a dated missing buy is priced at that day's market.
DELETE FROM gap;
DELETE FROM position;
DELETE FROM trade;
DELETE FROM attribution;
DELETE FROM cash_movement;
DELETE FROM corporate_action;
DELETE FROM ticker_catalog;
DELETE FROM quote;
DELETE FROM import_row;
DELETE FROM import_file;
DELETE FROM `import`;
DELETE FROM institution;

-- The two Rico descriptions no committed alias covers ("PETROBRAS PN N2", "VALE ON N1" normalize to
-- the forms below). Seeded as global fallbacks so the history import applies without a review stop.
DELETE FROM broker_asset_alias
 WHERE institution_id IS NULL AND normalized_description IN ('PETROBRAS PN', 'VALE ON');
INSERT INTO broker_asset_alias (institution_id, normalized_description, ticker, created_at) VALUES
  (NULL, 'PETROBRAS PN', 'PETR4', NOW()),
  (NULL, 'VALE ON', 'VALE3', NOW());

-- The classification the exemption meter reads (stock vs FII vs unit) and the strategy reads group by.
INSERT INTO ticker_catalog
  (ticker, short_name, bdi_type, isin, asset_kind, asset_class, first_seen, last_seen, created_at) VALUES
  ('PETR4',  'PETROBRAS',  '02', NULL, 'STOCK', 'ACOES', '2018-01-01', '2026-12-31', NOW()),
  ('VALE3',  'VALE',       '02', NULL, 'STOCK', 'ACOES', '2018-01-01', '2026-12-31', NOW()),
  ('BIDI11', 'INTER',      '02', NULL, 'STOCK', 'ACOES', '2018-01-01', '2026-12-31', NOW()),
  ('B3SA3',  'B3',         '02', NULL, 'STOCK', 'ACOES', '2018-01-01', '2026-12-31', NOW()),
  ('ITUB4',  'ITAUUNIBANCO','02', NULL, 'STOCK', 'ACOES', '2018-01-01', '2026-12-31', NOW()),
  ('ITSA4',  'ITAUSA',     '02', NULL, 'STOCK', 'ACOES', '2018-01-01', '2026-12-31', NOW()),
  ('WEGE3',  'WEG',        '02', NULL, 'STOCK', 'ACOES', '2018-01-01', '2026-12-31', NOW()),
  ('CXSE3',  'CAIXA SEG',  '02', NULL, 'STOCK', 'ACOES', '2018-01-01', '2026-12-31', NOW()),
  ('ALUP11', 'ALUPAR',     '02', NULL, 'UNIT',  'ACOES', '2018-01-01', '2026-12-31', NOW()),
  ('INBR32', 'INTER',      '02', NULL, 'STOCK', 'ACOES', '2018-01-01', '2026-12-31', NOW()),
  ('MXRF11', 'MAXI RENDA', '12', NULL, 'FII',   'FIIS',  '2018-01-01', '2026-12-31', NOW()),
  ('HGLG11', 'CSHG LOG',   '12', NULL, 'FII',   'FIIS',  '2018-01-01', '2026-12-31', NOW()),
  ('KNCR11', 'KINEA RENDA','12', NULL, 'FII',   'FIIS',  '2018-01-01', '2026-12-31', NOW()),
  ('XPML11', 'XP MALLS',   '12', NULL, 'FII',   'FIIS',  '2018-01-01', '2026-12-31', NOW()),
  ('MCCI11', 'MAUA CAP',   '12', NULL, 'FII',   'FIIS',  '2018-01-01', '2026-12-31', NOW()),
  ('BTLG11', 'BTG LOG',    '12', NULL, 'FII',   'FIIS',  '2018-01-01', '2026-12-31', NOW()),
  ('RBRR11', 'PATRIA HG',  '12', NULL, 'FII',   'FIIS',  '2018-01-01', '2026-12-31', NOW());

-- One known missing sale: the fixture's 2024-09-09 VALE3 sale of 30 is the true record it waits for.
-- A dated GAP priced at nothing (proceeds pending) that the import's reconcile retires.
INSERT INTO gap (ticker, `date`, side, quantity, unit_price, status, trade_watermark, action_watermark, created_at) VALUES
  ('VALE3', '2024-08-01', 'SELL', 30, NULL, 'OPEN', 0, 0, NOW());

-- Closes for the computed-performance series and the dated snapshot pricing. The 2019-10-31 and
-- 2026-11-28 rows carry the custody snapshots' own printed closes, so a dated missing buy on those
-- snapshots is priced at the day's market rather than a later close.
INSERT INTO quote (ticker, `date`, `close`, `source`, created_at) VALUES
  ('PETR4', '2018-03-31', 20.00, 'COTAHIST', NOW()),
  ('VALE3', '2018-03-31', 30.00, 'COTAHIST', NOW()),
  ('BIDI11','2018-03-31', 10.00, 'COTAHIST', NOW()),
  ('PETR4', '2019-10-31', 28.10, 'COTAHIST', NOW()),
  ('VALE3', '2019-10-31', 52.30, 'COTAHIST', NOW()),
  ('ITSA4', '2019-10-31', 11.40, 'COTAHIST', NOW()),
  ('HGLG11','2019-10-31', 148.00, 'COTAHIST', NOW()),
  ('KNCR11','2019-10-31', 99.50, 'COTAHIST', NOW()),
  ('XPML11','2019-10-31', 104.20, 'COTAHIST', NOW()),
  ('PETR4', '2021-06-30', 10.00, 'COTAHIST', NOW()),
  ('VALE3', '2021-06-30', 15.00, 'COTAHIST', NOW()),
  ('INBR32','2021-06-30', 10.00, 'COTAHIST', NOW()),
  ('MXRF11','2021-06-30', 10.00, 'COTAHIST', NOW()),
  ('B3SA3', '2021-06-30', 12.00, 'COTAHIST', NOW()),
  ('PETR4', '2024-09-30', 40.00, 'COTAHIST', NOW()),
  ('VALE3', '2024-09-30', 61.00, 'COTAHIST', NOW()),
  ('INBR32','2024-09-30', 10.00, 'COTAHIST', NOW()),
  ('MXRF11','2024-09-30', 10.00, 'COTAHIST', NOW()),
  ('B3SA3', '2024-09-30', 13.00, 'COTAHIST', NOW()),
  ('ALUP11','2024-09-30', 24.00, 'COTAHIST', NOW()),
  ('HGLG11','2024-09-30', 158.00, 'COTAHIST', NOW()),
  ('PETR4', '2026-10-31', 42.00, 'COTAHIST', NOW()),
  ('VALE3', '2026-10-31', 70.00, 'COTAHIST', NOW()),
  ('ITUB4', '2026-10-31', 32.00, 'COTAHIST', NOW()),
  ('B3SA3', '2026-10-31', 13.00, 'COTAHIST', NOW()),
  ('WEGE3', '2026-10-31', 50.00, 'COTAHIST', NOW()),
  ('CXSE3', '2026-10-31', 20.00, 'COTAHIST', NOW()),
  ('MCCI11','2026-10-31', 96.00, 'COTAHIST', NOW()),
  ('KNCR11','2026-10-31', 108.00, 'COTAHIST', NOW()),
  ('BTLG11','2026-10-31', 99.00, 'COTAHIST', NOW()),
  ('HGLG11','2026-10-31', 161.00, 'COTAHIST', NOW()),
  ('XPML11','2026-10-31', 112.00, 'COTAHIST', NOW()),
  ('RBRR11','2026-10-31', 74.00, 'COTAHIST', NOW()),
  ('ALUP11','2026-10-31', 30.00, 'COTAHIST', NOW()),
  ('INBR32','2026-10-31', 20.00, 'COTAHIST', NOW()),
  ('MXRF11','2026-10-31', 10.00, 'COTAHIST', NOW()),
  ('PETR4', '2026-11-28', 42.00, 'COTAHIST', NOW()),
  ('VALE3', '2026-11-28', 70.00, 'COTAHIST', NOW()),
  ('ITUB4', '2026-11-28', 32.00, 'COTAHIST', NOW()),
  ('B3SA3', '2026-11-28', 13.00, 'COTAHIST', NOW()),
  ('WEGE3', '2026-11-28', 50.00, 'COTAHIST', NOW()),
  ('CXSE3', '2026-11-28', 20.00, 'COTAHIST', NOW()),
  ('MCCI11','2026-11-28', 96.00, 'COTAHIST', NOW()),
  ('KNCR11','2026-11-28', 108.00, 'COTAHIST', NOW()),
  ('BTLG11','2026-11-28', 99.00, 'COTAHIST', NOW()),
  ('HGLG11','2026-11-28', 161.00, 'COTAHIST', NOW()),
  ('XPML11','2026-11-28', 112.00, 'COTAHIST', NOW()),
  ('RBRR11','2026-11-28', 74.00, 'COTAHIST', NOW()),
  ('ALUP11','2026-11-28', 30.00, 'COTAHIST', NOW()),
  ('INBR32','2026-11-28', 20.00, 'COTAHIST', NOW()),
  ('MXRF11','2026-11-28', 10.00, 'COTAHIST', NOW());
