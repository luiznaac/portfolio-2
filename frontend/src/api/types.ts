// Hand-maintained mirror of the backend's edge DTOs — see AGENTS.md and salgadinhos'
// `api-contract` skill. Any DTO change on the backend must update this file in the same commit.

export interface HealthCheckResult {
  service_name: string;
  is_healthy: boolean;
  timestamp: string;
}

export type AssetKind = "STOCK" | "UNIT" | "FII" | "BDR" | "ETF" | "RIGHT" | "UNKNOWN";
export type AssetClass = "ACOES" | "FIIS" | "RENDA_FIXA";

export interface CatalogEntry {
  ticker: string;
  short_name: string;
  bdi_type: string;
  isin?: string;
  asset_kind: AssetKind;
  asset_class?: AssetClass;
  // A manual classification that outranks the BDI-derived class and survives a COTAHIST refresh.
  asset_class_override?: AssetClass;
  first_seen: string;
  last_seen: string;
}

/** The manual classification request (PUT /tickers/{ticker}/classification). */
export interface TickerClassification {
  asset_class: AssetClass;
}

/** The bulk classification request (PUT /tickers/classification): only the chosen rows travel. */
export interface TickerBatchClassification {
  classifications: Record<string, AssetClass>;
}

/** One held-unclassified ticker the bulk modal lists (GET /tickers/unclassified). */
export interface ClassificationQueueItem {
  ticker: string;
  short_name: string;
  quantity: number;
  reason: UnclassifiedReason;
}

export type QuoteSource = "COTAHIST";

export interface Quote {
  ticker: string;
  date: string;
  close: number;
  source: QuoteSource;
}

export interface Institution {
  id: number;
  name: string;
}

export interface InstitutionCreation {
  name: string;
}

export type RefreshFailureKind = "SOURCE" | "TICKER";

/** One part of the refresh that did not complete, tagged by source or by ticker. */
export interface TickerRefreshFailure {
  kind: RefreshFailureKind;
  source?: string;
  ticker?: string;
  reason: string;
}

export type UnclassifiedReason = "ABSENT_FROM_LATEST_FILE" | "UNHANDLED_BDI_CODE";

/** A held ticker that is still classless, with why it could not be classified. */
export interface UnclassifiedTicker {
  ticker: string;
  reason: UnclassifiedReason;
}

export interface TickerRefreshResult {
  catalog: number;
  quotes: number;
  as_of?: string;
  failed: TickerRefreshFailure[];
  unclassified: UnclassifiedTicker[];
}

export type TradeSide = "BUY" | "SELL";

export type ImportSource =
  | "B3_TRADES"
  | "B3_POSITION"
  | "B3_MOVEMENTS"
  | "XP_REPORT"
  | "RICO_NOTES";
export type ImportStatus = "STAGED" | "REVIEWED" | "APPLIED" | "FAILED";

// The object an import lands on. The kind is typed so the parked session, the resume strip and the
// apply landing read the destination instead of inferring it from the file's source.
export type ImportDestinationObject =
  | "TRADES"
  | "POSITIONS"
  | "INCOME"
  | "STRATEGY_EDITION"
  | "CORPORATE_ACTIONS";

export interface ImportDestination {
  object_type: ImportDestinationObject;
  entity_id?: number;
}

export interface Import {
  id: number;
  source: ImportSource;
  file_name: string;
  file_hash: string;
  status: ImportStatus;
  destination: ImportDestination;
  has_original: boolean;
  created_at: string;
  // A custody snapshot's own date, confirmed at review and carried into the apply. Absent on a
  // ledger import, and on a custody import reconciled against today.
  snapshot_date?: string;
}

// What apply did with one staged row; persisted, so a rejected row stays visible as the retry
// batch after the import is APPLIED.
export type ImportRowOutcome = "applied" | "rejected" | "skipped_duplicate";

// One attempt at a source: the record's own identity, its state and when it was staged. The failed
// file is an attempt like any other and keeps its own import record.
export interface ImportAttempt {
  import_id: number;
  file_name: string;
  status: ImportStatus;
  created_at: string;
}

// GET /imports/sources: the latest attempt, the last applied one, how many sessions still wait for
// a decision, and the failure of the latest attempt (absent when the source is healthy).
export interface ImportSourceStatus {
  source: ImportSource;
  last_attempt: ImportAttempt;
  last_success?: ImportAttempt;
  pending: number;
  failure?: ImportAttempt;
}

// The apply response: the applied record beside the counts over its rows.
export interface ImportApplyResult {
  record: Import;
  applied: number;
  rejected: number;
  skipped_duplicate: number;
}

// The server's own review verdict for a staged row, computed with the occurrence walk apply uses.
// `new` is the first occurrence past what the ledger holds; `duplicate_in_ledger` is an occurrence
// the ledger already holds; `duplicate_in_file` repeats a row that is itself new in this file;
// `error` is a row the parser flagged. The frontend renders and counts this value — never infers it.
export type ImportRowSituation = "new" | "duplicate_in_file" | "duplicate_in_ledger" | "error";

export interface ImportRow {
  id: number;
  import_id: number;
  date?: string;
  side: TradeSide;
  venue: string;
  ticker?: string;
  quantity: number;
  unit_price: number;
  institution_name: string;
  error?: string;
  situation: ImportRowSituation;
  outcome?: ImportRowOutcome;
  // A broker note's raw asset description and the note it came from; absent for a layout that
  // prints a ticker.
  raw_description?: string;
  note_number?: string;
}

// The owner's answer for a broker description the review could not resolve
// (POST /imports/{id}/rows/{row_id}/ticker). Confirming writes the institution's Broker Asset
// Alias and updates the row, so the next note with the same description resolves silently.
export interface ImportRowTickerConfirmation {
  ticker: string;
}

export type TradeSource = "MANUAL" | "B3_IMPORT" | "OPENING";

