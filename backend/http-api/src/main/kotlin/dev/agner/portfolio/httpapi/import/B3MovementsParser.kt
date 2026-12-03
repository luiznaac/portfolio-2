package dev.agner.portfolio.httpapi.import

import dev.agner.portfolio.usecase.catalog.model.normalizedTicker
import dev.agner.portfolio.usecase.catalog.model.rightsTicker
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionCreation
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionKind
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionSource
import dev.agner.portfolio.usecase.import.model.ImportRowPayload
import dev.agner.portfolio.usecase.import.model.MovementsRouting
import dev.agner.portfolio.usecase.income.model.IncomeCreation
import dev.agner.portfolio.usecase.income.model.IncomeType
import dev.agner.portfolio.usecase.income.model.Provenance
import dev.agner.portfolio.usecase.listedasset.model.TradeSide
import kotlinx.datetime.LocalDate
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.Row
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import java.util.Locale

// The columns the B3 "Movimentação" export carries, by their verbatim headers. Two vocabularies are
// accepted: the broker / Área do Investidor one ("Tipo de Movimentação", "Código de Negociação") and
// the real B3 portal one ("Movimentação", "Produto"). A column is located by any of its aliases and
// the optional ones are simply absent from older exports.
private enum class MovementsColumn(val aliases: Set<String>) {
    DATE(setOf("Data", "Data do Negócio")),
    TYPE(setOf("Tipo de Movimentação", "Movimentação")),
    TICKER(setOf("Código de Negociação", "Ticker", "Produto")),
    INSTITUTION(setOf("Instituição")),
    QUANTITY(setOf("Quantidade")),
    UNIT_PRICE(setOf("Preço Unitário", "Preço unitário", "Preço")),
    GROSS(setOf("Valor", "Valor da Operação")),
    MARKET(setOf("Mercado")),
    FACTOR(setOf("Fator", "Fator de Bonificação", "Proporção", "Ratio")),
    NEW_TICKER(setOf("Novo Código de Negociação", "Novo Ticker")),
    PROCESS(setOf("Número do Processo", "Processo")),
    APPROVAL_DATE(setOf("Data de Aprovação")),
}

// Parses the B3 "Movimentação" export (the broader dataset: trades, proventos, corporate events and
// RF movements) and routes each listed-asset row by its event label:
//
// - Compra/Venda join the negotiation ledger.
// - Dividendo/JCP/Rendimento reconcile the income ledger.
// - Desdobramento/Desdobro/Grupamento/Bonificação/Ticker change become corporate actions.
// - Subscrição/Cessão/incorporação/fusão/cisão and anything unrecognised become review-queued
//   corporate actions — a listed-asset movement row is never silently dropped.
// - Renda Fixa products, broker transfers, transferred-income pairs and subscription rights are out
//   of the go-live scope and are skipped.
//
// The layout is recognised by its header row, never by the file name. The export's event encoding
// is not publicly documented, so a quantity event without a factor column is queued for review
// rather than guessed; the same applies to a cash event with no per-share amount.
@Component
class B3MovementsParser : IMovementsParser {

    override fun shouldExecute(fileName: String, content: ByteArray): Boolean = runCatching {
        WorkbookFactory.create(content.inputStream()).use { workbook ->
            isRecognised(columnHeaders(workbook.getSheetAt(0).getRow(0)))
        }
    }.getOrDefault(false)

    override fun parse(fileName: String, content: ByteArray): MovementsRouting =
        WorkbookFactory.create(content.inputStream()).use { workbook ->
            val sheet = workbook.getSheetAt(0)
            val headers = columnHeaders(sheet.getRow(0))
            require(isRecognised(headers)) {
                "B3 movimentações XLSX unrecognised layout in $fileName: found headers ${headers.keys}"
            }
            route(sheet, headers)
        }

    private fun isRecognised(headers: ColumnIndex): Boolean =
        listOf(MovementsColumn.DATE, MovementsColumn.TYPE, MovementsColumn.TICKER)
            .all { column -> column.aliases.any { it in headers } }

