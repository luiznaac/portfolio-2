// Pure Eventos corporativos helpers — no React imports here (see AGENTS.md). The page stays a thin
// renderer: the pt-BR labels, the one-line detail and the review split are computed and tested here.

import type {
  BrapiSyncReport,
  CorporateAction,
  CorporateActionKind,
  CorporateActionResolution,
  CorporateActionSource,
  CorporateActionStatus,
} from "../api/types.ts";
import { formatCurrency, formatNumber } from "./format.ts";

const KIND_LABELS: Record<CorporateActionKind, string> = {
  SPLIT: "Desdobramento",
  REVERSE_SPLIT: "Grupamento",
  BONUS_SHARES: "Bonificação em ações",
  TICKER_CHANGE: "Troca de código",
  RIGHTS_ISSUE: "Subscrição",
  RIGHTS_ASSIGNMENT: "Cessão",
  RIGHTS_ALLOTMENT: "Provisão de direitos",
  INCORPORATION: "Incorporação",
  CONVERSION: "Conversão de classe",
  MERGER: "Fusão",
  SPIN_OFF: "Cisão",
  CAPITAL_RETURN: "Restituição",
  AMORTIZATION: "Amortização",
  CASH_BONUS: "Bonificação em dinheiro",
  CREDIT: "Crédito de cotas",
  OTHER: "Outro",
};

const STATUS_LABELS: Record<CorporateActionStatus, string> = {
  APPLIED: "Aplicado",
  NEEDS_REVIEW: "Revisar",
};

// Where an event came from: the B3 Movimentações export, the one-off brapi sync, or the engine's
// own derived rights allotment. The page shows the BRAPI badge on a synced row so the paid feed's
// provenance is visible beside the export's, and names the derived fallback in the history.
const SOURCE_LABELS: Record<CorporateActionSource, string> = {
  B3_MOVEMENTS: "B3 · Movimentações",
  BRAPI: "BRAPI",
  DERIVED: "Derivado",
};

export function corporateActionSourceLabel(source: CorporateActionSource): string {
  return SOURCE_LABELS[source];
}

export function corporateActionKindLabel(kind: CorporateActionKind): string {
  return KIND_LABELS[kind];
}

export function corporateActionStatusLabel(status: CorporateActionStatus): string {
  return STATUS_LABELS[status];
}

// The one-line explanation of what the event did: the factor for a quantity event, the cash per
// share for a cash-only one, the new code for a remap, and the export's own label for a row that is
// waiting for a human.
export function corporateActionDetail(action: CorporateAction): string {
  switch (action.kind) {
    case "SPLIT":
      return action.ratio ? `×${formatNumber(action.ratio)}` : "fator ausente";
    case "REVERSE_SPLIT":
      return action.ratio ? `÷${formatNumber(action.ratio)}` : "fator ausente";
    case "BONUS_SHARES":
      return action.ratio ? `×${formatNumber(1 + action.ratio)}` : "fator ausente";
    case "CAPITAL_RETURN":
    case "AMORTIZATION":
    case "CASH_BONUS":
      return action.declared_value_per_share
        ? `${formatCurrency(action.declared_value_per_share)}/ação`
        : "valor ausente";
    case "TICKER_CHANGE":
      return action.target_ticker ? `→ ${action.target_ticker}` : "código ausente";
    case "INCORPORATION":
      // The row is the surviving ticker; `target_ticker` is the source code the owner supplied.
      if (action.granted_quantity !== undefined) {
        const source = action.target_ticker ? ` de ${action.target_ticker}` : "";
        return `+${formatNumber(action.granted_quantity)} un${source}`;
      }
      return action.target_ticker ? `de ${action.target_ticker}` : "origem ausente";
    case "CONVERSION": {
      // The row credits this leg from the source; the survivor and each redeemable outcome are one
      // linked conversion, so the detail names the grant and the code it converted from.
      const source = action.target_ticker ? ` de ${action.target_ticker}` : "";
      return action.granted_quantity !== undefined
        ? `+${formatNumber(action.granted_quantity)} un${source}`
        : `conversão${source}`;
    }
    case "RIGHTS_ALLOTMENT":
      // The row's ticker is the rights paper. A real allotment names the underlying and factor; the
      // derived fallback has neither, so it states the granted units it stood in for.
      if (action.target_ticker) {
        return `${action.target_ticker}${action.ratio ? ` ×${formatNumber(action.ratio)}` : ""}`;
      }
      return action.granted_quantity !== undefined
        ? `+${formatNumber(action.granted_quantity)} un`
        : "origem ausente";
    case "CREDIT":
      // A same-ticker grant: the credited units, and the paid subscription cost when one was recorded.
      return action.granted_quantity !== undefined
        ? `+${formatNumber(action.granted_quantity)} un${
            action.declared_value_per_share
              ? ` · ${formatCurrency(action.declared_value_per_share)}/cota`
              : ""
          }`
        : "cotas ausentes";
    default:
      return action.raw_type ?? "—";
  }
}

