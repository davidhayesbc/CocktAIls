package com.davidhayesbc.cocktails.android.catalogue

import com.davidhayesbc.cocktails.core.model.InventoryLevel
import com.davidhayesbc.cocktails.core.model.PantryEntry
import com.davidhayesbc.cocktails.core.model.RecipeDetail

internal data class CocktailVersion(
    val key: String,
    val familyKey: String,
    val drink: Drink,
    val personal: RecipeDetail? = null,
) {
    val title get() = drink.formula.title
    val source get() = personal?.sources?.firstOrNull()?.name ?: personal?.let { "Your recipe" }
        ?: sourceName(drink.formula.source)
    val favoriteKey get() = familyKey
}

internal data class CocktailFamilyResult(val key: String, val versions: List<CocktailVersion>) {
    val best get() = versions.first()
}

internal data class CocktailShoppingSuggestion(val ingredient: String, val name: String, val families: List<CocktailFamilyResult>)

/** One immutable availability snapshot per home. Catalogue data stays read-only.
 * Explicit household family links are the only cross-source grouping; names are never identities. */
internal class UnifiedCocktails(
    private val index: RecipeIndex?,
    private val personal: List<RecipeDetail>,
    entries: List<PantryEntry>,
    pantry: Set<String>,
    choices: Map<String, String>,
    private val familyLinks: Map<String, String> = emptyMap(),
) {
    private val active = entries.filter { it.level != InventoryLevel.OUT }
    private val resolved = index?.bottles?.resolve(active, choices).orEmpty()
    private val bottleStock = resolved.mapNotNull { it.ingredient }.toSet()
    val pantryStock = pantry.intersect(index?.names?.keys.orEmpty()) - bottleStock
    val stock = (pantryStock + bottleStock).toSet()
    // A known invalid, excluded or size-conflicting bottle is not implicitly treated as safe
    // stock for a household recipe either. An unclassified personal custom ingredient keeps
    // its explicitly assigned local identity.
    private val localStock = active.filterIndexed { i, _ ->
        index == null || resolved.getOrNull(i)?.let { it.ingredient != null || it.editable } == true
    }.map { localId(it.ingredientId.value) }.toSet()
    private val originals = personal.associateBy { personalKey(it.id.value) }
    private val catalogueFamilies = index?.formulas.orEmpty().map { it.family }.toSet()
    private val personalFormulas = personal.map { recipe ->
        val link = familyLinks[recipe.familyId.value]?.takeIf { it in catalogueFamilies }
        Formula(
            id = personalKey(recipe.id.value), family = link.orEmpty(),
            title = recipe.title, source = "household", origin = "", instructions = recipe.instructions,
            glass = "", garnish = "", score = 100, citation = "", review = "",
            pours = recipe.ingredients.map { line ->
                val canonical = index?.bottles?.ingredientForLabel(line.name)
                Pour(line.name, listOfNotNull(line.amount?.toString(), line.unit).joinToString(" "),
                    line.preparation.orEmpty(), line.optional,
                    listOf(canonical ?: localId(line.ingredientId.value)))
            },
        )
    }
    private val catalogueFormulas = index?.formulas.orEmpty()
    private val engine = index ?: RecipeIndex(emptyMap(), emptyList(), emptyMap(), emptyList(), emptyMap(),
        BottleIndex(emptyMap(), emptySet(), emptyMap(), emptyList(), emptyMap()), "")
    val families = calculate()
    val versions = families.flatMap { it.versions }.associateBy { it.key }

    fun name(id: String): String = index?.names?.get(id)
        ?: personal.asSequence().flatMap { it.ingredients.asSequence() }
            .firstOrNull { localId(it.ingredientId.value) == id }?.name ?: id

    private fun calculate(additional: String? = null): List<CocktailFamilyResult> {
        val newLocal = localStock + listOfNotNull(additional?.takeIf { it.startsWith(LOCAL) })
        val newStock = stock + listOfNotNull(additional?.takeUnless { it.startsWith(LOCAL) })
        val privateDrinks = engine.evaluate(newStock, catalogueFormulas, newLocal).map {
            CocktailVersion(catalogueKey(it.formula.id), catalogueFamilyKey(it.formula.family), it)
        }
        val localDrinks = engine.evaluate(newStock, personalFormulas, newLocal).map { drink ->
            val recipe = originals.getValue(drink.formula.id)
            val family = drink.formula.family.takeIf(String::isNotBlank)?.let(::catalogueFamilyKey)
                ?: personalFamilyKey(recipe.familyId.value)
            CocktailVersion(drink.formula.id, family, drink, recipe)
        }
        return (privateDrinks + localDrinks).groupBy { it.familyKey }.map { (key, variants) ->
            CocktailFamilyResult(key, variants.sortedWith(Comparator { a, b -> drinkRank.compare(a.drink, b.drink) }))
        }.sortedWith(compareBy({ it.best.drink.missing.size }, { normalizeLabel(it.best.title) }, { it.key }))
    }

    /** Re-evaluate candidate additions with exactly the same rules rather than guessing at counts.
     * A single stock addition may unlock multiple formulations, but each family counts once. */
    fun shoppingSuggestions(checkCancelled: () -> Unit = {}): List<CocktailShoppingSuggestion> {
        val ready = families.filter { it.best.drink.missing.isEmpty() }.map { it.key }.toSet()
        val candidates = families.asSequence().filter { it.key !in ready }
            .flatMap { it.versions.asSequence() }.filter { it.drink.missing.size == 1 }
            .flatMap { it.drink.missing.single().pour.choices.asSequence() }.distinct()
            .filter { it !in stock && it !in localStock }.toList()
        return candidates.mapNotNull { candidate ->
            checkCancelled()
            val unlocked = calculate(candidate).filter { it.key !in ready && it.best.drink.missing.isEmpty() }
            if (unlocked.isEmpty()) null else CocktailShoppingSuggestion(candidate, name(candidate), unlocked)
        }.sortedWith(compareByDescending<CocktailShoppingSuggestion> { it.families.size }.thenBy { it.name.lowercase() })
    }

    companion object {
        private const val LOCAL = "household-ingredient:"
        fun localId(id: String) = LOCAL + id
        fun personalKey(id: String) = "personal:$id"
        fun catalogueKey(id: String) = "catalogue:$id"
        fun catalogueFamilyKey(id: String) = "catalogue-family:$id"
        fun personalFamilyKey(id: String) = "personal-family:$id"
    }
}
