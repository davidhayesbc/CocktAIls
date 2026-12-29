package com.davidhayesbc.cocktails.android.catalogue

import com.davidhayesbc.cocktails.core.model.InventoryLevel
import com.davidhayesbc.cocktails.core.model.PantryEntry
import java.security.MessageDigest
import java.text.Normalizer

private val accents = Regex("\\p{M}+")
private val punctuation = Regex("[^\\p{L}\\d]+")
internal fun normalizeLabel(text: String): String =
    Normalizer.normalize(text.lowercase(), Normalizer.Form.NFKD).replace(accents, "")
        .replace("'", "").replace("’", "").replace(punctuation, " ").trim()

internal fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

internal data class Product(val name: String, val litres: String, val ingredient: String?)
internal data class BottleResult(val title: String, val key: String, val ingredient: String?, val basis: String, val editable: Boolean)

private fun canonicalCode(raw: String): String? {
    val code = raw.trim().replace(" ", "").replace("-", "")
    if (code.length !in 12..14 || code.any { it !in '0'..'9' } || code.all { it == '0' }) return null
    val sum = code.reversed().mapIndexed { index, c -> (c - '0') * if (index % 2 == 0) 1 else 3 }.sum()
    return code.padStart(14, '0').takeIf { sum % 10 == 0 }
}

private val measure = Regex("""(\d{1,4}(?:[.,]\d{1,2})?)\s*(ml|l)""", RegexOption.IGNORE_CASE)
private val unsafe = Regex("""\b(cocktails?|premix\w*|ready to (drink|serve)|gift pack|sampler|mocktail\w*|non ?alcoholic|alcohol free|zero proof|rtd)\b""")
private val modified = Regex("""\b(infused|flavou?red|spiced|cream|chill?i|pepper|berry|fruit|citrus|cherry|chocolate|vanilla|honey|coffee|coconut|hibiscus|rose|cucumber|raspberry|apple|peach|pineapple|sloe|lemon|lime|smoked)\b""")
private val broad = setOf("", "spirit", "spirits", "mixer", "mixers", "liqueur", "liqueurs", "other", "unknown", "alcohol", "syrup", "bitters", "wine", "garnish")
private val phrases = listOf("london dry gin", "old tom gin", "sloe gin", "navy strength gin", "bourbon whiskey",
    "rye whiskey", "rye whisky", "reposado tequila", "blanco tequila", "anejo tequila", "sweet vermouth",
    "dry vermouth", "blue curacao", "orange curacao", "triple sec", "creme de cassis", "creme de cacao",
    "creme de violette", "grenadine syrup", "grenadine", "simple syrup", "orgeat syrup", "orange bitters", "aromatic bitters")

