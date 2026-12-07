import test from "node:test";
import assert from "node:assert/strict";
import {
  boundaryValueProblems,
  editionProblems,
  handoffProblems,
  handoffTargetProblems,
  previousPeriod,
  seriesProblems,
  snapshotProblems,
} from "./report-era-guard.mjs";

// The guard's pure checks are the ticket's acceptance criteria in code: the report-era boundary, the
// edition timeline and the Aug handoff. The live runners fetch and hand these functions data; pinning
// the rules here keeps a regression from only surfacing as a red browser run.

test("previousPeriod walks a month backwards across the year boundary", () => {
  assert.equal(previousPeriod("2026-08"), "2026-07");
  assert.equal(previousPeriod("2026-01"), "2025-12");
  assert.equal(previousPeriod("2026-12"), "2026-11");
});

test("seriesProblems accepts a computed era that hands straight into the snapshots", () => {
  const months = [
    { period: "2026-06", source: "computed" },
    { period: "2026-07", source: "computed" },
    { period: "2026-08", source: "snapshot" },
    { period: "2026-09", source: "snapshot" },
    { period: "2026-10", source: "snapshot" },
  ];
  assert.deepEqual(seriesProblems(months), []);
});

test("seriesProblems rejects a gap, a snapshot-first series and a missing boundary", () => {
  assert.match(
    seriesProblems([
      { period: "2026-06", source: "computed" },
      { period: "2026-08", source: "snapshot" },
    ]).join("\n"),
    /gap/,
  );
  assert.match(
    seriesProblems([{ period: "2026-08", source: "snapshot" }]).join("\n"),
    /computed/,
  );
  assert.match(
    seriesProblems([
      { period: "2026-07", source: "computed" },
      { period: "2026-09", source: "snapshot" },
    ]).join("\n"),
    /boundary|gap/,
  );
});

test("editionProblems accepts four active editions with diffs after the first", () => {
  const editions = [
    { reference_month: "2026-08", status: "ACTIVE", diff_from_previous: undefined },
    { reference_month: "2026-09", status: "ACTIVE", diff_from_previous: diff() },
    { reference_month: "2026-10", status: "ACTIVE", diff_from_previous: diff() },
    { reference_month: "2026-11", status: "ACTIVE", diff_from_previous: diff() },
  ];
  assert.deepEqual(editionProblems(editions, ["2026-08", "2026-09", "2026-10", "2026-11"]), []);
});

test("editionProblems rejects a staged edition, a missing month and a missing diff", () => {
  assert.match(
    editionProblems(
      [
        { reference_month: "2026-08", status: "ACTIVE" },
        { reference_month: "2026-09", status: "STAGED", diff_from_previous: diff() },
      ],
      ["2026-08", "2026-09"],
    ).join("\n"),
    /STAGED/,
  );
  assert.match(
    editionProblems([{ reference_month: "2026-08", status: "ACTIVE" }], ["2026-08", "2026-09"]).join("\n"),
    /month/,
  );
  assert.match(
    editionProblems(
      [
        { reference_month: "2026-08", status: "ACTIVE" },
        { reference_month: "2026-09", status: "ACTIVE", diff_from_previous: null },
      ],
      ["2026-08", "2026-09"],
    ).join("\n"),
    /diff/,
  );
});

test("handoffProblems accepts a bucket that gave its units to the report slices", () => {
  const transfers = [
    { ticker: "PETR4", from_strategy_id: 1, to_strategy_id: 2, quantity: 135 },
    { ticker: "PETR4", from_strategy_id: 1, to_strategy_id: 3, quantity: 27 },
  ];
  const summaries = {
    PETR4: {
      custody_quantity: 167,
      slices: [
        { strategy_id: 1, quantity: 5 },
        { strategy_id: 2, quantity: 135 },
        { strategy_id: 3, quantity: 27 },
      ],
    },
  };
  assert.deepEqual(handoffProblems({ transfers, summaries }), []);
});

