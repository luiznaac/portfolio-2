package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.commons.DomainException
import kotlinx.datetime.YearMonth

// Raised when a close targets a period after the server's calendar month. A future month has no
// complete book to freeze, so only the calendar month or a past month may close.
class MonthCloseFutureException(period: YearMonth) : DomainException(
    error = "month-close-in-future",
    userMessage = "A future month cannot be closed",
    detail = "Month period $period is after the server's calendar month",
)
