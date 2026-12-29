package com.davidhayesbc.cocktails.android.catalogue

internal data class Pour(val label: String, val amount: String, val note: String, val optional: Boolean, val choices: List<String>,
    val quantity: Double? = null, val maxQuantity: Double? = null, val unit: String = "")
internal data class Formula(
    val id: String, val family: String, val title: String, val source: String, val origin: String,
    val instructions: String, val glass: String, val garnish: String, val score: Int,
    val citation: String, val review: String, val pours: List<Pour>, val servings: Double? = null,
) {
    val search = normalizeLabel(title + " " + pours.joinToString(" ") { it.label })
}
internal data class Alternative(val required: String, val via: String, val family: String, val kind: Fit, val reason: String)
internal data class Input(val id: String, val amount: String, val policy: String)
internal data class Preparation(val id: String, val method: String, val details: String, val inputs: List<Input>)
internal enum class Fit(val label: String) {
    EXACT("Exact"), EQUIVALENT("Equivalent"), PREPARE("Prepare"), SWAP("Substitution"), MISSING("Missing")
}
internal data class Offer(
    val kind: Fit, val held: String, val distance: Int = 0, val reason: String = "",
    val steps: List<Step> = emptyList(),
)
internal data class Step(val prep: Preparation, val inputs: List<Offer>)
internal data class MatchedPour(val pour: Pour, val offer: Offer)
internal data class Drink(val formula: Formula, val lines: List<MatchedPour>) {
    private val required = lines.filterNot { it.pour.optional }
    val missing = required.filter { it.offer.kind == Fit.MISSING }.distinctBy { it.pour.choices.toSet() }
    val steps = required.flatMap { it.offer.steps }.distinctBy { it.prep.id }
    val swaps = required.count { it.offer.kind == Fit.SWAP }
    val equivalents = required.count { it.offer.kind == Fit.EQUIVALENT } +
        steps.sumOf { step -> step.inputs.count { it.kind == Fit.EQUIVALENT } }
    val status = when {
        missing.isNotEmpty() -> "Missing " + missing.size
        swaps > 0 -> "With substitution"
        steps.isNotEmpty() -> "With preparation"
        equivalents > 0 -> "With equivalent"
        else -> "Ready"
    }
}

internal class RecipeIndex(
    val names: Map<String, String>,
    val formulas: List<Formula>,
    val coverage: Map<String, Map<String, Int>>,
    val alternatives: List<Alternative>,
    val preparations: Map<String, Preparation>,
    val bottles: BottleIndex,
    val notices: String,
) {
    // Direct stock, equivalent, preparation, substitution. Never chain substitutions or use browse ancestry.
    fun match(stock: Set<String>): List<List<Drink>> =
        evaluate(stock, formulas).groupBy { it.formula.family }.values.map { it.sortedWith(drinkRank) }
            .sortedWith(compareBy({ it.first().missing.size }, { it.first().formula.title.lowercase() }))

    // Household requirements can use exact local IDs where no catalogue identity exists.
    // Only explicitly supplied local stock receives self-coverage.
    fun evaluate(stock: Set<String>, recipes: List<Formula>, localStock: Set<String> = emptySet()): List<Drink> {
        val direct = mutableMapOf<String, MutableList<Offer>>()
        stock.sorted().forEach { id ->
            coverage[id].orEmpty().forEach { (target, distance) ->
                direct.getOrPut(target) { mutableListOf() }.add(Offer(Fit.EXACT, id, distance))
            }
        }
        localStock.forEach { id ->
            direct.getOrPut(id) { mutableListOf() }.add(Offer(Fit.EXACT, id))
        }
        val relaxed = alternatives.groupBy { it.required }
        val order = compareBy<Offer>({ it.kind }, { it.distance }, { it.held })
        fun best(id: String, family: String, policy: String? = null): Offer? {
            val exact = direct[id].orEmpty().filter { policy != "identity" || it.held == id }.minWithOrNull(order)
            if (exact != null) return exact
            if (policy != null && policy != "equivalent") return null
            return relaxed[id].orEmpty().asSequence()
                .filter { (it.family.isEmpty() || it.family == family) && (policy == null || it.kind == Fit.EQUIVALENT) }
                .flatMap { rule -> direct[rule.via].orEmpty().asSequence().map {
                    it.copy(kind = rule.kind, reason = rule.reason)
                } }.minWithOrNull(order)
        }
        val plans = mutableMapOf<String, Offer?>()
        fun prepare(id: String, trail: Set<String>): Offer? {
            val prep = preparations[id] ?: return null
            if (id in plans) return plans[id]
            require(id !in trail && trail.size < 32)
            val inputs = prep.inputs.map { input ->
                best(input.id, "", input.policy) ?: prepare(input.id, trail + id) ?: run {
                    plans[id] = null
                    return null
                }
            }
            val steps = inputs.flatMap { it.steps }.distinctBy { it.prep.id } + Step(prep, inputs)
            return Offer(Fit.PREPARE, id, steps = steps).also { plans[id] = it }
        }
        return recipes.map { formula ->
            Drink(formula, formula.pours.map { pour ->
                val offer = pour.choices.mapNotNull { id ->
                    val found = best(id, formula.family)
                    if (found == null || found.kind == Fit.SWAP) prepare(id, emptySet()) ?: found else found
                }.minWithOrNull(order)
                MatchedPour(pour, offer ?: Offer(Fit.MISSING, ""))
            })
        }
    }
}

internal val drinkRank = compareBy<Drink>({ it.missing.size }, { it.swaps }, { it.steps.size }, { it.equivalents }, { -it.formula.score }, { it.formula.id })
