package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.commons.DomainException
import kotlinx.datetime.YearMonth

// Raised when a month is opened at or before the latest closed month. The ritual advances one month
// per close, so the month after the last close is the next the owner may plan; an earlier month was
// already frozen and can never be closed again.
class MonthOpenBeforeLastCloseException(
    period: YearMonth,
    openMin: YearMonth,
) : DomainException(
    error = "month-open-before-last-close",
    userMessage = "This month is already in the closed past",
    detail = "Month period $period is before the first openable period $openMin",
)
