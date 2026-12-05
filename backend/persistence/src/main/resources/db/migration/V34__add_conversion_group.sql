-- A multi-outcome class conversion is a group of linked rows that share a group id: one surviving
-- class (the row that retires the source through its alias) plus one row per redeemable class the
-- conversion credits. Null on every single-row event, so the column is additive.
ALTER TABLE corporate_action ADD COLUMN conversion_group VARCHAR(36) NULL;