    private fun route(sheet: Sheet, headers: ColumnIndex): MovementsRouting {
        // POI's DataFormatter is not thread-safe, so it is per-parse rather than shared on this
        // singleton component; a concurrent upload must not reuse it.
        val formatter = DataFormatter(Locale.US)
        val rows = (1..sheet.lastRowNum).mapNotNull { rowIndex ->
            sheet.getRow(rowIndex)
                ?.takeIf { it.firstCellNum >= 0 }
                ?.let { parseRow(it, headers, formatter) }
        }
        // The fraction leaves custody in a `Fração em Ativos` debit and is auctioned in a later
        // `Leilão de Fração` credit. Booking the auction as a single SELL already removes the
        // quantity and lands the cash, so a debit paired with an auction (same ticker and quantity)
        // is not a second removal. An unpaired debit is never silently dropped — it queues for the
        // owner as an OTHER row.
        val auctionKeys = rows.filterIsInstance<RoutedRow.Auction>()
            .map { it.ticker to it.quantity }
            .toSet()
        val routed = rows.flatMap { row ->
            when {
                row is RoutedRow.Auction -> listOf(RoutedRow.Trade(row.payload))
                row is RoutedRow.FractionDebit && (row.ticker to row.quantity) in auctionKeys -> emptyList()
                row is RoutedRow.FractionDebit -> listOf(RoutedRow.Action(row.creation))
                else -> listOf(row)
            }
        }
        return MovementsRouting(
            trades = routed.filterIsInstance<RoutedRow.Trade>().map { it.payload },
            incomes = routed.filterIsInstance<RoutedRow.Income>().map { it.creation },
            corporateActions = withOrdinals(routed.filterIsInstance<RoutedRow.Action>().map { it.creation }),
        )
    }

    private fun parseRow(row: Row, headers: ColumnIndex, formatter: DataFormatter): RoutedRow? {
        val type = readText(cell(row, headers, MovementsColumn.TYPE), formatter) ?: MISSING_TYPE
        if (isOutOfScope(type)) return null
        val ticker = readTicker(cell(row, headers, MovementsColumn.TICKER), formatter) ?: return null
        val parsed = MovementRow(
            date = readDate(cell(row, headers, MovementsColumn.DATE), formatter) ?: return null,
            ticker = ticker,
            type = type,
            institution = readText(cell(row, headers, MovementsColumn.INSTITUTION), formatter).orEmpty(),
            quantity = readNumber(cell(row, headers, MovementsColumn.QUANTITY), formatter),
            unitPrice = readNumber(cell(row, headers, MovementsColumn.UNIT_PRICE), formatter),
            value = readNumber(cell(row, headers, MovementsColumn.GROSS), formatter),
            market = readText(cell(row, headers, MovementsColumn.MARKET), formatter).orEmpty(),
            factor = readNumber(cell(row, headers, MovementsColumn.FACTOR), formatter),
            targetTicker = readText(cell(row, headers, MovementsColumn.NEW_TICKER), formatter),
            processNumber = readText(cell(row, headers, MovementsColumn.PROCESS), formatter),
            approvalDate = readDate(cell(row, headers, MovementsColumn.APPROVAL_DATE), formatter),
        )

        return when (normalized(parsed.type)) {
            "COMPRA" -> trade(parsed, TradeSide.BUY)
            "VENDA" -> trade(parsed, TradeSide.SELL)
            "DIVIDENDO", "JCP", "JUROS SOBRE CAPITAL PROPRIO", "RENDIMENTO" -> income(parsed)
            // A fraction sold at auction (cash-in-lieu) and a listed redemption are both disposals:
            // book them as a SELL so the quantity leaves and the cash lands, and the tax ledger sees
            // the disposal. The auction also pairs with its custody debit (see `route`).
            "LEILAO DE FRACAO" -> RoutedRow.Auction(liquidation(parsed))
            "RESGATE" -> RoutedRow.Trade(liquidation(parsed))
            "FRACAO EM ATIVOS" -> fractionDebit(parsed)
            else -> RoutedRow.Action(corporateAction(parsed))
        }
    }

