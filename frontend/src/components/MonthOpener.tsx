import { type FormEvent, useState } from "react";
import { useOpenMonth } from "../api/queries.ts";
import type { MonthPeriodRange } from "../api/types.ts";
import { cn } from "../lib/cn.ts";
import {
  boundPeriod,
  emptyMonthForm,
  type MonthFormState,
  monthPeriodLabel,
  openableRange,
  toMonthCreation,
} from "../lib/month.ts";
import { Button } from "./Button.tsx";
import { NumberField } from "./NumberField.tsx";
import { Panel } from "./Panel.tsx";
import { PeriodSelect } from "./PeriodSelect.tsx";

type OpenerMode = "current" | "historical";

// Opening a month closes any month still open (the backend owns that invariant), so the copy warns
// before the button. The period selects are bounded by the server's window, never a ±2-year guess;
// they are further scoped to the month after the latest close, so a month already in the closed past
// is never offered. Mês atual is the plain form; Mês histórico frames the same form for closing a past
// month in order, valued as of its last day. Mês atual and Fechamentos both host this opener.
export function MonthOpener({
  range,
  onOpened,
  onCancel,
}: {
  range: MonthPeriodRange;
  onOpened: () => void;
  onCancel?: () => void;
}) {
  // The opener opens on the ritual's next month when that is not the calendar month (historical
  // mode), so the month after the last close is pre-selected; otherwise it opens on the current
  // month. "Mês atual" scopes the picker to the calendar month alone — it is the jump-to-live form,
  // never a silent way to open a past month with no historical framing.
  const historicalMode = range.default < range.max;
  const [mode, setMode] = useState<OpenerMode>(historicalMode ? "historical" : "current");
  const [form, setForm] = useState<MonthFormState>(() =>
    emptyMonthForm(historicalMode ? range.default : range.max),
  );
  const open = useOpenMonth();
  const creation = toMonthCreation(form);
  const historical = mode === "historical";
  const openable = openableRange(range);
  // The mode's own pickable window: historical continues the ritual from the month after the last
  // close; current is scoped to the calendar month alone.
  function targetFor(next: OpenerMode): MonthPeriodRange {
    return next === "historical" ? openable : { ...range, min: range.max };
  }
  const selectable = targetFor(mode);
  const noOpenable = selectable.min > selectable.max;

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    if (!creation || noOpenable) return;
    open.mutate(creation, { onSuccess: onOpened });
  }

  function chooseMode(next: OpenerMode) {
    setMode(next);
    const preferred = next === "historical" ? range.default : range.max;
    setForm((current) => ({ ...current, period: boundPeriod(preferred, targetFor(next)) }));
  }

  return (
    <Panel title="Abrir mês">
      <form onSubmit={handleSubmit} data-testid="month-opener" className="space-y-4">
        <div className="flex gap-1 rounded-[3px] border border-line-soft p-0.5 text-[12px]">
          <button
            type="button"
            aria-pressed={!historical}
            onClick={() => chooseMode("current")}
            className={cn(
              "rounded-[2px] px-2.5 py-1 font-cond font-semibold",
              !historical ? "bg-surface-3 text-ink" : "text-ink-dim",
            )}
          >
            Mês atual
          </button>
          <button
            type="button"
            aria-pressed={historical}
            onClick={() => chooseMode("historical")}
            className={cn(
              "rounded-[2px] px-2.5 py-1 font-cond font-semibold",
              historical ? "bg-surface-3 text-ink" : "text-ink-dim",
            )}
          >
            Mês histórico
          </button>
        </div>

        <div className="flex flex-wrap gap-3">
          {/* Two selects rather than a native month input: Firefox/Safari have no month picker. */}
          <div className="flex flex-col gap-1 text-[12.5px] text-ink-dim">
            <span>Período</span>
            <PeriodSelect
              range={selectable}
              period={form.period}
              onChange={(period) => setForm((current) => ({ ...current, period }))}
            />
            <span className="text-[11.5px] text-ink-faint">
              Histórico desde {monthPeriodLabel(range.min)}
              {range.open_min > range.min &&
                ` · aberto a partir de ${monthPeriodLabel(range.open_min)}`}
            </span>
          </div>
          <NumberField
            label="Capital (R$)"
            value={form.capital}
            onChange={(value) => setForm((current) => ({ ...current, capital: value }))}
          />
          <NumberField
            label="Reserva (piso, R$)"
            value={form.floor}
            onChange={(value) => setForm((current) => ({ ...current, floor: value }))}
          />
        </div>

        {historical && (
          <div
            data-testid="historical-open-notice"
            className="rounded-[3px] border border-line-soft bg-surface-2 px-3 py-2 text-[12px] leading-[1.5] text-attention"
          >
            Abrir em <b>histórico</b> só a partir de <b>{monthPeriodLabel(openable.min)}</b>. Um mês
            passado não fecha fora de ordem, então abrir antes do último fechamento é bloqueado. O
            fechamento avalia o livro no fim do mês.
          </div>
        )}

        {noOpenable && (
          <p className="text-[12.5px] text-attention">
            Nenhum mês disponível para abrir até {monthPeriodLabel(range.max)}. Feche o mês aberto
            ou aguarde o próximo.
          </p>
        )}

        {open.error && <p className="text-[12.5px] text-tax">{open.error.message}</p>}

        <div className="flex flex-wrap gap-2">
          <Button
            type="submit"
            variant="primary"
            disabled={!creation || open.isPending || noOpenable}
          >
            {open.isPending
              ? "Abrindo…"
              : historical
                ? `Abrir ${monthPeriodLabel(form.period)}`
                : "Abrir mês"}
          </Button>
          {onCancel && (
            <Button type="button" variant="ghost" onClick={onCancel}>
              Cancelar
            </Button>
          )}
        </div>
        <p className="text-[11.5px] text-ink-faint">
          {historical
            ? "Abrir um mês histórico o mantém aberto até você fechá-lo em ordem."
            : "Abrir um mês fecha o mês aberto atual."}
        </p>
      </form>
    </Panel>
  );
}
