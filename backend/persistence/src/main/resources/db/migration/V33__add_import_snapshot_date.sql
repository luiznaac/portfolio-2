-- A custody snapshot carries its own date from review into apply, so a dated reconciliation and the
-- GAPs it opens use that date instead of the run date. Null keeps the today projection and is the
-- value on every ledger import.
ALTER TABLE `import` ADD COLUMN snapshot_date DATE NULL;