export interface Trade {
  id: number;
  ticker: string;
  // The code the row was imported under, kept as provenance after a rename. Equal to `ticker` when
  // the paper has never been renamed.
  original_ticker: string;
  date: string;
  venue: string;
  side: TradeSide;
  quantity: number;
  unit_price: number;
  institution_id: number;
  fee?: number;
  source: TradeSource;
  confirmed_by_b3: boolean;
  ordinal: number;
  // How much of an OPENING seed the history backfill has already absorbed; zero on a regular trade.
  absorbed_quantity: number;
}

// The paged, filtered trade ledger (GET /trades/ledger). `next_cursor` is null on the last page;
// `total` and `financial_total` cover every row the filter matches, so the page can state "n de m"
// and a total while it loads more.
export interface TradeLedgerPage {
  rows: Trade[];
  next_cursor: string | null;
  total: number;
  financial_total: number;
}

export interface TradeCreation {
  ticker: string;
  side: TradeSide;
  date: string;
  venue: string;
  quantity: number;
  unit_price: number;
  institution_id: number;
  fee?: number;
}

export interface Position {
  ticker: string;
  quantity: number;
  average_price: number;
}

export interface PositionDetail {
  position: Position;
  trades: Trade[];
}

export interface PositionReconciliation {
  ticker: string;
  custody_quantity: number;
  ledger_quantity: number;
  has_drift: boolean;
}

// The attribution ledger: slices of the position mapped to strategies, plus the computed
// remainder that belongs to no strategy. `quantity` on a slice is its current total, not a delta.
export interface AttributionSlice {
  strategy_id: number;
  strategy_name: string;
  quantity: number;
}

export interface Attribution {
  ticker: string;
  custody_quantity: number;
  attributed_quantity: number;
  unattributed_quantity: number;
  slices: AttributionSlice[];
}

export interface AttributionSliceCreation {
  strategy_id: number;
  quantity: number;
}

// The manual Attribution Transfer: units move from the source slice to the destination slice and
// custody never changes. The endpoint is month-free and writes no inbox row.
export interface AttributionTransferCreation {
  from_strategy_id: number;
  to_strategy_id: number;
  quantity: number;
}

// The bulk legacy action's dry-run: every held Ticker that can enter its class's Manual Strategy,
// grouped per class, plus the Tickers it skips and why. `quantity` is the slice's new total (the
// whole custody), never a delta.
export type LegacyAttributionSkipReason =
  | "UNCLASSIFIED"
  | "NO_BUCKET"
  | "HAS_ATTRIBUTION"
  | "WRITE_FAILED";

export interface LegacyAttributionAdd {
  ticker: string;
  quantity: number;
  // Omitted when the ticker has no stored close: the value is unknown ("—"), never R$ 0,00.
  value?: number;
}

export interface LegacyAttributionGroup {
  asset_class: AssetClass;
  strategy_id: number;
  strategy_name: string;
  adds: LegacyAttributionAdd[];
}

export interface LegacyAttributionSkip {
  ticker: string;
  reason: LegacyAttributionSkipReason;
  asset_class?: AssetClass | null;
  message?: string;
}

export interface LegacyAttributionPreview {
  groups: LegacyAttributionGroup[];
  skips: LegacyAttributionSkip[];
}

export interface LegacyAttributionApplied extends LegacyAttributionAdd {
  strategy_id: number;
  strategy_name: string;
}

// Each Ticker is written independently, so the result reports the ones that landed beside the ones
// that were skipped — a bad Ticker never aborts the run.
export interface LegacyAttributionResult {
  attributed: LegacyAttributionApplied[];
  skipped: LegacyAttributionSkip[];
}

export type IndexId = "IPCA" | "CDI" | "SELIC";

// The target bucket a fixed-income product allocates to — derived by the backend from the rate kind
// and the index, never stored (see the backend's FixedIncomeSubClass).
export type FixedIncomeSubClass = "FIXED_RATE" | "FLOATING_RATE" | "INFLATION_LINKED";

export interface Bond {
  id: number;
  name: string;
  rate: number;
  maturity_date: string;
  index_id?: IndexId;
  sub_class: FixedIncomeSubClass;
}

export interface CheckingAccount {
  id: number;
  name: string;
  rate: number;
  index_id: IndexId;
  maturity_duration: string;
  sub_class: FixedIncomeSubClass;
}

export interface FixedRateBondCreation {
  name: string;
  rate: number;
  maturity_date: string;
}

export interface FloatingRateBondCreation {
  name: string;
  rate: number;
  maturity_date: string;
  index_id: IndexId;
}

export interface CheckingAccountCreation {
  name: string;
  rate: number;
  index_id: IndexId;
  maturity_duration: string;
}

// One day's consolidated accrual for a fixed-income product — the read behind a product's value
// (GET /fixed-income/bonds/{id}/positions and the checking-account equivalent).
export interface BondPosition {
  date: string;
  principal: number;
  yield: number;
  taxes: number;
}

export type MonthStatus = "OPEN" | "CLOSED";

export interface Month {
  id: number;
  period: string;
  capital: number;
  floor: number;
  status: MonthStatus;
  // Net external contribution recorded with the month and frozen at the close (negative = resgate).
  aportes: number;
}

// Target percentages are the percentage number — 50.00 is half (see the backend's Targets).
export interface ClassTarget {
  asset_class: AssetClass;
  percentage: number;
}

// The read shape: the derived catalog id, name and class, with an absent percentage when no share is
// stored (a registered strategy still appears, at a zero Ideal).
export interface StrategyTarget {
  strategy_id: number;
  name: string;
  asset_class: AssetClass;
  percentage?: number;
}

export interface SubClassTarget {
  sub_class: FixedIncomeSubClass;
  percentage: number;
}

// Ticker weights are not part of the month: they are derived from the month's Edition.
export interface Targets {
  classes: ClassTarget[];
  strategies: StrategyTarget[];
  sub_classes: SubClassTarget[];
}

// The write shape: a strategy target references its id and carries only the share.
export interface StrategyTargetWrite {
  strategy_id: number;
  percentage: number;
}