    // The real B3 Movimentação export prints the ticker inside "Produto" ("BBDC4 - BANCO ..."),
    // while the broker / Área do Investidor layouts print it alone. Take the leading token and keep
    // it only when it is a listed-asset ticker: an RF product ("CDB - ...", "Tesouro ...") is out of
    // scope and is skipped rather than staged as a corporate action on a phantom ticker.
    private fun readTicker(cell: Cell?, formatter: DataFormatter): String? {
        val raw = readText(cell, formatter) ?: return null
        val token = raw.substringBefore(" - ").substringBefore(' ').trim()
        return token.normalizedTicker().takeIf { it.matches(TICKER_PATTERN) }
    }

    // Rows the go-live scope leaves out: Renda Fixa (already dropped by the ticker), broker-to-broker
    // transfers (a custody move with no ledger effect), transferred-income pairs (the original row
    // is in the file) and subscription rights (a separate 15% book). The known rights rows are
    // skipped by label so they do not flood the review queue. A synthetic "Cessão"/"Subscrição"
    // label is not matched here; only the real note's "… de Direitos" forms are.
    private fun isOutOfScope(type: String): Boolean {
        val label = normalized(type)
        return label == "TRANSFERENCIA" ||
            label == "TRANSFERENCIA SEM FINANCEIRO" ||
            label.endsWith(" - TRANSFERIDO") ||
            label == "EMPRESTIMO" ||
            label.startsWith("DIREITO") ||
            label.startsWith("CESSAO DE DIREITOS") ||
            label == "RECIBO DE SUBSCRICAO" ||
            label == "SOLICITACAO DE SUBSCRICAO"
    }

    private fun trade(row: MovementRow, side: TradeSide): RoutedRow.Trade {
        val error = when {
            row.quantity == null -> "Invalid quantity"
            row.unitPrice == null -> "Invalid unit price"
            row.quantity.signum() <= 0 -> "Quantity must be positive"
            else -> grossError(row.value, row.quantity, row.unitPrice)
        }
        return RoutedRow.Trade(
            ImportRowPayload(
                date = row.date,
                side = side,
                venue = row.market,
                ticker = row.ticker,
                quantity = row.quantity ?: BigDecimal.ZERO,
                unitPrice = row.unitPrice ?: BigDecimal.ZERO,
                institutionName = row.institution,
                error = error,
            ),
        )
    }

    private fun income(row: MovementRow): RoutedRow {
        val derived = row.quantity?.times(row.unitPrice ?: BigDecimal.ZERO)
        val gross = derived ?: row.value
        if (gross == null) {
            return RoutedRow.Action(
                CorporateActionCreation(
                    ticker = row.ticker,
                    kind = CorporateActionKind.OTHER,
                    exDate = row.date,
                    rawType = row.type,
                    source = CorporateActionSource.B3_MOVEMENTS,
                ),
            )
        }
        val net = row.value ?: gross
        return RoutedRow.Income(
            IncomeCreation(
                ticker = row.ticker,
                date = row.date,
                type = incomeType(row.type),
                grossAmount = gross.max(net),
                netAmount = net,
                provenance = Provenance.B3,
            ),
        )
    }

    // A fraction sold at auction and a listed redemption are disposals, not cash-only events: both
    // remove the quantity and pay the cash. The file's `Valor` is the authoritative proceeds, so the
    // stored unit price is `Valor / Quantidade` (the auction price is rounded in the export). A row
    // that lacks a positive quantity or a price stages with an error rather than booking a guess.
    private fun liquidation(row: MovementRow): ImportRowPayload {
        val quantity = row.quantity
        val unitPrice = when {
            quantity != null && quantity.signum() > 0 && row.value != null ->
                row.value.divide(quantity, LIQUIDATION_PRICE_SCALE, RoundingMode.HALF_UP)
            else -> row.unitPrice ?: BigDecimal.ZERO
        }
        val error = when {
            quantity == null -> "Invalid quantity"
            quantity.signum() <= 0 -> "Quantity must be positive"
            unitPrice.signum() <= 0 -> "Invalid unit price"
            else -> null
        }
        return ImportRowPayload(
            date = row.date,
            side = TradeSide.SELL,
            venue = row.market,
            ticker = row.ticker,
            quantity = quantity ?: BigDecimal.ZERO,
            unitPrice = unitPrice,
            institutionName = row.institution,
            error = error,
        )
    }

