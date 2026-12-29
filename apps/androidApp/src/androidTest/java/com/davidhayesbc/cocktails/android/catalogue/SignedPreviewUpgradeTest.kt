package com.davidhayesbc.cocktails.android.catalogue

import android.graphics.Bitmap
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.davidhayesbc.cocktails.core.data.LocalCocktailRepository
import com.davidhayesbc.cocktails.core.model.*
import com.davidhayesbc.cocktails.shared.db.CocktailsDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

private const val HOME = "Synthetic upgrade home"
private const val TITLE = "Synthetic upgrade sour"
private const val BOTTLE = "Synthetic upgrade gin"
private const val BARCODE = "085246502273"
private const val MARKER = "synthetic-upgrade-test"
private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
private val context get() = instrumentation.targetContext
private fun phase(expected: String) {
    assumeTrue(InstrumentationRegistry.getArguments().getString("upgradeRehearsal") == expected)
}
@Suppress("DEPRECATION")
private fun version(): Long = context.packageManager.getPackageInfo(context.packageName, 0).let {
    if (android.os.Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong()
}
private fun repository() = AndroidSqliteDriver(CocktailsDatabase.Schema, context, "cocktails.db").let {
    it to LocalCocktailRepository(CocktailsDatabase(it))
}

private fun fixtureZip(): ByteArray {
    val file = File.createTempFile("upgrade-fixture", ".sqlite", context.cacheDir)
    try {
        BundledSQLiteDriver().open(file.absolutePath).use { db ->
            val sql = """
                PRAGMA user_version=8;
                CREATE TABLE ingredient(id,name);
                INSERT INTO ingredient VALUES('gin','Gin');
                CREATE TABLE coverage(stocked,required,distance);
                INSERT INTO coverage VALUES('gin','gin',0);
                CREATE TABLE choice(recipe,position,ingredient);
                INSERT INTO choice VALUES('fixture',1,'gin');
                CREATE TABLE requirement(recipe,position,label,quantity,max_quantity,unit,note,optional);
                INSERT INTO requirement VALUES('fixture',1,'Gin',30,NULL,'ml','',0);
                CREATE TABLE recipe(id,family,title,source,origin,instructions,glass,garnish,issues);
                INSERT INTO recipe VALUES('fixture','upgrade-family','Fixture catalogue sour','bar','Synthetic','Stir.','Glass',NULL,'[]');
                CREATE TABLE recipe_quality(recipe,score);
                INSERT INTO recipe_quality VALUES('fixture',90);
                CREATE TABLE decent_detail(recipe,cite_as,creator_credit);
                CREATE TABLE review(recipe,reason,batch,min_servings,max_servings,evidence);
                CREATE TABLE match_rule(required,via,family,kind,reason);
                CREATE TABLE preparation_input(output,ingredient,quantity,unit,policy,position);
                CREATE TABLE preparation(output,method,duration,yield_text,shelf_life,source_url);
                CREATE TABLE barcode_product(gtin14,name,litres,ingredient);
                INSERT INTO barcode_product VALUES('00085246502273','Synthetic upgrade gin','0.75','gin');
                CREATE TABLE barcode_exclusion(gtin14);
                CREATE TABLE alias(label,ingredient);
                CREATE TABLE source(id,repo,revision,notice);
                INSERT INTO source VALUES('bar','Synthetic','1','Synthetic fixture only');
                CREATE TABLE barcode_source(attribution,license_url,source_date);
            """.trimIndent()
            sql.split(';').filter(String::isNotBlank).forEach { statement -> db.prepare(statement.trim()).use { it.step() } }
        }
        val raw = file.readBytes()
        val bytes = ByteArrayOutputStream()
        val manifest = """{"schema":8,"scope":"private-review","counts":{"eligible_recipe":1},"sha256":"${digest(raw)}"}"""
        ZipOutputStream(bytes).use { zip ->
            mapOf("recipes.sqlite" to raw, "manifest.json" to manifest.encodeToByteArray()).forEach { (name, value) ->
                zip.putNextEntry(ZipEntry(name)); zip.write(value); zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    } finally { file.delete() }
}

/** Run only on a freshly installed, signed Preview 42 on a disposable emulator.
 * Never run either upgrade phase on a real user's device or household database. */
class SignedUpgradeSeedTest {
    @Test fun seed() {
        phase("seed")
        assertEquals(42L, version())
        val marker = File(context.filesDir, MARKER)
        assertFalse(marker.exists())
        val (driver, repo) = repository()
        try {
            val now = System.currentTimeMillis()
            repo.initialize(now)
            assertTrue(repo.pantry(repo.locations().first().id).isEmpty())
            assertTrue(repo.recipes().isEmpty())
            val home = requireNotNull(repo.addLocation(HOME, now + 1))
            repo.setPreferredHomeId(home.id)
            val bitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.rgb(180, 120, 40))
            val photo = ByteArrayOutputStream().use { bytes ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, bytes)); bytes.toByteArray()
            }
            bitmap.recycle()
            assertTrue(repo.addIngredient("Gin", "Spirit", InventoryLevel.HALF, home.id, now + 2, BARCODE,
                productName = BOTTLE, productPhotoJpeg = photo, drinkCategory = "Gin"))
            val bottle = repo.pantry(home.id).single()
            assertTrue(repo.updateSavedBottleDetails(bottle.inventoryId, BOTTLE, "Synthetic", "750 mL", "40%", now + 3))
            assertTrue(repo.addRecipeLines(TITLE, listOf(RecipeIngredientDraft("Gin", 30.0, "ml")),
                "Stir.", RecipeStyle.SHORT, nowMillis = now + 4))
            val recipe = repo.recipes().single()
            val member = repo.members().first().id
            assertTrue(repo.setFamilyFavorite(member, recipe.familyId, true, now + 5))
            repo.addTastingNote(recipe.id, member, 4, "Synthetic note", home.id, now + 6)
            val catalogue = CatalogueStore(File(context.noBackupFilesDir, "recipe-catalogue")).install(fixtureZip().inputStream())
            assertTrue(catalogue.match(setOf("gin")).single().first().missing.isEmpty())
            HomePantry(context, home.id).items = setOf("gin")
            marker.writeText(listOf(home.id, bottle.inventoryId, recipe.id.value, digest(photo), member).joinToString("\n"))
        } finally { driver.close() }
    }
}

