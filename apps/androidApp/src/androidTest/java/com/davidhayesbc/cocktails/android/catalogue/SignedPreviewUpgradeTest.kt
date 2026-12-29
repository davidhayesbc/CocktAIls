package com.davidhayesbc.cocktails.android.catalogue

import android.graphics.Bitmap
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.davidhayesbc.cocktails.android.product.stripJpegMetadata
import com.davidhayesbc.cocktails.core.data.LocalCocktailRepository
import com.davidhayesbc.cocktails.core.interchange.isProductPhotoJpeg
import com.davidhayesbc.cocktails.core.model.*
import com.davidhayesbc.cocktails.shared.db.CocktailsDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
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
private fun repository(databaseName: String = "cocktails.db") = AndroidSqliteDriver(CocktailsDatabase.Schema, context, databaseName).let {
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
                INSERT INTO requirement VALUES('fixture',1,'Gin','30',NULL,'ml','',0);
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

/** Same canonical photo format as the label capture path. Android encoders
 * may include ICC/EXIF segments even for a locally generated bitmap. */
private fun fixturePhoto(): ByteArray {
    val bitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
    val encoded = try {
        bitmap.eraseColor(android.graphics.Color.rgb(180, 120, 40))
        ByteArrayOutputStream().use { bytes ->
            assertTrue("Encode synthetic bottle photo", bitmap.compress(Bitmap.CompressFormat.JPEG, 95, bytes))
            bytes.toByteArray()
        }
    } finally { bitmap.recycle() }
    val photo = requireNotNull(stripJpegMetadata(encoded))
    assertTrue("Fixture must pass repository JPEG validation", isProductPhotoJpeg(photo))
    val decoded = requireNotNull(android.graphics.BitmapFactory.decodeByteArray(photo, 0, photo.size))
    try {
        assertEquals(40, decoded.width)
        assertEquals(40, decoded.height)
    } finally { decoded.recycle() }
    return photo
}

private fun seedFixture(repo: LocalCocktailRepository, catalogueRoot: File, marker: File) {
    val now = System.currentTimeMillis()
    assertFalse(marker.exists())
    repo.initialize(now)
    assertTrue(repo.pantry(repo.locations().first().id).isEmpty())
    assertTrue(repo.recipes().isEmpty())
    val home = requireNotNull(repo.addLocation(HOME, now + 1))
    repo.setPreferredHomeId(home.id)
    assertNotNull("Fixture GTIN is valid", normalizeGtinForLookup(BARCODE))
    val photo = fixturePhoto()
    assertTrue("Create synthetic bottle in original app", repo.addIngredient("Gin", "Spirit", InventoryLevel.HALF,
        home.id, now + 2, BARCODE, productName = BOTTLE, productPhotoJpeg = photo, drinkCategory = "Gin"))
    val bottle = repo.pantry(home.id).single()
    assertTrue("Set bottle package facts", repo.updateSavedBottleDetails(bottle.inventoryId, BOTTLE, "Synthetic", "750 mL", "40%", now + 3))
    assertTrue("Create personal recipe", repo.addRecipeLines(TITLE, listOf(RecipeIngredientDraft("Gin", 30.0, "ml")),
        "Stir.", RecipeStyle.SHORT, nowMillis = now + 4))
    val recipe = repo.recipes().single()
    val member = repo.members().first().id
    assertTrue("Favorite personal recipe", repo.setFamilyFavorite(member, recipe.familyId, true, now + 5))
    repo.addTastingNote(recipe.id, member, 4, "Synthetic note", home.id, now + 6)
    val catalogue = CatalogueStore(catalogueRoot).install(fixtureZip().inputStream())
    assertTrue(catalogue.match(setOf("gin")).single().first().missing.isEmpty())
    val pantry = HomePantry(context, home.id)
    pantry.items = setOf("gin")
    assertEquals(setOf("gin"), pantry.items)
    // Preview 42 uses SharedPreferences.apply(). Instrumentation immediately
    // kills its process on completion, unlike a normal Activity lifecycle.
    // A synchronous commit on the same preferences waits for queued writes
    // without changing their values, so the fixture exists on disk first.
    val prefs = context.getSharedPreferences("recipe_pantry_" + digest(home.id.toByteArray()),
        android.content.Context.MODE_PRIVATE)
    assertTrue("Flush the original app's pantry preferences", prefs.edit().commit())
    marker.writeText(listOf(home.id, bottle.inventoryId, recipe.id.value, digest(photo), member).joinToString("\n"))
}

private fun verifyFixture(repo: LocalCocktailRepository, catalogueRoot: File, markerFile: File) {
    val marker = markerFile.readLines()
    assertEquals(5, marker.size)
    repo.initialize(System.currentTimeMillis())
    assertEquals(marker[0], repo.preferredHomeId())
    assertEquals(HOME, repo.locations().single { it.id == marker[0] }.name)
    val bottle = repo.pantry(marker[0]).single()
    assertEquals(marker[1], bottle.inventoryId)
    assertEquals(BOTTLE, bottle.productName)
    assertEquals("Synthetic", bottle.brand)
    assertEquals("750 mL", bottle.bottleSize)
    assertEquals("40%", bottle.abvPercent)
    assertEquals(BARCODE, bottle.barcode)
    assertEquals("Gin", bottle.drinkCategory)
    assertEquals(InventoryLevel.HALF, bottle.level)
    assertEquals(marker[3], digest(requireNotNull(bottle.photoData)))
    val recipe = repo.recipes().single { it.id.value == marker[2] }
    assertEquals(TITLE, recipe.title)
    assertTrue(recipe.familyId in repo.favoriteFamilyIds(marker[4]))
    assertEquals("Synthetic note", repo.tastingNotes(recipe.id).single().note)
    val index = requireNotNull(CatalogueStore(catalogueRoot).current())
    val pantry = HomePantry(context, marker[0])
    assertEquals(setOf("gin"), pantry.items)
    assertEquals("gin", index.bottles.resolve(listOf(bottle), pantry.choices()).single().ingredient)
    // Check restored bottle matching independently of the restored pantry checkbox.
    val bottleOnly = UnifiedCocktails(index, repo.recipes(), listOf(bottle), emptySet(), pantry.choices())
    assertEquals(2, bottleOnly.families.size)
    assertTrue(bottleOnly.families.all { it.best.drink.missing.isEmpty() })
    val unified = UnifiedCocktails(index, repo.recipes(), listOf(bottle), pantry.items, pantry.choices())
    assertEquals(2, unified.families.size)
    assertTrue(unified.families.all { it.best.drink.missing.isEmpty() })
}

/** Normal emulator CI validates the complete fixture against an isolated DB
 * before the more expensive, cross-version signed rehearsal. */
class SignedUpgradeFixtureTest {
    @Test fun fixtureRoundTrip() {
        val id = "upgrade-fixture-" + UUID.randomUUID()
        val databaseName = "$id.db"
        val root = File(context.cacheDir, id).apply { mkdirs() }
        val marker = File(root, MARKER)
        val catalogue = File(root, "catalogue")
        try {
            val (seedDriver, seedRepo) = repository(databaseName)
            try { seedFixture(seedRepo, catalogue, marker) } finally { seedDriver.close() }
            val (verifyDriver, verifyRepo) = repository(databaseName)
            try { verifyFixture(verifyRepo, catalogue, marker) } finally { verifyDriver.close() }
        } finally {
            if (marker.exists()) context.deleteSharedPreferences("recipe_pantry_" + digest(marker.readLines().first().toByteArray()))
            context.deleteDatabase(databaseName)
            root.deleteRecursively()
        }
    }
}

/** Run only on a freshly installed, signed Preview 42 on a disposable emulator.
 * Never run either upgrade phase on a real user's device or household database. */
class SignedUpgradeSeedTest {
    @Test fun seed() {
        phase("seed")
        assertEquals(42L, version())
        val (driver, repo) = repository()
        try {
            seedFixture(repo, File(context.noBackupFilesDir, "recipe-catalogue"), File(context.filesDir, MARKER))
        } finally { driver.close() }
    }
}

/** Verify the old app's persisted seed in a fresh process, before any APK
 * update. This distinguishes incomplete fixture creation from migration loss. */
class SignedUpgradeSeedPersistenceTest {
    @Test fun persistedBeforeUpgrade() {
        phase("seed-check")
        assertEquals(42L, version())
        val marker = File(context.filesDir, MARKER).readLines()
        assertEquals(5, marker.size)
        val pantry = HomePantry(context, marker[0])
        assertEquals("Original app must persist pantry before upgrade", setOf("gin"), pantry.items)
        val (driver, repo) = repository()
        try {
            assertEquals(marker[0], repo.preferredHomeId())
            assertEquals(marker[1], repo.pantry(marker[0]).single().inventoryId)
            assertEquals(marker[3], digest(requireNotNull(repo.pantry(marker[0]).single().photoData)))
            assertEquals(TITLE, repo.recipes().single { it.id.value == marker[2] }.title)
            assertNotNull(CatalogueStore(File(context.noBackupFilesDir, "recipe-catalogue")).current())
        } finally { driver.close() }
    }
}

class SignedUpgradeVerifyTest {
    @Test fun verify() {
        phase("verify")
        assertTrue(version() > 42L)
        val (driver, repo) = repository()
        try {
            verifyFixture(repo, File(context.noBackupFilesDir, "recipe-catalogue"), File(context.filesDir, MARKER))
        } finally { driver.close() }
    }
}
