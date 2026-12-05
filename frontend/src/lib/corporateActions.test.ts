import { describe, expect, it } from "vitest";
import type { CorporateAction } from "../api/types.ts";
import {
  appliedHistory,
  catalogBlocked,
  corporateActionDetail,
  corporateActionKindLabel,
  corporateActionRows,
  corporateActionSourceLabel,
  corporateActionStatusLabel,
  initialDraft,
  isCreditCandidate,
  isManualReview,
  resolutionFieldLabel,
  resolutionFields,
  resolutionPayload,
  resolutionReady,
  reviewQueue,
  reviewReason,
  syncReportSummary,
} from "./corporateActions.ts";

const split: CorporateAction = {
  id: 1,
  ticker: "PETR4",
  kind: "SPLIT",
  ex_date: "2026-10-20",
  ratio: 2,
  source: "B3_MOVEMENTS",
  raw_type: "Desdobramento",
  ordinal: 1,
  status: "APPLIED",
  is_applied: true,
};

const group: CorporateAction = {
  ...split,
  id: 2,
  kind: "REVERSE_SPLIT",
  ratio: 10,
};

const reissue: CorporateAction = {
  ...split,
  id: 3,
  kind: "RIGHTS_ISSUE",
  ratio: undefined,
  raw_type: "Subscrição",
  status: "NEEDS_REVIEW",
};

const allotment: CorporateAction = {
  ...split,
  id: 4,
  ticker: "RBRP12",
  kind: "RIGHTS_ALLOTMENT",
  ratio: 0.05,
  target_ticker: "RBRP11",
  granted_quantity: 10,
  source: "DERIVED",
};

describe("corporateActionKindLabel", () => {
  it("renders each kind in pt-BR", () => {
    expect(corporateActionKindLabel("SPLIT")).toBe("Desdobramento");
    expect(corporateActionKindLabel("REVERSE_SPLIT")).toBe("Grupamento");
    expect(corporateActionKindLabel("BONUS_SHARES")).toBe("Bonificação em ações");
    expect(corporateActionKindLabel("TICKER_CHANGE")).toBe("Troca de código");
    expect(corporateActionKindLabel("RIGHTS_ALLOTMENT")).toBe("Provisão de direitos");
    expect(corporateActionKindLabel("OTHER")).toBe("Outro");
  });
});

describe("corporateActionSourceLabel", () => {
  it("names the export and the engine's derived fallback", () => {
    expect(corporateActionSourceLabel("B3_MOVEMENTS")).toBe("B3 · Movimentações");
    expect(corporateActionSourceLabel("DERIVED")).toBe("Derivado");
  });
});

describe("corporateActionStatusLabel", () => {
  it("renders the engine decision", () => {
    expect(corporateActionStatusLabel("APPLIED")).toBe("Aplicado");
    expect(corporateActionStatusLabel("NEEDS_REVIEW")).toBe("Revisar");
  });
});

describe("corporateActionDetail", () => {
  it("explains a quantity event with its factor", () => {
    expect(corporateActionDetail(split)).toBe("×2");
    expect(corporateActionDetail(group)).toBe("÷10");
  });

  it("explains a cash event with its per-share value", () => {
    expect(
      corporateActionDetail({
        ...split,
        kind: "CAPITAL_RETURN",
        ratio: undefined,
        declared_value_per_share: 1.5,
      }),
    ).toBe("R$ 1,50/ação");
  });

  it("explains a ticker change with the new code", () => {
    expect(corporateActionDetail({ ...split, kind: "TICKER_CHANGE", target_ticker: "VALE3" })).toBe(
      "→ VALE3",
    );
  });

  it("explains a rights allotment with its underlying and factor", () => {
    expect(corporateActionDetail(allotment)).toBe("RBRP11 ×0,05");
  });

  it("explains a derived allotment with the units it stood in for", () => {
    expect(
      corporateActionDetail({
        ...allotment,
        source: "DERIVED",
        target_ticker: undefined,
        ratio: undefined,
      }),
    ).toBe("+10 un");
  });

  it("falls back to the export label and then to a dash", () => {
    expect(corporateActionDetail(reissue)).toBe("Subscrição");
    expect(corporateActionDetail({ ...reissue, raw_type: undefined })).toBe("—");
  });
});

