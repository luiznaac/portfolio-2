// Pure calendar helpers — no React imports here (see AGENTS.md). Pages pass an ISO day in, so the
// proventos window and the tax period are deterministic under test; only `todayIso` reads the clock.

const ISO_DATE = /^(\d{4})-(\d{2})-(\d{2})$/;

// The browser's local calendar day. Building the string from the local fields keeps a 23:30 session
// from jumping to tomorrow's date through UTC.
export function todayIso(now: Date = new Date()): string {
  const year = String(now.getFullYear()).padStart(4, "0");
  const month = String(now.getMonth() + 1).padStart(2, "0");
  const day = String(now.getDate()).padStart(2, "0");
  return `${year}-${month}-${day}`;
}

// The `YYYY-MM` period an ISO day belongs to; a non-ISO input comes back untouched.
export function monthKey(iso: string): string {
  return ISO_DATE.test(iso) ? iso.slice(0, 7) : iso;
}

// The `YYYY-MM` month before the one `iso` belongs to; January walks to the previous December.
export function previousMonthKey(iso: string): string {
  const key = monthKey(iso);
  const match = /^(\d{4})-(\d{2})$/.exec(key);
  if (!match) return key;
  const previous = new Date(Date.UTC(Number(match[1]), Number(match[2]) - 2, 1));
  return `${previous.getUTCFullYear()}-${String(previous.getUTCMonth() + 1).padStart(2, "0")}`;
}

// A strict ISO calendar day: exactly yyyy-mm-dd, the shape the backend and the API use.
export function isIsoDay(value: string): boolean {
  return ISO_DATE.test(value);
}

const BRAZILIAN_DATE = /^(\d{1,2})\/(\d{1,2})\/(\d{4})$/;

function isCalendarDay(year: number, month: number, day: number): boolean {
  if (month < 1 || month > 12 || day < 1 || day > 31) return false;
  const date = new Date(Date.UTC(year, month - 1, day));
  return (
    date.getUTCFullYear() === year && date.getUTCMonth() === month - 1 && date.getUTCDate() === day
  );
}

// Accept the two platform date layouts — ISO (yyyy-mm-dd) and the Brazilian day-first
// (dd/mm/yyyy) — and return the canonical ISO day. A blank is the cleared value; anything else
// that is not a real calendar day returns null, so the caller can keep the last valid day.
export function parseDateInput(text: string): string | null {
  const trimmed = text.trim();
  if (trimmed === "") return "";

  const iso = ISO_DATE.exec(trimmed);
  if (iso !== null) {
    const [, year, month, day] = iso;
    return isCalendarDay(Number(year), Number(month), Number(day)) ? trimmed : null;
  }

  const brazilian = BRAZILIAN_DATE.exec(trimmed);
  if (brazilian !== null) {
    const [, day, month, year] = brazilian;
    return isCalendarDay(Number(year), Number(month), Number(day))
      ? `${year}-${month.padStart(2, "0")}-${day.padStart(2, "0")}`
      : null;
  }

  return null;
}

export function addDays(iso: string, days: number): string {
  const match = ISO_DATE.exec(iso);
  if (!match) return iso;
  const [, year, month, day] = match;
  const shifted = new Date(Date.UTC(Number(year), Number(month) - 1, Number(day) + days));
  return todayIso(new Date(shifted.getUTCFullYear(), shifted.getUTCMonth(), shifted.getUTCDate()));
}

// Whole days from `from` to `to`; negative when `to` is in the past.
export function daysBetween(from: string, to: string): number {
  const a = ISO_DATE.exec(from);
  const b = ISO_DATE.exec(to);
  if (!a || !b) return 0;
  const start = Date.UTC(Number(a[1]), Number(a[2]) - 1, Number(a[3]));
  const end = Date.UTC(Number(b[1]), Number(b[2]) - 1, Number(b[3]));
  return Math.round((end - start) / 86_400_000);
}
