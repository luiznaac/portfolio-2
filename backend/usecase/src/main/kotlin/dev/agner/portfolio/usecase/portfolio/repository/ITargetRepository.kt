package dev.agner.portfolio.usecase.portfolio.repository

import dev.agner.portfolio.usecase.portfolio.model.TargetsWrite

interface ITargetRepository {

    // The month's stored chain — strategy shares keyed by strategy id. EMPTY when none was entered.
    suspend fun fetchByMonth(monthId: Int): TargetsWrite

    // Replaces the whole chain for a month. The entry form always submits every rung, so the write
    // is a delete-then-insert inside one transaction and no per-row diff is needed.
    suspend fun replaceAll(monthId: Int, targets: TargetsWrite)
}
