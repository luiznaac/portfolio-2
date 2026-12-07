// The report-era acceptance guard ([issue #488](https://github.com/luiznaac/portfolio-2/issues/488)).
//
// It reads the running app over its own HTTP edge and checks the ticket's acceptance criteria: the
// four Editions per strategy import and diff and promote, the Aug legacy→report handoff, the
// Aug/Sep/Oct closes with Nov still open, and the performance series continuous across the
// legacy→report boundary. The pure rules live here and are pinned by the node test; the driver calls
// the live `main` once per phase. It writes nothing — the driver owns every mutation.
//
// Run: node tools/acceptance/report-era-guard.mjs --phase handoff --api http://localhost:8510
//      node tools/acceptance/report-era-guard.mjs --phase final   --api http://localhost:8510

import { fileURLToPath } from "node:url";

// The deterministic report-era scenario the seed and the driver build. Ids come from the phase-1
// seed, so the guard names them here rather than re-reading a mapping the runbook already fixed.
export const SCENARIO = {
  strategies: [
    { id: 9411, name: "Top Ações" },
    { id: 9412, name: "Top Dividendos" },
    { id: 9413, name: "Top Small Caps" },
    { id: 9414, name: "Top Dividendos Plus" },
    { id: 9415, name: "Fundamentalista FII" },
  ],
  editionMonths: ["2026-08", "2026-09", "2026-10", "2026-11"],
  closedMonths: ["2026-08", "2026-09", "2026-10"],
  openMonth: "2026-11",
  // The per-month Capital the driven ritual opens each close with — the driver passes these and the
  // guard confirms each frozen Snapshot carries the one its month was opened at.
  closedCapital: { "2026-08": 120000, "2026-09": 122000, "2026-10": 125000 },
  // The Aug→Oct diff the fixtures were shaped to exercise (XpReportEraFixturesTest pins the bytes).
  diffs: {
    9411: {
      "2026-09": { changed: ["ITUB4"] },
      "2026-10": { entered: ["CXSE3"], exited: ["WEGE3"] },
    },
  },
};

// The month before an ISO `YYYY-MM`, across a year boundary.
export function previousPeriod(period) {
  return shiftPeriod(period, -1);
}

// The series must be one unbroken run of months, and the computed (ledger) era must hand straight
// into the first snapshot: at least one computed month, then a snapshot on the very next month.
export function seriesProblems(months) {
  const problems = [];
  if (!Array.isArray(months) || months.length === 0) {
    return ["performance series is empty"];
  }
  for (let index = 1; index < months.length; index += 1) {
    const previous = months[index - 1];
    const current = months[index];
    if (current.period !== nextPeriod(previous.period)) {
      problems.push(`gap in the series between ${previous.period} and ${current.period}`);
    }
  }

  const firstSnapshot = months.findIndex((month) => month.source === "snapshot");
  if (firstSnapshot < 0) {
    problems.push("series has no snapshot point");
  } else if (firstSnapshot === 0) {
    problems.push("series starts at a snapshot; expected a computed era before the boundary");
  } else {
    const before = months[firstSnapshot - 1];
    if (before.source !== "computed") {
      problems.push(`the month before the first snapshot (${before.period}) is not computed`);
    }
    if (previousPeriod(months[firstSnapshot].period) !== before.period) {
      problems.push(`boundary gap: ${before.period} does not precede ${months[firstSnapshot].period}`);
    }
  }
  if (!months.some((month) => month.source === "computed")) {
    problems.push("series has no computed month");
  }
  return problems;
}

