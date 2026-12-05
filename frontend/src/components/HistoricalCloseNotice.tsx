import { historicalCloseNotice } from "../lib/fechamento.ts";
import { periodEndLabel } from "../lib/month.ts";

// The one amber as-of notice Fechamentos and Mês atual step 6 render for a historical close. It
// names the exact date the Snapshot freezes, so the irreversible write is explicit before it runs.
export function HistoricalCloseNotice({ period }: { period: string }) {
  return (
    <div
      data-testid="historical-close-notice"
      className="mb-3 rounded-[3px] border border-line-soft bg-surface-2 px-3 py-2 text-[12px] leading-[1.5] text-attention"
    >
      {historicalCloseNotice(periodEndLabel(period))}
    </div>
  );
}