export interface TargetsWrite {
  classes: ClassTarget[];
  strategies: StrategyTargetWrite[];
  sub_classes: SubClassTarget[];
}

export interface CurrentMonth {
  month: Month;
  targets: Targets;
}

// The inclusive window a month may be planned in (GET /month/period-range). `min` reaches back to
// the imported history, `max` never falls before the server's calendar month, and `default` is the
// next month of the ritual (the month after the latest close, else the latest trade). `open_min` is
// the earliest month that may be opened at all — the month after the latest close — so the opener's
// picker never offers a period already in the closed past.
export interface MonthPeriodRange {
  min: string;
  max: string;
  default: string;
  open_min: string;
}

export interface MonthCreation {
  period: string;
  capital: number;
  floor: number;
  aportes?: number;
}

export interface MonthUpdate {
  capital: number;
  floor: number;
  aportes?: number;
}

// The computed allocation tree (GET /month/current/allocation). Ideal/Actual/Deficit are R$; Drift
// is in percentage points (Actual − Ideal over Capital) and `target` is the rung's percentage, absent
// when the month's chain declares none (the backend omits nulls). The read is month-free: with no
// open month `period` is absent, the chain has no targets and only the custody-driven Actuals mean
// anything — the page blanks the planning columns rather than drawing zeroes.
export interface ClassAllocation {
  asset_class: AssetClass;
  target?: number;
  ideal: number;
  actual: number;
  deficit: number;
  drift: number;
  // The class's priced Actual excludes at least one held ticker with no close.
  partial?: boolean;
  unattributed: number;
  strategies: StrategyAllocation[];
  manual?: ManualAllocation;
  outside: OutsideAllocation;
  sub_classes: SubClassAllocation[];
}

export interface StrategyAllocation {
  strategy: string;
  // The catalog id, so the tree links to the strategy detail without matching on name. Absent when
  // the chain names a Strategy the catalog no longer carries.
  strategy_id?: number;
  /** Absent when the strategy has no stored share: present with a zero Ideal. */
  target?: number;
  ideal: number;
  actual: number;
  deficit: number;
  drift: number;
  // The strategy's priced Actual excludes at least one attributed unpriced leaf.
  partial?: boolean;
  tickers: TickerAllocation[];
}

// The Manual Strategy (bucket) rung: Actual only, so Alvo, Ideal, Δ R$ and Δ p.p. are absent rather
// than zero — a zero would draw an excess bar for money that has no target.
export interface ManualAllocation {
  strategy: string;
  // The catalog id, so the bucket links to its strategy detail.
  strategy_id?: number;
  actual: number;
  tickers: ActualTickerAllocation[];
}

// The class's outside custody, after the bucket, so the class's rows sum to its Actual.
export interface OutsideAllocation {
  actual: number;
  tickers: ActualTickerAllocation[];
}

// A held ticker whose catalog class is unknown: a data-quality state, counted in the Portfolio total
// but in no class or Strategy rung.
export interface UnclassifiedAllocation {
  actual: number;
  tickers: ActualTickerAllocation[];
}

// A leaf with only an Actual — a bucket, outside or unclassified ticker. `actual` is absent when the
// ticker has no stored close: unknown, rendered "—", never R$ 0,00. `quantity` keeps the valuation
// rule (actual = quantity × price) visible; `stale`/`quote_date` flag an old-but-real close.
export interface ActualTickerAllocation {
  ticker: string;
  actual?: number;
  quantity?: number;
  price?: number;
  quote_date?: string;
  stale?: boolean;
}

export interface SubClassAllocation {
  sub_class: FixedIncomeSubClass;
  target?: number;
  ideal: number;
  actual: number;
  deficit: number;
  drift: number;
}

export interface TickerAllocation {
  ticker: string;
  quantity?: number;
  target: number;
  ideal: number;
  // Absent when the leaf's ticker has no close: the target is planned, the value is unknown.
  actual?: number;
  deficit?: number;
  drift?: number;
  price?: number;
  quote_date?: string;
  stale?: boolean;
}

// A held ticker with a data-quality problem: no close at all (`unpriced`) or negative custody.
export interface HeldTicker {
  ticker: string;
  quantity: number;
}

export interface Allocation {
  // Absent when no month is open: the read is month-free and carries Actual only.
  period?: string;
  capital: number;
  floor: number;
  ideal: number;
  actual: number;
  deficit: number;
  drift: number;
  // Custody inside no Strategy — outside plus unclassified; bucket units are attributed.
  unattributed: number;
  // True when at least one held ticker has no close, so `actual` covers only the priced book.
  partial?: boolean;
  // Held tickers excluded from `actual` because they have no stored close.
  unpriced?: HeldTicker[];
  // Held tickers with negative custody, flagged for repair.
  negative?: HeldTicker[];
  unclassified: UnclassifiedAllocation;
  classes: ClassAllocation[];
}

// A period's stock-sale tax read (GET /tax/{period}). The meter tracks the month's gross
// STOCK sales against the R$20k exemption; crossing it taxes the whole month's net gain at 15%.
// Average prices are the fiscal mean unit cost of every held ticker.
export interface ExemptionMeter {
  gross_sales: number;
  exemption_limit: number;
  exceeded: boolean;
  realized_gain: number;
  taxable_gain: number;
  rate: number;
  tax: number;
}

export interface TickerAveragePrice {
  ticker: string;
  quantity: number;
  average_price: number;
}

// The four tax species a listed-asset sale realizes into. A STOCK sale is SWING unless a
// same-day same-institution buy offsets it (DAY_TRADE); an FII sale is always FII; a RIGHT sale is
// its own 15% bucket under DARF 6015, outside the stock meter and the FII bucket.
export type RealizedKind = "SWING" | "DAY_TRADE" | "FII" | "RIGHTS";

// One kind's realized month result: gains and losses are positive magnitudes, `result` is
// gains − losses.
export interface RealizedResult {
  kind: RealizedKind;
  gross_sales: number;
  gains: number;
  losses: number;
  result: number;
}

