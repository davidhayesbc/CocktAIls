package com.davidhayesbc.cocktails.android.catalogue

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipInputStream
import org.json.JSONObject

private const val MAX_DATABASE = 32 * 1024 * 1024
private const val READ_ONLY = 1 // SQLITE_OPEN_READONLY

/** Read the release ZIP as data only. Never run SQL, paths or scripts supplied by the archive. */
internal class CatalogueStore(private val root: File) {
    private val active get() = File(root, "catalogue-v8.sqlite")
    private companion object { val lock = Any() }

    fun current(): RecipeIndex? = synchronized(lock) { if (active.exists()) load(active) else null }

    fun installedDigest(): String? = synchronized(lock) {
        if (active.isFile && active.length() in 1L..MAX_DATABASE.toLong()) digest(active.readBytes()) else null
    }

    fun install(input: InputStream): RecipeIndex = installVerified(input, null)

    fun installVerified(input: InputStream, expected: String?): RecipeIndex = synchronized(lock) {
        root.mkdirs()
        val staged = File.createTempFile("recipes-", ".tmp", root)
        try {
            var manifest: JSONObject? = null
            var count = 0
            var total = 0
            val buffer = ByteArray(32768)
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(++count <= 64)
                    val database = entry.name == "recipes.sqlite"
                    val metadata = entry.name == "manifest.json"
                    if (database) require(staged.length() == 0L)
                    val bytes = if (metadata) java.io.ByteArrayOutputStream() else null
                    (if (database) staged.outputStream() else null).use { out ->
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= MAX_DATABASE * 2)
                            out?.write(buffer, 0, n)
                            bytes?.write(buffer, 0, n)
                            require((bytes?.size() ?: 0) <= 262144)
                        }
                    }
                    if (bytes != null) {
                        require(manifest == null)
                        manifest = JSONObject(bytes.toString("UTF-8"))
                    }
                    if (database) require(staged.length() in 1L..MAX_DATABASE.toLong())
                }
            }
            val info = requireNotNull(manifest)
            require(info.getInt("schema") == 8 && info.getString("scope") == "private-review")
            require(staged.length() > 0 && digest(staged.readBytes()) == info.getString("sha256"))
            require(expected == null || info.getString("sha256") == expected)
            val index = load(staged)
            index.match(emptySet()) // Exercise preparation dependencies before publication.
            require(index.formulas.size == info.getJSONObject("counts").getInt("eligible_recipe"))
            Files.move(staged.toPath(), active.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            index
        } finally {
            staged.delete()
        }
    }

    fun remove() = synchronized(lock) { check(!active.exists() || active.delete()) }

    private fun load(file: File): RecipeIndex = BundledSQLiteDriver().open(file.absolutePath, READ_ONLY).use { db ->
        db.prepare("PRAGMA trusted_schema=OFF").use { it.step() }
        require(db.rows("PRAGMA user_version") { getLong(0) }.single() == 8L)
        require(db.rows("PRAGMA quick_check(1)") { getText(0) }.single() == "ok")
        require(db.rows("SELECT name FROM sqlite_master WHERE type='trigger' OR sql LIKE 'CREATE VIRTUAL TABLE%'") { getText(0) }.isEmpty())
        require(db.rows("PRAGMA foreign_key_check") { getText(0) }.isEmpty())
        val names = db.rows("SELECT id,name FROM ingredient") { getText(0) to getText(1) }.toMap()
        val coverage = mutableMapOf<String, MutableMap<String, Int>>()
        db.each("SELECT stocked,required,distance FROM coverage") {
            coverage.getOrPut(getText(0)) { mutableMapOf() }[getText(1)] = getLong(2).toInt()
        }
        val choices = mutableMapOf<Pair<String, Long>, MutableList<String>>()
        db.each("SELECT recipe,position,ingredient FROM choice ORDER BY recipe,position,ingredient") {
            choices.getOrPut(getText(0) to getLong(1)) { mutableListOf() }.add(getText(2))
        }
        val pours = mutableMapOf<String, MutableList<Pour>>()
        db.each("""SELECT recipe,position,label,quantity,max_quantity,unit,note,optional
            FROM requirement ORDER BY recipe,position""") {
            val id = getText(0)
            val quantity = listOf(text(3), text(4)).filter(String::isNotBlank).joinToString("–")
            val unit = text(5)
            val amount = when (unit) {
                "topup" -> "Top up"
                "as written" -> quantity
                else -> "$quantity $unit".trim()
            }
            val note = text(6).takeUnless { it in listOf("add", "garnish", "Optional", unit) }.orEmpty()
            pours.getOrPut(id) { mutableListOf() }.add(Pour(getText(2), amount, note, getLong(7) != 0L,
                choices[id to getLong(1)].orEmpty(),
                text(3).toDoubleOrNull(), text(4).toDoubleOrNull(), unit))
        }
        val formulas = db.rows("""SELECT r.id,r.family,r.title,r.source,r.origin,r.instructions,r.glass,r.garnish,
            q.score,d.cite_as,v.reason,CAST(v.batch AS TEXT),CAST(v.min_servings AS TEXT),CAST(v.max_servings AS TEXT),v.evidence,d.creator_credit
            FROM recipe r JOIN recipe_quality q ON q.recipe=r.id
            LEFT JOIN decent_detail d ON d.recipe=r.id LEFT JOIN review v ON v.recipe=r.id
            WHERE r.issues='[]' ORDER BY r.id""") {
            val id = getText(0)
            val lines = pours.getValue(id)
            require(lines.any { !it.optional } && lines.all { it.choices.isNotEmpty() && it.choices.all(names::containsKey) })
            val servings = if (text(11) == "1") "Batch · " + listOf(text(12), text(13))
                .filter(String::isNotBlank).distinct().joinToString("–").ifBlank { "yield unknown" } else ""
            Formula(id, getText(1), getText(2), getText(3), text(4), getText(5), text(6), text(7),
                getLong(8).toInt(), listOf(text(9), text(15)).filter(String::isNotBlank).joinToString("\n"),
                listOf(servings, text(10), text(14)).filter(String::isNotBlank).distinct().joinToString("\n"), lines,
                text(12).toDoubleOrNull()?.takeIf { value -> value.isFinite() && value > 0 && value == text(13).toDoubleOrNull() })
        }
        require(formulas.isNotEmpty())
        val alternatives = db.rows("SELECT required,via,family,kind,reason FROM match_rule") {
            Alternative(getText(0), getText(1), getText(2),
                when (getText(3)) { "equivalent" -> Fit.EQUIVALENT; "substitution" -> Fit.SWAP; else -> error("Rule") }, getText(4))
        }
        val inputs = mutableMapOf<String, MutableList<Input>>()
        db.each("SELECT output,ingredient,CAST(quantity AS TEXT),unit,policy FROM preparation_input ORDER BY output,position") {
            inputs.getOrPut(getText(0)) { mutableListOf() }.add(Input(getText(1),
                text(2).removeSuffix(".0") + " " + text(3), getText(4)))
        }
        val preps = db.rows("SELECT output,method,duration,yield_text,shelf_life,source_url FROM preparation") {
            Preparation(getText(0), getText(1), (2..5).map { i -> text(i) }.filter(String::isNotBlank).joinToString(" · "),
                inputs.getValue(getText(0)))
        }.associateBy { it.id }
        val products = db.rows("SELECT gtin14,name,litres,ingredient FROM barcode_product") {
            getText(0) to Product(getText(1), getText(2), text(3).ifBlank { null })
        }.toMap()
        val excluded = db.rows("SELECT gtin14 FROM barcode_exclusion") { getText(0) }.toSet()
        val aliases = db.rows("SELECT label,ingredient FROM alias") { getText(0) to getText(1) }
        val sourceNotes = db.rows("SELECT repo,revision,notice FROM source ORDER BY id") {
            val note = getText(2)
            val body = if (note.startsWith("{")) {
                val terms = JSONObject(note)
                listOf("attribution", "decent_content", "decent_content_license_url", "third_party_notice")
                    .joinToString("\n") { terms.getString(it) }
            } else note
            getText(0) + "\n" + getText(1) + "\n" + body
        }
        val bcNotes = db.rows("SELECT attribution,license_url,source_date FROM barcode_source") {
            getText(0) + "\n" + getText(1) + "\n" + getText(2)
        }
        val notices = "Private offline collection. CocktAIls grouped variants and normalized measures, ingredient identities and garnishes. Original book rights remain with their owners.\n\n" +
            (sourceNotes + bcNotes).joinToString("\n\n")
        RecipeIndex(names, formulas, coverage, alternatives, preps,
            BottleIndex(products, excluded, names, aliases, coverage), notices)
    }
}

private fun SQLiteStatement.text(index: Int) = if (isNull(index)) "" else getText(index)

private inline fun SQLiteConnection.each(sql: String, read: SQLiteStatement.() -> Unit) {
    prepare(sql).use { query ->
        var count = 0
        while (query.step()) {
            require(++count <= 100000)
            query.read()
        }
    }
}

private inline fun <T> SQLiteConnection.rows(sql: String, read: SQLiteStatement.() -> T): List<T> {
    val result = mutableListOf<T>()
    each(sql) { result.add(read()) }
    return result
}
