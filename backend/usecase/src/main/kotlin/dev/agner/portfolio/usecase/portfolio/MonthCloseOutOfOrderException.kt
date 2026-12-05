package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.commons.DomainException
import kotlinx.datetime.YearMonth

// Raised when a close would land before a month already frozen. Months close in chronological order
// so the Snapshot era never gains a hole: a correction belongs in a later month's Snapshot, never an
// earlier one inserted behind the frontier.
class MonthCloseOutOfOrderException(
    period: YearMonth,
    lastClosed: YearMonth,
) : DomainException(
    error = "month-close-out-of-order",
    userMessage = "Months close in order",
    detail = "Month period $period is not later than the last closed month $lastClosed",
)
