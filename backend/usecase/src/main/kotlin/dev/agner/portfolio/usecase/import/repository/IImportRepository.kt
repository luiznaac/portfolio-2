package dev.agner.portfolio.usecase.import.repository

import dev.agner.portfolio.usecase.import.model.Import
import dev.agner.portfolio.usecase.import.model.ImportCreation
import dev.agner.portfolio.usecase.import.model.ImportRow
import dev.agner.portfolio.usecase.import.model.ImportRowOutcome
import dev.agner.portfolio.usecase.import.model.ImportSource
import dev.agner.portfolio.usecase.import.model.ImportStatus
import kotlinx.datetime.LocalDate

interface IImportRepository {

    // The hash is the file's identity — the stage idempotency check reads through it.
    suspend fun fetchByHash(fileHash: String): Import?

    suspend fun save(creation: ImportCreation): Import

    // Removes a pending import that staged no rows, so a fixed parser can read the same bytes again
    // instead of the hash no-op returning the empty staging forever. Children go first.
    suspend fun deleteStaging(importId: Int)

    suspend fun fetchAll(status: ImportStatus? = null, source: ImportSource? = null): List<Import>

    suspend fun fetchById(id: Int): Import?

    // The uploaded bytes retained at staging, or null when the import was staged without a file.
    suspend fun fetchOriginal(id: Int): ByteArray?

    suspend fun fetchRows(importId: Int): List<ImportRow>

    // Null when no import has that id.
    suspend fun updateStatus(id: Int, status: ImportStatus): Import?

    // The review transition together with the custody snapshot date it carries: both columns move in
    // one write, so an apply can never read a REVIEWED record without the date the owner confirmed.
    suspend fun review(id: Int, snapshotDate: LocalDate?): Import?

    // The apply-time decision for each row, written in the same transaction as the ledger writes.
    suspend fun saveOutcomes(importId: Int, outcomes: Map<Int, ImportRowOutcome>)

    // The review's confirmation: the row's ticker and the error it still carries.
    suspend fun updateRowTicker(importId: Int, rowId: Int, ticker: String, error: String?)
}
