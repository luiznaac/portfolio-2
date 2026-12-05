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
