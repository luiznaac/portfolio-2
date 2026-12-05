-- Ticker weights are derived from the month's Edition, so a month target no longer carries a ticker
-- rung or a ticker column. The feature was never exercised in production; delete any TICKER rows
-- defensively before dropping the column so the level discriminator stays readable.
DELETE FROM target WHERE `level` = 'TICKER';
ALTER TABLE target DROP COLUMN ticker;
