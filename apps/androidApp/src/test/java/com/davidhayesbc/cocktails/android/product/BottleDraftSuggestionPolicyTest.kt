package com.davidhayesbc.cocktails.android.product

import com.davidhayesbc.cocktails.core.data.ReferenceProduct
import com.davidhayesbc.cocktails.core.data.ReferenceProductMatch
import com.davidhayesbc.cocktails.core.data.ReferenceProductPack
import com.davidhayesbc.cocktails.core.model.titleCaseBottleMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BottleDraftSuggestionPolicyTest {
    @Test
    fun reprocessPreservesAllExistingManualValuesAndExplicitlyClearedScalars() {
        val manual = BottleDraftSuggestionFields("My bottle", "My product", "My brand", "700 mL", "41")
        assertEquals(manual, mergeBottleSuggestionFields(manual, "Provider product", "Provider brand",
            emptySet(), "1 L", "50"))
        val cleared = manual.copy(quantity = "", abvPercent = "")
        assertEquals(cleared, mergeBottleSuggestionFields(cleared, "Provider product", "Provider brand",
            setOf(BottleDraftField.QUANTITY, BottleDraftField.ABV_PERCENT), "1 L", "50"))
    }

    @Test
    fun explicitlyClearedBrandAndProductStayEmptyWhenRetryReturnsLateSuggestions() {
        val edited = preserveEditedBottleFields(
            current = emptySet(),
            persisted = setOf(BottleDraftField.BRAND, BottleDraftField.PRODUCT_NAME),
        )

        val afterLateResult = mergeBottleSuggestionFields(
            current = BottleDraftSuggestionFields("Unidentified bottle", "", ""),
            suggestedName = "Auchentoshan Three Wood",
            suggestedBrand = "Auchentoshan",
            editedFields = edited,
        )

        assertEquals("Auchentoshan Three Wood", afterLateResult.ingredientName)
        assertEquals("", afterLateResult.productName)
        assertEquals("", afterLateResult.brand)
    }

    @Test
    fun untouchedFieldsCanStillReceiveSuggestionsAfterUserRetriesLookup() {
        val result = mergeBottleSuggestionFields(
            current = BottleDraftSuggestionFields("Unidentified bottle", "", ""),
            suggestedName = "Auchentoshan Three Wood",
            suggestedBrand = "Auchentoshan",
            editedFields = emptySet(),
        )

        assertEquals(BottleDraftSuggestionFields("Auchentoshan Three Wood", "Auchentoshan Three Wood", "Auchentoshan"), result)
    }

    @Test
    fun automatedMetadataGetsTitleCaseWithoutFlatteningMixedCaseOrAcronyms() {
        assertEquals("Auchentoshan - Three Wood", titleCaseBottleMetadata("AUCHENTOSHAN - THREE WOOD"))
        assertEquals("McGuinness's Añejo XO No. 7", titleCaseBottleMetadata("McGuinness's AÑEJO XO NO. 7"))
        assertEquals("7UP", titleCaseBottleMetadata("7UP"))
        val result = mergeBottleSuggestionFields(
            BottleDraftSuggestionFields("Unidentified bottle", "", ""),
            "AUCHENTOSHAN - THREE WOOD", "AUCHENTOSHAN", emptySet(),
        )
        assertEquals(BottleDraftSuggestionFields("Auchentoshan - Three Wood", "Auchentoshan - Three Wood", "Auchentoshan"), result)
    }

    @Test
    fun restoredCatalogueDraftTitlesLegacyValuesAndPreservesManualEdits() {
        val row = ReferenceProduct(
            "three-wood", "5011333150725", "05011333150725", "AUCHENTOSHAN - THREE WOOD",
            "Spirits", "Whisky", "Single Malt Scotch Whisky", "Scotland",
            "0.750", "1", "43", true, emptyList(),
        )
        val pack = ReferenceProductPack(
            1, "bc-liquor-products", 1, "2026-07-01", "2026-07-01", "hash", "https://example.com",
            "License", "https://example.com/license", false, "2026-07-01", "2026-07-01", "Attribution",
        )
        val match = ReferenceProductMatch(row, pack)
        val legacy = BottleDraftSuggestionFields(row.name, row.name, "", "750 mL", "43")
        val updated = refreshVerifiedCatalogueDraft(legacy, match, emptySet())
        assertEquals(BottleDraftSuggestionFields("Auchentoshan - Three Wood", "Auchentoshan - Three Wood", "Auchentoshan", "750 mL", "43"), updated)
        assertEquals(updated, refreshVerifiedCatalogueDraft(updated, match, emptySet()))
        val manual = legacy.copy(productName = "", ingredientName = "My Three Wood", brand = "MY BRAND")
        assertEquals(manual, refreshVerifiedCatalogueDraft(manual, match, emptySet()))
        val cleared = legacy.copy(productName = "")
        assertEquals(cleared.copy(ingredientName = "Auchentoshan - Three Wood"), refreshVerifiedCatalogueDraft(
            cleared, match, setOf(BottleDraftField.PRODUCT_NAME, BottleDraftField.BRAND),
        ))
        assertNull(match.copy(product = row.copy(name = "THREE WOOD")).suggestedBrand)
        assertNull(match.copy(product = row.copy(name = "SPIRITS - THREE WOOD")).suggestedBrand)
        assertNull(match.copy(source = pack.copy(sourceId = "other")).suggestedBrand)
    }
}
