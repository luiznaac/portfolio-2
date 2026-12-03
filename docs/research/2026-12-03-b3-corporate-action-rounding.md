---
source: B3 and issuer fatos relevantes, CVM/B3 Ofício Circular 055/2025, and the repo's CorporateActionCalculator, B3MovementsParser and live homelab shapes (counts and public corporate-action facts only, no holder values)
branch: research/b3-corporate-action-rounding
date: 2026-12-03
---

# Does a B3 corporate action ever leave a fractional custody quantity?

Context: the go-live reconstruction produced a handful of positions with a fractional share count after importing the real B3 Movimentação export. A listed-asset custody quantity on B3 is a whole number of shares, so either the event math or the import is wrong. This note settles the issuer/B3 rule and what the export actually carries.

## Verdict

Never. A bonificação, desdobramento or grupamento is executed **always in whole shares**; any fraction the holder is entitled to is grouped with everyone else's fractions, sold in a B3 fraction auction (leilão de fração), and the net proceeds are paid in cash. The app must therefore floor every quantity event to a whole number and never store a fraction. The per-share cost is preserved across the event, so the floored fraction carries its own cost away rather than inflating the remaining shares.

## The rule

An issuer fato relevante states it directly: "a bonificação será efetuada sempre em números inteiros" and "eventuais frações ... serão separadas, agrupadas em números inteiros e vendidas em leilão na B3". The same applies to a grupamento, which B3 documents as whole-share consolidation with the residual fraction sold in auction. Example arithmetic from an issuer notice: 55 shares at a 30% bonus entitle 16.5 new shares, the holder is credited 16, and the 0.5 is auctioned. Whole shares only.

## What the export carries

The real B3 Movimentação export pairs each bonus with two follow-on rows:

- `Bonificação em Ativos` — the bonus event itself, carrying the granted quantity and a factor.
- `Fração em Ativos` — debits the sub-1 fraction from custody, so the custody line returns to a whole number.
- `Leilão de Fração` — the auction sale of the grouped fractions, carrying quantity and unit price (cash).

An engine that applies only the bonus factor keeps the fraction; the `Fração em Ativos` debit is what removes it. Acknowledge-as-handled currently drops both `Fração em Ativos` and `Leilão de Fração`, so the fraction stays and the auction cash is lost (repo issue #508). Flooring the bonus/split at the calculator is the minimal correct fix for the quantity; booking the fraction debit and the auction cash is the #508 follow-up.

## The Copel conversion (a non-rename that looks like one)

Copel's move to the Novo Mercado was a two-stage mandatory conversion, not a simple rename:

- CPLE6 (PNB) → CPLE5 (PNA), 1:1, effective 2025-11-10 with credit 2025-11-12.
- CPLE5 (PNA) → 1 CPLE3 (ON) + 1 CPLE7 (PNC compulsorily redeemable), effective 2025-12-22.
- CPLE7 redeemed automatically at R$ 0,7749 per share, paid 2025-12-30.

brapi's `/api/v2/tickers/renames` does **not** report CPLE6→CPLE3, so the brapi sync never enqueues it. The B3 Movimentação export instead carries the conversion as `Atualização` rows under the new codes (CPLE5, then CPLE3 and CPLE7) plus the CPLE7 `Resgate`. Those labels classify to `OTHER`, which is a review kind: acknowledging them applies no ledger effect, and the resolve path cannot change an `OTHER` into a `TICKER_CHANGE`. The old-code holding therefore never canonicalizes, a later new-code sale runs against no custody and goes negative, and the resgate cash is dropped. This is the #508 gap ("Atualização ... the only signal of a rename/conversion" and "Resgate") plus the #513 alias-semantics gap.

## Implication for the engine

- Floor every quantity event (`SPLIT`, `BONUS_SHARES`, conversion-bearing `TICKER_CHANGE`, and `REVERSE_SPLIT` already does) to scale 0 with `FLOOR`.
- Compute the average price over the whole entitled quantity, not the floored quantity, so the fraction's share of cost leaves with the fraction (consistent with the existing reverse-split path).
- Scale attribution slices with the same floor.
- A held ticker still shows no class until the A6 COTAHIST refresh runs; the catalog holds only the import placeholder before it. Classification is derived from the BDI type on refresh, never guessed at import.

## Sources

- Itaú Unibanco, Fato Relevante — bonificação em ações (10%, fractions sold at auction): https://www.itau.com.br/download-file/v2/d/42787847-4cf6-4461-94a5-40ed237dca33/381dd2fe-c509-52de-0470-bca329d4449b
- Magazine Luiza, Aviso aos Acionistas — bonificação, "sempre em números inteiros", fractions to auction: https://ri.magazineluiza.com.br/Download.aspx?Arquivo=Ri0VTeiCh+8%2F6xAKRGlIxg%3D%3D
- B3, Precificação adequada das ações — grupamento and treatment of fractions: https://www.b3.com.br/pt_br/produtos-e-servicos/solucoes-para-emissores/aumento-de-liquidez/precificacao-adequada-das-acoes/
- Copel, Fato Relevante 12/25 — Unificação PN, PNB→PNA 2025-11-10/12: https://www.rad.cvm.gov.br/ENETWeb/frmDownloadDocumento.aspx?CodigoInstituicao=1&Tela=ext&descTipo=IPE&numProtocolo=1439632
- B3, Ofício Circular 055/2025-VNC — CPLE5→CPLE3 + CPLE7, CPLE7 resgate R$ 0,7749 on 2025-12-30: https://www.b3.com.br/data/files/73/A4/3F/E9/8FAEA9105B12E5A9AC094EA8/OC%20055-2025-VNC%20TRATAMENTO%20DAS%20POSICOES%20GARANTIAS%20E%20DAS%20CARTEIRAS%20DE%20INDICES%20EM%20VIRTUDE%20DA%20CONVERSAO_%20PT.pdf
- Estadão E-Investidor — Copel unifica ações sob CPLE3 a partir de 2025-12-22: https://www.estadao.com.br/einvestidor/cenarios-e-mercado/copel-cple6-cple3-acoes-hoje-negociacao-novo-mercado/
- Repo: `backend/usecase/.../corporateaction/CorporateActionCalculator.kt`, `backend/http-api/.../import/B3MovementsParser.kt`; issues #508, #513, #482.
