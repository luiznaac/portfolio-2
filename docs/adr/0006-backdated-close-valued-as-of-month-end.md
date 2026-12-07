# A backdated close is valued as of month-end, and the ritual closes in order

A past month inside the supported period window can be closed into an immutable Snapshot. The
Snapshot is valued **as of that month's last day**, never against today's book: positions come from
the ledger replayed through `period.endDate()` (`PositionService.fetchThrough`), listed assets from
the last stored close on or before that date (`QuoteService.latestCloseOn`), and the RF book from
each product's dated position series at its last point up to it. The close-state computation is the
same one the current-month close runs — holdings, attribution, class/strategy slices, income, orders
and tax — so a historical Snapshot and a live one share one shape and one set of rules. Income and
tax are already period-parameterised; the month's own Capital, Floor and Aportes supply the rest.

The current-month close is unchanged in observable values: its end date is not before today, so the
as-of reads it now performs resolve to the values the earlier current-book reads returned.

A close is refused when the month is later than the server's calendar month (`month-close-in-future`),
outside the period window (`month-period-outside-window`), or not later than the latest closed month
(`month-close-out-of-order`, a 409). Ordering is what keeps the Snapshot era gapless: the performance
read joins the computed pre-planning era to the first Snapshot, and every later Snapshot follows the
one before it, so a month inserted behind the frontier would either shadow a computed month or leave a
hole. The no-gap guarantee is the **era join**: the computed months end the month before the first
Snapshot, and the Snapshot months run forward from it. The ritual steers the owner along the
contiguous path — the opener defaults to the month after the last close — while the performance read
reports the stored truth and does not synthesize a month the owner deliberately skipped.

Opening is the same ritual in order. The earliest openable month is the month after the latest close
(exposed as `openMin` on `GET /month/period-range`), and the opener's picker scopes to it, so a month
already in the closed past is never offered. A past OPEN month is **kept**, with its targets, orders,
transfers and harvest pairs, until the owner closes it — opening another month while it is open is
refused (`month-still-open`). Once the live calendar month is open, a backdated open is refused
(`month-backdated-while-live`): the ritual is one-way. Opening the current month over an earlier open
month keeps the old auto-close-without-a-Snapshot behaviour, though the calendar-month upper bound
makes that path largely unreachable in practice.

**Considered options**: **let the owner import a frozen Snapshot** (a seed/admin destination — out of
scope, and it bypasses the regular close computation); **relax the current-month guard only, keeping
today's valuation** (the Snapshot would file today's book under a past period — the exact wrong the
guard existed to prevent); **derive the past Snapshot from the stored position projection** (a later
trade would silently rewrite the past month; the dated replay is the book the month actually ended
with); **keep the backdated month discard** (it silently deletes a book the owner was still working);
**allow out-of-order closes** (the performance join assumes the first Snapshot is the earliest and the
snapshots are contiguous).

The decision is cheap to unwind at the service seam: the as-of reads and the ordering checks live in
`MonthService`/`MonthlyCloseService`, and the current-month path already proves the as-of valuation
degenerates to today's. What is harder to unwind is the stored frontier: once months close in order,
an earlier month has no place to go, so a later change needs a data migration rather than a code edit.

## Addendum: Attribution is derived as of month-end, not ledgered by month

Attribution is a date-less current mapping: the `attribution` table is keyed `(ticker, strategy_id)`
with no date, and its composition mutations carry no date either. A quantity corporate action still
scales **every current slice** of the paper whatever its ex-date, so once an event after a historical
month is applied the current slices are in post-event units while `fetchThrough` and `latestCloseOn`
give that month's pre-event units. Reading today's slices for a past month would break the
`Σ attributions ≤ Position.quantity` invariant and freeze the mismatch into the Snapshot.

`AttributionService.fetchAsOf(asOf)` therefore **derives** the slices as they stood at the date: it
starts from the current slices and reverses every applied scaling event whose ex-date is after `asOf`,
per paper, across the alias chain (events are grouped onto the current canonical code, so a rename's
old-code event is found and its ratio applied). Only quantity-scaling events are reversed — a split,
a reverse split, a bonus, a rename-with-ratio, an incorporation or a conversion-with-ratio. The read
is keyed on the canonical code, the same way `fetchThrough` projects historical holdings and the live
ledger presents them, so the close pairs like with like. `MonthlyCloseService` freezes this read for
its `attributionSnapshots` and `strategySlices`.

The derivation relies on the **one-open-month invariant**: months are worked one open at a time, in
order, so the composition edits (`setSlice`, `transfer`, `removeSlice`) can only have targeted the
single open month. The current composition is that month's; only the quantity scaling distorts it,
and a reversal — rather than a replay of the whole Attribution history — is therefore sufficient.

The reversal is **approximate at floored boundaries**. `CorporateActionCalculator.scaleQuantity`
floors to whole shares, so a split/bonus/rename/conversion's floor-multiply is undone exactly by a
ceiling-divide when its factor is at least one (a reverse-style factor below one can come back a unit
high), but a reverse split's floor-divide loses a sub-share remainder that multiplying back
cannot recover — the derived slice can differ from the true as-of value by that floored fraction: less
than one unit for a split or bonus, and up to the reverse split's leftover (bounded by its ratio), and
a composition edit the owner made in today's units carries the same rounding. The tolerance is
accepted and documented; the as-of **position** replay (`fetchThrough`) stays exact, and the error is
bounded by an event's own rounding rather than accumulating over the current composition.

**Considered options**: give Attribution a month-dated / event-sourced ledger — the exact alternative,
rejected for now as a bigger model change (a new key, a history table and a migration for every
existing row, plus a write path for each composition edit) when the derived read closes the unit
mismatch at the read seam with a documented rounding tolerance; **read today's slices for a past
month** — the unit mismatch this addendum exists to close; **replay the whole Attribution history from
the trades** — the exact full-history approach, rejected for the same reason as the month-dated
ledger.

## Addendum: the historical month's plan is valued as of month-end too

The as-of rule is not the close's alone. A past month opened for planning — the state the ritual
works it in before it is closed — is what the owner reviews at `Cadeia de alvos → plano calculado →
ordens executadas`, and reading today's book there would show today's rebalancing needs, ideals and
funding while the Snapshot later froze the month's. The plan and the close would then disagree about
which book they describe.

`OrderPlanService.computePlan` therefore values a historical month's positions (`fetchThrough`),
prices (`latestCloseOn`), funding (`allocations.fetchAsOf`, so the Uninvested Balance is the month's)
and Attribution (`fetchLedgerAsOf`) as of `period.endDate()`, mirroring the close. The historical-vs-live
decision is one keyed read, `MonthService.asOfDate(month)` — the month's last day when its period is
before the server calendar month, `null` when it is the live month — the same `null`-means-today
convention `AllocationService` already uses. For the live calendar month every read degenerates to
today's, so its behaviour and fast path are unchanged.

All the reads switch together: pairing an as-of position with a current allocation would corrupt the
Uninvested Balance, and with current Attribution it would mismatch units — the exact wrong the dated
Attribution addendum above closes. `OrderLifecycleService.refresh` already recomputes the full plan
and persists it, so the persisted orders and the Snapshot's frozen `orders` follow automatically.

**Considered options**: value only the close as-of and leave the plan on today's book — the plan/close
disagreement this addendum removes; **a separate as-of plan read alongside the live one** — two plans
and two DTO shapes for one month's review, when a single keyed date chooses the right reads; **date
the plan off a new profile flag** — a second source of "historical vs live" that could drift from the
close's own clock-driven rule.
