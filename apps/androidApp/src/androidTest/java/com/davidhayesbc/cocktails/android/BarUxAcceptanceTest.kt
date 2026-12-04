package com.davidhayesbc.cocktails.android

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.davidhayesbc.cocktails.android.product.stripJpegMetadata
import com.davidhayesbc.cocktails.android.ui.CocktailsApp
import com.davidhayesbc.cocktails.android.ui.theme.CocktailsTheme
import com.davidhayesbc.cocktails.core.data.LocalCocktailRepository
import com.davidhayesbc.cocktails.core.model.InventoryLevel
import com.davidhayesbc.cocktails.shared.db.CocktailsDatabase
import java.io.ByteArrayOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class BarUxAcceptanceTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var driver: AndroidSqliteDriver
    private lateinit var repo: LocalCocktailRepository
    private lateinit var home: String

    @Before fun setup() {
        driver = AndroidSqliteDriver(CocktailsDatabase.Schema, InstrumentationRegistry.getInstrumentation().targetContext, null)
        repo = LocalCocktailRepository(CocktailsDatabase(driver))
        repo.initialize(1_000)
        home = repo.locations().first().id
    }

    @After fun close() { driver.close() }

    @Test fun preciseBottlePhotoDetailsStockAndBackToSameRow() {
        val label = Bitmap.createBitmap(30, 60, Bitmap.Config.ARGB_8888)
        label.eraseColor(android.graphics.Color.rgb(30, 100, 65))
        val bytes = ByteArrayOutputStream().use { output ->
            check(label.compress(Bitmap.CompressFormat.JPEG, 84, output))
            checkNotNull(stripJpegMetadata(output.toByteArray())) { "Could not sanitize the synthetic label JPEG" }
        }
        label.recycle()
        repeat(18) { index ->
            assertTrue(repo.addIngredient("Filler ${index.toString().padStart(2, '0')}", "Spirit", InventoryLevel.FULL, home, 2_000L + 20 * index))
        }
        assertTrue(repo.addIngredient("Gin", "Spirit", InventoryLevel.FULL, home, 3_000,
            brand = "Sample House", productName = "Sample Reserve", productPhotoJpeg = bytes))
        assertTrue(repo.addIngredient("Gin", "Spirit", InventoryLevel.LOW, home, 3_100,
            brand = "Other House", productName = "Other Reserve"))
        val first = repo.pantry(home).single { it.productName == "Sample Reserve" }
        val second = repo.pantry(home).single { it.productName == "Other Reserve" }

        compose.setContent { CocktailsTheme(darkTheme = true) { CocktailsApp(repo) } }
        compose.onNodeWithTag("navigation-my_bar").performClick()
        compose.onNodeWithTag("my-bar-scroll").performScrollToNode(hasTestTag("bottle-row-${first.inventoryId}"))
        compose.onNodeWithTag("stock-${first.inventoryId}").performClick()
        compose.onNodeWithText("Half").performClick()
        compose.onNodeWithTag("saved-bottle-detail").assertDoesNotExist()
        assertEquals(InventoryLevel.HALF, repo.pantry(home).single { it.inventoryId == first.inventoryId }.level)

        compose.onNodeWithTag("bottle-row-${first.inventoryId}").performClick()
        compose.onNodeWithTag("saved-bottle-detail").assertIsDisplayed()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Bottle label").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Bottle label").performClick()
        compose.onNodeWithTag("bottle-photo-preview").assertIsDisplayed()
        compose.onNodeWithTag("zoom-bottle-photo").performClick()
        compose.onNodeWithTag("close-bottle-photo").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("bottle-row-${first.inventoryId}").assertIsDisplayed()

        compose.onNodeWithTag("my-bar-scroll").performScrollToNode(hasTestTag("bottle-row-${second.inventoryId}"))
        compose.onNodeWithTag("bottle-row-${second.inventoryId}").performClick()
        compose.onNodeWithTag("saved-bottle-detail").assertIsDisplayed()
        compose.onNodeWithContentDescription("Bottle label").assertDoesNotExist()
        compose.onNodeWithText("Add label photo").assertIsDisplayed().performClick()
        compose.onNodeWithText("Take photo").assertIsDisplayed()
        compose.onNodeWithText("Choose photo").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("saved-bottle-detail").performScrollToNode(hasTestTag("edit-saved-bottle"))
        compose.onNodeWithTag("edit-saved-bottle").performClick()
        compose.onNodeWithTag("saved-bottle-edit-name").performTextReplacement("Other Reserve Labelled")
        compose.onNodeWithText("Save details").performClick()
        val changed = repo.pantry(home).single { it.inventoryId == second.inventoryId }
        assertEquals("Other Reserve Labelled", changed.productName)
        assertEquals(second.ingredientId, changed.ingredientId)
        assertEquals(second.level, changed.level)
        assertEquals("Sample Reserve", repo.pantry(home).single { it.inventoryId == first.inventoryId }.productName)
    }

    @Test fun compactLargeTextMakeCanStillReachFirstBottleAction() {
        compose.setContent {
            val dpDensity = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(dpDensity, 2f)) {
                CocktailsTheme(darkTheme = true) {
                    Box(Modifier.size(320.dp, 420.dp)) { CocktailsApp(repo) }
                }
            }
        }
        compose.onNodeWithTag("make-scroll").performScrollToNode(hasTestTag("make-add-first-bottle"))
        compose.onNodeWithTag("make-add-first-bottle").assertIsDisplayed().performClick()
        compose.onNodeWithTag("intake-manual-start").assertIsDisplayed()
    }
}
