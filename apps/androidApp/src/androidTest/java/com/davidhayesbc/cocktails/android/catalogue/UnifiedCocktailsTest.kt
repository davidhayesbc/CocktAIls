package com.davidhayesbc.cocktails.android.catalogue

import androidx.test.platform.app.InstrumentationRegistry
import com.davidhayesbc.cocktails.core.model.*
import org.junit.Assert.*
import org.junit.Test

class UnifiedCocktailsTest {
    private val names = mapOf("orange-liqueur" to "Orange liqueur", "lime" to "Lime")
    private val coverage = names.keys.associateWith { mapOf(it to 0) }
    private val index = RecipeIndex(
        names, listOf(
            Formula("catalogue-1", "sidecar", "Example Sour", "bar", "", "Shake.", "", "", 90, "", "",
                listOf(Pour("Orange liqueur", "30 ml", "", false, listOf("orange-liqueur")), Pour("Lime", "10 ml", "", true, listOf("lime")))),
        ), coverage, emptyList(), emptyMap(),
        BottleIndex(mapOf(
            "00085246502273" to Product("Example Orange Liqueur", "0.375", "orange-liqueur"),
            "00085246502280" to Product("Example Orange Liqueur", "0.75", "orange-liqueur"),
        ), emptySet(), names, emptyList(), coverage), "Fixture notices",
    )
    private fun bottle(code: String, size: String, level: InventoryLevel = InventoryLevel.FULL) =
        PantryEntry(code, IngredientId("user-liqueur"), "Orange liqueur", "Spirit", level, null,
            "Example Orange Liqueur", "Example", code, bottleSize = size)
    private fun personal(id: String, family: String) = RecipeDetail(
        RecipeVariantId(id), CocktailFamilyId(family), "Example Sour", "Stir.", "", 1.0, RecipeStyle.SOUR,
        listOf(RecipeLine(IngredientId("different-local-id"), "Orange liqueur", 25.0, "ml", false)),
    )
    private val small = bottle("085246502273", "375 mL")
    private val large = bottle("085246502280", "750 mL")
    private val linked = personal("household-1", "my-sidecar")
    private val unrelated = personal("household-2", "unrelated")
    private val links = mapOf("my-sidecar" to "sidecar")

    @Test fun stableFamiliesDistinctSizesAndLocalCanonicalIngredient() {
        for (held in listOf(small, large)) {
            val results = UnifiedCocktails(index, listOf(linked, unrelated), listOf(held), emptySet(), emptyMap(), links)
            assertEquals(2, results.families.size)
            val family = results.families.single { it.key == "catalogue-family:sidecar" }
            assertEquals(setOf("catalogue:catalogue-1", "personal:household-1"), family.versions.map { it.key }.toSet())
            assertTrue(results.versions.values.all { it.drink.missing.isEmpty() })
            assertEquals("Stir.", results.versions.getValue("personal:household-1").personal?.instructions)
            assertEquals("Shake.", results.versions.getValue("catalogue:catalogue-1").drink.formula.instructions)
        }
        assertNotEquals(index.bottles.resolve(listOf(small), emptyMap()).single().key,
            index.bottles.resolve(listOf(large), emptyMap()).single().key)
        assertNull(index.bottles.resolve(listOf(small.copy(bottleSize = "750 mL")), emptyMap()).single().ingredient)
    }

    @Test fun availabilityAndShoppingAgreeAcrossHomesOutAndRestock() {
        for (entries in listOf(emptyList(), listOf(small.copy(level = InventoryLevel.OUT)), listOf(small.copy(bottleSize = "750 mL")))) {
            val result = UnifiedCocktails(index, listOf(linked), entries, emptySet(), emptyMap(), links)
            assertTrue(result.families.single().versions.all { it.drink.missing.size == 1 })
            val suggestion = result.shoppingSuggestions().single()
            assertEquals("orange-liqueur", suggestion.ingredient)
            assertEquals(1, suggestion.families.size)
        }
        val stocked = UnifiedCocktails(index, listOf(linked), listOf(large), emptySet(), emptyMap(), links)
        assertTrue(stocked.families.single().versions.all { it.drink.missing.isEmpty() })
        assertTrue(stocked.shoppingSuggestions().isEmpty())
    }

    @Test fun noCatalogueStillSupportsPersonalRecipesAndExactLocalStock() {
        val local = personal("custom", "mine")
        val stock = small.copy(ingredientId = local.ingredients.single().ingredientId)
        val result = UnifiedCocktails(null, listOf(local), listOf(stock), emptySet(), emptyMap())
        assertEquals("Ready", result.families.single().best.drink.status)
    }

    @Test fun overlaysRestoreWithoutPackOrTitleGuessing() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("catalogue_personal_v1", android.content.Context.MODE_PRIVATE)
        val previous = CataloguePersonalStore(context).export()
        try {
            prefs.edit().clear().commit()
            val store = CataloguePersonalStore(context)
            store.link("my-sidecar", "sidecar")
            store.setFavorite("catalogue-family:sidecar", "member", true)
            store.addNote("catalogue-1", "member", "home", "Less lime", 4, false, 100)
            val backup = store.export()
            prefs.edit().clear().commit()
            store.restore(backup)
            store.restore(backup)
            assertEquals(links, store.links())
            assertTrue(store.isFavorite("catalogue-family:sidecar", "member"))
            assertEquals("Less lime", store.notes("catalogue-1").single().text)
            assertEquals(setOf("catalogue-1"), store.savedFormulations())
            assertTrue(store.notes("renamed-id-not-same-formula").isEmpty())
        } finally {
            prefs.edit().clear().commit()
            CataloguePersonalStore(context).restore(previous)
        }
    }
}