// One carry bucket's movement in the month: opening balance, loss banked this month, carry consumed
// by this month's taxable gains, and the balance carried into the next month. Before a seeded
// bucket's adoption boundary the numbers are unknown (`available: false`) and render as "—".
export interface CarryBucket {
  kind: RealizedKind;
  available: boolean;
  opening_balance: number | null;
  loss_banked: number | null;
  loss_applied: number | null;
  closing_balance: number | null;
}

// An open missing-sale GAP dated in the period: its proceeds are unknown, so the month's result is
// pending. It never enters the tax arithmetic.
export interface TaxPendingGap {
  id: number;
  ticker: string;
  date: string;
  quantity: number;
}

// A ticker the catalog could not classify, held at period end, sold inside it, or both. Its sales
// are excluded from the meter rather than guessed.
export type TaxUnclassifiedStatus = "HELD" | "SOLD" | "HELD_AND_SOLD";

export interface TaxUnclassifiedTicker {
  ticker: string;
  status: TaxUnclassifiedStatus;
}

// The same-day both-sides guard: a warning only, never a day-trade tax computation.
export interface DayTradeWarning {
  ticker: string;
  institution_id: number;
  date: string;
  quantity: number;
}

// The rights row's own 15% DARF 6015 line, after its species-bound carry bucket.
export interface RightsTax {
  rate: number;
  taxable_gain: number;
  tax: number;
}

export interface StockTaxReport {
  period: string;
  meter: ExemptionMeter;
  average_prices: TickerAveragePrice[];
  realized: RealizedResult[];
  carry: CarryBucket[];
  day_trades: DayTradeWarning[];
  pending_gaps: TaxPendingGap[];
  unclassified: TaxUnclassifiedTicker[];
  /** The DARF 6015 deadline: the last business day of the following month. */
  darf_due_date: string;
  rights: RightsTax;
}

// The harvest pass (GET /tax/harvest). A pair sells a losing STOCK position on `sell.date` and
// rebuys it on the next business day, sized to the remaining R$20k headroom. `headroom` is what the
// month's meter still allows; `minimum_loss` is the gate a pair must clear.
export interface HarvestLeg {
  date: string;
  quantity: number;
  price: number;
  amount: number;
}

export interface HarvestProposal {
  ticker: string;
  strategy_id?: number;
  strategy?: string;
  quantity: number;
  average_price: number;
  price: number;
  loss: number;
  neutro: boolean;
  sell: HarvestLeg;
  rebuy: HarvestLeg;
}

/** A loss-making position the owner opted out of harvesting — reported so the choice is reversible. */
export interface HarvestIgnored {
  ticker: string;
  strategy_id?: number;
  strategy?: string;
  quantity: number;
  loss: number;
  neutro: boolean;
}

/** FIIs are report-only: 20% of an unrealized gain, zero on a loss, never a proposed pair. */
export interface FiiHarvestReport {
  ticker: string;
  quantity: number;
  price: number;
  average_price: number;
  unrealized_result: number;
  estimated_tax: number;
}

export interface HarvestPair {
  id: number;
  ticker: string;
  strategy_id?: number;
  strategy?: string;
  loss: number;
  sell: HarvestLeg;
  rebuy: HarvestLeg;
}

/** The acceptance payload — both legs are editable before the pair is stored. */
export interface HarvestPairCreation {
  ticker: string;
  strategy_id?: number;
  sell_date: string;
  sell_quantity: number;
  sell_price: number;
  rebuy_date: string;
  rebuy_quantity: number;
  rebuy_price: number;
}

export interface HarvestOptOutUpdate {
  opted_out: boolean;
}

export interface HarvestReport {
  period: string;
  headroom: number;
  minimum_loss: number;
  suggestions: HarvestProposal[];
  ignored: HarvestIgnored[];
  fii_report: FiiHarvestReport[];
  pairs: HarvestPair[];
}

// The order engine's read (GET /month/current/orders?phase=ideals|candidates|funding|full). Ideal/amount
// are R$; `target_quantity` is the whole-unit floor of a ticker slice and is absent when no quote
// prices it. Candidates aggregate a ticker's target across strategies; a targeted surplus stays a
// hold unless the funding pass sells it to cover a buy. The full phase adds the pro-rata scaling, the
// attribution bias/transfers and the RF sub-class orders.
export type OrderPlanPhase = "IDEALS" | "CANDIDATES" | "FUNDING" | "FULL";
export type OrderSide = "BUY" | "SELL" | "NEW_ENTRY" | "EXIT";

/** Why a funding SELL exists, in the cascade's source order. */
export type FundingSource = "NEUTRO" | "OUTSIDE_STRATEGY" | "SURPLUS";

export interface TickerOrderPlan {
  ticker: string;
  /** The Strategy this slice belongs to — the Attribution ledger's key. */
  strategy: string;
  target: number;
  ideal: number;
  price?: number;
  target_quantity?: number;
  /** The Edition Entry's "não operar" flag for this (strategy, ticker) slice. */
  neutro: boolean;
  /** The stored Attribution slice quantity for this (strategy, ticker). */
  attributed_quantity: number;
  /** Ideal − attributed × price, capped by custody; absent when no quote prices it. */
  deficit?: number;
}

export interface StrategyOrderPlan {
  strategy: string;
  /** Absent when the strategy has no stored share: present with a zero Ideal. */
  target?: number;
  ideal: number;
  tickers: TickerOrderPlan[];
}

/** How an RF sub-class order moves money. */
export type FixedIncomeOrderSide = "CONTRIBUTE" | "REDEEM";

export interface FixedIncomeOrder {
  sub_class: FixedIncomeSubClass;
  side: FixedIncomeOrderSide;
  /** Positive R$; the side carries the direction. */
  amount: number;
}

export interface SubClassOrderPlan {
  sub_class: FixedIncomeSubClass;
  target?: number;
  ideal: number;
  /** Present from the full phase on. */
  actual?: number;
  deficit?: number;
  orders: FixedIncomeOrder[];
}

