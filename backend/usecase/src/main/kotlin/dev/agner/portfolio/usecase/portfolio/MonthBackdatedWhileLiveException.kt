package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.commons.DomainException
import kotlinx.datetime.YearMonth

// Raised when a backdated month is opened while the server's calendar month is the one OPEN. Once
// the live month is open the ritual is one-way: you may only open the current or a later month, so a
// past month cannot be slipped in behind the live book.
class MonthBackdatedWhileLiveException(
    period: YearMonth,
    livePeriod: YearMonth,
) : DomainException(
    error = "month-backdated-while-live",
    userMessage = "The live month is already open",
    detail = "Cannot open backdated month $period while $livePeriod is open",
)
