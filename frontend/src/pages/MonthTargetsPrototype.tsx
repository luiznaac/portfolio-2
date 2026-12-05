// PROTOTYPE — throwaway. Three structural variants of the redesigned "Cadeia de alvos"
// (issue #540): every registered REPORT_DRIVEN strategy present, grouped by class, only the share
// editable, and the "Tickers por estratégia" rung gone. Switch with `?variant=A|B|C` on /plan.
// No persistence, no real mutation — fixtures only, so it runs with just `npm run dev`.
import { type ReactNode, useEffect, useState } from "react";
import { useSearchParams } from "react-router-dom";
import type { AssetClass } from "../api/types.ts";
import { Button } from "../components/Button.tsx";
import { Chip } from "../components/Chip.tsx";
import { ClassBadge } from "../components/ClassBadge.tsx";
import { NumberField } from "../components/NumberField.tsx";
import { Panel } from "../components/Panel.tsx";
import { cn } from "../lib/cn.ts";
import { subClassLabel } from "../lib/fixedIncome.ts";
import { assetClassLabel } from "../lib/month.ts";

type Kind = "REPORT_DRIVEN" | "MANUAL";

interface ProtoStrategy {
  id: number;
  name: string;
  assetClass: AssetClass;
  kind: Kind;
}

const CATALOG: ProtoStrategy[] = [
  { id: 1, name: "Top Dividendos", assetClass: "ACOES", kind: "REPORT_DRIVEN" },
  { id: 2, name: "Small Caps", assetClass: "ACOES", kind: "REPORT_DRIVEN" },
  { id: 3, name: "Top FIIs", assetClass: "FIIS", kind: "REPORT_DRIVEN" },
  { id: 4, name: "Fundamentalista FII", assetClass: "FIIS", kind: "REPORT_DRIVEN" },
  { id: 5, name: "Legado Ações", assetClass: "ACOES", kind: "MANUAL" },
  { id: 6, name: "Legado FIIs", assetClass: "FIIS", kind: "MANUAL" },
];

const EQUITY_CLASSES: AssetClass[] = ["ACOES", "FIIS"];
const RF_SUB_CLASSES = ["FIXED_RATE", "FLOATING_RATE", "INFLATION_LINKED"] as const;
type RfSubClass = (typeof RF_SUB_CLASSES)[number];

const CLASS_INIT: Record<AssetClass, string> = { ACOES: "55", FIIS: "30", RENDA_FIXA: "15" };
const SUB_INIT: Record<RfSubClass, string> = {
  FIXED_RATE: "20",
  FLOATING_RATE: "50",
  INFLATION_LINKED: "30",
};
const SHARE_INIT: Record<number, string> = { 1: "50", 3: "70", 4: "20" };

function number(value: string | undefined): number {
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : 0;
}

function reportStrategies(assetClass: AssetClass): ProtoStrategy[] {
  return CATALOG.filter((s) => s.kind === "REPORT_DRIVEN" && s.assetClass === assetClass).sort(
    (a, b) => a.name.localeCompare(b.name),
  );
}

function manualBucket(assetClass: AssetClass): ProtoStrategy | undefined {
  return CATALOG.find((s) => s.kind === "MANUAL" && s.assetClass === assetClass);
}

function used(shares: Record<number, string>, assetClass: AssetClass): number {
  return reportStrategies(assetClass).reduce((sum, s) => sum + number(shares[s.id]), 0);
}

function restante(shares: Record<number, string>, assetClass: AssetClass): number | null {
  if (!manualBucket(assetClass)) return null;
  return Math.max(0, 100 - used(shares, assetClass));
}

function useFixture() {
  const [classShares, setClassShares] = useState(CLASS_INIT);
  const [subShares, setSubShares] = useState(SUB_INIT);
  const [shares, setShares] = useState<Record<number, string>>(SHARE_INIT);
  const setShare = (id: number, value: string) =>
    setShares((current) => ({ ...current, [id]: value }));
  return { classShares, setClassShares, subShares, setSubShares, shares, setShare };
}