// The class rung is a variant: equities carry strategies, fixed income carries sub-classes. The
// backend omits the list that does not apply rather than sending an always-empty one.
export interface EquitiesOrderPlan {
  asset_class: Exclude<AssetClass, "RENDA_FIXA">;
  target?: number;
  ideal: number;
  strategies: StrategyOrderPlan[];
}

export interface FixedIncomeOrderPlan {
  asset_class: Extract<AssetClass, "RENDA_FIXA">;
  target?: number;
  ideal: number;
  sub_classes: SubClassOrderPlan[];
}

export type ClassOrderPlan = EquitiesOrderPlan | FixedIncomeOrderPlan;

export interface OrderCandidate {
  ticker: string;
  side: OrderSide;
  quantity: number;
  price?: number;
  amount?: number;
  /** Ideal − position × price in R$; negative side is a surplus; absent without a quote. */
  deficit?: number;
  ideal: number;
  target_quantity: number;
  position_quantity: number;
  /** Set on a SELL the funding pass emits; null on every other candidate. */
  funding_source?: FundingSource;
}

/** The funding pass's arithmetic; present from the funding phase on, restated in scaled terms at full. */
export interface FundingSummary {
  buy_amount: number;
  sell_amount: number;
  unfunded_amount: number;
  neutro_deficit: number;
}

/** The pro-rata pass's arithmetic at the full phase; factor 1 means every buy was funded. */
export interface ProRataSummary {
  original_buy_amount: number;
  factor: number;
  buy_amount: number;
  unfunded_amount: number;
}

/** A held ticker no Target names; held for attention, never auto-exited. */
export interface OutsideStrategyHolding {
  ticker: string;
  quantity: number;
  price?: number;
  amount?: number;
  /** The full-position manual EXIT default, floored to whole units. */
  suggested_exit_quantity: number;
}

/** A held ticker the catalog has not classified — a data-quality state, never an outside holding. */
export interface UnclassifiedHolding {
  ticker: string;
  quantity: number;
  price?: number;
  amount?: number;
}

export type AttributionSide = "ALLOCATE" | "DEALLOCATE";

/** A suggested change to the Attribution ledger caused by a buy or a sell. */
export interface AttributionMove {
  ticker: string;
  strategy: string;
  side: AttributionSide;
  quantity: number;
}

/** A bookkeeping move between two slices of the same ticker — no tax effect, no custody movement. */
export interface AttributionTransfer {
  ticker: string;
  from_strategy: string;
  to_strategy: string;
  quantity: number;
  price?: number;
  amount?: number;
}

export interface OrderPlan {
  period: string;
  phase: OrderPlanPhase;
  capital: number;
  floor: number;
  investable_capital: number;
  classes: ClassOrderPlan[];
  candidates: OrderCandidate[];
  funding?: FundingSummary;
  outside_strategy: OutsideStrategyHolding[];
  unclassified: UnclassifiedHolding[];
  /** Present from the full phase on. */
  pro_rata?: ProRataSummary;
  attribution: AttributionMove[];
  transfers: AttributionTransfer[];
}

// A strategy report's analyst recommendation — the English key the backend serialises.
export type Rating = "BUY" | "NEUTRAL" | "SELL" | "RESTRICTED";

// The currency an Edition Entry's target price is quoted in. Null reads as BRL, the reports' default.
export type TargetCurrency = "BRL" | "USD";

export type EditionStatus = "STAGED" | "ACTIVE";

// A Strategy is either report-driven (fed by an Edition, planned through Targets) or manual — the
// legacy bucket, one per Asset Class, with no Edition and no Targets.
export type StrategyKind = "REPORT_DRIVEN" | "MANUAL";

// The latest Edition reduced to a catalog row: no entries and no diff, so the strategy list stays
// one read. `status` drives the staged badge.
export interface EditionSummary {
  id: number;
  reference_month: string;
  status: EditionStatus;
}

export interface Strategy {
  id: number;
  name: string;
  asset_class: AssetClass;
  kind: StrategyKind;
  // Only the catalog read (GET /strategies) carries it; a strategy with no edition omits it.
  latest_edition?: EditionSummary;
}

export interface StrategyCreation {
  name: string;
  asset_class: AssetClass;
  kind: StrategyKind;
}

// A Strategy's attributed holdings, priced at the current quote — the read behind the read-only
// manual Strategy detail. `share` is the slice's percentage of the bucket total.
export interface StrategyHolding {
  ticker: string;
  quantity: number;
  value: number;
  share: number;
}

export interface StrategyHoldings {
  strategy_id: number;
  strategy_name: string;
  total_value: number;
  holdings: StrategyHolding[];
}

export interface EditionEntry {
  ticker: string;
  weight: number;
  rating?: Rating;
  target_price?: number;
  target_currency?: TargetCurrency;
  do_not_trade: boolean;
}

export interface DiffWeight {
  ticker: string;
  weight: number;
}

export interface DiffChange {
  ticker: string;
  weight_before: number;
  weight_after: number;
  rating_before?: Rating;
  rating_after?: Rating;
}

export interface EditionDiff {
  entered: DiffWeight[];
  exited: DiffWeight[];
  changed: DiffChange[];
}

export interface Edition {
  id: number;
  strategy_id: number;
  reference_month: string;
  status: EditionStatus;
  diff_from_previous?: EditionDiff;
  entries: EditionEntry[];
}

// The POST /strategies/{id}/editions/import response: the layout parser that read the report (the
// reference prototype's "Parser" column) beside the staged edition it produced.
export interface EditionImport {
  parser: string;
  edition: Edition;
}

export interface EditionActivation {
  reference_month: string;
  entries: EditionEntry[];
}

