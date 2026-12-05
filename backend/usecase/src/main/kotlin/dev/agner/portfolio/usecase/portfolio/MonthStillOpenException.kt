package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.commons.DomainException
import kotlinx.datetime.YearMonth

// Raised when a month is opened while a past month is still OPEN. The past month is kept, with its
// targets, orders, transfers and harvest pairs, until the owner closes it. Opening another month
// must never silently discard a book the owner was still working.
class MonthStillOpenException(period: YearMonth) : DomainException(
    error = "month-still-open",
    userMessage = "A past month is still open",
    detail = "Close month $period before opening another",
)
