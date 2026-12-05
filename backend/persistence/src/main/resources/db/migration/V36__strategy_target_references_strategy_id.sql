-- Strategy targets now reference the catalog by strategy id. Legacy free-text strategy rows carry no
-- id to map onto the catalog, and the free-text feature was never exercised in production, so drop
-- them before the name column goes.
DELETE FROM target WHERE `level` = 'STRATEGY';
ALTER TABLE target ADD strategy_id INT NULL;
ALTER TABLE target ADD CONSTRAINT fk_target_strategy_id__id FOREIGN KEY (strategy_id) REFERENCES strategy(id) ON DELETE RESTRICT ON UPDATE RESTRICT;
ALTER TABLE target DROP COLUMN strategy;