describe("corporateActionRows", () => {
  it("carries the derived labels and the review flag", () => {
    const rows = corporateActionRows([split, reissue]);

    expect(rows[0]).toMatchObject({
      key: 1,
      date: "2026-10-20",
      ticker: "PETR4",
      kindLabel: "Desdobramento",
      detail: "×2",
      statusLabel: "Aplicado",
      isReview: false,
    });
    expect(rows[1].isReview).toBe(true);
    expect(rows[1].statusLabel).toBe("Revisar");
  });

  it("labels an acknowledged manual kind as handled, not applied", () => {
    const rows = corporateActionRows([{ ...reissue, status: "APPLIED", is_applied: true }]);

    expect(rows[0].statusLabel).toBe("Tratado");
  });

  it("marks a derived allotment instead of showing an empty provenance", () => {
    const rows = corporateActionRows([{ ...allotment, raw_type: undefined }]);

    expect(rows[0].source).toBe("Derivado");
    expect(rows[0].kindLabel).toBe("Provisão de direitos");
  });

  it("is empty when there is no log", () => {
    expect(corporateActionRows([])).toEqual([]);
  });
});

describe("reviewQueue", () => {
  it("keeps only the rows the engine queued", () => {
    expect(reviewQueue([split, group, reissue]).map((action) => action.id)).toEqual([3]);
  });
});

describe("appliedHistory", () => {
  it("keeps the rows the engine applied", () => {
    expect(appliedHistory([split, group, reissue]).map((action) => action.id)).toEqual([1, 2]);
  });
});

describe("isManualReview", () => {
  it("names the kinds the engine never applies on its own", () => {
    expect(isManualReview(reissue)).toBe(true);
    expect(isManualReview({ ...split, kind: "MERGER" })).toBe(true);
    expect(isManualReview(split)).toBe(false);
    expect(isManualReview(allotment)).toBe(false);
  });
});

describe("an incorporation", () => {
  const incorporation: CorporateAction = {
    ...split,
    id: 7,
    ticker: "RDOR3",
    kind: "INCORPORATION",
    ratio: undefined,
    granted_quantity: 103.31,
    target_ticker: undefined,
    status: "NEEDS_REVIEW",
    is_applied: false,
  };

  it("is a computable conversion resolved by the source code, not a manual acknowledgement", () => {
    expect(isManualReview(incorporation)).toBe(false);
    expect(resolutionFields(incorporation)).toEqual(["target_ticker"]);
    expect(resolutionFieldLabel(incorporation, "target_ticker")).toBe("Código de origem");
    expect(resolutionReady(incorporation, {})).toBe(false);
    expect(resolutionReady(incorporation, { target_ticker: "sula11" })).toBe(true);
    expect(resolutionPayload(incorporation, { target_ticker: "sula11" })).toEqual({
      target_ticker: "SULA11",
    });
  });

  it("explains the granted credit and falls back to the source before it is supplied", () => {
    expect(corporateActionDetail(incorporation)).toBe("+103,31 un");
    expect(corporateActionDetail({ ...incorporation, granted_quantity: undefined })).toBe(
      "origem ausente",
    );
    expect(corporateActionDetail({ ...incorporation, target_ticker: "SULA11" })).toBe(
      "+103,31 un de SULA11",
    );
  });

  it("asks the owner for the source the export never names", () => {
    expect(reviewReason(incorporation)).toBe(
      "A exportação nomeia só o código sobrevivente; informe o código de origem (o ticker convertido).",
    );
  });
});