// Four editions per strategy, every one promoted (ACTIVE), and a diff stored on every edition after
// the first — the reviewed timeline the report era exists to produce.
export function editionProblems(editions, expectedMonths) {
  const problems = [];
  const list = Array.isArray(editions) ? editions : [];
  const covered = list.map((edition) => edition.reference_month).sort();
  const expected = [...expectedMonths].sort();
  if (JSON.stringify(covered) !== JSON.stringify(expected)) {
    problems.push(`edition months cover ${covered.join(", ") || "none"}, expected ${expected.join(", ")}`);
  }
  for (const edition of list) {
    if (edition.status !== "ACTIVE") {
      problems.push(`${edition.reference_month}: status ${edition.status}, expected ACTIVE`);
    }
  }
  const ordered = [...list].sort((a, b) => a.reference_month.localeCompare(b.reference_month));
  for (const edition of ordered.slice(1)) {
    if (diffIsEmpty(edition.diff_from_previous)) {
      problems.push(`${edition.reference_month}: no diff against the previous active edition`);
    }
  }
  return problems;
}

// The Aug handoff: every transfer moved whole units out of a legacy bucket into a report slice, the
// bucket now holds exactly the custody the transfers did not move, and each destination holds
// exactly what it received.
export function handoffProblems({ transfers, summaries }) {
  const problems = [];
  if (!Array.isArray(transfers) || transfers.length === 0) {
    return ["no transfers were proposed — the Aug handoff never ran"];
  }
  const byTicker = groupBy(transfers, (transfer) => transfer.ticker);
  for (const [ticker, tickerTransfers] of Object.entries(byTicker)) {
    const summary = summaries[ticker];
    if (summary === undefined) {
      problems.push(`${ticker}: no attribution summary`);
      continue;
    }
    const slices = new Map(summary.slices.map((slice) => [slice.strategy_id, Number(slice.quantity)]));
    const movedFrom = new Map();
    const movedTo = new Map();
    for (const transfer of tickerTransfers) {
      const quantity = Number(transfer.quantity);
      if (!(quantity > 0)) problems.push(`${ticker}: a transfer carries non-positive quantity ${transfer.quantity}`);
      if (transfer.from_strategy_id === transfer.to_strategy_id) {
        problems.push(`${ticker}: a transfer moves between the same strategy`);
      }
      movedFrom.set(transfer.from_strategy_id, (movedFrom.get(transfer.from_strategy_id) ?? 0) + quantity);
      movedTo.set(transfer.to_strategy_id, (movedTo.get(transfer.to_strategy_id) ?? 0) + quantity);
    }

    const custody = Number(summary.custody_quantity);
    // The bucket starts holding the whole custody, so after giving exactly `moved` units it keeps
    // the remainder (the deliberate leftover, or zero when the handoff consumed everything).
    for (const [strategyId, moved] of movedFrom) {
      const expected = custody - moved;
      const actual = slices.get(strategyId) ?? 0;
      if (!near(actual, expected)) {
        problems.push(`${ticker}: bucket ${strategyId} holds ${actual}, expected ${expected}`);
      }
    }
    for (const [strategyId, moved] of movedTo) {
      const actual = slices.get(strategyId) ?? 0;
      if (!near(actual, moved)) {
        problems.push(`${ticker}: report slice ${strategyId} holds ${actual}, expected the ${moved} it received`);
      }
    }
    if (summary.attributed_quantity !== undefined && !near(Number(summary.attributed_quantity), custody)) {
      problems.push(`${ticker}: attributed ${summary.attributed_quantity} of ${custody} custody units`);
    }
  }
  return problems;
}

// Value continuity across the boundary: the first snapshot's booked holdings (Capital − Caixa) are
// exactly the computed era's last month-end value, so the series reads as one portfolio, not two.
export function boundaryValueProblems({ lastComputedValue, firstSnapshot }) {
  if (lastComputedValue === null || lastComputedValue === undefined) {
    return ["no computed month to anchor the boundary value"];
  }
  const booked = Number(firstSnapshot.capital) - Number(firstSnapshot.caixa);
  if (!near(Number(lastComputedValue), booked)) {
    return [`boundary value: the computed era ends at ${lastComputedValue}, the first snapshot books ${booked} (capital − caixa)`];
  }
  return [];
}

