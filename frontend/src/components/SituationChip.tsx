import type { ImportRowSituation } from "../api/types.ts";
import { Chip, type ChipTone } from "./Chip.tsx";

// The per-row review verdict renders as a chip (the reference's `.chip`), not a status badge.
// A repeat is a valid occurrence (the same trade made twice, or a re-upload already in the ledger),
// not a problem: it keeps a neutral tone so the review reserves attention/error colours for rows
// that actually need a decision. The counts line already states them as information.
const STYLES: Record<ImportRowSituation, { label: string; tone: ChipTone }> = {
  new: { label: "Novo", tone: "green" },
  duplicate_in_file: { label: "Repetida no arquivo", tone: "neutral" },
  duplicate_in_ledger: { label: "Já no livro", tone: "neutral" },
  error: { label: "Atenção", tone: "rose" },
};

export function SituationChip({ situation }: { situation: ImportRowSituation }) {
  const { label, tone } = STYLES[situation];
  return <Chip tone={tone}>{label}</Chip>;
}