type Fixture = ReturnType<typeof useFixture>;

const VARIANT_NAMES: Record<string, string> = {
  A: "Tabela por classe",
  B: "Painel em colunas",
  C: "Barra de alocação",
};
const VARIANTS = ["A", "B", "C"];
const STEP_SEGMENTS = ["capital", "targets", "plan", "execution", "transfer", "close"];

export function MonthTargetsPrototype() {
  const [params, setParams] = useSearchParams();
  const raw = params.get("variant") ?? "A";
  const variant = VARIANTS.includes(raw) ? raw : "A";

  return (
    <div data-testid="month-targets-prototype">
      <div className="mb-3 flex flex-wrap items-center gap-2">
        <Chip tone="green">Aberto</Chip>
        <span className="font-cond text-[15px] font-semibold">nov/2026</span>
        <span className="text-[13px] text-ink-dim">
          Capital R$ 210.000,00 · Reserva R$ 12.000,00
        </span>
        <Chip tone="amber">protótipo</Chip>
      </div>

      <div className="mb-3">
        <Panel title="Etapas do mês">
          <div className="mb-2 flex gap-1">
            {STEP_SEGMENTS.map((segment, index) => (
              <span
                key={segment}
                className={cn("h-1 flex-1 rounded-xs", index < 2 ? "bg-return-up" : "bg-line")}
              />
            ))}
          </div>
          <div className="font-mono text-[10.5px] tracking-[.08em] text-ink-faint uppercase">
            etapa 2 de 6 · Cadeia de alvos
          </div>
        </Panel>
      </div>

      <div data-testid={`variant-${variant}`}>
        {variant === "A" && <VariantA />}
        {variant === "B" && <VariantB />}
        {variant === "C" && <VariantC />}
      </div>

      <PrototypeSwitcher
        variant={variant}
        onSelect={(next) => {
          const params = new URLSearchParams(window.location.search);
          params.set("variant", next);
          setParams(params, { replace: true });
        }}
      />
    </div>
  );
}

// ---------------------------------------------------------------------------------------------
// Variant A — one console table per equities class; the fixed rungs sit above as a number grid.

function VariantA() {
  const fixture = useFixture();
  return (
    <Panel title="Cadeia de alvos">
      <div className="space-y-6">
        <RungTitle>Por classe</RungTitle>
        <div className="flex flex-wrap gap-3">
          {EQUITY_CLASSES.concat("RENDA_FIXA").map((assetClass) => (
            <NumberField
              key={assetClass}
              label={assetClassLabel(assetClass)}
              value={fixture.classShares[assetClass]}
              onChange={(value) =>
                fixture.setClassShares((current) => ({ ...current, [assetClass]: value }))
              }
            />
          ))}
        </div>

        <RungTitle>Sub-classes de renda fixa</RungTitle>
        <div className="flex flex-wrap gap-3">
          {RF_SUB_CLASSES.map((subClass) => (
            <NumberField
              key={subClass}
              label={subClassLabel(subClass)}
              value={fixture.subShares[subClass]}
              onChange={(value) =>
                fixture.setSubShares((current) => ({ ...current, [subClass]: value }))
              }
            />
          ))}
        </div>

        <RungTitle>Estratégias</RungTitle>
        <div className="space-y-4">
          {EQUITY_CLASSES.map((assetClass) => (
            <ClassTable key={assetClass} assetClass={assetClass} fixture={fixture} />
          ))}
        </div>

        <SaveBar />
      </div>
    </Panel>
  );
}