    // The custody debit half of a fraction pair. The cash arrives later on its `Leilão de Fração`
    // credit, so the debit itself is only a statement: it is paired away in `route`, or kept as an
    // OTHER review row when no auction names it.
    private fun fractionDebit(row: MovementRow): RoutedRow.FractionDebit = RoutedRow.FractionDebit(
        ticker = row.ticker,
        quantity = row.quantity ?: BigDecimal.ZERO,
        creation = CorporateActionCreation(
            ticker = row.ticker,
            kind = CorporateActionKind.OTHER,
            exDate = row.date,
            rawType = row.type,
            source = CorporateActionSource.B3_MOVEMENTS,
        ),
    )

    private fun corporateAction(row: MovementRow): CorporateActionCreation {
        val kind = kind(row)
        // A subscription row with a factor carries the terms of a real rights allotment: the rights
        // ticker is the new code it prints, or B3's `XXXX` + 2 derivation from the underlying. Any
        // other kind keeps the row's own code and target.
        val isAllotment = kind == CorporateActionKind.RIGHTS_ALLOTMENT
        val perShare = when {
            row.quantity != null && row.quantity.signum() > 0 && row.value != null ->
                row.value.divide(row.quantity, PER_SHARE_SCALE, RoundingMode.HALF_UP)
            else -> row.unitPrice
        }
        return CorporateActionCreation(
            ticker = if (isAllotment) {
                row.targetTicker?.normalizedTicker() ?: row.ticker.rightsTicker()
            } else {
                row.ticker
            },
            kind = kind,
            exDate = row.date,
            approvalDate = row.approvalDate,
            ratio = row.factor,
            declaredValuePerShare = if (isAllotment) null else perShare,
            targetTicker = if (isAllotment) row.ticker else row.targetTicker,
            source = CorporateActionSource.B3_MOVEMENTS,
            processNumber = row.processNumber,
            rawType = row.type,
            // An incorporation credits the surviving ticker it names; the granted quantity is the
            // credit, and the source ticker (the code converted in) is what the owner must supply.
            grantedQuantity = if (kind == CorporateActionKind.INCORPORATION) {
                row.quantity?.takeIf { it.signum() > 0 }
            } else {
                null
            },
        )
    }

    // A subscription row is a computable rights allotment only when it carries the issuance factor;
    // without it there is nothing to compute, so it stays the review kind.
    private fun kind(row: MovementRow): CorporateActionKind =
        if (normalized(row.type) == "SUBSCRICAO" && row.factor != null) {
            CorporateActionKind.RIGHTS_ALLOTMENT
        } else {
            kind(row.type)
        }

    // The export's type vocabulary, accent- and case-insensitive. RF rows and unknown labels land
    // in OTHER so they queue for review; the raw label stays on the row for the reviewer.
    private fun kind(type: String): CorporateActionKind = when (normalized(type)) {
        "DESDOBRO", "DESDOBRAMENTO" -> CorporateActionKind.SPLIT
        "GRUPAMENTO" -> CorporateActionKind.REVERSE_SPLIT
        "BONIFICACAO EM ATIVOS", "BONIFICACAO EM ACOES", "BONIFICACAO" -> CorporateActionKind.BONUS_SHARES
        "BONIFICACAO EM DINHEIRO" -> CorporateActionKind.CASH_BONUS
        "RESTITUICAO", "RESTITUICAO DE CAPITAL" -> CorporateActionKind.CAPITAL_RETURN
        "AMORTIZACAO" -> CorporateActionKind.AMORTIZATION
        "SUBSCRICAO" -> CorporateActionKind.RIGHTS_ISSUE
        "CESSAO" -> CorporateActionKind.RIGHTS_ASSIGNMENT
        "INCORPORACAO" -> CorporateActionKind.INCORPORATION
        "FUSAO" -> CorporateActionKind.MERGER
        "CISAO" -> CorporateActionKind.SPIN_OFF
        "ALTERACAO DE CODIGO DE NEGOCIACAO", "TICKER CHANGE" -> CorporateActionKind.TICKER_CHANGE
        else -> CorporateActionKind.OTHER
    }