test("handoffProblems rejects units left in the bucket or missing at the destination", () => {
  const transfers = [{ ticker: "PETR4", from_strategy_id: 1, to_strategy_id: 2, quantity: 135 }];
  assert.match(
    handoffProblems({
      transfers,
      summaries: {
        PETR4: {
          custody_quantity: 167,
          slices: [
            { strategy_id: 1, quantity: 5 },
            { strategy_id: 2, quantity: 135 },
          ],
        },
      },
    }).join("\n"),
    /bucket|1/,
  );
  assert.match(
    handoffProblems({
      transfers,
      summaries: {
        PETR4: {
          custody_quantity: 167,
          slices: [
            { strategy_id: 1, quantity: 32 },
            { strategy_id: 2, quantity: 100 },
          ],
        },
      },
    }).join("\n"),
    /2/,
  );
});

test("handoffTargetProblems accepts report slices that match the plan's whole-unit targets", () => {
  const leaves = [
    { ticker: "PETR4", strategy: "Top Ações", target_quantity: 135 },
    { ticker: "PETR4", strategy: "Top Dividendos Plus", target_quantity: 27 },
    { ticker: "VALE3", strategy: "Top Ações", target_quantity: null },
  ];
  const summaries = {
    PETR4: {
      slices: [
        { strategy_name: "Top Ações", quantity: 135 },
        { strategy_name: "Top Dividendos Plus", quantity: 27 },
      ],
    },
  };
  assert.deepEqual(handoffTargetProblems({ leaves, summaries }), []);
});

test("handoffTargetProblems rejects a report slice short of its Aug target", () => {
  const leaves = [{ ticker: "PETR4", strategy: "Top Ações", target_quantity: 135 }];
  const summaries = { PETR4: { slices: [{ strategy_name: "Top Ações", quantity: 100 }] } };
  assert.match(handoffTargetProblems({ leaves, summaries }).join("\n"), /135/);
});

test("snapshotProblems accepts a fully on-chain close: a report slice and a bucket both re-derive", () => {
  const snapshot = {
    period: "2026-08",
    capital: 120000,
    holdings: [{ ticker: "PETR4", quantity: 167, average_price: 40 }],
    classes: [{ asset_class: "ACOES", actual: 6680 }],
    attributions: [
      { ticker: "PETR4", strategy_id: 9411, quantity: 162 },
      { ticker: "PETR4", strategy_id: 9416, quantity: 5 },
    ],
    strategies: [
      { strategy_id: 9411, strategy: "Top Ações", kind: "REPORT_DRIVEN", value_end: 6480 },
      { strategy_id: 9416, strategy: "Legado Ações", kind: "MANUAL", value_end: 200 },
    ],
  };
  const chainFor = (strategyId) => (strategyId === 9411 ? new Set(["PETR4"]) : undefined);
  assert.deepEqual(
    snapshotProblems([snapshot], ["2026-08"], { chainFor, closedCapital: { "2026-08": 120000 } }),
    [],
  );
});

test("snapshotProblems accepts an off-chain outside remainder a driven close legitimately leaves", () => {
  // Oct exited WEGE3 but no trade sold it: WEGE3 stays attributed but off Top Ações' chain, so the
  // slice re-derives to PETR4 alone. The residual is real; the slice must not be inflated to hide it.
  const snapshot = {
    period: "2026-10",
    capital: 125000,
    holdings: [
      { ticker: "WEGE3", quantity: 54, average_price: 40 },
      { ticker: "PETR4", quantity: 167, average_price: 40 },
    ],
    classes: [{ asset_class: "ACOES", actual: 8840 }],
    attributions: [
      { ticker: "WEGE3", strategy_id: 9411, quantity: 54 },
      { ticker: "PETR4", strategy_id: 9411, quantity: 167 },
    ],
    strategies: [{ strategy_id: 9411, strategy: "Top Ações", kind: "REPORT_DRIVEN", value_end: 6680 }],
  };
  const chainFor = () => new Set(["PETR4"]);
  assert.deepEqual(
    snapshotProblems([snapshot], ["2026-10"], { chainFor, closedCapital: { "2026-10": 125000 } }),
    [],
  );
});