internal class BottleIndex(
    private val products: Map<String, Product>,
    private val excluded: Set<String>,
    names: Map<String, String>,
    aliases: List<Pair<String, String>>,
    private val coverage: Map<String, Map<String, Int>>,
) {
    private val labels = mutableMapOf<String, MutableSet<String>>()
    private val brands = mutableMapOf<String, MutableSet<String>>()
    private val valid = names.keys.filterNot { it.startsWith("decent-category/") || it.startsWith("iba/") }.toSet()
    private val styles = mutableMapOf<String, MutableSet<String>>()
    init {
        fun alias(name: String, id: String) {
            if (id in valid) styles.getOrPut(normalizeLabel(name)) { mutableSetOf() }.add(id)
        }
        names.forEach { (id, name) -> alias(name, id) }
        aliases.forEach { alias(it.first, it.second) }
        alias("grenadine", "grenadine-syrup")
        alias("orgeat syrup", "orgeat")
        products.values.forEach { p ->
            labels.getOrPut(normalizeLabel(p.name)) { mutableSetOf() }.add(p.ingredient.orEmpty())
            brands.getOrPut(normalizeLabel(p.name.substringBefore(" - "))) { mutableSetOf() }.add(p.ingredient.orEmpty())
        }
    }

    /** Exact, unambiguous canonical name/alias only. Never infer from a partial title. */
    fun ingredientForLabel(label: String): String? =
        styles[normalizeLabel(label)]?.singleOrNull()

    fun resolve(entries: List<PantryEntry>, saved: Map<String, String>): List<BottleResult> =
        entries.filterNot { it.level == InventoryLevel.OUT }.map { entry ->
            val title = entry.productName?.takeIf { it.isNotBlank() } ?: entry.name
            val key = digest(listOf(entry.inventoryId, entry.barcode, entry.name, entry.productName, entry.brand,
                entry.category, entry.drinkCategory, entry.bottleSize, entry.abvPercent).joinToString("\u0000").toByteArray())
            fun result(id: String?, basis: String, editable: Boolean = true) = BottleResult(title, key, id, basis, editable)
            val code = entry.barcode?.takeIf { it.isNotBlank() }?.let {
                canonicalCode(it) ?: return@map result(null, "Check barcode", false)
            }
            if (code != null && code in excluded) return@map result(null, "Excluded barcode", false)
            val product = code?.let(products::get)
            if (product != null) {
                measure.matchEntire(entry.bottleSize.orEmpty().trim())?.let {
                    val quantity = it.groupValues[1].replace(',', '.').toBigDecimal()
                    val litres = if (it.groupValues[2].equals("ml", true)) quantity.movePointLeft(3) else quantity
                    if (litres.compareTo(product.litres.toBigDecimal()) != 0) return@map result(null, "Check bottle size", false)
                }
                product.ingredient?.let { return@map result(it, "Barcode", false) }
            }
            saved[key]?.let { return@map if (it in valid) result(it, "Confirmed") else result(null, "Review previous choice") }
            if (product != null) return@map result(null, "Unclassified product")
            val name = normalizeLabel(title)
            val brand = normalizeLabel(entry.brand.orEmpty())
            val full = if (brand.isBlank() || name == brand || name.startsWith(brand + " ")) name else "$brand $name"
            val category = normalizeLabel(entry.drinkCategory.ifBlank { entry.category })
            if (unsafe.containsMatchIn(full) || unsafe.containsMatchIn(category)) return@map result(null, "Review product")
            val style = if (category in broad) emptySet() else styles[category].orEmpty()
            fun compatible(a: String, b: String) = a == b || coverage[a]?.containsKey(b) == true || coverage[b]?.containsKey(a) == true
            fun choose(ids: Set<String>, basis: String): BottleResult {
                val id = ids.singleOrNull()
                return if (id != null && id in valid && style.all { compatible(id, it) }) result(id, basis)
                    else result(null, "Check product and style")
            }
            for (label in listOf(full, name)) {
                if (label in broad || (label != full && modified.containsMatchIn(brand))) continue
                val ids = styles[label].orEmpty() + labels[label].orEmpty()
                if (ids.isNotEmpty()) return@map choose(ids, "Product")
            }
            val tails = full.indices.filter { full[it] == ' ' }
            for (split in tails) {
                val group = brands[full.take(split)] ?: continue
                val target = styles[full.substring(split + 1)]?.singleOrNull() ?: continue
                if (group.all { coverage[it]?.containsKey(target) == true }) return@map choose(setOf(target), "Product")
            }
            for (phrase in phrases) {
                if (!full.endsWith(" $phrase")) continue
                val prefix = full.removeSuffix(phrase)
                if (modified.containsMatchIn(prefix) || Regex("""\b(extra|liqueur|syrup|bitters|and|with)\b""").containsMatchIn(prefix))
                    return@map result(null, "Review product modifiers")
                styles[phrase]?.let { return@map choose(it, "Style") }
            }
            val conflicting = tails.flatMap { styles[full.substring(it + 1)].orEmpty() }.any { tail -> style.none { compatible(tail, it) } }
            if (style.isNotEmpty() && !conflicting && !modified.containsMatchIn(full)) choose(style, "Style")
            else result(null, "Choose ingredient")
        }
}
