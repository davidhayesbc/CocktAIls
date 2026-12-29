package com.davidhayesbc.cocktails.android.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.davidhayesbc.cocktails.android.product.*
import com.davidhayesbc.cocktails.core.model.BottleIntakeDraft
import com.davidhayesbc.cocktails.core.model.InventoryLevel
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NameBottleLookupUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun nameTypingIsLocalAndWebAndTextExtractionAreExplicit() {
        val queries = AtomicReference<String>()
        val networkCalls = AtomicInteger()
        val modelCalls = AtomicInteger()
        val selected = AtomicReference<ReviewedNameMatch>()
        val source = WebPageText("Dubonnet Rouge 750 mL", "https://example.com/us", "Dubonnet Rouge 19% ABV", "Fixture")
        val search = object : WebSearchProvider {
            override suspend fun search(query: String, limit: Int): WebSearchResult {
                networkCalls.incrementAndGet()
                queries.set(query)
                return WebSearchResult.Found(listOf(WebSearchHit("Dubonnet Rouge 750 mL", source.sourceUrl, "US 19% ABV")))
            }
        }
        val page = object : WebPageContentProvider {
            override suspend fun fetch(url: String): WebPageResult {
                networkCalls.incrementAndGet()
                assertEquals(source.sourceUrl, url)
                return WebPageResult.Found(source)
            }
        }
        val draft = BottleIntakeDraft("d","s",1,"3163933575001",null,"Dubonnet Rouge","Wine",null,
            "Dubonnet Rouge",null,null,"750 mL","14.8%",true,true,"h",InventoryLevel.FULL,1)
        compose.setContent {
            MaterialTheme {
                NameBottleLookupDialog(draft, { emptyList() }, search, page,
                    extract = {
                        modelCalls.incrementAndGet()
                        BottleDetailExtractionResult.Found(BottleDetailSuggestions("Fixture","fixture",it.sourceUrl,
                            listOf(BottleFactEvidence(BottleFactField.ABV_PERCENT,"19%","Dubonnet Rouge 19% ABV"))))
                    }, modelAvailable = true, onChooseLocal = { false },
                    onChooseWeb = { selected.set(it); true }, onDismiss = {})
            }
        }
        compose.onNodeWithTag("name-lookup-query").performTextInput(" Canada")
        compose.waitForIdle()
        assertEquals(0, networkCalls.get())
        assertEquals(0, modelCalls.get())
        compose.onNodeWithTag("name-lookup-scroll").performScrollToNode(hasTestTag("name-lookup-web-search"))
        compose.onNodeWithTag("name-lookup-web-search").performClick()
        compose.waitUntil(5000) { networkCalls.get() == 1 }
        assertFalse(queries.get().contains("3163933575001"))
        assertEquals(0, modelCalls.get())
        compose.onNodeWithTag("name-lookup-scroll").performScrollToNode(hasTestTag("name-lookup-select-source"))
        compose.onNodeWithTag("name-lookup-select-source").performClick()
        compose.waitUntil(5000) { modelCalls.get() == 1 }
        compose.onNodeWithTag("name-lookup-scroll").performScrollToNode(hasTestTag("name-lookup-fact-abv_percent"))
        compose.onNodeWithTag("name-lookup-fact-abv_percent").assertIsOff()
        assertNull(selected.get())
        compose.onNodeWithTag("name-lookup-fact-abv_percent").performClick()
        compose.onNodeWithTag("name-lookup-scroll").performScrollToNode(hasTestTag("name-lookup-apply"))
        compose.onNodeWithTag("name-lookup-apply").performClick()
        assertEquals(setOf(BottleFactField.ABV_PERCENT), selected.get().fields)
        assertEquals(2, networkCalls.get())
    }
}