class SignedUpgradeVerifyTest {
    @Test fun verify() {
        phase("verify")
        assertTrue(version() > 42L)
        val marker = File(context.filesDir, MARKER).readLines()
        assertEquals(5, marker.size)
        val (driver, repo) = repository()
        try {
            repo.initialize(System.currentTimeMillis())
            assertEquals(marker[0], repo.preferredHomeId())
            assertEquals(HOME, repo.locations().single { it.id == marker[0] }.name)
            val bottle = repo.pantry(marker[0]).single()
            assertEquals(marker[1], bottle.inventoryId)
            assertEquals(BOTTLE, bottle.productName)
            assertEquals(InventoryLevel.HALF, bottle.level)
            assertEquals(marker[3], digest(requireNotNull(bottle.photoData)))
            val recipe = repo.recipes().single { it.id.value == marker[2] }
            assertEquals(TITLE, recipe.title)
            assertTrue(recipe.familyId in repo.favoriteFamilyIds(marker[4]))
            assertEquals("Synthetic note", repo.tastingNotes(recipe.id).single().note)
            val index = requireNotNull(CatalogueStore(File(context.noBackupFilesDir, "recipe-catalogue")).current())
            val pantry = HomePantry(context, marker[0])
            assertEquals(setOf("gin"), pantry.items)
            val unified = UnifiedCocktails(index, repo.recipes(), repo.pantry(marker[0]), pantry.items, pantry.choices())
            assertEquals(2, unified.families.size)
            assertTrue(unified.families.all { it.best.drink.missing.isEmpty() })
        } finally { driver.close() }
    }
}
