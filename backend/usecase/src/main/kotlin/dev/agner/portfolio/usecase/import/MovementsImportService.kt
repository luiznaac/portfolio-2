package dev.agner.portfolio.usecase.import

import dev.agner.portfolio.usecase.configuration.ITransactionTemplate
import dev.agner.portfolio.usecase.corporateaction.CorporateActionService
import dev.agner.portfolio.usecase.import.model.Import
import dev.agner.portfolio.usecase.import.model.ImportApplyResult
import dev.agner.portfolio.usecase.import.model.ImportDestination
import dev.agner.portfolio.usecase.import.model.ImportDestinationObject
import dev.agner.portfolio.usecase.import.model.ImportSource
import dev.agner.portfolio.usecase.import.model.ImportStatus
import dev.agner.portfolio.usecase.import.model.MovementsImportResult
import dev.agner.portfolio.usecase.import.model.MovementsRouting
import dev.agner.portfolio.usecase.income.IncomeService
import org.springframework.stereotype.Service

// The Movimentações import orchestrator: the parser has already split the rows by destination, so
// this only dispatches them. Trades ride the existing staged/reviewed/applied pipeline (institution
// creation, catalog upsert and natural-key dedup come with it); cash proventos reconcile the income
// ledger; corporate actions go through their engine. One transaction wraps the whole file, so a
// failure cannot leave trades applied beside unprocessed events.
@Service
class MovementsImportService(
    private val imports: ImportService,
    private val incomeService: IncomeService,
    private val corporateActionService: CorporateActionService,
    private val transaction: ITransactionTemplate,
    private val telemetry: ImportTelemetry,
) {

    suspend fun import(
        fileName: String,
        fileHash: String,
        routing: MovementsRouting,
        original: ByteArray? = null,
    ): MovementsImportResult {
        val (result, tradeApply) = transaction.execute {
            val trades = applyTrades(fileName, fileHash, routing, original)
            val incomes = incomeService.reconcile(routing.incomes)
            val actions = corporateActionService.importEvents(
                routing.corporateActions.map { it.copy(fileHash = fileHash) },
            )
            MovementsImportResult(
                trades = trades.absorbed,
                incomes = incomes.size,
                corporateActions = actions,
                tradeImport = trades.tradeImport,
                reuploaded = trades.reuploaded,
            ) to trades.applyResult
        }
        // The trade apply lands inside this file's one transaction, so its signal waits until that
        // transaction has committed — a rolled-back file counts no rows it did not land.
        tradeApply?.let(telemetry::record)
        return result
    }

    // A re-import of the same file finds its own Import by hash. APPLIED means its trades are
    // already in the ledger; STAGED/REVIEWED are walked forward; FAILED is terminal for the file.
    // The import record travels back beside the count so the page can name the date of a repeat
    // upload whose only outcome is "nothing new". The trade leg lands on the trades object; the
    // events and income legs have their own ledgers.
    private suspend fun applyTrades(
        fileName: String,
        fileHash: String,
        routing: MovementsRouting,
        original: ByteArray?,
    ): TradeOutcome {
        if (routing.trades.isEmpty()) {
            return TradeOutcome(absorbed = 0, tradeImport = null, reuploaded = false, applyResult = null)
        }
        // Malformed rows stage but apply skips them, so they do not count as absorbed trades.
        val validTrades = routing.trades.count { it.error == null }
        val staged = imports.stage(
            ImportSource.B3_MOVEMENTS,
            fileName,
            fileHash,
            routing.trades,
            ImportDestination(ImportDestinationObject.TRADES),
            original,
        )
        val fileImport = staged.record
        val reuploaded = !staged.created
        val (absorbed, applyResult) = when (fileImport.status) {
            ImportStatus.APPLIED, ImportStatus.FAILED -> 0 to null
            ImportStatus.STAGED -> {
                imports.review(fileImport.id)
                validTrades to imports.applyBatch(fileImport.id)
            }
            ImportStatus.REVIEWED -> validTrades to imports.applyBatch(fileImport.id)
        }
        return TradeOutcome(absorbed, fileImport, reuploaded, applyResult)
    }
}

// What the trade leg of one upload did: the count it absorbed plus the import record the page reads
// to explain an all-zero repeat, and the apply result whose signal the orchestrator emits after its
// transaction commits (null when the leg staged nothing or the file was already applied).
private data class TradeOutcome(
    val absorbed: Int,
    val tradeImport: Import?,
    val reuploaded: Boolean,
    val applyResult: ImportApplyResult?,
)
