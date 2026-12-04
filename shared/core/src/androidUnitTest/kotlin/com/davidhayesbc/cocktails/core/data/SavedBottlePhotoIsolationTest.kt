package com.davidhayesbc.cocktails.core.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.davidhayesbc.cocktails.core.model.InventoryLevel
import com.davidhayesbc.cocktails.shared.db.CocktailsDatabase
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SavedBottlePhotoIsolationTest {
    @Test
    fun retakePersistsOnTheSelectedProductWithoutGivingSiblingBottlesItsLabel() {
        withRepository { db, repo ->
            val home = repo.locations().single().id
            val firstPhoto = jpeg(0xAA2233)
            val retake = jpeg(0x2233AA)
            assertTrue(repo.addIngredient(
                "Gin", "Spirit", InventoryLevel.FULL, home, 20,
                barcode = "0012345678905", brand = "Example One",
                productName = "One London Dry", productPhotoJpeg = firstPhoto,
            ))
            assertTrue(repo.addIngredient(
                "Gin", "Spirit", InventoryLevel.LOW, home, 30,
                barcode = "003105474011", brand = "Example Two", productName = "Two London Dry",
            ))
            val before = repo.pantry(home)
            val photographed = before.single { it.brand == "Example One" }
            val sibling = before.single { it.brand == "Example Two" }
            assertEquals(photographed.ingredientId, sibling.ingredientId)
            assertContentEquals(firstPhoto, photographed.photoData)
            assertNull(sibling.photoData)
            assertTrue(repo.updateSavedBottlePhoto(photographed.inventoryId, retake, 40))
            assertFalse(repo.updateSavedBottlePhoto(photographed.inventoryId, byteArrayOf(1, 2, 3), 45))

            val after = LocalCocktailRepository(db).pantry(home)
            val updated = after.single { it.inventoryId == photographed.inventoryId }
            assertContentEquals(retake, updated.photoData)
            assertEquals(photographed.productId, updated.productId)
            assertEquals(photographed.barcode, updated.barcode)
            assertEquals(photographed.level, updated.level)
            assertNull(after.single { it.inventoryId == sibling.inventoryId }.photoData)
        }
    }

    @Test
    fun addPhotoToLegacyIngredientKeepsTheSameInventoryIdentityAndStockLevel() {
        withRepository { db, repo ->
            val home = repo.locations().single().id
            assertTrue(repo.addIngredient("Tonic", "Mixer", InventoryLevel.HALF, home, 20))
            val before = repo.pantry(home).single()
            assertNull(before.productId)
            val label = jpeg(0x45A067)
            assertTrue(repo.updateSavedBottlePhoto(before.inventoryId, label, 30))
            assertFalse(repo.updateSavedBottlePhoto("no-such-bottle", label, 40))

            val after = LocalCocktailRepository(db).pantry(home).single()
            assertEquals(before.inventoryId, after.inventoryId)
            assertEquals(before.ingredientId, after.ingredientId)
            assertEquals(before.level, after.level)
            assertNull(after.barcode)
            assertNotNull(after.productId)
            assertContentEquals(label, after.photoData)
        }
    }

    @Test
    fun sameProductSharesItsLabelAcrossHomesButStockIsIndependent() {
        withRepository { db, repo ->
            val home = repo.locations().single().id
            val cabin = assertNotNull(repo.addLocation("Test cabin", 20)).id
            val barcode = "0012345678905"
            assertTrue(repo.addIngredient("Gin", "Spirit", InventoryLevel.FULL, home, 25, barcode = barcode))
            assertTrue(repo.addIngredient("Gin", "Spirit", InventoryLevel.LOW, cabin, 30, barcode = barcode))
            val homeEntry = repo.pantry(home).single()
            val cabinEntry = repo.pantry(cabin).single()
            assertEquals(assertNotNull(homeEntry.productId), cabinEntry.productId)
            val label = jpeg(0x658311)
            assertTrue(repo.updateSavedBottlePhoto(cabinEntry.inventoryId, label, 35))

            val reopened = LocalCocktailRepository(db)
            val storedHome = reopened.pantry(home).single()
            val storedCabin = reopened.pantry(cabin).single()
            assertContentEquals(label, storedHome.photoData)
            assertContentEquals(label, storedCabin.photoData)
            assertEquals(InventoryLevel.FULL, storedHome.level)
            assertEquals(InventoryLevel.LOW, storedCabin.level)
        }
    }

    private fun withRepository(block: (CocktailsDatabase, LocalCocktailRepository) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            CocktailsDatabase.Schema.create(driver)
            val db = CocktailsDatabase(driver)
            block(db, LocalCocktailRepository(db).also { it.initialize(10) })
        } finally {
            driver.close()
        }
    }

    private fun jpeg(rgb: Int): ByteArray {
        val image = BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until image.height) for (x in 0 until image.width) image.setRGB(x, y, rgb)
        return ByteArrayOutputStream().also { assertTrue(ImageIO.write(image, "jpg", it)) }.toByteArray()
    }
}