function ClassTable({ assetClass, fixture }: { assetClass: AssetClass; fixture: Fixture }) {
  const strategies = reportStrategies(assetClass);
  const total = used(fixture.shares, assetClass);
  const remaining = restante(fixture.shares, assetClass);
  return (
    <div>
      <div className="mb-1.5 flex items-center gap-2">
        <ClassBadge assetClass={assetClass} />
        <span className="flex-1" />
        <Chip tone={total > 100 ? "rose" : "neutral"}>
          {total.toFixed(2).replace(".", ",")}% usado
        </Chip>
      </div>
      <div className="overflow-hidden rounded-panel border border-line">
        <table className="w-full border-collapse text-[13px]">
          <thead>
            <tr>
              <th className="bg-panel-2 px-2.5 py-1.5 text-left font-mono text-[10.5px] tracking-[.1em] text-faint uppercase">
                Estratégia
              </th>
              <th className="w-40 bg-panel-2 px-2.5 py-1.5 text-right font-mono text-[10.5px] tracking-[.1em] text-faint uppercase">
                Participação (%)
              </th>
            </tr>
          </thead>
          <tbody>
            {strategies.map((strategy) => (
              <tr key={strategy.id} className="border-t border-line-soft">
                <td className="px-2.5 py-1.5 text-ink">{strategy.name}</td>
                <td className="px-2.5 py-1.5 text-right">
                  <input
                    type="number"
                    step="0.01"
                    placeholder="—"
                    value={fixture.shares[strategy.id] ?? ""}
                    onChange={(event) => fixture.setShare(strategy.id, event.target.value)}
                    className="w-24 rounded-sm border border-line bg-surface-2 px-2 py-1 text-right text-[13px] text-ink"
                  />
                </td>
              </tr>
            ))}
            {remaining !== null && (
              <tr className="border-t border-line-soft bg-panel-2">
                <td className="px-2.5 py-1.5 text-ink-dim">
                  restante — {manualBucket(assetClass)?.name}, sem alvo
                </td>
                <td className="px-2.5 py-1.5 text-right font-mono text-ink-dim">
                  {remaining.toFixed(2).replace(".", ",")}%
                </td>
              </tr>
            )}
          </tbody>
        </table>
      </div>
    </div>
  );
}

// ---------------------------------------------------------------------------------------------
// Variant B — dominant columns, one per class, the share as a large inline number.

function VariantB() {
  const fixture = useFixture();
  return (
    <Panel title="Cadeia de alvos">
      <div className="space-y-4">
        <div className="flex flex-wrap gap-3">
          {EQUITY_CLASSES.concat("RENDA_FIXA").map((assetClass) => (
            <NumberField
              key={assetClass}
              label={`${assetClassLabel(assetClass)} · % do Capital`}
              value={fixture.classShares[assetClass]}
              onChange={(value) =>
                fixture.setClassShares((current) => ({ ...current, [assetClass]: value }))
              }
            />
          ))}
        </div>

        <div className="grid gap-3 md:grid-cols-3">
          {EQUITY_CLASSES.map((assetClass) => (
            <ClassColumn key={assetClass} assetClass={assetClass} fixture={fixture} />
          ))}
          <div className="rounded-panel border border-line bg-panel-2 p-2.5">
            <div className="mb-2 flex items-center gap-2">
              <ClassBadge assetClass="RENDA_FIXA" />
            </div>
            <div className="space-y-2">
              {RF_SUB_CLASSES.map((subClass) => (
                <label key={subClass} className="flex flex-col gap-1 text-[12.5px] text-ink-dim">
                  {subClassLabel(subClass)}
                  <input
                    type="number"
                    step="0.01"
                    value={fixture.subShares[subClass]}
                    onChange={(event) =>
                      fixture.setSubShares((current) => ({
                        ...current,
                        [subClass]: event.target.value,
                      }))
                    }
                    className="rounded-sm border border-line bg-surface-2 px-2 py-1.5 text-right text-[13px] text-ink"
                  />
                </label>
              ))}
            </div>
          </div>
        </div>

        <SaveBar />
      </div>
    </Panel>
  );
}

