---
source: ISO 15022/20022 corporate-action event taxonomy; Sharesight help centre; Portfolio Performance and Ghostfolio project trackers; the repo's CorporateAction model, B3MovementsParser and PositionService; live homelab shapes (counts only)
branch: research/corporate-action-identity-sota
date: 2026-12-03
---

# How should a portfolio tracker model a share-class conversion, and why did ours miss one?

Context: the go-live book ended with the old Copel preferred class still held and the new common class negative. The conversion is a public, mandatory, multi-step corporate event, yet the app never linked the two codes. This note answers two questions: why it slipped through, and how state-of-the-art tools model this class of event so the fix is principled rather than a one-off patch.

## Why the Copel conversion slipped through

The event was a two-stage mandatory conversion, not a rename:

1. CPLE6 (PNB) → CPLE5 (PNA), 1:1, effective 2025-11-10/12.
2. CPLE5 (PNA) → 1 CPLE3 (ON) + 1 CPLE7 (PNC compulsorily redeemable), effective 2025-12-22.
3. CPLE7 redeemed automatically at R$ 0,7749 per share, paid 2025-12-30.

Four gaps compounded:

- **The B3 export never states the source.** It delivered the conversion as `Atualização` (position restatement) rows under the *new* codes plus a `Resgate` row, not as a `TICKER_CHANGE`/`INCORPORATION` on the old code. Our parser routes `Atualização` to `OTHER`, a review kind.
- **Acknowledge-as-handled applied no ledger effect.** The go-live runbook cleared those `OTHER` rows by acknowledging them; `resolve` returns before `settle`, so no alias was written and no quantity moved. This is the fixed #508 gap, but the CPLE rows were cleared before #508 landed.
- **brapi's rename feed was incomplete.** `/tickers/renames` does not list CPLE6→CPLE3, so the A5 sync could not create the edge either.
- **Identity is alias-based and write-once.** A symbol edge is written only by an applied rename/incorporation that names the source. A restatement under a new code creates nothing, so the ledger kept two unrelated positions; a later sale of the new code ran against no custody and went negative. The designed backstop — custody-snapshot reconciliation (A8) — had not run yet.

So the root cause is not "a rename failed". It is that the event is a **multi-outcome conversion the data source only describes as restatements plus a redemption**, and the model had no first-class event for it until the just-merged single-survivor incorporation (#516) — which still needs a source the export does not carry.

## What the industry standard says

Corporate actions are a standard event taxonomy, not free text. ISO 15022 (and its ISO 20022 successor) encode the event in field `22F::CAEV`:

- `CONV` — conversion of securities (preferred shares or convertibles) into another security at a stated ratio; mandatory or voluntary.
- `MRGR` — merger/exchange of securities, possibly with a cash component.
- `REDM` — final redemption of an entire issue (bonds, preferred equity, funds), issuer-decided.
- `SPLF` / `SPLR` — stock split / reverse split.
- `BONU` — bonus issue; `DVCA` — cash dividend; spin-off and rights codes alongside.

The message always carries the event type, the relevant dates (ex, record, pay), and the terms (ratio, price, cash), and it names the source and target securities. Best practice follows from that: a **dated corporate-action event** transforms a holding into one or more outcomes (scrip and/or cash) while preserving cost basis, and identity is a **security master with a dated symbol history** so a transaction keeps the code it traded under while reads resolve to the current one.

## How leading tools handle it

- **Sharesight** is the clearest model. A merger or a class/name change is recorded with a **"Merge this holding"**: the user supplies the date, the new holding and the quantity; the system writes a merge-out (sell-like) on the old holding and a merge-in (buy-like) on the new one that **carries the cost base and purchase dates across**, links the chain so a later sale can walk back to the original parcels for CGT, and adds to an existing holding if both are held. Sharesight automates name changes only for ASX/NZX; for other markets it explicitly asks the owner to enter the merge. It also states fractional entitlements are rounded to whole shares.
- **Portfolio Performance** has dedicated stock-split handling but, as of 2026, still lacks dedicated corporate-action types for spin-offs, mergers and stock dividends; the maintainer's open proposal is a generic corporate-action transaction that can **touch both a source and a target instrument** and carry a cash leg, with a securities-distribution category kept separate from dividends.
- **Ghostfolio** added a `SPLIT` activity only in 3.52.0; before that, splits were modelled by re-normalising history or by a sell-plus-buy pair, and a ticker rename means re-creating the activities.

Two things are consistent across all of them: the merge/conversion is a **paired event that carries cost basis**, and it is often **owner-entered from the broker's statement** because the data feeds are incomplete. Fully automatic conversion from a bare ticker feed is not the state of the art — the custodian statement is the authority.

## Recommended model

1. **Security master with dated aliases.** Give each paper a stable internal identity; keep its symbol history with effective dates. Transactions store the code they traded under; every read resolves through the dated history. This is what lets an old-code buy and a new-code sell land in one book.
2. **First-class `CONVERSION` event** (ISO `CONV`), separate from `TICKER_CHANGE`: a dated event with a source, one or more target outcomes, and a ratio or granted quantity per outcome. A conversion that yields a surviving class *and* a redeemable class is one event with two outcomes, not one rename plus a cash row.
3. **`REDEMPTION`** (ISO `REDM`) as a disposal that removes the units and books the cash, preserving the redeemed leg's cost basis (which itself came from the conversion's cost split).
4. **Cost basis carried, never reset.** A conversion is tax-neutral: the combined cost basis moves to the surviving units; a redemption then realises the redeemed leg against its allocated cost.
5. **Statement rows are prompts, not silent acknowledgements.** A restatement under a code with no prior ledger history should raise "suspected conversion — supply the source code" at import time, and reconciliation against the custody snapshot (A8) should be the gate before any statement row is cleared.
6. **Reconciliation is the safety net.** Every tool above leans on the broker/custodian statement as the authority; our A8 is exactly that, and it must run before the book is trusted.