describe("a quantity-bearing restatement", () => {
  const restatement: CorporateAction = {
    ...split,
    id: 8,
    ticker: "MXRF11",
    kind: "OTHER",
    ratio: undefined,
    granted_quantity: 30,
    raw_type: "Atualização",
    status: "NEEDS_REVIEW",
    is_applied: false,
  };

  it("credits the same ticker by default, with an optional paid cost", () => {
    expect(isCreditCandidate(restatement)).toBe(true);
    expect(isManualReview(restatement)).toBe(false);
    expect(resolutionFields(restatement)).toEqual(["declared_value_per_share"]);
    expect(resolutionFieldLabel(restatement, "declared_value_per_share")).toBe(
      "Custo por cota (opcional)",
    );
    expect(resolutionReady(restatement, {})).toBe(true);
    expect(resolutionPayload(restatement, {})).toEqual({ apply_as_credit: true });
    expect(resolutionPayload(restatement, { declared_value_per_share: "2,5" })).toEqual({
      apply_as_credit: true,
      declared_value_per_share: 2.5,
    });
  });

  it("still allows promoting it to a conversion by supplying the origin code", () => {
    expect(resolutionFields(restatement, "conversion")).toEqual(["target_ticker"]);
    expect(resolutionFieldLabel(restatement, "target_ticker")).toBe("Código de origem");
    expect(resolutionPayload(restatement, { target_ticker: "cple5" }, "conversion")).toEqual({
      target_ticker: "CPLE5",
    });
  });

  it("warns that the credit may be applied to the same code or converted", () => {
    expect(reviewReason(restatement)).toContain("Crédito de cotas");
  });
});

describe("a restatement with no grant", () => {
  const restatement: CorporateAction = {
    ...split,
    id: 9,
    ticker: "CPLE7",
    kind: "OTHER",
    ratio: undefined,
    raw_type: "Atualização",
    status: "NEEDS_REVIEW",
    is_applied: false,
  };

  it("stays a suspected conversion ask for the source code", () => {
    expect(isCreditCandidate(restatement)).toBe(false);
    expect(isManualReview(restatement)).toBe(false);
    expect(resolutionFields(restatement)).toEqual(["target_ticker"]);
    expect(reviewReason(restatement)).toContain("Possível conversão");
  });
});

describe("a quantity credit", () => {
  it("labels its granted units", () => {
    expect(corporateActionKindLabel("CREDIT")).toBe("Crédito de cotas");
    expect(
      corporateActionDetail({ ...split, kind: "CREDIT", ratio: undefined, granted_quantity: 30 }),
    ).toBe("+30 un");
  });
});

describe("a conversion", () => {
  const conversion: CorporateAction = {
    ...split,
    kind: "CONVERSION",
    ratio: undefined,
    granted_quantity: 100,
    target_ticker: "CPLE5",
  };

  it("labels its granted units and the source it converted from", () => {
    expect(corporateActionKindLabel("CONVERSION")).toBe("Conversão de classe");
    expect(corporateActionDetail(conversion)).toBe("+100 un de CPLE5");
    expect(isManualReview(conversion)).toBe(false);
    expect(resolutionFields(conversion)).toEqual(["target_ticker"]);
  });
});

describe("resolutionFields", () => {
  it("offers the field each computable kind needs", () => {
    expect(resolutionFields(split)).toEqual(["ratio"]);
    expect(resolutionFields({ ...split, kind: "BONUS_SHARES" })).toEqual([
      "ratio",
      "declared_value_per_share",
    ]);
    expect(resolutionFields({ ...split, kind: "CAPITAL_RETURN" })).toEqual([
      "declared_value_per_share",
    ]);
    expect(resolutionFields({ ...split, kind: "TICKER_CHANGE" })).toEqual(["target_ticker"]);
    expect(resolutionFields(allotment)).toEqual(["ratio", "target_ticker"]);
  });

  it("offers no data for a manual review kind", () => {
    expect(resolutionFields(reissue)).toEqual([]);
  });
});