function ClassColumn({ assetClass, fixture }: { assetClass: AssetClass; fixture: Fixture }) {
  const strategies = reportStrategies(assetClass);
  const total = used(fixture.shares, assetClass);
  const remaining = restante(fixture.shares, assetClass);
  return (
    <div className="rounded-panel border border-line bg-panel-2 p-2.5">
      <div className="mb-2 flex items-center gap-2">
        <ClassBadge assetClass={assetClass} />
        <span className="flex-1" />
        <Chip tone={total > 100 ? "rose" : "neutral"}>{total.toFixed(0)}% de 100</Chip>
      </div>
      <div className="mb-2 h-1.5 overflow-hidden rounded-xs bg-line">
        <div
          className="h-full rounded-xs bg-action"
          style={{ width: `${Math.min(100, total)}%` }}
        />
      </div>
      <div className="space-y-2">
        {strategies.map((strategy) => (
          <label key={strategy.id} className="flex items-center gap-2 text-[13px] text-ink">
            <span className="flex-1 truncate">{strategy.name}</span>
            <input
              type="number"
              step="0.01"
              placeholder="—"
              value={fixture.shares[strategy.id] ?? ""}
              onChange={(event) => fixture.setShare(strategy.id, event.target.value)}
              className="w-20 rounded-sm border border-line bg-surface-2 px-2 py-1 text-right text-[13px] text-ink"
            />
          </label>
        ))}
        {remaining !== null && (
          <div className="flex items-center gap-2 border-t border-line-soft pt-2 text-[12.5px] text-ink-dim">
            <span className="flex-1 truncate">{manualBucket(assetClass)?.name} · legado</span>
            <span className="font-mono">{remaining.toFixed(2).replace(".", ",")}%</span>
          </div>
        )}
      </div>
    </div>
  );
}

// ---------------------------------------------------------------------------------------------
// Variant C — the 100% allocation bar is the primary affordance; shares edit beneath it.

function VariantC() {
  const fixture = useFixture();
  return (
    <Panel title="Cadeia de alvos">
      <div className="space-y-6">
        <RungTitle>Por classe</RungTitle>
        <div className="flex flex-wrap gap-3">
          {EQUITY_CLASSES.concat("RENDA_FIXA").map((assetClass) => (
            <NumberField
              key={assetClass}
              label={assetClassLabel(assetClass)}
              value={fixture.classShares[assetClass]}
              onChange={(value) =>
                fixture.setClassShares((current) => ({ ...current, [assetClass]: value }))
              }
            />
          ))}
        </div>

        <RungTitle>Estratégias · barra de 100% por classe</RungTitle>
        <div className="space-y-5">
          {EQUITY_CLASSES.map((assetClass) => (
            <AllocationRow key={assetClass} assetClass={assetClass} fixture={fixture} />
          ))}
        </div>

        <RungTitle>Sub-classes de renda fixa</RungTitle>
        <div className="space-y-2">
          <div className="flex h-3 overflow-hidden rounded-xs bg-line">
            {RF_SUB_CLASSES.map((subClass) => (
              <div
                key={subClass}
                className="h-full bg-violet"
                style={{ width: `${Math.min(100, number(fixture.subShares[subClass]))}%` }}
              />
            ))}
          </div>
          <div className="flex flex-wrap gap-3">
            {RF_SUB_CLASSES.map((subClass) => (
              <NumberField
                key={subClass}
                label={subClassLabel(subClass)}
                value={fixture.subShares[subClass]}
                onChange={(value) =>
                  fixture.setSubShares((current) => ({ ...current, [subClass]: value }))
                }
              />
            ))}
          </div>
        </div>

        <SaveBar />
      </div>
    </Panel>
  );
}

const SEGMENT_TONES = ["bg-action", "bg-violet", "bg-return-up", "bg-attention"];

