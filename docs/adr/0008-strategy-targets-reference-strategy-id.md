# A strategy target references the strategy by id, not by free text

The month's Target chain keeps a strategy rung, but a `StrategyTarget` now references the registered
strategy by **id** and carries only `{ strategy_id, percentage }`. Its name and asset class are
derived from the strategy catalog on read; they are never stored on the target. The open month's
targets read synthesizes **one row per registered `REPORT_DRIVEN` strategy**, grouped under that
strategy's own class, merging the stored shares in by id. A strategy with no stored share still
appears, with an absent percentage and a zero Ideal — exactly like an untargeted RF sub-class. A
strategy registered after the month opened appears blank without a save.

The write validates every submitted id against the catalog: an unknown id, a `MANUAL` strategy (the
bucket) or a Renda Fixa strategy is a domain error (`invalid-strategy-target`) with the canonical
error body. The over-100 per-class guard now sums by the **derived** class, so a target can never
disagree with the strategy's registered class. A blank share persists nothing for that strategy; a
zero share means "wind down" — its attributed money is a Surplus.

The persistence follows: the `target` table stores `strategy_id` (a foreign key to `strategy`) for
`STRATEGY` rows instead of the old name column, via `V36__strategy_target_references_strategy_id`.
Legacy free-text rows cannot be mapped onto the catalog and the free-text feature was never
exercised in production, so the migration drops them.

`TargetChainCalculator` carries each strategy's target as nullable (absent = zero Ideal) and places
it by its derived class. `TargetsCatalog` is the one seam that joins the stored shares to the
catalog: the open month uses `synthesize` (the full report set), while a historical performance read
uses `enrich` (only the stored ids) so a strategy registered later never rewrites a closed book.

**Considered options**: **keep the free-text name and add a picker only in the UI** (the server would
still accept any name, so the typo path stays open); **store the name and class on the target after a
picker choice** (a second copy that drifts when a strategy is renamed or reclassified); **synthesize
the full catalog for historical months too** (a strategy registered later would appear in a frozen
book it never belonged to); **leave a strategy absent until it gets a share** (the owner would not
see the registered strategy in the month, so it would silently plan nothing, which is the original
bug).

The decision is reversible at the seam: the write shape and `TargetsCatalog` own the reference
semantics, so reintroducing a free-text form would change the write DTO, the validation and the
overlay, not the chain arithmetic or the consumers.
