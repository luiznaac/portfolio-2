# A ticker rename is a global identity fact, independent of the catalog and the ledger

A listed-asset rename is an **identity** fact, not a per-holder ledger event: whenever a rename is
known and it names a target code, the corporate-action engine writes the `ticker_alias` edge. It does
so whether or not the old code is in the **catalog** or in this holder's trades. The `ticker_alias`
edge is what the `TickerAliasResolver` walks to the canonical code, so grouping is a single
ledger-independent chain.

The **catalog remap** is a separate concern from the alias edge: it copies the old entry's ISIN, kind
and class onto the new code and already no-ops when the old row is absent. A rename therefore applies
**even when its old code was never traded** — the common ancestor-rename case, where the brapi
`/tickers/renames` feed states a paper's full chain and the old code sits in neither the catalog nor
the ledger. The catalog is never *given* a defunct code just to clear a rename: the owner never
fabricates one, and the catalog refresh only brings in active codes. A retired code that was already
in the catalog keeps a resolvable row (its ISIN moved to the new code), but its identity lives in the
alias edge, not in a catalog entry that would need pricing.

A rename **parks only when it names no target code**. The owner clears it by supplying the new code
through the ordinary resolve; there is no separate dismiss, and acknowledging it as no-effect would be
wrong — a rename always has an effect (the identity move). This removes the earlier "source absent
from the catalog" park and the matching resolve rejection: both were the defect, because they made a
known rename inert and left the queue unclearable.

Identity grouping is **date-agnostic**. A code's whole history is one paper regardless of when each
trade fell relative to a rename, so a buy dated before the rename and a sell dated after it land in
one position, one tax book and one performance series. An edge's `effective_date` is provenance (it
dates the rewrite), never a grouping boundary — a date-aware split would make the same paper two
positions across its own rename. A trade dated before the rename but inserted after it applied
canonicalises to the new code and, when the rename carries a conversion ratio (brapi's
`conversionRatio`), is scaled by it: the rename replays as a `TICKER_CHANGE` quantity event keyed on
the canonical book, so cost and quantity move exactly as a split does.

**B3 wins over brapi** when the two sources disagree on a rename's target for the same old code. A
brapi rename never overwrites the alias edge a B3 event already wrote for that old code, and never
remaps the catalog to its own target when B3's edge already owns it; brapi only fills where no B3 edge
exists. (This is the identity half of the cross-source rule; the scaling half — a brapi
rename-with-ratio paired with a B3 incorporation/conversion — is `CrossSourceConversion`.)

Existing books are healed by a guarded one-off re-settle (`POST /corporate-actions/resettle-renames`),
surfaced by the acceptance runbook, not a silent migration: it re-applies every parked rename that
already names its target using its stored target, ratio and date, with no brapi call, and is
idempotent. A rename that still carries no target stays parked for the owner.

**Considered options**: **keep parking a source-absent rename** (the original defect — an inert row
with no effect and no clean clear); **filter ancestor renames at sync** (drops real identity facts and
still leaves an old-code insert uncanonicalised); **an explicit dismiss/ignore resolution** (a rename
always has an effect, so "dismiss" would hide a real move, and the owner can always supply the target a
missing one lacks); **make grouping date-aware** (splits one paper into two across its own rename);
**hold defunct codes in the catalog** (the catalog is the active universe, and a defunct code has no
quote or active classification to carry). A ticker cycle still fails loudly (`ticker-alias-cycle`) in
the resolver rather than being guessed around; the sources are forward-only, so no write-time conflict
UI is added.

The decision is reversible at the engine seam: if rename handling ever needs to be date-aware or
catalog-gated, the change is the `statusFor`/`remap` decision and the resolver's grouping, not the
stored rows or the read consumers.
