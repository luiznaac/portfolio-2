package dev.agner.portfolio.usecase.strategy.model

// An Edition Entry's analyst recommendation, as the XP reports print it ("Compra"/"Neutro"/"Venda").
// "Restrito" is the analyst's restricted-recommendation status; it is a distinct rating, not a
// missing one, so it stays on the entry and surfaces as a rating change in the Edition diff.
// The keys are English and cross the API; the pt-BR label lives in the frontend's i18n.
enum class Rating {
    BUY,
    NEUTRAL,
    SELL,
    RESTRICTED,
}