describe("reviewReason", () => {
  it("states the missing column for a computable kind", () => {
    expect(reviewReason({ ...split, ratio: undefined })).toBe("A exportação não trouxe o fator.");
    expect(reviewReason({ ...split, kind: "CAPITAL_RETURN", ratio: undefined })).toBe(
      "A exportação não trouxe o valor por ação.",
    );
    expect(
      reviewReason({
        ...split,
        kind: "BONUS_SHARES",
        ratio: undefined,
        declared_value_per_share: 0,
      }),
    ).toBe("A exportação não trouxe o fator.");
    expect(
      reviewReason({
        ...split,
        kind: "BONUS_SHARES",
        ratio: 0.02,
        declared_value_per_share: undefined,
      }),
    ).toBe("A exportação não trouxe o valor por ação.");
    expect(
      reviewReason({
        ...split,
        kind: "BONUS_SHARES",
        ratio: 0.02,
        declared_value_per_share: -1,
      }),
    ).toBe("A exportação não trouxe o valor por ação.");
  });

  it("names the catalog as the blocker for a ticker change that has its new code", () => {
    expect(
      reviewReason({ ...split, kind: "TICKER_CHANGE", target_ticker: "VALE3", ratio: undefined }),
    ).toBe(
      "O ticker de origem não está no catálogo; atualize o catálogo em Ativos · Posições e aplique.",
    );
  });

  it("states the manual decision a review kind needs", () => {
    expect(reviewReason(reissue)).toBe(
      "Sem efeito automático: o motor não aplica Subscrição sozinho.",
    );
  });
});

describe("catalogBlocked", () => {
  it("names the ticker-change row whose source is missing from the catalog", () => {
    expect(
      catalogBlocked({ ...split, kind: "TICKER_CHANGE", target_ticker: "VALE3", ratio: undefined }),
    ).toBe(true);
    expect(catalogBlocked({ ...split, kind: "TICKER_CHANGE", target_ticker: undefined })).toBe(
      false,
    );
    expect(catalogBlocked(split)).toBe(false);
  });
});

describe("initialDraft", () => {
  it("prefills the fields the export already brought", () => {
    expect(initialDraft({ ...split, kind: "BONUS_SHARES", ratio: 0.5 })).toEqual({
      ratio: "0.5",
    });
    expect(
      initialDraft({
        ...split,
        kind: "TICKER_CHANGE",
        ratio: undefined,
        target_ticker: "VALE3",
      }),
    ).toEqual({ target_ticker: "VALE3" });
  });

  it("leaves the missing column empty", () => {
    expect(initialDraft({ ...split, ratio: undefined })).toEqual({});
    expect(initialDraft(reissue)).toEqual({});
  });
});

describe("resolutionReady", () => {
  it("requires every offered field to carry a positive number", () => {
    expect(resolutionReady(split, {})).toBe(false);
    expect(resolutionReady(split, { ratio: "0" })).toBe(false);
    expect(resolutionReady(split, { ratio: "2" })).toBe(true);
    expect(resolutionReady({ ...split, kind: "BONUS_SHARES" }, { ratio: "0,5" })).toBe(false);
    expect(
      resolutionReady(
        { ...split, kind: "BONUS_SHARES" },
        { ratio: "0,5", declared_value_per_share: "1.5" },
      ),
    ).toBe(true);
    expect(
      resolutionReady(
        { ...split, kind: "BONUS_SHARES" },
        { ratio: "0,5", declared_value_per_share: "0" },
      ),
    ).toBe(true);
    expect(
      resolutionReady({ ...split, kind: "CAPITAL_RETURN" }, { declared_value_per_share: "0" }),
    ).toBe(false);
  });

  it("requires a target code for a ticker change and nothing for a manual kind", () => {
    expect(resolutionReady({ ...split, kind: "TICKER_CHANGE" }, { target_ticker: " " })).toBe(
      false,
    );
    expect(resolutionReady({ ...split, kind: "TICKER_CHANGE" }, { target_ticker: "vale3" })).toBe(
      true,
    );
    expect(resolutionReady(reissue, {})).toBe(true);
  });
});