// Proventos (Income): a listed asset's cash payment and its lifecycle stage. `tax_nature` is what
// separates income from corporate-action cash; `provenance` is the record's origin. Amounts arrive
// exactly as the B3 export gives them — gross and net stored, retained derived as gross − net.
export type IncomeType = "DIVIDEND" | "JCP" | "FUND_INCOME";
export type IncomeStatus = "ANNOUNCED" | "PAYABLE" | "RECEIVED" | "RECONCILED";
export type TaxNature = "INCOME" | "COST_REDUCTION" | "RETURN_OF_CAPITAL" | "OTHER";
export type Provenance = "B3" | "BRAPI" | "XP" | "KINVO" | "MANUAL";

export interface Income {
  id: number;
  ticker: string;
  date: string;
  type: IncomeType;
  gross_amount: number;
  retained_amount: number;
  net_amount: number;
  tax_nature: TaxNature;
  provenance: Provenance;
  status: IncomeStatus;
  // True when the amount came from brapi's split-adjusted `rate` rather than the paid `rawRate`.
  estimated: boolean;
}

/** The additive GET /income filters: an absent field is no narrowing. */
export interface IncomeQuery {
  from?: string;
  to?: string;
  ticker?: string;
  status?: IncomeStatus;
}

// Eventos corporativos: a holder-neutral event template plus the engine's decision. `ratio` keeps
// the event's own direction — DESDOBRAMENTO multiplies the quantity by it, GRUPAMENTO divides — and
// the amounts stay null on kinds that do not carry them. NEEDS_REVIEW is the review queue.
export type CorporateActionKind =
  | "SPLIT"
  | "REVERSE_SPLIT"
  | "BONUS_SHARES"
  | "TICKER_CHANGE"
  | "RIGHTS_ISSUE"
  | "RIGHTS_ASSIGNMENT"
  | "RIGHTS_ALLOTMENT"
  | "INCORPORATION"
  | "CONVERSION"
  | "MERGER"
  | "SPIN_OFF"
  | "CAPITAL_RETURN"
  | "AMORTIZATION"
  | "CASH_BONUS"
  | "CREDIT"
  | "OTHER";
export type CorporateActionStatus = "APPLIED" | "NEEDS_REVIEW";
// BRAPI is the paid one-off sync; DERIVED is the engine's own zero-cost rights allotment, derived
// from a sale with no receipt, which a real allotment retires.
export type CorporateActionSource = "B3_MOVEMENTS" | "BRAPI" | "DERIVED";

export interface CorporateAction {
  id: number;
  ticker: string;
  kind: CorporateActionKind;
  // Absent only on a parked brapi event that carried no ex-date; an applied event always has one.
  ex_date?: string;
  approval_date?: string;
  ratio?: number;
  declared_value_per_share?: number;
  target_ticker?: string;
  // The holder's computed grant of a RIGHTS_ALLOTMENT, the units a CONVERSION row grants, or the
  // units a same-ticker CREDIT adds; absent on every other kind.
  granted_quantity?: number;
  // The id linking one multi-outcome CONVERSION's rows (survivor + redeemable outcomes); absent on
  // every single-row event.
  conversion_group?: string;
  // Derived on read for the review queue: `SUSPECTED_CONVERSION` on a restatement (`Atualização`)
  // with no quantity, or `QUANTITY_CREDIT_OR_CONVERSION` when it carries a grant.
  review_reason?: string;
  source: CorporateActionSource;
  process_number?: string;
  raw_type?: string;
  ordinal: number;
  file_hash?: string;
  status: CorporateActionStatus;
  // Derived on read from `status`; the API serialises it beside the stored fields.
  is_applied: boolean;
}

// The POST /corporate-actions/resettle-renames report: the parked renames the one-off heal promoted
// to applied and the ones still parked because they name no target (only the owner can clear those).
export interface RenameResettleResult {
  healed: number;
  remaining: number;
}

// One redeemable leg the owner supplies when promoting a restatement to a conversion: the code it
// credits and the units it grants.
export interface ConversionOutcomeInput {
  ticker: string;
  granted_quantity: number;
}

// The POST /corporate-actions/{id}/resolve body: the template data the B3 export did not carry. A
// field left out keeps the stored value, and an empty body acknowledges a kind the engine cannot
// compute on its own — either way the event joins the applied history. A quantity-bearing
// `Atualização` instead sets `apply_as_credit` to apply its grant on the same ticker (an optional
// `declared_value_per_share` is the paid subscription cost), or supplies `target_ticker` to promote
// it to a conversion — it cannot be acknowledged with no decision.
export interface CorporateActionResolution {
  // The ex-date a brapi event lacked; a dated event keeps its stored date.
  ex_date?: string;
  ratio?: number;
  declared_value_per_share?: number;
  // The source ticker a conversion converted from (also the "origin code" of an incorporation).
  target_ticker?: string;
  // The redeemable legs of a conversion; when omitted the engine uses the same-file restatement
  // siblings on the same ex-date.
  outcomes?: ConversionOutcomeInput[];
  // Apply a quantity-bearing restatement as a same-ticker credit instead of a conversion.
  apply_as_credit?: boolean;
}

// The POST /corporate-actions/sync report: what the one-off brapi run fetched, applied, parked and
// failed, with the window it covered. The raw payload stays in the backend audit.
export interface BrapiSyncReport {
  id: number;
  started_at: string;
  as_of: string;
  window_from: string;
  window_to: string;
  ticker_count: number;
  fetched: number;
  applied: number;
  parked: number;
  income: number;
  failed_tickers: string[];
}

// The POST /corporate-actions/import response: how many rows each destination absorbed and the
// corporate-action rows the log now holds. `trade_import` is the import the file's trade rows
// staged or matched (absent when the file carried no trades), and `reuploaded` says its hash was
// already known — enough to explain an all-zero repeat instead of showing a silent zero summary.
export interface MovementsImportResult {
  trades: number;
  incomes: number;
  corporate_actions: CorporateAction[];
  trade_import?: Import;
  reuploaded: boolean;
}

// Ordens: the persisted month plan. A suggested order's lifecycle is the server's match against the
// month's trade ledger (suggested → executed → imported); the frontend only renders the state.
export type SuggestedOrderStatus = "SUGGESTED" | "EXECUTED" | "IMPORTED";
export type TransferStatus = "PENDING" | "APPROVED" | "REJECTED";