export interface CorporateActionRow {
  key: number;
  date: string;
  ticker: string;
  kindLabel: string;
  detail: string;
  status: CorporateActionStatus;
  statusLabel: string;
  isReview: boolean;
  source: string;
  sourceLabel: string;
  isBrapi: boolean;
}

export function corporateActionRows(actions: CorporateAction[]): CorporateActionRow[] {
  return actions.map((action) => ({
    key: action.id,
    date: action.ex_date ?? "—",
    ticker: action.ticker,
    kindLabel: corporateActionKindLabel(action.kind),
    detail: corporateActionDetail(action),
    status: action.status,
    // A manual kind the owner acknowledged is settled without the engine's math, so the history
    // says "Tratado" instead of claiming an application that never ran.
    statusLabel:
      action.status === "APPLIED" && isManualReview(action)
        ? "Tratado"
        : corporateActionStatusLabel(action.status),
    isReview: action.status === "NEEDS_REVIEW",
    // The derived allotment is the engine's own fallback, so the history names it instead of a
    // provenance column the export never carried.
    source:
      action.source === "DERIVED"
        ? corporateActionSourceLabel(action.source)
        : (action.process_number ?? action.raw_type ?? "—"),
    sourceLabel: corporateActionSourceLabel(action.source),
    isBrapi: action.source === "BRAPI",
  }));
}

// The review queue is the subset of the log the engine refused to apply on its own.
export function reviewQueue(actions: CorporateAction[]): CorporateAction[] {
  return actions.filter((action) => action.status === "NEEDS_REVIEW");
}

// The applied history is everything the engine settled or the owner acknowledged; it is the log
// beside the queue.
export function appliedHistory(actions: CorporateAction[]): CorporateAction[] {
  return actions.filter((action) => action.status === "APPLIED");
}

// The template fields the resolve form offers for a parked event. A manual kind offers none — its
// decision is the acknowledgement itself.
export type ResolutionField = "ex_date" | "ratio" | "declared_value_per_share" | "target_ticker";

export const RESOLUTION_FIELD_LABELS: Record<ResolutionField, string> = {
  ex_date: "Data ex",
  ratio: "Fator",
  declared_value_per_share: "Valor por ação",
  target_ticker: "Novo código",
};

// The `target_ticker` field names the other code: the new code of a rename, but the source code an
// incorporation converted from, so its label is the event's, not the field's.
export function resolutionFieldLabel(action: CorporateAction, field: ResolutionField): string {
  if (field === "declared_value_per_share" && isCreditCandidate(action)) {
    return "Custo por cota (opcional)";
  }
  if (
    field === "target_ticker" &&
    (action.kind === "INCORPORATION" ||
      action.kind === "CONVERSION" ||
      isSuspectedConversion(action))
  ) {
    return "Código de origem";
  }
  return RESOLUTION_FIELD_LABELS[field];
}

// One table for every kind: whether the engine can apply it at all (mirrors the backend's
// requiresReview) and which missing columns the resolve form asks for. A new kind is one row here,
// so the manual set, the form and the reason text cannot drift apart.
interface KindRule {
  manual: boolean;
  fields: ResolutionField[];
  // A bonus's declared capitalized value may legitimately be zero (a reserve-funded bonus, whose
  // granted shares carry no cost); every other amount the form asks for must be positive.
  allowZeroValue?: boolean;
}

const KIND_RULES: Record<CorporateActionKind, KindRule> = {
  SPLIT: { manual: false, fields: ["ratio"] },
  REVERSE_SPLIT: { manual: false, fields: ["ratio"] },
  BONUS_SHARES: {
    manual: false,
    fields: ["ratio", "declared_value_per_share"],
    allowZeroValue: true,
  },
  TICKER_CHANGE: { manual: false, fields: ["target_ticker"] },
  CAPITAL_RETURN: { manual: false, fields: ["declared_value_per_share"] },
  AMORTIZATION: { manual: false, fields: ["declared_value_per_share"] },
  CASH_BONUS: { manual: false, fields: ["declared_value_per_share"] },
  RIGHTS_ISSUE: { manual: true, fields: [] },
  RIGHTS_ASSIGNMENT: { manual: true, fields: [] },
  RIGHTS_ALLOTMENT: { manual: false, fields: ["ratio", "target_ticker"] },
  // An incorporation credits the surviving ticker the row names; the owner supplies the source code
  // it converted from, and the engine derives the ratio.
  INCORPORATION: { manual: false, fields: ["target_ticker"] },
  // A conversion row also names only the code it credits; the owner supplies the source, and the
  // engine carries the cost across the survivor and each redeemable outcome.
  CONVERSION: { manual: false, fields: ["target_ticker"] },
  MERGER: { manual: true, fields: [] },
  SPIN_OFF: { manual: true, fields: [] },
  // A same-ticker quantity credit is applied by the backend once resolved; it is never used as a
  // parked input kind here.
  CREDIT: { manual: false, fields: [], allowZeroValue: true },
  OTHER: { manual: true, fields: [] },
};