// "To match the Aug Editions": every report slice must end holding exactly the whole-unit quantity
// the Aug plan targets for its (strategy, ticker) leaf, so a mis-sized transfer cannot pass.
export function handoffTargetProblems({ leaves, summaries }) {  const problems = [];
  for (const leaf of leaves) {
    if (leaf.target_quantity === null || leaf.target_quantity === undefined) continue;
    const summary = summaries[leaf.ticker];
    if (summary === undefined) {
      problems.push(`${leaf.ticker}: no attribution summary`);
      continue;
    }
    const slice = summary.slices.find((candidate) => candidate.strategy_name === leaf.strategy);
    const held = slice === undefined ? 0 : Number(slice.quantity);
    const expected = Number(leaf.target_quantity);
    if (!near(held, expected)) {
      problems.push(`${leaf.ticker} ${leaf.strategy}: holds ${held}, Aug plan targets ${expected}`);
    }
  }
  return problems;
}

// The closed months must freeze a real book, not an empty shell: class actuals reconcile to the valued
// The closed months must freeze a real book, not an empty shell: class actuals reconcile to the valued
// holdings, every held unit is attributed to some slice, each Snapshot carries the Capital its month was
// opened at, and every Strategy slice is re-derived from the ledger — a MANUAL bucket books all its
// attributed units, a REPORT_DRIVEN Strategy books only the attributed units in that month's Edition
// chain. Re-deriving the slice value independently of the close's own `unattributed` field is what makes
// this non-vacuous: a slice that silently drops an on-chain ticker, or books a unit it does not hold,
// fails here even though the close's internal (actual − slices) remainder would still absorb it. The
// off-chain remainder itself is legitimate — a later Edition can drop a held ticker while the synthetic
// run executes no trade to sell it — so it is not required to vanish; only the slices must be right.
export function snapshotProblems(snapshots, expectedMonths, { chainFor, closedCapital } = {}) {
  const problems = [];
  const byPeriod = new Map(snapshots.map((snapshot) => [snapshot.period, snapshot]));
  for (const period of expectedMonths) {
    if (!byPeriod.has(period)) problems.push(`snapshot for ${period} is missing`);
  }
  for (const snapshot of snapshots) {
    const { period } = snapshot;
    const holdings = snapshot.holdings ?? [];
    // The synthetic scenario pins each ticker's stored close equal to its average price (Ações R$ 40,
    // FIIs R$ 100), so the holding's average_price stands in for the month-end close the close book used.
    const price = new Map(holdings.map((holding) => [holding.ticker, Number(holding.average_price)]));
    const value = holdings.reduce((total, holding) => total + Number(holding.quantity) * Number(holding.average_price), 0);
    if (holdings.length === 0) problems.push(`${period}: the snapshot froze no holdings`);

    const expectedCapital = closedCapital?.[period];
    if (expectedCapital !== undefined && !near(Number(snapshot.capital), Number(expectedCapital))) {
      problems.push(`${period}: capital ${snapshot.capital}, expected the ritual's ${expectedCapital}`);
    }

    const classes = snapshot.classes ?? [];
    const classSum = classes.reduce((total, classTotal) => total + Number(classTotal.actual), 0);
    if (classes.length === 0) problems.push(`${period}: the snapshot froze no classes`);
    if (!near(classSum, value)) {
      problems.push(`${period}: class actuals sum ${classSum}, holdings value ${value}`);
    }

    const custody = new Map(holdings.map((holding) => [holding.ticker, Number(holding.quantity)]));
    const attributed = new Map();
    const byStrategy = new Map();
    for (const slice of snapshot.attributions ?? []) {
      attributed.set(slice.ticker, (attributed.get(slice.ticker) ?? 0) + Number(slice.quantity));
      const rows = byStrategy.get(slice.strategy_id) ?? [];
      rows.push({ ticker: slice.ticker, quantity: Number(slice.quantity) });
      byStrategy.set(slice.strategy_id, rows);
    }
    for (const [ticker, quantity] of custody) {
      if (!near(attributed.get(ticker) ?? 0, quantity)) {
        problems.push(`${period}: ${ticker} attributes ${attributed.get(ticker) ?? 0} of ${quantity} custody units`);
      }
    }

    const strategies = snapshot.strategies ?? [];
    if (strategies.length === 0) problems.push(`${period}: the snapshot froze no Strategy slices`);
    for (const slice of strategies) {
      const rows = byStrategy.get(slice.strategy_id) ?? [];
      const valueOf = (row) => row.quantity * (price.get(row.ticker) ?? 0);
      let expected;
      if (slice.kind === "MANUAL") {
        // A bucket has no target chain: every unit attributed to it is inside.
        expected = rows.reduce((total, row) => total + valueOf(row), 0);
      } else {
        const chain = chainFor?.(slice.strategy_id, period);
        if (chain === undefined) {
          problems.push(`${period}: no Edition chain for ${slice.strategy} (${slice.strategy_id})`);
          continue;
        }
        expected = rows.filter((row) => chain.has(row.ticker)).reduce((total, row) => total + valueOf(row), 0);
      }
      if (!near(Number(slice.value_end), expected)) {
        problems.push(
          `${period}: ${slice.strategy} books ${slice.value_end}, its ${slice.kind} holdings value ${expected}`,
        );
      }
    }
  }
  return problems;
}