export interface SuggestedOrder {
  id: number;
  ticker: string;
  side: OrderSide;
  quantity: number;
  suggested_price?: number;
  executed_quantity: number;
  status: SuggestedOrderStatus;
  matched_trade_id?: number;
}

// An Attribution Transfer proposal: bookkeeping only, sized in whole units at the ticker's quote.
export interface TransferProposal {
  id: number;
  ticker: string;
  from_strategy_id: number;
  from_strategy: string;
  to_strategy_id: number;
  to_strategy: string;
  quantity: number;
  amount?: number;
  auto_approved: boolean;
  status: TransferStatus;
}

export interface UnplannedTrade {
  id: number;
  ticker: string;
  side: TradeSide;
  quantity: number;
}

export interface OrderList {
  period: string;
  orders: SuggestedOrder[];
  transfers: TransferProposal[];
  unplanned_trades: UnplannedTrade[];
}

export interface OrderMatchUpdate {
  trade_id?: number | null;
}

// The monthly close (POST /month/current/close): the immutable snapshot of the month the ritual
// locked. The holdings and attributions are frozen at close time, the class totals are the
// allocation's class rungs, and the tax block is the carry roll plus the exemption meter's finals.
export interface HoldingSnapshot {
  ticker: string;
  quantity: number;
  average_price: number;
}

export interface AttributionSnapshot {
  ticker: string;
  strategy_id: number;
  strategy: string;
  quantity: number;
}

export interface ClassTotalSnapshot {
  asset_class: AssetClass;
  target?: number;
  ideal: number;
  actual: number;
  deficit: number;
  drift: number;
  unattributed: number;
}

// One Strategy's frozen slice at the close, the manual bucket included. The identity is frozen
// beside the value so a later rename or kind change cannot rewrite a closed month; `flow` is the
// month's netted bookkeeping flow, valued at the same close.
export interface StrategySliceSnapshot {
  strategy_id: number;
  strategy: string;
  kind: StrategyKind;
  value_end: number;
  flow: number;
}

export interface IncomeTotals {
  gross: number;
  retained: number;
  net: number;
}

export interface TickerIncomeSnapshot {
  ticker: string;
  net: number;
}

export interface OrdersSnapshot {
  orders: SuggestedOrder[];
  transfers: TransferProposal[];
  unplanned_trades: UnplannedTrade[];
}

export interface TaxCloseSnapshot {
  carry: CarryBucket[];
  meter: ExemptionMeter;
}

export interface CloseState {
  period: string;
  capital: number;
  floor: number;
  aportes: number;
  caixa: number;
  holdings: HoldingSnapshot[];
  attributions: AttributionSnapshot[];
  classes: ClassTotalSnapshot[];
  strategies?: StrategySliceSnapshot[];
  income: IncomeTotals;
  income_by_ticker?: TickerIncomeSnapshot[];
  orders: OrdersSnapshot;
  tax: TaxCloseSnapshot;
}

export interface Snapshot {
  id: number;
  month_id: number;
  state: CloseState;
  created_at: string;
}

// The 409 body a blocked close returns: the canonical error fields plus the undecided proposals, so
// the caller can approve or reject them by id before retrying the close.
export interface PendingTransfer {
  id: number;
  ticker: string;
  from_strategy: string;
  to_strategy: string;
  quantity: number;
  amount?: number;
}

export interface PendingTransfersError {
  error: string;
  message: string;
  detail: string;
  pending_transfers: PendingTransfer[];
}

// Performance (GET /months/{id}/performance, GET /performance/series). The decomposition is the
// month's return after net aportes and net income; the benchmark is the target-weighted blend of the
// policy's class benchmarks (IBOV for Ações/FIIs, CDI for RF Pós/Pré, IPCA for RF Inflação). Null
// fields are omitted by the backend.
export type BenchmarkIndex = "CDI" | "IPCA" | "IBOV";

export interface PerformanceDecomposition {
  value_start?: number;
  value_end: number;
  net_aportes: number;
  net_income: number;
  // A strategy slice's bookkeeping attribution change valued at the close; the return nets it out.
  flow?: number;
  return_percentage?: number;
}

export interface BenchmarkContribution {
  label: string;
  target: number;
  benchmark?: BenchmarkIndex;
  return_percentage?: number;
}

export interface BenchmarkBlend {
  return_percentage?: number;
  contributions: BenchmarkContribution[];
}

// One Strategy's realised return for the month, the Manual Strategy (bucket) included. There is no
// plan-vs-actual comparison here; the slice is measured on its own attributed units.
export interface StrategyPerformance {
  strategy_id: number;
  strategy: string;
  kind: StrategyKind;
  decomposition: PerformanceDecomposition;
}

export interface ClassPerformance {
  asset_class: AssetClass;
  decomposition: PerformanceDecomposition;
  benchmark_return?: number;
  // The class line equals its slices plus the read-only outside row.
  strategies?: StrategyPerformance[];
  outside?: PerformanceDecomposition;
}

export interface TickerPerformance {
  ticker: string;
  asset_class?: AssetClass;
  decomposition: PerformanceDecomposition;
  benchmark_return?: number;
}

export interface MonthPerformance {
  month_id: number;
  period: string;
  decomposition: PerformanceDecomposition;
  xirr?: number;
  benchmark: BenchmarkBlend;
  classes: ClassPerformance[];
  tickers: TickerPerformance[];
}

// Which era a series point belongs to: the pre-planning months computed from the live ledger
// (`computed`), or the months replayed from their immutable Snapshot (`snapshot`).
export type PerformanceSource = "computed" | "snapshot";

