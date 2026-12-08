import { type FormEvent, useReducer, useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import {
  useActivateEdition,
  useApplyImport,
  useConfirmImportRowTicker,
  useEditions,
  useImport,
  useImportEdition,
  useImportRows,
  usePositions,
  useReviewImport,
  useStageImport,
  useStrategies,
} from "../api/queries.ts";
import type {
  Edition,
  EditionImport,
  Import,
  ImportRow,
  ImportSource,
  Strategy,
  TargetCurrency,
} from "../api/types.ts";
import { Badge } from "../components/Badge.tsx";
import { Button } from "../components/Button.tsx";
import { Chip } from "../components/Chip.tsx";
import { DateField } from "../components/DateField.tsx";
import { ImportOutcomeSummary } from "../components/ImportOutcomeSummary.tsx";
import { ImportProvenance, shortHash } from "../components/ImportProvenance.tsx";
import { Panel } from "../components/Panel.tsx";
import { SituationChip } from "../components/SituationChip.tsx";
import { type Column, Table } from "../components/Table.tsx";
import { WizardStepper } from "../components/WizardStepper.tsx";
import { formatTarget } from "../lib/allocation.ts";
import {
  formatCurrency,
  formatIsoDate,
  formatNumber,
  formatTradeSide,
  plural,
} from "../lib/format.ts";
import {
  DESTINATIONS,
  type DestinationMeta,
  destinationRoute,
  type ImportVariant,
  importVariants,
  resolveDestination,
  sessionPath,
  sessionStep,
  variantFor,
} from "../lib/importDestinations.ts";
import {
  type CustodyDivergence,
  type CustodyDivergenceSummary,
  custodyDivergenceSummary,
  custodyDivergences,
} from "../lib/importDivergences.ts";
import { rejectedBatch, summarizeOutcomes, summarizeSituations } from "../lib/importSituations.ts";
import { ROUTES, strategyDetailTab } from "../lib/routes.ts";
import {
  activeEdition,
  activeEditionBefore,
  type EditionDecision,
  type EditionDeltaRow,
  type EditionEntryChange,
  editionDeltaRows,
  editionDeltaSummary,
  editionExitedRows,
  ratingLabel,
  referenceMonthLabel,
  reportDrivenStrategies,
  stagedEdition,
} from "../lib/strategy.ts";

const STEPS = ["Arquivo", "Destino e mapeamento", "Linhas", "Aplicar"] as const;
const CUSTODY_STEPS = ["Arquivo", "Destino e mapeamento", "Divergências", "Aplicar"] as const;
const EDITION_STEPS = ["Arquivo", "Destino e mapeamento", "Diff da edição", "Promover"] as const;
const NEXT_RECOMPUTE_NOTE =
  "O plano atual já está calculado; os novos pesos entram no próximo recálculo, não retroativamente.";

type EditionSession = {
  staged: EditionImport | null;
  decisionEditionId: number | null;
  decision?: EditionDecision;
};

type EditionSessionAction =
  | { type: "staged"; imported: EditionImport }
  | { type: "promote"; editionId: number }
  | { type: "decided"; decision: EditionDecision }
  | { type: "reset" };

const EMPTY_EDITION_SESSION: EditionSession = { staged: null, decisionEditionId: null };

function editionSessionReducer(
  session: EditionSession,
  action: EditionSessionAction,
): EditionSession {
  switch (action.type) {
    case "staged":
      return { staged: action.imported, decisionEditionId: null };
    case "promote":
      return { ...session, decisionEditionId: action.editionId };
    case "decided":
      return { ...session, decision: action.decision };
    case "reset":
      return EMPTY_EDITION_SESSION;
  }
}

const DATE_COLUMN: Column<ImportRow> = {
  key: "date",
  header: "Data",
  render: (row) => row.date ?? "—",
};
const NOTE_COLUMN: Column<ImportRow> = {
  key: "note",
  header: "Nota",
  render: (row) => <span className="font-mono">{row.note_number ?? "—"}</span>,
};
// A broker note prints a description instead of a ticker, so the review shows the raw description
// beside the ticker the alias resolved — the mapping the owner is confirming.
const DESCRIPTION_COLUMN: Column<ImportRow> = {
  key: "description",
  header: "Descrição",
  render: (row) => row.raw_description ?? "—",
};
const SIDE_COLUMN: Column<ImportRow> = {
  key: "side",
  header: "Lado",
  render: (row) => (
    <Badge tone={row.side === "BUY" ? "ok" : "warn"}>{formatTradeSide(row.side)}</Badge>
  ),
};
type TickerConfirmation = {
  pendingRowId: number | null;
  onConfirm: (rowId: number, ticker: string) => void;
};

// A broker-note row whose description did not resolve (or named more than one paper) has no ticker
// to apply, so the review asks the owner for it here — once per description, because confirming
// writes the broker alias. A row the alias resolved keeps the plain ticker.
function TickerCell({ row, pendingRowId, onConfirm }: { row: ImportRow } & TickerConfirmation) {
  const [ticker, setTicker] = useState("");

  if (row.raw_description === undefined || row.ticker !== undefined) {
    return (
      <span
        data-testid={
          row.raw_description === undefined ? undefined : `ticker-${row.raw_description}`
        }
        className="font-mono font-medium"
      >
        {row.ticker ?? "—"}
      </span>
    );
  }

  const pending = pendingRowId === row.id;
  return (
    <form
      className="flex items-center gap-1.5"
      onSubmit={(event) => {
        event.preventDefault();
        if (ticker.trim().length === 0) return;
        onConfirm(row.id, ticker.trim());
      }}
    >
      <input
        aria-label={`Ticker para ${row.raw_description}`}
        value={ticker}
        onChange={(event) => setTicker(event.target.value)}
        placeholder="Ticker"
        className={`w-24 ${FIELD}`}
      />
      <Button
        type="submit"
        variant="ghost"
        disabled={pending || ticker.trim().length === 0}
        className="px-2 py-1 text-[11.5px]"
      >
        {pending ? "…" : "Confirmar"}
      </Button>
    </form>
  );
}

function tickerColumn(confirmation: TickerConfirmation): Column<ImportRow> {
  return {
    key: "ticker",
    header: "Ticker",
    render: (row) => <TickerCell row={row} {...confirmation} />,
  };
}
const QUANTITY_COLUMN: Column<ImportRow> = {
  key: "quantity",
  header: "Qtd",
  align: "right",
  render: (row) => formatNumber(row.quantity),
};
const PRICE_COLUMN: Column<ImportRow> = {
  key: "unit_price",
  header: "Preço",
  align: "right",
  render: (row) => formatNumber(row.unit_price),
};
const INSTITUTION_COLUMN: Column<ImportRow> = {
  key: "institution",
  header: "Instituição",
  render: (row) => row.institution_name,
};
const SITUATION_COLUMN: Column<ImportRow> = {
  key: "situation",
  header: "Situação",
  render: (row) => <SituationChip situation={row.situation} />,
};
const ERROR_COLUMN: Column<ImportRow> = {
  key: "error",
  header: "Observação",
  render: (row) => <span className="text-tax">{row.error ?? ""}</span>,
};

// The note columns only appear for a broker-note import; a ticker layout keeps the original table.
function rowColumns(brokerNote: boolean, confirmation: TickerConfirmation): Column<ImportRow>[] {
  return [
    DATE_COLUMN,
    ...(brokerNote ? [NOTE_COLUMN, DESCRIPTION_COLUMN] : []),
    SIDE_COLUMN,
    tickerColumn(confirmation),
    QUANTITY_COLUMN,
    PRICE_COLUMN,
    INSTITUTION_COLUMN,
    SITUATION_COLUMN,
    ERROR_COLUMN,
  ];
}

const FIELD = "rounded-sm border border-line bg-surface-2 px-2 py-1.5 text-[13px] text-ink";
const CALLOUT =
  "rounded-sm border-l-[3px] border-accent bg-surface-2 px-3 py-2 text-[12.5px] text-ink";
const DANGER = "rounded-sm border-l-[3px] border-tax bg-surface-2 px-3 py-2 text-[12.5px] text-ink";

// The one review surface: a full-screen four-step assistant opened by every upload. Step 1 reads
// the file and stages it — nothing is applied there. The staged record is the session: leaving at
// any point parks it, and the record's destination decides where an apply lands.
export function ImportAssistant() {
  const { importId } = useParams();
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const id = importId === undefined ? null : Number(importId);
  const sessionId = id !== null && Number.isFinite(id) && id > 0 ? id : null;

  const contextDestination = resolveDestination(searchParams.get("object"));
  const isEdition = contextDestination.object === "STRATEGY_EDITION";
  const contextStrategyId = Number(searchParams.get("strategy"));
  const [strategyChoice, setStrategyChoice] = useState<number | null>(null);
  const strategyId =
    Number.isInteger(contextStrategyId) && contextStrategyId > 0
      ? contextStrategyId
      : strategyChoice;

  const record = useImport(sessionId);
  const rows = useImportRows(sessionId);
  const stageImport = useStageImport();
  const reviewImport = useReviewImport();
  const applyImport = useApplyImport();
  const confirmTicker = useConfirmImportRowTicker();
  const strategies = useStrategies(isEdition);
  const editions = useEditions(isEdition ? strategyId : null);
  const importEdition = useImportEdition();
  const activateEdition = useActivateEdition();

  const [file, setFile] = useState<File | null>(null);
  const [sourceChoice, setSourceChoice] = useState<ImportSource | null>(null);
  const [stepOverride, setStepOverride] = useState<number | null>(null);
  // The custody snapshot's own date. The draft is what the owner is typing before review; once the
  // review commits it, the record carries it, so a resumed session reads the committed value back
  // instead of falling to today. Empty means "today", the behaviour before dated snapshots.
  const [snapshotDateDraft, setSnapshotDateDraft] = useState<string | null>(null);
  const [editionSession, dispatchEdition] = useReducer(
    editionSessionReducer,
    EMPTY_EDITION_SESSION,
  );

  const destination =
    record.data === undefined
      ? contextDestination
      : DESTINATIONS[record.data.destination.object_type];
  // Trades offers two layouts (B3 workbook, Rico broker note); every other destination has one.
  // The pick sets the source the record is staged under and the file type the input accepts.
  const variants = importVariants(destination);
  const variant = variantFor(destination, sourceChoice);
  const isCustody = destination.object === "POSITIONS";
  const snapshotDate = snapshotDateDraft ?? record.data?.snapshot_date ?? "";
  // The divergence list compares the staged snapshot against the book at the snapshot's date, so the
  // read is enabled only for the custody variant and follows the date field.
  const positions = usePositions(isCustody, snapshotDate === "" ? undefined : snapshotDate);
  const strategy = strategies.data?.find((candidate) => candidate.id === strategyId);
  // Promotion flips the staged edition to ACTIVE in the editions read, so the session keeps the
  // promoted edition's id and derives it from the read instead of holding a stale copy.
  const decisionEdition = editions.data?.find(
    (edition) => edition.id === editionSession.decisionEditionId,
  );
  // The staged edition is the session: a report staged in this assistant, or the one a previous
  // visit parked on the strategy. Re-entering resumes the diff instead of asking for the file again.
  const staged =
    editionSession.staged?.edition ?? decisionEdition ?? stagedEdition(editions.data ?? []);
  // The backend stages a report against the newest active edition before its month; the assistant
  // reads the same baseline so an older report never shows a diff promotion would not produce.
  const active =
    staged === undefined
      ? activeEdition(editions.data ?? [])
      : activeEditionBefore(editions.data ?? [], staged.reference_month);
  const editionDecision = editionSession.decision;
  const step =
    stepOverride ??
    (isEdition
      ? staged === undefined
        ? 1
        : 3
      : sessionStep(sessionId !== null, record.data?.status));

  const rowItems = rows.data ?? [];
  const situations = summarizeSituations(rowItems);
  const outcomes = summarizeOutcomes(rowItems);
  const rejected = rejectedBatch(rowItems);
  const validRows = situations.new + situations.duplicate_in_file;
  const divergences = custodyDivergences(rowItems, positions.data ?? []);
  const divergenceSummary = custodyDivergenceSummary(divergences);

  const mutationError =
    stageImport.error ??
    reviewImport.error ??
    applyImport.error ??
    confirmTicker.error ??
    importEdition.error ??
    activateEdition.error;

  function handleStage(event: FormEvent) {
    event.preventDefault();
    if (!file) return;
    // A rejected upload must not leave the old File parked for a silent retry: clear it so the next
    // send is a deliberate re-selection.
    const clearOnError = () => setFile(null);
    if (isEdition) {
      if (strategy === undefined) return;
      importEdition.mutate(
        { strategyId: strategy.id, file },
        {
          onSuccess: (imported) => {
            dispatchEdition({ type: "staged", imported });
            setStepOverride(2);
          },
          onError: clearOnError,
        },
      );
      return;
    }
    if (!destination.supported) return;
    stageImport.mutate(
      { source: variant.source, file, destination: destination.object },
      {
        onSuccess: ({ import: stagedRecord, created }) => {
          // A fresh upload walks the full flow; a hash match resumes wherever the record already is.
          setStepOverride(created ? 2 : sessionStep(true, stagedRecord.status));
          navigate(sessionPath(stagedRecord.id), { replace: true });
        },
        onError: clearOnError,
      },
    );
  }

  function handleVariant(source: ImportSource) {
    setSourceChoice(source);
    setFile(null);
  }

  function handleContinue() {
    if (isEdition) {
      setStepOverride(Math.min(4, step + 1));
      return;
    }
    if (sessionId === null || record.data === undefined) return;
    if (record.data.status === "REVIEWED") {
      setStepOverride(4);
      return;
    }
    reviewImport.mutate(
      { importId: sessionId, asOf: snapshotDate === "" ? undefined : snapshotDate },
      { onSuccess: () => setStepOverride(4) },
    );
  }

  function handleConfirmTicker(rowId: number, ticker: string) {
    if (sessionId === null) return;
    confirmTicker.mutate({ importId: sessionId, rowId, ticker });
  }

  function handleApply() {
    if (isEdition || sessionId === null) return;
    applyImport.mutate(sessionId, {
      onSuccess: (result) =>
        navigate(destinationRoute(result.record.destination.object_type), {
          state: { importApplied: result },
        }),
    });
  }

  function handlePromote() {
    if (strategy === undefined || staged === undefined) return;
    const promoting = staged;
    dispatchEdition({ type: "promote", editionId: promoting.id });
    activateEdition.mutate(
      {
        strategyId: strategy.id,
        activation: { reference_month: promoting.reference_month, entries: promoting.entries },
      },
      { onSuccess: () => dispatchEdition({ type: "decided", decision: "promoted" }) },
    );
  }

  function handleExit() {
    if (isEdition && strategy !== undefined) {
      navigate(strategyDetailTab(strategy.id, "edicoes"));
      return;
    }
    navigate(ROUTES.imports);
  }

  function handleAnotherFile() {
    dispatchEdition({ type: "reset" });
    setStepOverride(1);
  }

  return (
    <div
      data-testid="import-assistant"
      className="fixed inset-0 z-50 flex flex-col overflow-hidden bg-bg"
    >
      <header className="flex h-11 flex-none items-center gap-3 border-b border-line px-5">
        <span className="text-[13px] font-semibold text-ink">Importar arquivo</span>
        <span className="text-[12.5px] text-ink-dim">{destination.label}</span>
        {isEdition && strategy !== undefined && (
          <span className="text-[12.5px] text-ink-faint">· {strategy.name}</span>
        )}
        <span className="flex-1" />
        {record.data !== undefined && (
          <ImportProvenance record={record.data} className="text-ink-faint" />
        )}
        <Button variant="ghost" onClick={handleExit}>
          Sair
        </Button>
      </header>

      <div className="flex-1 overflow-y-auto px-5 py-4">
        <div className="mx-auto max-w-[1040px]">
          <WizardStepper
            steps={isEdition ? EDITION_STEPS : isCustody ? CUSTODY_STEPS : STEPS}
            current={step - 1}
          />
          {mutationError && <p className={`mb-4 ${DANGER}`}>{mutationError.message}</p>}

          {step === 1 &&
            (isEdition ? (
              <StepEditionFile
                destination={destination}
                strategies={reportDrivenStrategies(strategies.data ?? [])}
                strategy={strategy}
                onStrategy={setStrategyChoice}
                file={file}
                onFile={setFile}
                onStage={handleStage}
                pending={importEdition.isPending}
              />
            ) : (
              <StepFile
                destination={destination}
                variants={variants}
                variant={variant}
                onVariant={handleVariant}
                file={file}
                onFile={setFile}
                onStage={handleStage}
                pending={stageImport.isPending}
              />
            ))}

          {step === 2 &&
            (isEdition
              ? strategy !== undefined &&
                staged !== undefined && (
                  <StepEditionDestination
                    destination={destination}
                    strategy={strategy}
                    staged={staged}
                    parser={editionSession.staged?.parser}
                    fileName={file?.name}
                  />
                )
              : record.data !== undefined && (
                  <StepDestination destination={destination} record={record.data} />
                ))}

          {step === 3 &&
            (isEdition
              ? staged !== undefined && (
                  <StepEditionDiff active={active} staged={staged} loading={editions.isLoading} />
                )
              : isCustody
                ? record.data !== undefined && (
                    <StepDivergences
                      divergences={divergences}
                      summary={divergenceSummary}
                      loading={rows.isLoading || positions.isLoading}
                      snapshotDate={snapshotDate}
                      onSnapshotDateChange={setSnapshotDateDraft}
                    />
                  )
                : record.data !== undefined && (
                    <StepRows
                      rows={rowItems}
                      situations={situations}
                      rejected={rejected.length}
                      loading={rows.isLoading}
                      brokerNote={record.data.source === "RICO_NOTES"}
                      confirmation={{
                        pendingRowId: confirmTicker.isPending
                          ? (confirmTicker.variables?.rowId ?? null)
                          : null,
                        onConfirm: handleConfirmTicker,
                      }}
                    />
                  ))}

          {step === 4 &&
            (isEdition
              ? strategy !== undefined &&
                staged !== undefined && (
                  <StepEditionPromote
                    destination={destination}
                    strategy={strategy}
                    staged={staged}
                    active={active}
                    decision={editionDecision}
                    pending={activateEdition.isPending}
                    error={activateEdition.error?.message}
                    onPromote={handlePromote}
                    onDiscard={() => dispatchEdition({ type: "decided", decision: "discarded" })}
                    onAnotherFile={handleAnotherFile}
                  />
                )
              : isCustody
                ? record.data !== undefined && (
                    <StepCustodyApply
                      destination={destination}
                      record={record.data}
                      summary={divergenceSummary}
                      outcomes={outcomes}
                      pending={applyImport.isPending}
                      snapshotDate={snapshotDate}
                      onApply={handleApply}
                    />
                  )
                : record.data !== undefined && (
                    <StepApply
                      destination={destination}
                      record={record.data}
                      situations={situations}
                      outcomes={outcomes}
                      validRows={validRows}
                      rejectedRows={rejected}
                      pending={applyImport.isPending}
                      onApply={handleApply}
                    />
                  ))}
        </div>
      </div>

      <footer className="flex flex-none items-center gap-3 border-t border-line px-5 py-3">
        {step > 1 && (
          <Button variant="ghost" onClick={() => setStepOverride(step - 1)}>
            ← Voltar
          </Button>
        )}
        <span className="flex-1" />
        <span className="text-[11.5px] text-ink-faint">
          {footerNote(step, isEdition, isCustody)}
        </span>
        {step === 2 && (isEdition || record.data !== undefined) && (
          <Button variant="primary" onClick={() => setStepOverride(3)}>
            Continuar →
          </Button>
        )}
        {step === 3 && (
          <Button
            variant="primary"
            onClick={handleContinue}
            disabled={!isEdition && (reviewImport.isPending || record.data?.status === "APPLIED")}
          >
            {!isEdition && reviewImport.isPending ? "Revisando…" : "Continuar →"}
          </Button>
        )}
      </footer>
    </div>
  );
}

function footerNote(step: number, isEdition: boolean, isCustody: boolean): string {
  if (isEdition) {
    return step < 4
      ? "Sair a qualquer momento guarda a edição em revisão na estratégia."
      : "Promover é a decisão; descartar deixa a edição ativa como está.";
  }
  if (step < 4) return "Sair a qualquer momento guarda a sessão na Caixa de entrada.";
  return isCustody
    ? "Aplicar é a decisão; a custódia vira a posição e as divergências viram lacunas."
    : "Aplicar é a decisão; o registro guarda o hash e o original.";
}

function ReportFileInput({
  accept,
  onFile,
}: {
  accept: string;
  onFile: (file: File | null) => void;
}) {
  return (
    <input
      type="file"
      accept={accept}
      aria-label="Arquivo"
      onChange={(event) => {
        onFile(event.target.files?.[0] ?? null);
        // Reset so picking a file that shares a name with the last one (the XP report folders reuse
        // filenames across months) still fires a change instead of silently keeping the old File.
        event.target.value = "";
      }}
      className="block w-full text-[13px] text-ink-dim file:mr-3 file:rounded-sm file:border-0 file:bg-surface-2 file:px-3 file:py-1.5 file:text-ink"
    />
  );
}

// The chosen file's name, shown outside the input because ReportFileInput clears its own value.
// It confirms exactly which file will be sent, which the identical names across months obscure.
function SelectedFile({ file }: { file: File | null }) {
  if (file === null) return null;
  return (
    <p data-testid="selected-file" className="text-[12.5px] text-ink">
      Arquivo selecionado: <b className="font-mono">{file.name}</b>
    </p>
  );
}

function MappingGrid({ mapping }: { mapping: readonly { from: string; to: string }[] }) {
  return (
    <div className="grid grid-cols-2 gap-x-6 gap-y-1 text-[12.5px]">
      {mapping.map((cell) => (
        <div key={cell.from} className="flex items-center gap-2">
          <span className="text-ink-dim">{cell.from}</span>
          <span className="text-ink-faint">→</span>
          <span className="text-ink">{cell.to}</span>
        </div>
      ))}
    </div>
  );
}

function StepEditionFile({
  destination,
  strategies,
  strategy,
  onStrategy,
  file,
  onFile,
  onStage,
  pending,
}: {
  destination: DestinationMeta;
  strategies: Strategy[];
  strategy?: Strategy;
  onStrategy: (strategyId: number | null) => void;
  file: File | null;
  onFile: (file: File | null) => void;
  onStage: (event: FormEvent) => void;
  pending: boolean;
}) {
  return (
    <Panel
      title="Arquivo"
      action={
        <span className="text-[11.5px] text-ink-faint">destino e parser pré-preenchidos</span>
      }
    >
      <form onSubmit={onStage} className="space-y-4">
        <div className="rounded-sm border border-line bg-surface-2 px-3 py-2.5 text-[12.5px]">
          <p className="text-ink">
            Destino definido pelo contexto: <b>{destination.label}</b>
            {strategy !== undefined && (
              <>
                {" · "}
                <b>{strategy.name}</b>
              </>
            )}
          </p>
          <p className="mt-1 text-ink-dim">Parser reconhecido: {destination.parser}</p>
        </div>

        {strategies.length === 0 ? (
          <p className={CALLOUT}>Nenhuma estratégia com relatório para receber a edição.</p>
        ) : (
          strategy === undefined && (
            <label className="block text-[12.5px] text-ink-dim">
              Estratégia
              <select
                aria-label="Estratégia"
                value=""
                onChange={(event) =>
                  onStrategy(event.target.value === "" ? null : Number(event.target.value))
                }
                className={`mt-1 block w-full ${FIELD}`}
              >
                <option value="">Escolha a estratégia</option>
                {strategies.map((option) => (
                  <option key={option.id} value={option.id}>
                    {option.name}
                  </option>
                ))}
              </select>
            </label>
          )
        )}

        <ReportFileInput accept=".pdf" onFile={onFile} />
        <SelectedFile file={file} />
        <p className={CALLOUT}>
          Nada é aplicado no upload: o relatório vira uma edição em revisão. Promover substitui a
          edição ativa e é uma decisão separada.
        </p>
        <Button
          type="submit"
          variant="primary"
          disabled={!file || strategy === undefined || pending}
        >
          {pending ? "Enviando…" : "Enviar e revisar"}
        </Button>
      </form>
    </Panel>
  );
}

function StepEditionDestination({
  destination,
  strategy,
  staged,
  parser,
  fileName,
}: {
  destination: DestinationMeta;
  strategy: Strategy;
  staged: Edition;
  parser?: string;
  fileName?: string;
}) {
  return (
    <div className="space-y-4">
      <Panel
        title="Destino"
        action={<span className="text-[11.5px] text-ink-faint">pré-preenchido</span>}
      >
        <dl className="divide-y divide-line-soft text-[12.5px]">
          <Detail
            label="Destino"
            value={`${strategy.name} · ${referenceMonthLabel(staged.reference_month)}`}
          />
          <Detail label="Parser" value={parser ?? destination.parser} />
          <Detail label="Aplicação" value="promover a edição a ativa" />
          {fileName !== undefined && <Detail label="Arquivo" value={fileName} />}
        </dl>
      </Panel>

      <Panel
        title="Mapeamento"
        action={<span className="text-[11.5px] text-ink-faint">template lembrado</span>}
      >
        <MappingGrid mapping={destination.mapping} />
        <p className={`mt-3 ${CALLOUT}`}>
          O template reconhecido preenche as colunas, mas nada entra sem esta revisão.
        </p>
      </Panel>
    </div>
  );
}

function StepEditionDiff({
  active,
  staged,
  loading,
}: {
  active?: Edition;
  staged: Edition;
  loading: boolean;
}) {
  const rows = editionDeltaRows(staged, active);
  const summary = editionDeltaSummary(rows);
  const alerts = rows.filter((row) => row.doNotTradeFlip);
  const exited = editionExitedRows(staged, active);

  const columns: Column<EditionDeltaRow>[] = [
    {
      key: "ticker",
      header: "Ticker",
      render: (row) => <span className="font-mono font-semibold text-ink">{row.ticker}</span>,
    },
    {
      key: "weight",
      header: "Peso",
      align: "right",
      render: (row) => (
        <span className="font-mono">{deltaText(row.weightBefore, row.weight, formatTarget)}</span>
      ),
    },
    {
      key: "target",
      header: "Preço-alvo",
      align: "right",
      render: (row) => <span className="font-mono">{priceDeltaText(row)}</span>,
    },
    {
      key: "rating",
      header: "Rating",
      render: (row) => deltaText(row.ratingBefore, row.rating, ratingLabel),
    },
    {
      key: "do_not_trade",
      header: "Não operar",
      render: (row) => <DoNotTradeCell row={row} />,
    },
    {
      key: "change",
      header: "Situação",
      render: (row) => <EditionChangeCell change={row.change} />,
    },
  ];

  return (
    <div className="space-y-4">
      <p className={CALLOUT}>
        O assistente compara o relatório com a edição ativa antes de promover; a promoção acontece
        na última etapa.
      </p>

      <Panel
        title="Diff da edição"
        action={
          <div className="flex flex-wrap items-center gap-2 text-[11.5px]">
            <span className="text-ink-dim">
              {plural(summary.weightChanges, "peso alterado", "pesos alterados")}
            </span>
            <span className="text-ink-dim">
              {plural(summary.targetPriceChanges, "preço-alvo alterado", "preços-alvo alterados")}
            </span>
            <span className="text-ink-dim">
              {plural(summary.ratingChanges, "rating alterado", "ratings alterados")}
            </span>
            {summary.alerts > 0 && (
              <Chip tone="rose">{plural(summary.alerts, "alerta", "alertas")}</Chip>
            )}
            {exited.length > 0 && (
              <Chip tone="rose">{plural(exited.length, "saída", "saídas")}</Chip>
            )}
          </div>
        }
      >
        {loading ? (
          <p className="text-[13.5px] text-ink-dim">Carregando…</p>
        ) : (
          <>
            <p className="mb-2 text-[12.5px] text-ink-dim">
              Contra a edição ativa{" "}
              <span className="font-mono text-ink">
                {active === undefined ? "—" : referenceMonthLabel(active.reference_month)}
              </span>
              . Uma linha aparece como alterada quando peso, rating ou preço-alvo mudam; o{" "}
              <b className="text-ink">não operar</b> é um alerta de política.
            </p>
            <div data-testid="edition-delta">
              <Table columns={columns} rows={rows} rowKey={(row) => row.ticker} />
            </div>

            {exited.length > 0 && (
              <div data-testid="edition-exits" className="mt-3">
                <p className="mb-1 text-[11.5px] text-ink-dim">Saídas</p>
                <div className="flex flex-wrap gap-1.5">
                  {exited.map((row) => (
                    <Chip key={row.ticker} tone="rose">
                      − {row.ticker} {formatTarget(row.weight)}
                    </Chip>
                  ))}
                </div>
              </div>
            )}

            {alerts.length > 0 && (
              <div className="mt-3 space-y-2">
                {alerts.map((row) => (
                  <p key={row.ticker} className={DANGER}>
                    <b>Alerta.</b>{" "}
                    {row.doNotTrade
                      ? `${row.ticker} passa a não operar nesta edição: o plano não sugere compra nem venda do ativo enquanto ela estiver ativa.`
                      : `${row.ticker} deixa de não operar nesta edição: o plano volta a poder sugerir compra ou venda do ativo.`}
                  </p>
                ))}
              </div>
            )}

            <p className={`mt-3 ${CALLOUT}`}>
              <b>O que o diff não diz.</b> Esta edição muda alvos de estratégia, não custódia.{" "}
              {NEXT_RECOMPUTE_NOTE}
            </p>
          </>
        )}
      </Panel>
    </div>
  );
}

function StepEditionPromote({
  destination,
  strategy,
  staged,
  active,
  decision,
  pending,
  error,
  onPromote,
  onDiscard,
  onAnotherFile,
}: {
  destination: DestinationMeta;
  strategy: Strategy;
  staged: Edition;
  active?: Edition;
  decision?: EditionDecision;
  pending: boolean;
  error?: string;
  onPromote: () => void;
  onDiscard: () => void;
  onAnotherFile: () => void;
}) {
  const promoted = decision === "promoted";

  return (
    <div className="space-y-4">
      <Panel title="O que esta importação muda">
        <ul className="divide-y divide-line-soft text-[12.5px]">
          {destination.changes.map((change) => (
            <li key={change.object} className="flex flex-wrap items-baseline gap-2 py-1.5">
              <span className="font-medium text-ink">{change.object}</span>
              <span className="text-ink-dim">{change.what}</span>
            </li>
          ))}
        </ul>
        <Link
          to={strategyDetailTab(strategy.id, "edicoes")}
          className="mt-2 inline-block text-[12px] font-medium text-accent hover:underline"
        >
          Abrir Edições de {strategy.name} →
        </Link>
      </Panel>

      <Panel title={promoted ? "Promovida" : "Promover"}>
        {promoted ? (
          <div className="space-y-2 text-[12.5px] text-ink">
            <p data-testid="edition-decision-note">
              <b>Edição promovida.</b> O plano usa os novos pesos no próximo recálculo.
            </p>
            <Link
              to={strategyDetailTab(strategy.id, "edicoes")}
              className="inline-block text-[12px] font-medium text-accent hover:underline"
            >
              Ver Estratégias →
            </Link>
          </div>
        ) : (
          <div className="space-y-3 text-[12.5px] text-ink">
            <p>
              Edição {referenceMonthLabel(staged.reference_month)} contra a ativa{" "}
              <span className="font-mono">
                {active === undefined ? "—" : referenceMonthLabel(active.reference_month)}
              </span>
              .
            </p>
            <p data-testid="edition-decision-note">
              {decision === "discarded"
                ? "Edição não promovida · a edição ativa segue valendo até o próximo recálculo; a edição em revisão continua na estratégia até ser substituída."
                : "Promover substitui a edição ativa; descartar deixa a edição ativa como está."}
            </p>
            <p className={CALLOUT}>{NEXT_RECOMPUTE_NOTE}</p>
            <div className="flex flex-wrap items-center gap-2">
              <Button variant="primary" onClick={onPromote} disabled={pending}>
                {pending ? "Promovendo…" : "Promover a ativa"}
              </Button>
              <Button variant="ghost" onClick={onDiscard} disabled={pending}>
                Descartar
              </Button>
              <Button variant="ghost" onClick={onAnotherFile} disabled={pending}>
                Enviar outro arquivo
              </Button>
            </div>
            {error !== undefined && <p className="text-tax">{error}</p>}
          </div>
        )}
      </Panel>
    </div>
  );
}

function DoNotTradeCell({ row }: { row: EditionDeltaRow }) {
  if (row.doNotTradeFlip) {
    return row.doNotTrade ? (
      <Chip tone="rose">novo: não operar</Chip>
    ) : (
      <Chip tone="amber">deixa de não operar</Chip>
    );
  }
  return row.doNotTrade ? <Chip tone="amber">sim</Chip> : <span className="text-ink-dim">—</span>;
}

function EditionChangeCell({ change }: { change: EditionEntryChange }) {
  if (change === "new") return <Chip tone="green">nova</Chip>;
  if (change === "changed") return <Chip tone="amber">alterada</Chip>;
  return <span className="text-ink-dim">—</span>;
}

function priceLabel(value: number | undefined, currency: TargetCurrency | undefined): string {
  return value === undefined ? "—" : formatCurrency(value, currency);
}

// A target-price cell reads the staged price beside the active one, each in its own currency — a
// price that moved and a currency that moved are both changes.
function priceDeltaText(row: EditionDeltaRow): string {
  const after = priceLabel(row.targetPrice, row.targetCurrency);
  const unchanged =
    row.targetPriceBefore === row.targetPrice && row.targetCurrencyBefore === row.targetCurrency;
  if (row.targetPriceBefore === undefined || unchanged) return after;
  return `${priceLabel(row.targetPriceBefore, row.targetCurrencyBefore)} → ${after}`;
}

function deltaText<T>(
  before: T | undefined,
  after: T | undefined,
  format: (value: T | undefined) => string,
): string {
  if (before === undefined || before === after) return format(after);
  return `${format(before)} → ${format(after)}`;
}

function StepFile({
  destination,
  variants,
  variant,
  onVariant,
  file,
  onFile,
  onStage,
  pending,
}: {
  destination: DestinationMeta;
  variants: readonly ImportVariant[];
  variant: ImportVariant;
  onVariant: (source: ImportSource) => void;
  file: File | null;
  onFile: (file: File | null) => void;
  onStage: (event: FormEvent) => void;
  pending: boolean;
}) {
  return (
    <Panel
      title="Arquivo"
      action={
        <span className="text-[11.5px] text-ink-faint">destino e parser pré-preenchidos</span>
      }
    >
      {!destination.supported ? (
        <p className={CALLOUT}>
          O assistente para {destination.label} chega numa próxima fatia. Por enquanto, envie um
          extrato B3 de negociação para Ativos · Negócios.
        </p>
      ) : (
        <form onSubmit={onStage} className="space-y-4">
          <div className="rounded-sm border border-line bg-surface-2 px-3 py-2.5 text-[12.5px]">
            <p className="text-ink">
              Destino definido pelo contexto: <b>{destination.label}</b>
            </p>
            <p className="mt-1 text-ink-dim">Parser reconhecido: {variant.parser}</p>
          </div>
          {variants.length > 1 && (
            <label className="block text-[12.5px] text-ink-dim">
              Formato
              <select
                aria-label="Formato"
                value={variant.source}
                onChange={(event) => onVariant(event.target.value as ImportSource)}
                className={`mt-1 block w-full ${FIELD}`}
              >
                {variants.map((option) => (
                  <option key={option.source} value={option.source}>
                    {option.parser}
                  </option>
                ))}
              </select>
            </label>
          )}
          <ReportFileInput accept={variant.accept} onFile={onFile} />
          <SelectedFile file={file} />
          <p className={CALLOUT}>
            Nada é aplicado no upload: o arquivo é lido, tem o hash calculado e fica em revisão. A
            aplicação é uma decisão separada.
          </p>
          <Button type="submit" variant="primary" disabled={!file || pending}>
            {pending ? "Enviando…" : "Enviar e revisar"}
          </Button>
        </form>
      )}
    </Panel>
  );
}

function StepDestination({
  destination,
  record,
}: {
  destination: DestinationMeta;
  record: Import;
}) {
  const variant = variantFor(destination, record.source);
  return (
    <div className="space-y-4">
      <Panel
        title="Destino"
        action={<span className="text-[11.5px] text-ink-faint">pré-preenchido</span>}
      >
        <dl className="divide-y divide-line-soft text-[12.5px]">
          <Detail label="Destino" value={destination.label} />
          <Detail label="Parser" value={variant.parser} />
          <Detail label="Aplicação" value="aplicar as linhas válidas" />
          <Detail
            label="Arquivo"
            value={`${record.file_name} · sha256 ${shortHash(record.file_hash)}`}
          />
        </dl>
      </Panel>

      <Panel
        title="Mapeamento"
        action={<span className="text-[11.5px] text-ink-faint">template lembrado</span>}
      >
        <MappingGrid mapping={variant.mapping} />
        <p className={`mt-3 ${CALLOUT}`}>
          O template reconhecido preenche as colunas, mas nada entra sem esta revisão.
        </p>
      </Panel>
    </div>
  );
}

// The custody snapshot's own date. Blank keeps the today projection the app had before dated
// snapshots; a date makes the review and the apply reconcile against the book through that day and
// dates every gap it opens with it.
function SnapshotDateField({
  value,
  onChange,
}: {
  value: string;
  onChange: (value: string) => void;
}) {
  return (
    <div className={`${CALLOUT} flex flex-wrap items-center gap-3`}>
      <label htmlFor="snapshot-date" className="font-medium text-ink">
        Data da posição
      </label>
      <DateField
        id="snapshot-date"
        data-testid="snapshot-date"
        value={value}
        onChange={onChange}
        className={FIELD}
      />
      <span className="text-ink-dim">
        {value === ""
          ? "Sem data, a conferência usa a posição de hoje."
          : "A conferência e as lacunas usam o livro até esta data."}
      </span>
    </div>
  );
}

// The date the review already committed: the record carries it into the apply, so this step only
// states it. Empty means the review confirmed "today", the pre-dated behaviour.
function SnapshotDateSummary({ value }: { value: string }) {
  return (
    <p className={CALLOUT}>
      Data da posição: <b>{value === "" ? "hoje" : formatIsoDate(value)}</b>.{" "}
      {value === ""
        ? "A conferência usa a posição de hoje."
        : "A conferência e as lacunas usam o livro até esta data."}
    </p>
  );
}

function StepDivergences({
  divergences,
  summary,
  loading,
  snapshotDate,
  onSnapshotDateChange,
}: {
  divergences: CustodyDivergence[];
  summary: CustodyDivergenceSummary;
  loading: boolean;
  snapshotDate: string;
  onSnapshotDateChange: (value: string) => void;
}) {
  const columns: Column<CustodyDivergence>[] = [
    {
      key: "ticker",
      header: "Ticker",
      render: (row) => <span className="font-mono font-semibold text-ink">{row.ticker}</span>,
    },
    {
      key: "custody",
      header: "Custódia",
      align: "right",
      render: (row) => <span className="font-mono">{formatNumber(row.custodyQuantity)}</span>,
    },
    {
      key: "ledger",
      header: "Livro",
      align: "right",
      render: (row) => <span className="font-mono">{formatNumber(row.ledgerQuantity)}</span>,
    },
    {
      key: "delta",
      header: "Divergência",
      align: "right",
      render: (row) => <span className="font-mono">{divergenceDelta(row.delta)}</span>,
    },
    { key: "situation", header: "Situação", render: (row) => <DivergenceCell divergence={row} /> },
  ];

  return (
    <div className="space-y-4">
      <SnapshotDateField value={snapshotDate} onChange={onSnapshotDateChange} />

      <p className={CALLOUT}>
        A custódia substitui a posição no aplicar. Uma divergência não bloqueia a aplicação: ela
        abre uma lacuna em Ativos · Lacunas, e a venda faltante fica com resultado pendente.
      </p>

      <Panel
        title="Divergências"
        action={
          <div className="flex flex-wrap items-center gap-2 text-[11.5px]">
            <span className="text-ink-dim">
              {plural(summary.divergent, "divergência", "divergências")}
            </span>
            {summary.missingSales > 0 && (
              <Chip tone="amber">
                {plural(summary.missingSales, "provento pendente", "proventos pendentes")}
              </Chip>
            )}
          </div>
        }
      >
        {loading ? (
          <p className="text-[13.5px] text-ink-dim">Carregando…</p>
        ) : divergences.length === 0 ? (
          <p className="text-[13.5px] text-ink-dim">Nenhuma posição no arquivo.</p>
        ) : (
          <div data-testid="custody-divergences">
            <Table columns={columns} rows={divergences} rowKey={(row) => row.ticker} />
          </div>
        )}
      </Panel>
    </div>
  );
}

function divergenceDelta(delta: number): string {
  if (delta === 0) return "0";
  return `${delta > 0 ? "+" : "−"}${formatNumber(Math.abs(delta))}`;
}

function DivergenceCell({ divergence }: { divergence: CustodyDivergence }) {
  if (divergence.kind === "aligned") return <Chip tone="green">confere</Chip>;
  if (divergence.kind === "missing_buy") return <Chip tone="amber">compra faltante</Chip>;
  return <Chip tone="amber">venda faltante · proventos pendentes</Chip>;
}

function StepCustodyApply({
  destination,
  record,
  summary,
  outcomes,
  pending,
  snapshotDate,
  onApply,
}: {
  destination: DestinationMeta;
  record: Import;
  summary: CustodyDivergenceSummary;
  outcomes: ReturnType<typeof summarizeOutcomes>;
  pending: boolean;
  snapshotDate: string;
  onApply: () => void;
}) {
  return (
    <div className="space-y-4">
      <SnapshotDateSummary value={snapshotDate} />

      <Panel title="O que esta importação muda">
        <ul className="divide-y divide-line-soft text-[12.5px]">
          {destination.changes.map((change) => (
            <li key={change.object} className="flex flex-wrap items-baseline gap-2 py-1.5">
              <span className="font-medium text-ink">{change.object}</span>
              <span className="text-ink-dim">{change.what}</span>
            </li>
          ))}
        </ul>
        <Link
          to={ROUTES.gaps}
          className="mt-2 inline-block text-[12px] font-medium text-accent hover:underline"
        >
          Abrir Ativos · Lacunas →
        </Link>
      </Panel>

      <Panel
        title={
          record.status === "APPLIED"
            ? "Aplicada"
            : record.status === "FAILED"
              ? "Falhou"
              : "Aplicar"
        }
      >
        {record.status === "APPLIED" ? (
          <div className="space-y-2 text-[12.5px] text-ink">
            <ImportOutcomeSummary
              applied={outcomes.applied}
              rejected={outcomes.rejected}
              skippedDuplicate={outcomes.skipped_duplicate}
            />
            <p>As divergências abertas por esta importação estão em Ativos · Lacunas.</p>
            <Link
              to={ROUTES.gaps}
              className="inline-block text-[12px] font-medium text-accent hover:underline"
            >
              Ver Lacunas →
            </Link>
          </div>
        ) : record.status === "FAILED" ? (
          <p className="text-[12.5px] text-tax">
            Esta tentativa falhou e não pode ser aplicada. O arquivo fica no registro da fonte;
            reenvie-o para abrir uma nova sessão.
          </p>
        ) : (
          <div className="space-y-3 text-[12.5px] text-ink">
            <p>
              {plural(summary.total, "posição na custódia", "posições na custódia")} ·{" "}
              {plural(summary.divergent, "divergência", "divergências")} ·{" "}
              {plural(
                summary.missingSales,
                "venda faltante com resultado pendente",
                "vendas faltantes com resultado pendente",
              )}
              .
            </p>
            <p className={DANGER}>
              Aplicar substitui a posição pela custódia e abre uma lacuna para cada divergência.
              Nada é bloqueado: a lacuna é a fila de reconciliação.
            </p>
            <Button variant="danger" onClick={onApply} disabled={pending}>
              {pending ? "Aplicando…" : `Aplicar ${plural(summary.total, "posição", "posições")}`}
            </Button>
          </div>
        )}
      </Panel>
    </div>
  );
}

function StepRows({
  rows,
  situations,
  rejected,
  loading,
  brokerNote,
  confirmation,
}: {
  rows: ImportRow[];
  situations: ReturnType<typeof summarizeSituations>;
  rejected: number;
  loading: boolean;
  brokerNote: boolean;
  confirmation: TickerConfirmation;
}) {
  return (
    <Panel
      title="Linhas"
      action={
        <div className="flex flex-wrap items-center gap-3 text-[11.5px]">
          <span className="text-yield">{situations.new} aceitas</span>
          <span className="text-accent">{situations.duplicate_in_ledger} já no livro</span>
          <span className="text-accent">{situations.duplicate_in_file} repetidas no arquivo</span>
          <span className="text-tax">{rejected} com atenção</span>
        </div>
      }
    >
      {rejected > 0 && (
        <p className={`mb-3 ${CALLOUT}`}>
          {rejected} linha(s) com atenção ficam no lote de reenvio: as linhas válidas aplicam, a
          rejeitada não bloqueia o lote.
        </p>
      )}
      {loading ? (
        <p className="text-[13.5px] text-ink-dim">Carregando…</p>
      ) : rows.length === 0 ? (
        <p className="text-[13.5px] text-ink-dim">Nenhuma linha no arquivo.</p>
      ) : (
        <Table
          columns={rowColumns(brokerNote, confirmation)}
          rows={rows}
          rowKey={(row) => row.id}
        />
      )}
    </Panel>
  );
}

function StepApply({
  destination,
  record,
  situations,
  outcomes,
  validRows,
  rejectedRows,
  pending,
  onApply,
}: {
  destination: DestinationMeta;
  record: Import;
  situations: ReturnType<typeof summarizeSituations>;
  outcomes: ReturnType<typeof summarizeOutcomes>;
  validRows: number;
  rejectedRows: ImportRow[];
  pending: boolean;
  onApply: () => void;
}) {
  return (
    <div className="space-y-4">
      <Panel title="O que esta importação muda">
        <ul className="divide-y divide-line-soft text-[12.5px]">
          {destination.changes.map((change) => (
            <li key={change.object} className="flex flex-wrap items-baseline gap-2 py-1.5">
              <span className="font-medium text-ink">{change.object}</span>
              <span className="text-ink-dim">{change.what}</span>
            </li>
          ))}
        </ul>
        <Link
          to={destination.route}
          className="mt-2 inline-block text-[12px] font-medium text-accent hover:underline"
        >
          Abrir {destination.label} →
        </Link>
      </Panel>

      <Panel
        title={
          record.status === "APPLIED"
            ? "Aplicada"
            : record.status === "FAILED"
              ? "Falhou"
              : "Aplicar"
        }
      >
        {record.status === "APPLIED" ? (
          <div className="text-[12.5px] text-ink">
            <ImportOutcomeSummary
              applied={outcomes.applied}
              rejected={outcomes.rejected}
              skippedDuplicate={outcomes.skipped_duplicate}
            />
          </div>
        ) : record.status === "FAILED" ? (
          <p className="text-[12.5px] text-tax">
            Esta tentativa falhou e não pode ser aplicada. O arquivo fica no registro da fonte;
            reenvie-o para abrir uma nova sessão.
          </p>
        ) : (
          <div className="space-y-3 text-[12.5px] text-ink">
            <p>
              {validRows} linha(s) válida(s) · {situations.duplicate_in_ledger} já no livro ·{" "}
              {rejectedRows.length} no lote de reenvio.
            </p>
            <p className={DANGER}>
              Nada foi aplicado ainda. Aplicar grava as linhas válidas no destino; as rejeitadas
              ficam guardadas no lote de reenvio.
            </p>
            {rejectedRows.length > 0 && (
              <div className="text-ink-dim">
                {rejectedRows.map((row) => (
                  <p key={row.id}>
                    {row.ticker}: {row.error ?? "linha com atenção"}
                  </p>
                ))}
              </div>
            )}
            <Button variant="danger" onClick={onApply} disabled={pending}>
              {pending ? "Aplicando…" : `Aplicar ${validRows} linha(s) válida(s)`}
            </Button>
          </div>
        )}
      </Panel>
    </div>
  );
}

function Detail({ label, value }: { label: string; value: string }) {
  return (
    <div className="flex items-baseline gap-3 py-1.5">
      <dt className="w-24 flex-none text-ink-dim">{label}</dt>
      <dd className="text-ink">{value}</dd>
    </div>
  );
}