function nextPeriod(period) {
  return shiftPeriod(period, 1);
}

function shiftPeriod(period, delta) {
  const [year, month] = period.split("-").map(Number);
  const shifted = new Date(Date.UTC(year, month - 1 + delta, 1));
  return `${shifted.getUTCFullYear()}-${String(shifted.getUTCMonth() + 1).padStart(2, "0")}`;
}

function diffIsEmpty(diff) {
  if (!diff) return true;
  return (diff.entered?.length ?? 0) + (diff.exited?.length ?? 0) + (diff.changed?.length ?? 0) === 0;
}

function groupBy(rows, key) {
  return rows.reduce((groups, row) => {
    const value = key(row);
    (groups[value] ??= []).push(row);
    return groups;
  }, {});
}

function near(actual, expected, tolerance = 1e-6) {
  return Math.abs(actual - expected) <= tolerance;
}

function hasDiffEntry(edition, kind, ticker) {
  return (edition.diff_from_previous?.[kind] ?? []).some((entry) => entry.ticker === ticker);
}

async function getJson(api, path) {
  const response = await fetch(`${api}${path}`);
  if (!response.ok) {
    throw new Error(`GET ${path} answered ${response.status}`);
  }
  return response.json();
}

async function checkHandoff(api) {
  const orders = await getJson(api, "/orders");
  const pending = orders.transfers.filter((transfer) => transfer.status === "PENDING");
  if (pending.length > 0) {
    return [`${pending.length} transfer(s) still PENDING after the handoff`];
  }
  const plan = await getJson(api, "/month/current/orders?phase=full");
  const leaves = plan.classes
    .flatMap((classPlan) => classPlan.strategies ?? [])
    .flatMap((strategy) => strategy.tickers ?? []);
  const tickers = [...new Set([...orders.transfers.map((transfer) => transfer.ticker), ...leaves.map((leaf) => leaf.ticker)])];
  const summaries = {};
  for (const ticker of tickers) {
    summaries[ticker] = await getJson(api, `/positions/${encodeURIComponent(ticker)}/attribution`);
  }
  return [
    ...handoffProblems({ transfers: orders.transfers, summaries }),
    ...handoffTargetProblems({ leaves, summaries }),
  ];
}