// The export's `Atualização` label, normalized; the only line a restatement leaves.
function isRestatementLabel(action: CorporateAction): boolean {
  if (action.kind !== "OTHER") return false;
  const label = (action.raw_type ?? "")
    .normalize("NFD")
    .replace(/\p{M}+/gu, "")
    .trim()
    .toUpperCase();
  return label === "ATUALIZACAO";
}

// A restatement that carries a positive quantity is a real quantity movement (a subscription or
// bonificação credit, or a conversion survivor), not a bare rename signal. Resolving it credits the
// same code by default; the owner can still choose a conversion origin.
export function isCreditCandidate(action: CorporateAction): boolean {
  return isRestatementLabel(action) && (action.granted_quantity ?? 0) > 0;
}

// An unclassified restatement (`Atualização`) is the only signal of a class conversion whose source
// the export omitted. Without a quantity it is a rename/conversion ask, not a credit.
export function isSuspectedConversion(action: CorporateAction): boolean {
  return isRestatementLabel(action);
}

export type ResolutionMode = "credit" | "conversion";

// A quantity-bearing restatement opens on the credit path; every other parked row has a single mode.
export function defaultResolutionMode(action: CorporateAction): ResolutionMode {
  return isCreditCandidate(action) ? "credit" : "conversion";
}

// The one predicate the form, the readiness check and the payload share: the owner chose to credit
// this quantity-bearing restatement rather than convert it.
export function isCreditMode(action: CorporateAction, mode: ResolutionMode): boolean {
  return isCreditCandidate(action) && mode === "credit";
}

export function isManualReview(action: CorporateAction): boolean {
  if (isSuspectedConversion(action)) return false;
  return KIND_RULES[action.kind].manual;
}

// An event the source never dated cannot be applied until the owner supplies the day, so the form
// asks for it before the kind's own missing columns. A quantity-bearing restatement opens on the
// credit path (an optional paid cost); switching it to conversion asks for the origin code.
export function resolutionFields(
  action: CorporateAction,
  mode: ResolutionMode = defaultResolutionMode(action),
): ResolutionField[] {
  const fields: ResolutionField[] = isCreditMode(action, mode)
    ? ["declared_value_per_share"]
    : isSuspectedConversion(action)
      ? ["target_ticker"]
      : KIND_RULES[action.kind].fields;
  return action.ex_date === undefined ? ["ex_date", ...fields] : fields;
}

// A parked column is unusable when absent or non-positive — except a bonus's declared capitalized
// value, where zero is the right answer for a reserve-funded bonus and only an absent value parks it.
function isNonPositive(value: number | undefined): boolean {
  return value === undefined || value <= 0;
}

// The relaxed test for a zero-cost bonus's declared value: zero is present, a negative is not.
function isZeroOrPositive(value: number | undefined): boolean {
  return value !== undefined && value >= 0;
}

// A ticker change carrying its new code was parked because the source ticker is absent from the
// catalog; the row has to point at the repair before its resolve can land.
export function catalogBlocked(action: CorporateAction): boolean {
  return action.kind === "TICKER_CHANGE" && action.target_ticker !== undefined;
}

// Why the engine parked the event, in the owner's words — enough context to decide what to supply.
export function reviewReason(action: CorporateAction): string {
  if (isCreditCandidate(action)) {
    const units =
      action.granted_quantity !== undefined
        ? ` de ${formatNumber(action.granted_quantity)} cotas`
        : "";
    return `Crédito de cotas${units}: aplique como crédito no mesmo código (informe o custo por cota se foi subscrição paga) ou troque para conversão e informe o código de origem.`;
  }
  if (action.review_reason === "SUSPECTED_CONVERSION" || isSuspectedConversion(action)) {
    return "Possível conversão: a atualização aparece sob um código novo sem histórico. Informe o código de origem (o ticker convertido) para aplicar a conversão.";
  }
  const rule = KIND_RULES[action.kind];
  if (rule.manual) {
    return `Sem efeito automático: o motor não aplica ${corporateActionKindLabel(action.kind)} sozinho.`;
  }
  if (action.ex_date === undefined) {
    return "O evento não trouxe a data ex; informe-a para aplicar.";
  }
  if (action.kind === "TICKER_CHANGE") {
    return action.target_ticker
      ? "O ticker de origem não está no catálogo; atualize o catálogo em Ativos · Posições e aplique."
      : "A exportação não trouxe o novo código.";
  }
  if (action.kind === "INCORPORATION" || action.kind === "CONVERSION") {
    return "A exportação nomeia só o código sobrevivente; informe o código de origem (o ticker convertido).";
  }
  const factorMissing = rule.fields.includes("ratio") && isNonPositive(action.ratio);
  const valueMissing =
    rule.fields.includes("declared_value_per_share") &&
    (rule.allowZeroValue === true
      ? !isZeroOrPositive(action.declared_value_per_share)
      : isNonPositive(action.declared_value_per_share));
  if (factorMissing && valueMissing) return "A exportação não trouxe o fator e o valor por ação.";
  if (factorMissing) return "A exportação não trouxe o fator.";
  if (valueMissing) return "A exportação não trouxe o valor por ação.";
  return "A exportação não trouxe os dados do evento.";
}