export interface PeriodPerformance {
  period: string;
  source: PerformanceSource;
  decomposition: PerformanceDecomposition;
  xirr?: number;
  benchmark_return?: number;
  // Each policy index's own return for the period, so the history can overlay CDI/IPCA/IBOV beside
  // the blended benchmark. Absent returns are omitted by the backend.
  benchmarks?: PeriodBenchmark[];
  // Each class's frozen value at the close, plus the previous close when the series has one.
  classes?: PeriodClass[];
  // Each Strategy's frozen slice at the close, the bucket included. Computed months carry none.
  strategies?: PeriodStrategy[];
  // A computed month excludes at least one held ticker with no close.
  partial?: boolean;
}

// One policy index's return in a period; absent when the SGS series could not price it.
export interface PeriodBenchmark {
  index: BenchmarkIndex;
  return_percentage?: number;
}

export interface PeriodClass {
  asset_class: AssetClass;
  value_end: number;
}

// One Strategy's frozen value at the month's close; the identity is frozen with it.
export interface PeriodStrategy {
  strategy_id: number;
  strategy: string;
  kind: StrategyKind;
  value_end: number;
  flow: number;
}

export interface PerformanceSeries {
  months: PeriodPerformance[];
  // The Snapshot era's annualized return; absent before the first close.
  xirr?: number;
  // The computed pre-planning era's annualized return, never blended with `xirr`.
  computed_xirr?: number;
  // True only when the trade ledger itself has no row.
  ledger_empty?: boolean;
}

// The stored benchmark series' freshness (GET /benchmarks) and the data panel's manual re-check
// (POST /benchmarks/refresh). `last_fetched_at` is absent when the index was never fetched.
export interface BenchmarkStatusReport {
  indexes: BenchmarkStatus[];
}

export interface BenchmarkStatus {
  index: BenchmarkIndex;
  last_fetched_at?: string;
}

// History backfill (POST /history/backfill) and its GAP records (GET /gaps). A GAP is an unexplained
// custody delta: an upward one is a missing buy priced at the market close, a downward one a missing
// sale whose proceeds (and therefore realized result) stay pending until replaced.
export type GapStatus = "OPEN" | "REPLACED";

export interface Gap {
  id: number;
  ticker: string;
  date: string;
  quantity: number;
  unit_price?: number;
  status: GapStatus;
  // The highest trade/corporate-action id the ledger held when the gap was created: only a newer
  // record can fill it. Internal bookkeeping, but part of the wire shape.
  trade_watermark: number;
  action_watermark: number;
  // A missing sale with no price yet; the backend serializes it only on that variant.
  realized_pending?: boolean;
}

export interface GapPriceUpdate {
  unit_price: number;
}

export interface OpeningSeedCreation {
  ticker: string;
  quantity: number;
  unit_price: number;
  date: string;
  venue?: string;
}

export interface BackfillReport {
  absorbed_seeds: number;
  adjusted_seeds: number;
  gaps_created: number;
  gaps_replaced: number;
  positions_reprojected: number;
}

// One-off benchmark backfill (POST /benchmarks/backfill?from=YYYY-MM-DD), a curl/runbook action with
// no UI: one row per index and the stored point count the window now holds.
export interface BenchmarkBackfillReport {
  indexes: BenchmarkBackfillEntry[];
}

export interface BenchmarkBackfillEntry {
  index: BenchmarkIndex;
  from: string;
  to: string;
  points: number;
}

// GET /portfolio/status — the landing's single aggregate read. It is the portfolio's standing
// status, not a screen: the status strip, the month line, the data-state panel and the attention
// queue all read this one route. Every field is typed (numbers, ids, enum kinds); the frontend
// owns every sentence.
export type MonthActionKind =
  | "OPEN_MONTH"
  | "SET_CAPITAL"
  | "SET_TARGETS"
  | "REFRESH_PLAN"
  | "IMPORT_STATEMENT"
  | "DECIDE_TRANSFER"
  | "CLOSE_MONTH";

export type StatusRefType =
  | "PORTFOLIO"
  | "MONTH"
  | "TRANSFER"
  | "IMPORT"
  | "EDITION"
  | "CORPORATE_ACTION"
  | "GAP"
  | "QUOTE"
  | "TICKER"
  | "INCOME";

export type AttentionKind =
  | "PENDING_TRANSFER"
  | "STAGED_IMPORT"
  | "STAGED_EDITION"
  | "CORPORATE_ACTION_REVIEW"
  | "UNCLASSIFIED_TICKER"
  | "OPEN_GAP"
  | "STALE_QUOTE";

export type AttentionObject = "MONTH" | "IMPORT" | "STRATEGY" | "CORPORATE_ACTION" | "ASSET";

export type AttentionSeverity = "ACTION" | "WATCH";

export interface MonthRef {
  id: number;
  period: string;
}

export interface StatusRef {
  type: StatusRefType;
  id?: number;
  ticker?: string;
}

/** The first unfinished of the six plan steps, with the object it acts on. */
export interface MonthNextAction {
  kind: MonthActionKind;
  ref: StatusRef;
}

export interface MonthBlock {
  open: boolean;
  steps_done: number;
  steps_total: number;
  suggested_orders: number;
  pending_transfers: number;
  next_action?: MonthNextAction;
}

export interface StaleQuote {
  ticker: string;
  date: string;
  close: number;
  days_old: number;
}

export interface SnapshotRef {
  month_id: number;
  period: string;
  created_at: string;
}

/** One finding the owner acts on (ACTION) or watches (WATCH); `params` are its sentence's numbers. */
export interface AttentionItem {
  kind: AttentionKind;
  object: AttentionObject;
  severity: AttentionSeverity;
  ref: StatusRef;
  params: Record<string, number>;
}

export interface PortfolioDataBlock {
  quotes_as_of?: string;
  stale_quotes: StaleQuote[];
  open_gaps: number;
  last_snapshot?: SnapshotRef;
}

export interface PortfolioStatus {
  as_of: string;
  open_month?: MonthRef;
  last_close?: MonthRef;
  capital: number;
  invested: number;
  uninvested_balance?: number;
  deficit: number;
  drift: number;
  month: MonthBlock;
  data: PortfolioDataBlock;
  attention: AttentionItem[];
}