async function checkFinal(api) {
  const problems = [];

  // Fetch the five report strategies' Editions once: the per-month chains the closed Snapshots' Strategy
  // slices are re-derived against, reused by the Edition checks below.
  const editionsByStrategy = new Map();
  const chains = new Map();
  for (const strategy of SCENARIO.strategies) {
    const editions = await getJson(api, `/strategies/${strategy.id}/editions`);
    editionsByStrategy.set(strategy.id, editions);
    for (const edition of editions) {
      // The on-chain tickers a report slice books: the Edition's weighted entries, matching the plan's
      // effective target chain (every `weight > 0` entry, `do_not_trade` included).
      const tickers = new Set(
        (edition.entries ?? []).filter((entry) => Number(entry.weight) > 0).map((entry) => entry.ticker),
      );
      chains.set(`${strategy.id}|${edition.reference_month}`, tickers);
    }
  }

  const closed = await getJson(api, "/months");
  const closedPeriods = closed.map((month) => month.period).sort();
  for (const period of SCENARIO.closedMonths) {
    if (!closedPeriods.includes(period)) problems.push(`month ${period} is not closed`);
  }

  const current = await getJson(api, "/month/current");
  if (current.month.period !== SCENARIO.openMonth) {
    problems.push(`the open month is ${current.month.period}, expected ${SCENARIO.openMonth}`);
  }

  const series = await getJson(api, "/performance/series");
  problems.push(...seriesProblems(series.months));

  const snapshots = [];
  for (const month of closed.filter((candidate) => SCENARIO.closedMonths.includes(candidate.period))) {
    snapshots.push((await getJson(api, `/months/${month.id}`)).state);
  }
  problems.push(
    ...snapshotProblems(snapshots, SCENARIO.closedMonths, {
      chainFor: (strategyId, period) => chains.get(`${strategyId}|${period}`),
      closedCapital: SCENARIO.closedCapital,
    }),
  );

  const lastComputed = [...series.months].reverse().find((month) => month.source === "computed");
  const firstSnapshot = snapshots.find((snapshot) => snapshot.period === SCENARIO.closedMonths[0]);
  if (firstSnapshot !== undefined) {
    problems.push(
      ...boundaryValueProblems({
        lastComputedValue: lastComputed?.decomposition?.value_end ?? null,
        firstSnapshot,
      }),
    );
  }

  for (const strategy of SCENARIO.strategies) {
    const editions = editionsByStrategy.get(strategy.id);
    problems.push(
      ...editionProblems(editions, SCENARIO.editionMonths).map((problem) => `${strategy.name}: ${problem}`),
    );
    for (const [month, expected] of Object.entries(SCENARIO.diffs[strategy.id] ?? {})) {
      const edition = editions.find((candidate) => candidate.reference_month === month);
      if (edition === undefined) continue;
      for (const ticker of expected.entered ?? []) {
        if (!hasDiffEntry(edition, "entered", ticker)) {
          problems.push(`${strategy.name} ${month}: diff is missing entered ${ticker}`);
        }
      }
      for (const ticker of expected.exited ?? []) {
        if (!hasDiffEntry(edition, "exited", ticker)) {
          problems.push(`${strategy.name} ${month}: diff is missing exited ${ticker}`);
        }
      }
      for (const ticker of expected.changed ?? []) {
        if (!hasDiffEntry(edition, "changed", ticker)) {
          problems.push(`${strategy.name} ${month}: diff is missing changed ${ticker}`);
        }
      }
    }
  }


  const novPlan = await getJson(api, "/month/current/orders?phase=full");
  const leaves = (novPlan.classes ?? []).flatMap((classPlan) => (classPlan.strategies ?? []).flatMap((strategy) => strategy.tickers ?? []));
  if ((novPlan.candidates ?? []).length === 0 && leaves.length === 0) {
    problems.push("the open Nov month has no plan");
  }

  return problems;
}

async function main(argv) {
  const api = flagValue(argv, "--api") ?? "http://localhost:8510";
  const phase = flagValue(argv, "--phase") ?? "final";
  const problems =
    phase === "handoff" ? await checkHandoff(api) : phase === "final" ? await checkFinal(api) : [`unknown phase ${phase}`];

  if (problems.length > 0) {
    console.error(`report-era guard failed (${phase}):\n  ${problems.join("\n  ")}`);
    process.exitCode = 1;
    return;
  }
  console.log(`report-era guard passed (${phase})`);
}

function flagValue(argv, name) {
  const index = argv.indexOf(name);
  return index >= 0 ? argv[index + 1] : undefined;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2)).catch((error) => {
    console.error(`report-era guard crashed: ${error.message}`);
    process.exitCode = 1;
  });
}
