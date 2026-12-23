package com.davidhayesbc.cocktails.android.catalogue

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import com.davidhayesbc.cocktails.core.model.IngredientId
import com.davidhayesbc.cocktails.core.model.InventoryLevel
import com.davidhayesbc.cocktails.core.model.PantryEntry
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic pack. No household export or third-party recipe data. */
class OfflineCatalogueTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = UUID.randomUUID().toString()
    private val root by lazy { File(context.cacheDir, id).apply { mkdirs() } }
    private val store by lazy { CatalogueStore(root) }
    private val bottle = PantryEntry("b", IngredientId("local"), "Example", "Spirit", InventoryLevel.LOW,
        null, "Example", null, "085246502273", bottleSize = "750 mL")

    @After fun clean() {
        root.deleteRecursively()
        for (home in listOf(id, id + "2")) context.deleteSharedPreferences("recipe_pantry_" + digest(home.toByteArray()))
    }

    private fun pack(badDigest: Boolean = false, version: Int = 8): ByteArray {
        val path = File(root, UUID.randomUUID().toString())
        BundledSQLiteDriver().open(path.absolutePath).use { db ->
            val sql = """
                PRAGMA user_version = 8;
                CREATE TABLE ingredient(id,name);
                INSERT INTO ingredient VALUES ('bottle','Example'),('base','Base'),('water','Water'),('sugar','Sugar'),('syrup','Syrup');
                CREATE TABLE coverage(stocked,required,distance);
                INSERT INTO coverage SELECT id,id,0 FROM ingredient;
                INSERT INTO coverage VALUES('bottle','base',1);
                CREATE TABLE choice(recipe,position,ingredient);
                INSERT INTO choice VALUES('demo',1,'base'),('demo',2,'water'),('second',1,'syrup');
                CREATE TABLE requirement(recipe,position,label,quantity,max_quantity,unit,note,optional);
                INSERT INTO requirement VALUES('demo',1,'Base','2',NULL,'parts','',0),('demo',2,'Water','1',NULL,'part','',0),('second',1,'Syrup','1',NULL,'part','',0);
                CREATE TABLE recipe(id,family,title,source,origin,instructions,glass,garnish,issues);
                INSERT INTO recipe VALUES('demo','first','Test Highball','bar','Source','Build.','Glass',NULL,'[]'),('second','first','Test Highball','iba','Source','Stir.','Glass',NULL,'[]'),('bad','hidden','Invalid','bar','','','',NULL,'["bad unit"]');
                CREATE TABLE recipe_quality(recipe,score);
                INSERT INTO recipe_quality VALUES('demo',75),('second',95),('bad',100);
                CREATE TABLE decent_detail(recipe,cite_as,creator_credit);
                CREATE TABLE review(recipe,reason,batch,min_servings,max_servings,evidence);
                CREATE TABLE match_rule(required,via,family,kind,reason);
                CREATE TABLE preparation_input(output,ingredient,quantity,unit,policy,position);
                INSERT INTO preparation_input VALUES('syrup','water',1,'part','identity',1),('syrup','sugar',1,'part','identity',2);
                CREATE TABLE preparation(output,method,duration,yield_text,shelf_life,source_url);
                INSERT INTO preparation VALUES('syrup','Stir to dissolve.',NULL,NULL,NULL,'Source');
                CREATE TABLE barcode_product(gtin14,name,litres,ingredient);
                INSERT INTO barcode_product VALUES('00085246502273','Example','0.75','bottle');
                CREATE TABLE barcode_exclusion(gtin14);
                CREATE TABLE alias(label,ingredient);
                CREATE TABLE source(id,repo,revision,notice);
                INSERT INTO source VALUES('bar','example','1','Fixture notice');
                CREATE TABLE barcode_source(attribution,license_url,source_date);
            """.trimIndent()
            sql.split(';').filter { it.isNotBlank() }.forEach { statement ->
                db.prepare(statement.trim()).use { it.step() }
            }
        }
        val raw = path.readBytes()
        val checksum = if (badDigest) "corrupt" else digest(raw)
        val manifest = """{"schema":$version,"scope":"private-review","counts":{"eligible_recipe":2},"sha256":"$checksum"}"""
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, content) in mapOf("recipes.sqlite" to raw, "manifest.json" to manifest.toByteArray(),
                "matches.sql" to "DO NOT EXECUTE".toByteArray())) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun replacementFailureLeavesOfflineCopyIntact() {
        assertNull(store.current())
        store.install(pack().inputStream())
        for (invalid in listOf(pack(true), pack(version = 7), byteArrayOf(1))) {
            assertTrue(runCatching { store.install(invalid.inputStream()) }.isFailure)
            assertEquals(2, store.current()!!.formulas.size)
        }
        val refreshed = store.install(pack().inputStream())
        assertTrue(refreshed.notices.contains("Fixture notice"))
        store.remove()
        assertNull(store.current())
    }

    @Test fun stockChecksRankingAndPreparation() {
        val index = store.install(pack().inputStream())
        fun resolve(row: PantryEntry) = index.bottles.resolve(listOf(row), emptyMap()).singleOrNull()
        assertNull(resolve(bottle.copy(level = InventoryLevel.OUT)))
        assertNull(resolve(bottle.copy(bottleSize = "1 L"))!!.ingredient)
        assertNull(resolve(bottle.copy(barcode = "085246502272"))!!.ingredient)
        assertEquals("bottle", resolve(bottle)!!.ingredient)
        assertEquals("bottle", resolve(bottle.copy(barcode = null))!!.ingredient)
        val held = setOf("bottle", "water", "sugar")
        val group = index.match(held).single()
        assertEquals("demo", group.first().formula.id)
        assertEquals("Ready", group.first().status)
        assertEquals("syrup", group.last().steps.single().prep.id)
        assertEquals(1, index.match(held - "water").single().first().missing.size)
        val other = bottle.copy(barcode = null, productName = "Unknown selection")
        val key = resolve(other)!!.key
        assertEquals("base", index.bottles.resolve(listOf(other), mapOf(key to "base")).single().ingredient)
        assertNotEquals(key, resolve(other.copy(drinkCategory = "Different"))!!.key)
    }

    @Test fun pantryPersistsForOneHomeAndUpdatesResults() {
        val index = store.install(pack().inputStream())
        val screen = mutableStateOf("Pantry")
        compose.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize()) {
                    CatalogueContent(index, id, listOf(bottle), true, screen.value) { screen.value = it }
                }
            }
        }
        compose.waitUntil(10000) { compose.onAllNodesWithText("Water").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("ingredient-water").performClick()
        compose.runOnIdle { screen.value = "Catalogue" }
        compose.waitUntil(10000) { compose.onAllNodesWithText("Test Highball").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Test Highball").performClick()
        compose.onNodeWithText("Exact · Water · Pantry").assertExists()
        assertEquals(setOf("water"), HomePantry(context, id).items)
        assertTrue(HomePantry(context, id + "2").items.isEmpty())
    }

    private fun sqliteDigest(zip: ByteArray) = ZipInputStream(zip.inputStream()).use {
        assertEquals("recipes.sqlite", it.nextEntry.name)
        digest(it.readBytes())
    }

    @Test fun downloadUsesTrustedBuildAndDoesNotForwardToken() {
        val zip = pack()
        val hash = sqliteDigest(zip)
        val archive = digest(zip)
        val run = """{"id":41,"path":".github/workflows/recipe-catalogue.yml","head_repository":{"full_name":"$CATALOGUE_REPO"},"event":"schedule","head_branch":"main","conclusion":"success"}"""
        val other = run.replace("41", "42").replace("main", "feature")
        val runs = """{"workflow_runs":[$other,$run]}"""
        val artifacts = """{"artifacts":[
            {"name":"private-recipe-candidate","expired":false,"id":120},
            {"name":"recipe-db-v8-$hash","expired":false},
            {"name":"private-recipe-review","expired":false,"id":123,"size_in_bytes":${zip.size},"digest":"sha256:$archive"}
        ]}"""
        var downloads = 0
        var denied = false
        val feed = GitHubCatalogueFeed("test") { url ->
            val asset = url.host == "store.blob.core.windows.net"
            val redirect = url.path.endsWith("/artifacts/123/zip")
            object : HttpURLConnection(url) {
                override fun disconnect() = Unit
                override fun connect() = Unit
                override fun usingProxy() = false
                override fun getHeaderField(name: String?) = "https://store.blob.core.windows.net/signed"
                override fun getResponseCode(): Int {
                    assertFalse(instanceFollowRedirects)
                    if (asset) assertNull(getRequestProperty("Authorization"))
                    else {
                        assertEquals("api.github.com", url.host)
                        assertEquals("Bearer test", getRequestProperty("Authorization"))
                    }
                    return when {
                        denied -> 401
                        redirect -> 302
                        else -> 200
                    }
                }
                override fun getInputStream() = when {
                    asset -> { downloads++; zip.inputStream() }
                    url.path.endsWith("/recipe-catalogue.yml/runs") -> runs.byteInputStream()
                    url.path.endsWith("/runs/41/artifacts") -> artifacts.byteInputStream()
                    else -> error("Unexpected path")
                }
            }
        }
        assertEquals(SyncStatus.INSTALLED, refreshCatalogue(store, feed, 0).first)
        assertEquals(hash, store.installedDigest())
        assertEquals(SyncStatus.CURRENT, refreshCatalogue(store, feed, 41).first)
        assertEquals(1, downloads)
        denied = true
        val failure = runCatching { refreshCatalogue(store, feed, 41) }.exceptionOrNull()
        assertEquals(SyncStatus.ACCESS, (failure as FeedError).status)
        assertEquals(2, store.current()!!.formulas.size)
    }

    @Test fun rejectsWrongDatabaseRollbackAndUnsafeAssets() {
        val zip = pack()
        store.install(zip.inputStream())
        val installed = store.installedDigest()
        var release = CatalogueBuild(20L, 1L, "0".repeat(64), digest(zip))
        val feed = object : CatalogueFeed {
            override fun latest() = release
            override fun download(build: CatalogueBuild) = zip
        }
        assertTrue(runCatching { refreshCatalogue(store, feed, 0) }.isFailure)
        release = release.copy(archive = "1".repeat(64))
        assertTrue(runCatching { refreshCatalogue(store, feed, 0) }.isFailure)
        release = release.copy(database = sqliteDigest(zip), archive = digest(zip))
        assertTrue(runCatching { refreshCatalogue(store, feed, 21) }.isFailure)
        assertEquals(installed, store.installedDigest())
        listOf("http://store.blob.core.windows.net/a", "https://store.blob.core.windows.net.invalid",
            "https://test@release-assets.githubusercontent.com/file", "https://example.com").forEach {
            assertTrue(runCatching { assetUrl(it) }.isFailure)
        }
        assertTrue(runCatching { limitedBytes(zip.inputStream(), zip.size - 1) }.isFailure)
    }

    @Test fun savesOnlyWorkingAccessAndKeepsCatalogueAfterDisconnect() {
        val zip = pack()
        val build = CatalogueBuild(45L, 1L, sqliteDigest(zip), digest(zip))
        val token = "github_pat_" + id
        val updates = CatalogueUpdates(context, store, { supplied ->
            object : CatalogueFeed {
                override fun latest(): CatalogueBuild {
                    if (supplied != token) throw FeedError(SyncStatus.ACCESS)
                    return build
                }
                override fun download(build: CatalogueBuild) = zip
            }
        }, id)
        try {
            assertEquals(SyncStatus.ACCESS, updates.check("invalid"))
            assertFalse(updates.state().connected)
            assertEquals(SyncStatus.INSTALLED, updates.check(token, daily = true))
            assertTrue(updates.state().daily)
            assertEquals(SyncStatus.CURRENT, updates.check(background = true))
            assertEquals(SyncStatus.ACCESS, updates.check(token + "invalid"))
            assertEquals(SyncStatus.CURRENT, updates.check())
            updates.setDaily(false)
            assertNull(updates.check(background = true))
            updates.disconnect()
            assertFalse(updates.state().connected)
            assertEquals(2, store.current()!!.formulas.size)
        } finally {
            updates.disconnect()
            context.deleteSharedPreferences(id)
            context.deleteSharedPreferences(id + "-access")
        }
    }
}