    private fun incomeType(type: String): IncomeType = when (normalized(type)) {
        "JCP", "JUROS SOBRE CAPITAL PROPRIO" -> IncomeType.JCP
        "RENDIMENTO" -> IncomeType.FUND_INCOME
        else -> IncomeType.DIVIDEND
    }

    private fun grossError(gross: BigDecimal?, quantity: BigDecimal, unitPrice: BigDecimal): String? {
        if (gross == null) return null
        val expected = quantity.multiply(unitPrice).setScale(GROSS_SCALE, RoundingMode.HALF_UP)
        return if (gross.setScale(GROSS_SCALE, RoundingMode.HALF_UP).compareTo(expected) == 0) {
            null
        } else {
            "Gross $gross does not match quantity x price ($expected)"
        }
    }

    // The dedup key carries an occurrence ordinal, so two same-day events of one kind stay
    // distinct while a re-import of the same row resolves to the same key.
    private fun withOrdinals(creations: List<CorporateActionCreation>): List<CorporateActionCreation> {
        val ordinalByIndex = creations.withIndex()
            .groupBy { (_, creation) -> Triple(creation.ticker, creation.kind, creation.exDate) }
            .values
            .flatMap { group -> group.mapIndexed { ordinal, (index, _) -> index to ordinal + 1 } }
            .toMap()
        return creations.mapIndexed { index, creation -> creation.copy(ordinal = ordinalByIndex.getValue(index)) }
    }

    private fun cell(row: Row, headers: ColumnIndex, column: MovementsColumn): Cell? =
        column.aliases.firstNotNullOfOrNull { headers[it] }
            ?.let { row.getCell(it, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL) }

    private fun normalized(text: String): String =
        Normalizer.normalize(text.trim().uppercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(DIACRITICS, "")
            .trim()

    private data class MovementRow(
        val date: LocalDate,
        val ticker: String,
        val type: String,
        val institution: String,
        val quantity: BigDecimal?,
        val unitPrice: BigDecimal?,
        val value: BigDecimal?,
        val market: String,
        val factor: BigDecimal?,
        val targetTicker: String?,
        val processNumber: String?,
        val approvalDate: LocalDate?,
    )

    private sealed class RoutedRow {
        data class Trade(val payload: ImportRowPayload) : RoutedRow()
        data class Income(val creation: IncomeCreation) : RoutedRow()
        data class Action(val creation: CorporateActionCreation) : RoutedRow()

        // The auction half of a fraction pair: a SELL that also names the (ticker, quantity) a
        // `Fração em Ativos` debit must match to be netted away.
        data class Auction(val payload: ImportRowPayload) : RoutedRow() {
            val ticker: String get() = requireNotNull(payload.ticker) { "an auction has no ticker" }
            val quantity: BigDecimal get() = payload.quantity
        }

        // The custody debit half of a pair, carrying the OTHER row it becomes when no auction names it.
        data class FractionDebit(
            val ticker: String,
            val quantity: BigDecimal,
            val creation: CorporateActionCreation,
        ) : RoutedRow()
    }

    private companion object {
        const val GROSS_SCALE = 2
        const val MISSING_TYPE = "(sem tipo)"
        const val PER_SHARE_SCALE = 6
        const val LIQUIDATION_PRICE_SCALE = 6
        val TICKER_PATTERN = Regex("^[A-Z0-9]{4,6}$")
        val DIACRITICS = Regex("\\p{M}+")
    }
}
