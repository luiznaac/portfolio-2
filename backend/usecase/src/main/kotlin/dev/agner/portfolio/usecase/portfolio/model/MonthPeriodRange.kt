package dev.agner.portfolio.usecase.portfolio.model

import kotlinx.datetime.YearMonth

// The inclusive window the tax picker may select and the opener may plan in. `min` reaches back to
// imported history (or an existing month older than it); `max` never falls before the server's
// calendar month, so a closed month can never hide itself; `default` is the next month of the
// ritual — the month after the latest close, falling back to the latest imported trade month when
// nothing has closed yet, clamped into the window.
//
// `openMin` is the earliest period a month may be *opened* at: the month after the latest closed
// month, or the history floor when nothing has closed. It equals `min` until the first close, then
// advances one month per close so the ritual stays in order — opening at or before the latest close
// is refused. The opener's picker scopes its lower bound to `openMin`; the tax picker keeps `min`.
data class MonthPeriodRange(
    val min: YearMonth,
    val max: YearMonth,
    val default: YearMonth,
    val openMin: YearMonth = min,
) {
    fun contains(period: YearMonth): Boolean = period in min..max
}