export type ResolutionDraft = Partial<Record<ResolutionField, string>>;

// The form opens with whatever the export already brought, so only the missing column is typed — a
// bonus shares row that has its factor keeps it while the owner supplies the per-share value.
export function initialDraft(action: CorporateAction): ResolutionDraft {
  const draft: ResolutionDraft = {};
  if (action.ratio !== undefined) draft.ratio = String(action.ratio);
  // A credit's per-unit cost is a decision, not an export value: leave it blank so a free credit is
  // the default rather than silently booking the export's statement value as a subscription cost.
  if (action.declared_value_per_share !== undefined && !isCreditCandidate(action)) {
    draft.declared_value_per_share = String(action.declared_value_per_share);
  }
  if (action.target_ticker !== undefined) draft.target_ticker = action.target_ticker;
  return draft;
}

// A Brazilian decimal comma is the owner's natural input; the wire body is a plain number.
function parseAmount(raw: string | undefined): number {
  const value = (raw ?? "").trim().replace(",", ".");
  return value === "" ? Number.NaN : Number(value);
}

export function resolutionReady(
  action: CorporateAction,
  draft: ResolutionDraft,
  mode: ResolutionMode = defaultResolutionMode(action),
): boolean {
  const rule = KIND_RULES[action.kind];
  return resolutionFields(action, mode).every((field) => {
    if (field === "target_ticker") return (draft[field] ?? "").trim().length > 0;
    if (field === "ex_date") return /^\d{4}-\d{2}-\d{2}$/.test((draft[field] ?? "").trim());
    // A credit's per-unit cost is optional: blank applies a free credit, a provided zero is also
    // free, a provided positive becomes the paid basis.
    if (isCreditMode(action, mode) && field === "declared_value_per_share") {
      const raw = (draft[field] ?? "").trim();
      if (raw === "") return true;
      const cost = parseAmount(raw);
      return Number.isFinite(cost) && cost >= 0;
    }
    const amount = parseAmount(draft[field]);
    if (!Number.isFinite(amount)) return false;
    const zeroAllowed = field === "declared_value_per_share" && rule.allowZeroValue === true;
    return zeroAllowed ? amount >= 0 : amount > 0;
  });
}

// The sync report in the owner's words: the window it covered, what it did, and the tickers the
// provider refused. A run with no failure says so rather than hiding the empty list.
export interface SyncReportSummary {
  windowLabel: string;
  countsLabel: string;
  failedLabel: string;
}

export function syncReportSummary(report: BrapiSyncReport): SyncReportSummary {
  return {
    windowLabel: `${report.window_from} → ${report.window_to} · ${report.ticker_count} ${
      report.ticker_count === 1 ? "ticker" : "tickers"
    }`,
    countsLabel: `${report.fetched} lidos · ${report.applied} aplicados · ${report.parked} em revisão · ${report.income} proventos`,
    failedLabel:
      report.failed_tickers.length === 0
        ? "Nenhuma falha"
        : `Falharam: ${report.failed_tickers.join(", ")}`,
  };
}

export function resolutionPayload(
  action: CorporateAction,
  draft: ResolutionDraft,
  mode: ResolutionMode = defaultResolutionMode(action),
): CorporateActionResolution {
  const resolution: CorporateActionResolution = {};
  if (isCreditMode(action, mode)) resolution.apply_as_credit = true;
  for (const field of resolutionFields(action, mode)) {
    if (field === "ex_date") {
      const date = (draft.ex_date ?? "").trim();
      if (date !== "") resolution.ex_date = date;
      continue;
    }
    if (field === "target_ticker") {
      const ticker = (draft.target_ticker ?? "").trim();
      if (ticker !== "") resolution.target_ticker = ticker.toUpperCase();
      continue;
    }
    const amount = parseAmount(draft[field]);
    if (Number.isFinite(amount)) resolution[field] = amount;
  }
  return resolution;
}