function AllocationRow({ assetClass, fixture }: { assetClass: AssetClass; fixture: Fixture }) {
  const strategies = reportStrategies(assetClass);
  const total = used(fixture.shares, assetClass);
  const remaining = restante(fixture.shares, assetClass);
  return (
    <div>
      <div className="mb-1.5 flex items-center gap-2">
        <ClassBadge assetClass={assetClass} />
        <span className="flex-1" />
        <span className="font-mono text-[11.5px] text-ink-dim">
          {total.toFixed(2).replace(".", ",")}% / 100%
        </span>
      </div>
      <div className="flex h-4 overflow-hidden rounded-sm bg-line">
        {strategies.map((strategy, index) => {
          const width = Math.min(100, number(fixture.shares[strategy.id]));
          if (width <= 0) return null;
          return (
            <div
              key={strategy.id}
              className={cn("h-full", SEGMENT_TONES[index % SEGMENT_TONES.length])}
              style={{ width: `${width}%` }}
              title={`${strategy.name} ${width}%`}
            />
          );
        })}
        {remaining !== null && remaining > 0 && (
          <div className="h-full bg-panel-3" style={{ width: `${remaining}%` }} />
        )}
      </div>
      <div className="mt-2 flex flex-wrap gap-3">
        {strategies.map((strategy) => (
          <label key={strategy.id} className="flex flex-col gap-1 text-[12.5px] text-ink-dim">
            {strategy.name}
            <input
              type="number"
              step="0.01"
              placeholder="—"
              value={fixture.shares[strategy.id] ?? ""}
              onChange={(event) => fixture.setShare(strategy.id, event.target.value)}
              className="w-24 rounded-sm border border-line bg-surface-2 px-2 py-1 text-right text-[13px] text-ink"
            />
          </label>
        ))}
        {remaining !== null && (
          <div className="flex flex-col gap-1 text-[12.5px] text-ink-dim">
            {manualBucket(assetClass)?.name} · restante
            <span className="rounded-sm border border-line bg-panel-3 px-2 py-1 text-right font-mono text-[13px] text-muted">
              {remaining.toFixed(2).replace(".", ",")}%
            </span>
          </div>
        )}
      </div>
    </div>
  );
}

// ---------------------------------------------------------------------------------------------
// Shared chrome.

function RungTitle({ children }: { children: ReactNode }) {
  return (
    <h3 className="font-cond text-[12.5px] font-bold tracking-[.04em] text-ink-dim uppercase">
      {children}
    </h3>
  );
}

function SaveBar() {
  const [saved, setSaved] = useState(false);
  return (
    <div className="flex flex-wrap items-center gap-3 border-t border-line-soft pt-3">
      <Button variant="primary" onClick={() => setSaved(true)}>
        Salvar alvos
      </Button>
      <span className="text-[11.5px] text-ink-faint">
        protótipo — sem persistência, o payload enviaria só{` { strategy_id, percentage }`}
      </span>
      {saved && <Chip tone="green">Alvos salvos (protótipo)</Chip>}
    </div>
  );
}

function PrototypeSwitcher({
  variant,
  onSelect,
}: {
  variant: string;
  onSelect: (variant: string) => void;
}) {
  const cycle = (step: number) => {
    const index = VARIANTS.indexOf(variant);
    onSelect(VARIANTS[(index + step + VARIANTS.length) % VARIANTS.length]);
  };

  useEffect(() => {
    function onKey(event: KeyboardEvent) {
      const target = event.target as HTMLElement | null;
      if (
        target?.tagName === "INPUT" ||
        target?.tagName === "TEXTAREA" ||
        target?.isContentEditable
      ) {
        return;
      }
      if (event.key === "ArrowLeft") {
        onSelect(VARIANTS[(VARIANTS.indexOf(variant) - 1 + VARIANTS.length) % VARIANTS.length]);
      }
      if (event.key === "ArrowRight") {
        onSelect(VARIANTS[(VARIANTS.indexOf(variant) + 1) % VARIANTS.length]);
      }
    }
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [variant, onSelect]);

  return (
    <div className="fixed bottom-5 left-1/2 z-50 flex -translate-x-1/2 items-center gap-2 rounded-full border border-line bg-panel-3 px-3 py-1.5 shadow-lg">
      <button
        type="button"
        aria-label="variante anterior"
        onClick={() => cycle(-1)}
        className="rounded-full px-2 text-ink hover:bg-panel-2"
      >
        ←
      </button>
      <span className="font-mono text-[11.5px] tracking-[.06em] text-ink uppercase">
        {variant} ({VARIANT_NAMES[variant]})
      </span>
      <button
        type="button"
        aria-label="próxima variante"
        onClick={() => cycle(1)}
        className="rounded-full px-2 text-ink hover:bg-panel-2"
      >
        →
      </button>
    </div>
  );
}