## How to handle the live Copel position now

The event is a mandatory, tax-neutral merge into CPLE3 plus a small cash redemption of CPLE7. The SOTA treatment is a merge that carries the cost basis (Sharesight-style), which maps onto the just-merged `INCORPORATION` engine path:

- Record a `CONVERSION`/incorporation with source CPLE6, surviving ticker CPLE3, and the granted ON quantity; the engine derives the ratio, moves the CPLE6 position into CPLE3 carrying its cost basis, retires CPLE6 through the alias, and reprojects (which now floors to whole shares and deletes the superseded row).
- Book the CPLE7 redemption cash as a `REDEMPTION` disposal on the (transient) CPLE7 leg. The current model has the redemption but not the two-outcome conversion, so the clean fix is a follow-up `CONVERSION` event type; in the interim the CPLE7 cash can be booked as a small cash movement.
- Do **not** patch the position table directly: that bypasses the alias chain the reads depend on and loses the audit trail. Use the event path, then `POST /positions/reproject`.

The durable product change is the `CONVERSION` (multi-outcome) + `REDEMPTION` pair from the recommended model, so a future issuer does the same thing without a bespoke import.

## Sources

- ISO 20022, `CorporateActionEventType15Code` (CONV, MRGR, REDM, SPLF): https://www.iso20022.org/standardsrepository/type/CorporateActionEventType15Code
- ISO 15022 MT564 field 22F CAEV: https://www.iso20022.org/15022/uhb/mt564-5-field-22f.htm
- Sharesight, "How to record a company merger" (merge carries cost base, chains for CGT, adds to an existing holding): https://help.sharesight.com/mergers/
- Sharesight, "How Sharesight automatically handles corporate actions" (name changes only ASX/NZX; merge manually otherwise): https://help.sharesight.com/how-sharesight-automatically-handles-corporate-actions/
- Sharesight, "Soul Patts & Brickworks merger" (fractional entitlements rounded to whole shares): https://help.sharesight.com/how-to-handle-the-soul-patts-and-brickworks-merger/
- Portfolio Performance manual, "Recording a Merger, Spin-Off, or Stock Split": https://help.portfolio-performance.info/en/how-to/
- Copel conversion terms — CVM fato relevante and B3 Ofício Circular 055/2025 (see the 2026-12-03 B3 rounding note on branch `research/b3-corporate-action-rounding`).

## Community sources

- `author`: buchen (Portfolio Performance maintainer)
  `venue`: github
  `date`: 2026-02-15
  `permalink`: https://github.com/portfolio-performance/portfolio/issues/5466
  Claim summary: PP lacks dedicated corporate-action types; the proposed design is a generic event that can touch a source and a target instrument and carry a cash leg.
- `author`: dtslvr (Ghostfolio maintainer)
  `venue`: github
  `date`: 2026-08-15
  `permalink`: https://github.com/ghostfolio/ghostfolio/discussions/1072
  Claim summary: Ghostfolio added the SPLIT activity in 3.52.0; splits before that were modelled by re-normalising history or a sell/buy pair.
- `author`: Harry_Hirsch et al.
  `venue`: discourse
  `date`: 2020-08-13
  `permalink`: https://forum.portfolio-performance.info/t/stock-split-and-merger/10488
  Claim summary: the community workaround for a merger is to book the old shares as a sale and the new shares as a buy on the merger date.
