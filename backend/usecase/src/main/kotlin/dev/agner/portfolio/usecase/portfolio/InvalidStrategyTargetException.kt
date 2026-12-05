package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.commons.DomainException

// A strategy target references its strategy by id. An id that does not resolve to a registered
// REPORT_DRIVEN strategy — unknown, manual, or Renda Fixa — would silently plan nothing, so the write
// refuses it instead of storing a dangling reference.
class InvalidStrategyTargetException(
    strategyId: Int,
) : DomainException(
    error = "invalid-strategy-target",
    userMessage = "The target strategy is not a registered report strategy",
    detail = "Strategy target references strategy $strategyId, which is not a report-driven strategy",
)