describe("resolutionPayload", () => {
  it("builds the wire body, accepting a decimal comma and normalising the ticker", () => {
    expect(
      resolutionPayload(
        { ...split, kind: "BONUS_SHARES" },
        { ratio: "0,5", declared_value_per_share: "1.5" },
      ),
    ).toEqual({ ratio: 0.5, declared_value_per_share: 1.5 });
    expect(
      resolutionPayload(
        { ...split, kind: "BONUS_SHARES" },
        { ratio: "0,5", declared_value_per_share: "0" },
      ),
    ).toEqual({ ratio: 0.5, declared_value_per_share: 0 });
    expect(
      resolutionPayload({ ...split, kind: "TICKER_CHANGE" }, { target_ticker: "vale3" }),
    ).toEqual({ target_ticker: "VALE3" });
  });

  it("sends an empty body for a manual kind", () => {
    expect(resolutionPayload(reissue, {})).toEqual({});
  });
});

describe("corporateActionSourceLabel paid feed", () => {
  it("names the export and the paid feed", () => {
    expect(corporateActionSourceLabel("B3_MOVEMENTS")).toBe("B3 · Movimentações");
    expect(corporateActionSourceLabel("BRAPI")).toBe("BRAPI");
  });
});

describe("syncReportSummary", () => {
  it("states the window, the counts and the failures in the owner's words", () => {
    const summary = syncReportSummary({
      id: 1,
      started_at: "2026-11-17T12:00:00",
      as_of: "2026-11-17",
      window_from: "2018-03-05",
      window_to: "2026-11-17",
      ticker_count: 2,
      fetched: 9,
      applied: 5,
      parked: 1,
      income: 3,
      failed_tickers: [],
    });

    expect(summary.windowLabel).toBe("2018-03-05 → 2026-11-17 · 2 tickers");
    expect(summary.countsLabel).toBe("9 lidos · 5 aplicados · 1 em revisão · 3 proventos");
    expect(summary.failedLabel).toBe("Nenhuma falha");
  });

  it("names the tickers the provider refused", () => {
    const summary = syncReportSummary({
      id: 2,
      started_at: "2026-11-17T12:00:00",
      as_of: "2026-11-17",
      window_from: "2020-01-02",
      window_to: "2026-11-17",
      ticker_count: 1,
      fetched: 0,
      applied: 0,
      parked: 0,
      income: 0,
      failed_tickers: ["PETR4"],
    });

    expect(summary.windowLabel).toBe("2020-01-02 → 2026-11-17 · 1 ticker");
    expect(summary.failedLabel).toBe("Falharam: PETR4");
  });
});

describe("an event the source never dated", () => {
  const undated: CorporateAction = {
    ...split,
    ex_date: undefined,
    status: "NEEDS_REVIEW",
    is_applied: false,
  };

  it("asks for the ex-date before the kind's own missing column", () => {
    expect(resolutionFields(undated)).toEqual(["ex_date", "ratio"]);
    expect(reviewReason(undated)).toContain("data ex");
  });

  it("keeps the decision disabled until the date is supplied", () => {
    expect(resolutionReady(undated, { ratio: "2" })).toBe(false);
    expect(resolutionReady(undated, { ex_date: "2026-10-20", ratio: "2" })).toBe(true);
  });

  it("sends the supplied date with the rest of the decision", () => {
    expect(resolutionPayload(undated, { ex_date: "2026-10-20", ratio: "2" })).toEqual({
      ex_date: "2026-10-20",
      ratio: 2,
    });
  });
});