test("snapshotProblems rejects a report slice that silently drops an on-chain ticker", () => {
  // Both WEGE3 and PETR4 are on the chain, but the slice books only PETR4 — the vacuous
  // slices+remainder==total check would pass this; re-deriving the slice does not.
  const snapshot = {
    period: "2026-10",
    capital: 125000,
    holdings: [
      { ticker: "WEGE3", quantity: 54, average_price: 40 },
      { ticker: "PETR4", quantity: 167, average_price: 40 },
    ],
    classes: [{ asset_class: "ACOES", actual: 8840 }],
    attributions: [
      { ticker: "WEGE3", strategy_id: 9411, quantity: 54 },
      { ticker: "PETR4", strategy_id: 9411, quantity: 167 },
    ],
    strategies: [{ strategy_id: 9411, strategy: "Top Ações", kind: "REPORT_DRIVEN", value_end: 6680 }],
  };
  const chainFor = () => new Set(["PETR4", "WEGE3"]);
  assert.match(
    snapshotProblems([snapshot], ["2026-10"], { chainFor }).join("\n"),
    /Top Ações books 6680, its REPORT_DRIVEN holdings value 8840/,
  );
});

test("snapshotProblems rejects a report slice with no Edition chain to re-derive against", () => {
  const snapshot = {
    period: "2026-10",
    holdings: [{ ticker: "PETR4", quantity: 167, average_price: 40 }],
    classes: [{ asset_class: "ACOES", actual: 6680 }],
    attributions: [{ ticker: "PETR4", strategy_id: 9411, quantity: 167 }],
    strategies: [{ strategy_id: 9411, strategy: "Top Ações", kind: "REPORT_DRIVEN", value_end: 6680 }],
  };
  assert.match(snapshotProblems([snapshot], ["2026-10"], { chainFor: () => undefined }).join("\n"), /no Edition chain/);
});

test("snapshotProblems rejects a Snapshot whose Capital is not the month's opened Capital", () => {
  const snapshot = {
    period: "2026-09",
    capital: 99999,
    holdings: [{ ticker: "PETR4", quantity: 167, average_price: 40 }],
    classes: [{ asset_class: "ACOES", actual: 6680 }],
    attributions: [{ ticker: "PETR4", strategy_id: 9411, quantity: 167 }],
    strategies: [{ strategy_id: 9411, strategy: "Top Ações", kind: "REPORT_DRIVEN", value_end: 6680 }],
  };
  const chainFor = () => new Set(["PETR4"]);
  assert.match(
    snapshotProblems([snapshot], ["2026-09"], { chainFor, closedCapital: { "2026-09": 122000 } }).join("\n"),
    /capital 99999, expected the ritual's 122000/,
  );
});

test("snapshotProblems rejects a missing month, an empty book and a broken reconciliation", () => {
  assert.match(snapshotProblems([], ["2026-08"]).join("\n"), /missing/);
  const empty = { period: "2026-08", holdings: [], classes: [], attributions: [], strategies: [] };
  assert.match(snapshotProblems([empty], ["2026-08"]).join("\n"), /holdings|classes|Strategy/);
  const broken = {
    period: "2026-08",
    holdings: [{ ticker: "PETR4", quantity: 167, average_price: 40 }],
    classes: [{ asset_class: "ACOES", actual: 1000 }],
    attributions: [{ ticker: "PETR4", strategy_id: 9411, quantity: 100 }],
    strategies: [{ strategy_id: 9411, strategy: "Top Ações", kind: "REPORT_DRIVEN", value_end: 1000 }],
  };
  const chainFor = () => new Set(["PETR4"]);
  assert.match(snapshotProblems([broken], ["2026-08"], { chainFor }).join("\n"), /class actuals|attributes/);
});

test("boundaryValueProblems accepts a computed era that hands into the first snapshot's book", () => {
  assert.deepEqual(
    boundaryValueProblems({ lastComputedValue: 114520, firstSnapshot: { capital: 120000, caixa: 5480 } }),
    [],
  );
  assert.match(
    boundaryValueProblems({ lastComputedValue: 114520, firstSnapshot: { capital: 130000, caixa: 5480 } }).join("\n"),
    /boundary value/,
  );
  assert.match(boundaryValueProblems({ lastComputedValue: null, firstSnapshot: {} }).join("\n"), /computed/);
});

function diff() {
  return { entered: [{ ticker: "X", weight: 1 }], exited: [], changed: [] };
}
