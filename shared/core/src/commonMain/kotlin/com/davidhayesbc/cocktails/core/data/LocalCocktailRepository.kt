package com.davidhayesbc.cocktails.core.data

import com.davidhayesbc.cocktails.shared.db.CocktailsDatabase
import com.davidhayesbc.cocktails.shared.db.Bottle_intake_draft
import com.davidhayesbc.cocktails.shared.db.Bottle_intake_session
import com.davidhayesbc.cocktails.core.model.HomeLocation
import com.davidhayesbc.cocktails.core.model.IngredientId
import com.davidhayesbc.cocktails.core.model.InventoryLevel
import com.davidhayesbc.cocktails.core.model.PantryEntry
import com.davidhayesbc.cocktails.core.model.LocalProductBarcodeMatch
import com.davidhayesbc.cocktails.core.model.BottleIntakeDraft
import com.davidhayesbc.cocktails.core.model.BottleIntakeSession
import com.davidhayesbc.cocktails.core.model.BottleIntakeSessionStatus
import com.davidhayesbc.cocktails.core.model.BottleIntakeCommitResult
import com.davidhayesbc.cocktails.core.model.ProductFactSource
import com.davidhayesbc.cocktails.core.model.ProductFactSourceDraft
import com.davidhayesbc.cocktails.core.model.CocktailFamilyId
import com.davidhayesbc.cocktails.core.model.RecipeCard
import com.davidhayesbc.cocktails.core.model.RecipeDetail
import com.davidhayesbc.cocktails.core.model.RecipeLine
import com.davidhayesbc.cocktails.core.model.RecipeIngredientDraft
import com.davidhayesbc.cocktails.core.model.RecentDrink
import com.davidhayesbc.cocktails.core.model.RecipeStyle
import com.davidhayesbc.cocktails.core.model.RecipeVariantId
import com.davidhayesbc.cocktails.core.model.RecipeSourceInfo
import com.davidhayesbc.cocktails.core.model.TastingNote
import com.davidhayesbc.cocktails.core.model.CocktailFamily
import com.davidhayesbc.cocktails.core.model.RecipeIngredient
import com.davidhayesbc.cocktails.core.model.RecipeVariant
import com.davidhayesbc.cocktails.core.model.ShopSuggestion
import com.davidhayesbc.cocktails.core.model.MemberProfile
import com.davidhayesbc.cocktails.core.matching.rankSpiritUnlocks
import com.davidhayesbc.cocktails.core.matching.HomeLocationArea
import com.davidhayesbc.cocktails.core.model.newUuidV7
import com.davidhayesbc.cocktails.core.model.normalizeGtinForLookup
import com.davidhayesbc.cocktails.core.interchange.HouseholdBundle
import com.davidhayesbc.cocktails.core.interchange.CatalogPackDecodeResult
import com.davidhayesbc.cocktails.core.interchange.decodeCatalogPack
import com.davidhayesbc.cocktails.core.interchange.RecipeImportApplyResult
import com.davidhayesbc.cocktails.core.interchange.RecipeImportPreview
import com.davidhayesbc.cocktails.core.interchange.RecipeImportProvenance
import com.davidhayesbc.cocktails.core.interchange.StagedRecipeImport
import com.davidhayesbc.cocktails.core.interchange.hasSameRecipeFormulation
import com.davidhayesbc.cocktails.core.interchange.MAX_PRODUCT_PHOTO_BYTES
import com.davidhayesbc.cocktails.core.interchange.isProductPhotoJpeg
import com.davidhayesbc.cocktails.core.interchange.photoSha256
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.encodeToString

private fun normalizeBottleQuantity(value: String?): String? = value?.trim()?.takeIf(String::isNotEmpty)

private fun isValidBottleQuantity(value: String?): Boolean = value == null ||
    (value.trim().isNotEmpty() && value.trim().length <= 80 && value.none { it < ' ' || it == '\u007f' })

private fun normalizeBottleAbv(value: String?): String? = value?.trim()?.takeIf(String::isNotEmpty)

private fun isValidBottleAbv(value: String?): Boolean {
    if (value == null || value.isBlank()) return true
    val normalized = value.trim().removeSuffix("%").trim()
    val percent = normalized.toDoubleOrNull() ?: return false
    return percent.isFinite() && percent in 0.0..100.0 && value.length <= 16
}

class LocalCocktailRepository(private val database: CocktailsDatabase) {
    private val queries = database.householdQueries
    private val bundleStore = HouseholdBundleStore(database)

    fun exportHouseholdBundle(exportedAt: Long): String = bundleStore.export(exportedAt)

    fun previewHouseholdBundle(bundle: HouseholdBundle): ImportPreviewResult = bundleStore.preview(bundle)

    fun applyHouseholdBundle(
        bundle: HouseholdBundle,
        preview: HouseholdImportPreview,
        resolutions: Map<String, ConflictResolution>,
        nowMillis: Long,
    ): ImportApplyResult = bundleStore.apply(bundle, preview, resolutions, nowMillis)

    fun initialize(nowMillis: Long) {
        if (queries.selectFirstHousehold().executeAsOneOrNull() != null) return

        val householdId = newUuidV7(nowMillis)
        val memberId = newUuidV7(nowMillis)
        val locationId = newUuidV7(nowMillis)
        database.transaction {
            queries.insertHousehold(householdId, "Our Bar", nowMillis)
            queries.insertMember(memberId, householdId, "You", nowMillis)
            queries.insertLocation(locationId, householdId, "Home", nowMillis)
            queries.setPreferredHome(locationId)
            queries.setPreferredMember(memberId)
            writeRevision(householdId, "HOUSEHOLD", memberId, nowMillis, jsonObject("name" to jsonString("Our Bar")))
            writeRevision(memberId, "MEMBER", memberId, nowMillis, jsonObject("name" to jsonString("You")))
            writeRevision(locationId, "LOCATION", memberId, nowMillis, jsonObject("name" to jsonString("Home")))
        }
    }

    fun locations(): List<HomeLocation> =
        queries.selectLocations().executeAsList().map { HomeLocation(it.id, it.name) }

    fun preferredHomeId(): String? = queries.selectPreferredHome().executeAsOneOrNull()

    fun setPreferredHomeId(locationId: String) {
        queries.setPreferredHome(locationId)
    }

    fun automaticHomeSelectionEnabled(): Boolean = localPreference(AUTO_HOME_SELECTION_KEY) == "true"

    fun setAutomaticHomeSelectionEnabled(enabled: Boolean) {
        setLocalPreference(AUTO_HOME_SELECTION_KEY, enabled.toString())
        if (!enabled) setLocalPreference(AUTO_HOME_SELECTION_OVERRIDE_KEY, "false")
    }

    fun automaticHomeSelectionOverridden(): Boolean = localPreference(AUTO_HOME_SELECTION_OVERRIDE_KEY) == "true"

    fun setAutomaticHomeSelectionOverridden(overridden: Boolean) {
        setLocalPreference(AUTO_HOME_SELECTION_OVERRIDE_KEY, overridden.toString())
    }

    fun homeLocationAreas(): List<HomeLocationArea> = locations().mapNotNull { location ->
        val latitude = localPreference(homeAreaKey(location.id, "latitude"))?.toDoubleOrNull()
        val longitude = localPreference(homeAreaKey(location.id, "longitude"))?.toDoubleOrNull()
        val radius = localPreference(homeAreaKey(location.id, "radius"))?.toDoubleOrNull()
        if (latitude == null || longitude == null || radius == null) null
        else HomeLocationArea(location.id, latitude, longitude, radius)
    }

    fun setHomeLocationArea(locationId: String, latitude: Double, longitude: Double, radiusMeters: Double): Boolean {
        if (locations().none { it.id == locationId }) return false
        if (!latitude.isFinite() || latitude !in -90.0..90.0) return false
        if (!longitude.isFinite() || longitude !in -180.0..180.0) return false
        if (!radiusMeters.isFinite() || radiusMeters !in MIN_HOME_RADIUS_METERS..MAX_HOME_RADIUS_METERS) return false
        setLocalPreference(homeAreaKey(locationId, "latitude"), latitude.toString())
        setLocalPreference(homeAreaKey(locationId, "longitude"), longitude.toString())
        setLocalPreference(homeAreaKey(locationId, "radius"), radiusMeters.toString())
        return true
    }

    fun clearHomeLocationArea(locationId: String) {
        listOf("latitude", "longitude", "radius").forEach { removeLocalPreference(homeAreaKey(locationId, it)) }
    }

    fun localPreference(key: String): String? = queries.selectLocalPreference(key).executeAsOneOrNull()

    fun setLocalPreference(key: String, value: String) {
        queries.setLocalPreference(key, value)
    }

    fun removeLocalPreference(key: String) {
        queries.deleteLocalPreference(key)
    }

    fun members(): List<MemberProfile> {
        val householdId = queries.selectFirstHousehold().executeAsOne().id
        return queries.selectMembers(householdId).executeAsList().map { MemberProfile(it.id, it.display_name) }
    }

    fun addMember(name: String, nowMillis: Long): MemberProfile? {
        val cleaned = name.trim()
        if (cleaned.isEmpty()) return null
        val householdId = queries.selectFirstHousehold().executeAsOne().id
        val member = MemberProfile(newUuidV7(nowMillis), cleaned)
        database.transaction {
            queries.insertMember(member.id, householdId, member.name, nowMillis)
            writeRevision(member.id, "MEMBER", member.id, nowMillis, jsonObject("name" to jsonString(member.name)))
        }
        return member
    }

    fun preferredMemberId(): String? = queries.selectPreferredMember().executeAsOneOrNull()

    fun setPreferredMemberId(memberId: String) {
        queries.setPreferredMember(memberId)
    }

    fun addLocation(name: String, nowMillis: Long): HomeLocation? {
        val cleaned = name.trim()
        if (cleaned.isEmpty()) return null
        val id = newUuidV7(nowMillis)
        database.transaction {
            val householdId = queries.selectFirstHousehold().executeAsOne().id
            val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
            queries.insertLocation(id, householdId, cleaned, nowMillis)
            writeRevision(id, "LOCATION", memberId, nowMillis, jsonObject("name" to jsonString(cleaned)))
        }
        return HomeLocation(id, cleaned)
    }

    fun recipeFamilies(): List<RecipeCard> = queries.selectRecipeFamilies().executeAsList().map {
        RecipeCard(CocktailFamilyId(it.family_id), it.canonical_name, it.variant_count.toInt())
    }

    fun favoriteFamilyIds(memberId: String): Set<CocktailFamilyId> =
        queries.selectActiveFavoriteFamilies(memberId).executeAsList().mapTo(mutableSetOf(), ::CocktailFamilyId)

    fun isFamilyFavorite(memberId: String, familyId: CocktailFamilyId): Boolean = familyId in favoriteFamilyIds(memberId)

    /** Favorites are household records; removal is a tombstone so stale backups cannot restore them. */
    fun setFamilyFavorite(memberId: String, familyId: CocktailFamilyId, favorite: Boolean, nowMillis: Long): Boolean {
        if (members().none { it.id == memberId } || recipeFamilies().none { it.familyId == familyId }) return false
        if (isFamilyFavorite(memberId, familyId) == favorite) return true
        val recordId = favoriteRecordId(memberId, familyId.value)
        val createdAt = queries.selectFavorite(memberId, familyId.value).executeAsOneOrNull() ?: nowMillis
        database.transaction {
            val revisionId = writeRevision(
                recordId,
                "FAVORITE",
                memberId,
                nowMillis,
                jsonObject(
                    "memberId" to jsonString(memberId),
                    "familyId" to jsonString(familyId.value),
                    "createdAt" to createdAt.toString(),
                    "deleted" to favorite.not().toString(),
                ),
            )
            if (favorite) {
                queries.insertFavoriteIgnore(memberId, familyId.value, createdAt)
                queries.deleteTombstone(recordId)
            } else {
                queries.insertFavoriteIgnore(memberId, familyId.value, createdAt)
                queries.insertTombstone(recordId, "FAVORITE", revisionId, nowMillis)
            }
        }
        return true
    }

    fun recipes(): List<RecipeDetail> = queries.selectRecipeVariants().executeAsList().map { row ->
        RecipeDetail(
            id = RecipeVariantId(row.variant_id),
            familyId = CocktailFamilyId(row.family_id),
            title = row.title,
            instructions = row.instructions,
            preparation = row.preparation,
            servings = row.servings,
            style = RecipeStyle.valueOf(row.style),
            ingredients = queries.selectRecipeIngredients(row.variant_id).executeAsList().map {
                RecipeLine(IngredientId(it.ingredient_id), it.canonical_name, it.amount_value, it.amount_unit, it.optional != 0L, it.preparation)
            },
            sourceKind = row.source_kind,
            sources = queries.selectRecipeSourcesForVariant(row.variant_id).executeAsList().map { source ->
                val sourceNotes = parseImportedSourceNotes(source.modifications)
                RecipeSourceInfo(
                    id = source.id,
                    name = source.source_name,
                    recordId = source.source_record_id,
                    url = source.source_url,
                    license = source.license_name,
                    attribution = source.attribution,
                    linked = sourceAssociationLinked(source.modifications),
                    canReassociate = sourceNotes != null,
                    historyUrl = source.modifications?.let(::parseSourceHistoryUrl),
                    modifications = parseSourceModificationDisplay(source.modifications),
                    originalIngredients = source.modifications?.let(::parseSourceOriginalIngredients),
                    licenseUrl = source.modifications?.let(::parseSourceLicenseUrl),
                    repositoryUrl = source.modifications?.let(::parseSourceRepositoryUrl),
                    repositoryRevision = source.modifications?.let(::parseSourceRepositoryRevision),
                    licenseNotice = source.modifications?.let { sourceMetadataString(it, "licenseNotice") },
                    catalogDescription = source.modifications?.let { sourceMetadataString(it, "catalogDescription") },
                    rawQuantities = source.modifications?.let { sourceMetadataString(it, "rawQuantities") } == "true",
                )
            },
        )
    }

    fun hasStarterCatalog(): Boolean = queries.selectAllSourcesForBundle().executeAsList().any { source ->
        source.source_record_id?.startsWith("cocktails-wikipedia-iba-starter:") == true
    }

    fun hasCatalogPack(id: String): Boolean = queries.selectAllSourcesForBundle().executeAsList().any {
        it.source_record_id?.startsWith("$id:") == true
    }

    /** One atomic install action retaining each source pack's stable identity and licence. */
    fun installCatalogPacks(packJsons: List<String>, nowMillis: Long): CatalogInstallResult {
        if (packJsons.isEmpty() || packJsons.size > 10) return CatalogInstallResult.Invalid("Invalid collection size.")
        val ids = mutableSetOf<String>()
        for (json in packJsons) when (val decoded = decodeCatalogPack(json)) {
            is CatalogPackDecodeResult.Invalid -> return CatalogInstallResult.Invalid(decoded.reason)
            is CatalogPackDecodeResult.Valid -> if (!ids.add(decoded.pack.id)) return CatalogInstallResult.Invalid("Duplicate collection source.")
        }
        return try {
            database.transactionWithResult {
                var added = 0
                var present = 0
                for (json in packJsons) when (val result = installCatalogPack(json, nowMillis)) {
                    is CatalogInstallResult.Installed -> { added += result.added; present += result.alreadyPresent }
                    is CatalogInstallResult.Invalid -> error(result.reason) // Roll back all sources, including earlier successful inserts.
                }
                CatalogInstallResult.Installed(added, present)
            }
        } catch (_: Exception) { CatalogInstallResult.Invalid("The starter collection could not be installed. Existing recipes are unchanged.") }
    }

    /** Adds an audited bundled pack without overwriting any existing or archived household records. */
    fun installCatalogPack(packJson: String, nowMillis: Long): CatalogInstallResult {
        val pack = when (val decoded = decodeCatalogPack(packJson)) {
            is CatalogPackDecodeResult.Invalid -> return CatalogInstallResult.Invalid(decoded.reason)
            is CatalogPackDecodeResult.Valid -> decoded.pack
        }
        return try {
            database.transactionWithResult {
                val householdId = queries.selectFirstHousehold().executeAsOne().id
                val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
                val existingSources = queries.selectAllSourcesForBundle().executeAsList()
                var added = 0
                var skipped = 0
                for ((rowIndex, recipe) in pack.records.withIndex()) {
                    val sourceRecordId = "${pack.id}:${recipe.recordId}"
                    if (existingSources.any { it.source_name == pack.sourceName && it.source_record_id == sourceRecordId }) {
                        skipped++
                        continue
                    }
                    // Uploaded collections add formulations to a matching family, never edit a household recipe.
                    val names = (recipe.familyAliases + recipe.title).map(::catalogFamilyKey).toSet()
                    val existingFamily = queries.selectAllFamiliesForBundle().executeAsList()
                        .filter { catalogFamilyKey(it.canonical_name) in names }.sortedBy { it.id }.firstOrNull()
                    val familyId = existingFamily?.id ?: newUuidV7(nowMillis + rowIndex * 20L)
                    val variantId = newUuidV7(nowMillis + rowIndex * 20L + 1)
                    val sourceId = newUuidV7(nowMillis + rowIndex * 20L + 2)
                    if (existingFamily == null) {
                        queries.insertRecipeFamily(familyId, recipe.title, nowMillis)
                        writeRevision(familyId, "COCKTAIL_FAMILY", memberId, nowMillis, jsonObject("name" to jsonString(recipe.title)))
                    }
                    queries.insertCatalogRecipeVariant(variantId, familyId, recipe.title, recipe.instructions, "", recipe.servings, recipe.style.name, nowMillis)
                    val ingredientIds = recipe.ingredients.map { it.name to it.category }.distinctBy { "${it.first.lowercase()}\u0000${it.second.lowercase()}" }
                    ingredientIds.forEachIndexed { index, (name, category) ->
                        queries.insertIngredientIgnore(newUuidV7(nowMillis + rowIndex * 100L + index + 100), name, category, nowMillis)
                    }
                    val ids = ingredientIds.associate { (name, category) ->
                        "${name.lowercase()}\u0000${category.lowercase()}" to queries.selectIngredientByNameAndCategory(name, category).executeAsOne()
                    }
                    recipe.ingredients.forEachIndexed { index, line ->
                        val ingredientId = ids.getValue("${line.name.lowercase()}\u0000${line.category.lowercase()}")
                        queries.insertRecipeIngredient(
                            id = newUuidV7(nowMillis + rowIndex * 100L + index + 500),
                            variant_id = variantId,
                            ingredient_id = ingredientId,
                            amount_value = line.amount,
                            amount_unit = line.unit,
                            preparation = line.preparation,
                            optional = if (line.optional) 1L else 0L,
                            sort_order = index.toLong(),
                        )
                    }
                    val linesPayload = recipe.ingredients.joinToString(prefix = "[", postfix = "]") { line ->
                        jsonObject(
                            "name" to jsonString(line.name), "amount" to (line.amount?.toString() ?: "null"),
                            "unit" to (line.unit?.let(::jsonString) ?: "null"), "preparation" to (line.preparation?.let(::jsonString) ?: "null"),
                            "optional" to line.optional.toString(),
                        )
                    }
                    val variantRevision = writeRevision(
                        variantId, "RECIPE_VARIANT", memberId, nowMillis,
                        jsonObject("familyId" to jsonString(familyId), "title" to jsonString(recipe.title), "instructions" to jsonString(recipe.instructions),
                            "style" to jsonString(recipe.style.name), "servings" to recipe.servings.toString(), "ingredients" to linesPayload),
                    )
                    queries.updateRecipeVariantRevision(variantRevision, variantId)
                    val modifications = jsonObject(
                        "catalogPackId" to jsonString(pack.id), "catalogPackVersion" to pack.version.toString(),
                        "licenseUrl" to jsonString(pack.licenseUrl),
                        "repositoryUrl" to nullableJsonString(pack.repositoryUrl), "repositoryRevision" to jsonString(pack.repositoryRevision),
                        "historyUrl" to nullableJsonString(recipe.historyUrl), "modifications" to jsonString(recipe.modifications),
                        "originalIngredients" to jsonString(recipe.originalIngredients),
                        "licenseNotice" to nullableJsonString(pack.licenseNotice),
                        "sourceMetadata" to (recipe.sourceMetadata?.toString() ?: "null"),
                        "catalogDescription" to nullableJsonString(recipe.sourceMetadata?.get("displayDescription")?.jsonPrimitive?.contentOrNull),
                        "rawQuantities" to (recipe.sourceMetadata?.get("rawQuantities")?.toString() ?: "false"),
                        "associationState" to jsonString("LINKED"),
                    )
                    queries.insertRecipeSource(sourceId, variantId, pack.sourceName, sourceRecordId, recipe.permanentUrl, pack.licenseName, pack.attribution, modifications, nowMillis)
                    writeRecipeSourceRevision(sourceId, memberId, nowMillis)
                    added++
                }
                bundleStore.export(nowMillis)
                CatalogInstallResult.Installed(added, skipped)
            }
        } catch (exception: Exception) {
            CatalogInstallResult.Invalid("Catalog was not installed: ${exception.message ?: "database validation failed"}.")
        }
    }

    /** Reversible, explicit link management for a previously imported source record. */
    fun reassociateRecipeSource(sourceId: String, targetVariantId: RecipeVariantId?, nowMillis: Long): Boolean {
        var changed = false
        database.transaction {
            val source = queries.selectRecipeSourceById(sourceId).executeAsOneOrNull() ?: return@transaction
            val targetId = targetVariantId?.value ?: source.variant_id
            val target = recipes().firstOrNull { it.id.value == targetId } ?: return@transaction
            val staged = parseImportedSourceNotes(source.modifications) ?: return@transaction
            if (targetVariantId != null) {
                val targetLines = target.ingredients.map { RecipeIngredientDraft(it.name, it.amount, it.unit, it.preparation, it.optional) }
                if (!hasSameRecipeFormulation(staged, target.servings, target.style, targetLines)) return@transaction
            }
            val shouldLink = targetVariantId != null
            val alreadyLinked = sourceAssociationLinked(source.modifications)
            if (source.variant_id == targetId && shouldLink == alreadyLinked) {
                changed = true
                return@transaction
            }
            if (queries.selectLatestRecordRevision(source.id, "RECIPE_SOURCE").executeAsOneOrNull() == null) {
                // Establish the pre-change link as a base revision for imports created by older app builds.
                val memberId = preferredMemberId() ?: queries.selectFirstMember(queries.selectFirstHousehold().executeAsOne().id).executeAsOne().id
                writeRecipeSourceRevision(source.id, memberId, nowMillis)
            }
            val updatedModifications = withSourceAssociationState(source.modifications, shouldLink)
            queries.updateRecipeSourceAssociation(targetId, updatedModifications, source.id)
            val memberId = preferredMemberId() ?: queries.selectFirstMember(queries.selectFirstHousehold().executeAsOne().id).executeAsOne().id
            writeRecipeSourceRevision(source.id, memberId, nowMillis)
            changed = true
        }
        return changed
    }

    private fun writeRecipeSourceRevision(sourceId: String, memberId: String, nowMillis: Long) {
        val source = queries.selectRecipeSourceById(sourceId).executeAsOne()
        val payload = jsonObject(
            "variantId" to jsonString(source.variant_id),
            "sourceName" to jsonString(source.source_name),
            "sourceRecordId" to (source.source_record_id?.let(::jsonString) ?: "null"),
            "sourceUrl" to (source.source_url?.let(::jsonString) ?: "null"),
            "licenseName" to (source.license_name?.let(::jsonString) ?: "null"),
            "attribution" to (source.attribution?.let(::jsonString) ?: "null"),
            "modifications" to (source.modifications?.let(::jsonString) ?: "null"),
            "importedAt" to source.imported_at.toString(),
        )
        val revisionId = writeRevision(sourceId, "RECIPE_SOURCE", memberId, nowMillis, payload)
        queries.selectRevisionHeads(sourceId, "RECIPE_SOURCE").executeAsList()
            .filter { it != revisionId }.forEach { queries.updateRecordRevisionParentIgnore(revisionId, it) }
    }

    fun addRecipe(
        title: String,
        ingredientNames: List<String>,
        instructions: String,
        style: RecipeStyle,
        existingFamilyId: CocktailFamilyId? = null,
        nowMillis: Long,
    ): Boolean = addRecipeLines(
        title = title,
        ingredientLines = ingredientNames.map(::RecipeIngredientDraft),
        instructions = instructions,
        style = style,
        existingFamilyId = existingFamilyId,
        servings = 1.0,
        nowMillis = nowMillis,
    )

    fun addRecipeLines(
        title: String,
        ingredientLines: List<RecipeIngredientDraft>,
        instructions: String,
        style: RecipeStyle,
        existingFamilyId: CocktailFamilyId? = null,
        servings: Double = 1.0,
        nowMillis: Long,
    ): Boolean = createRecipeLines(title, ingredientLines, instructions, style, existingFamilyId, servings, nowMillis) != null

    /** Applies a staged user-file import as one transaction; no recipe is written if validation finds a conflict. */
    fun applyRecipeImport(
        preview: RecipeImportPreview,
        provenance: RecipeImportProvenance,
        existingFamilyByGroup: Map<String, CocktailFamilyId>,
        nowMillis: Long,
        existingVariantByRow: Map<Int, RecipeVariantId> = emptyMap(),
    ): RecipeImportApplyResult {
        if (!preview.canApply) return RecipeImportApplyResult.Invalid("Fix every row and provenance error before importing.")
        val sourceName = provenance.sourceName.trim()
        val licenseName = provenance.licenseName.trim()
        val attribution = provenance.attribution.trim()
        if (sourceName.isEmpty() || licenseName.isEmpty() || attribution.isEmpty()) {
            return RecipeImportApplyResult.Invalid("Source name, license or terms, and attribution are required.")
        }
        if (existingFamilyByGroup.keys.any { key -> preview.recipes.none { it.familyGroupKey == key } }) {
            return RecipeImportApplyResult.Invalid("A selected cocktail-family association does not match this import preview.")
        }
        if (existingVariantByRow.keys.any { row -> preview.recipes.none { it.rowNumber == row } }) {
            return RecipeImportApplyResult.Invalid("A selected recipe match no longer exists in this import preview.")
        }

        return try {
            database.transactionWithResult {
                val householdId = queries.selectFirstHousehold().executeAsOne().id
                val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
                val activeFamilyIds = queries.selectRecipeFamilies().executeAsList().mapTo(mutableSetOf()) { it.family_id }
                if (existingFamilyByGroup.values.any { it.value !in activeFamilyIds }) {
                    return@transactionWithResult RecipeImportApplyResult.Invalid("A selected family no longer exists. Refresh the import preview.")
                }

                val existingSources = queries.selectAllSourcesForBundle().executeAsList()
                val existingVariants = queries.selectAllVariantsForBundle().executeAsList().associateBy { it.id }
                val activeVariants = existingVariants.values.filter {
                    queries.selectTombstone(it.id, "RECIPE_VARIANT").executeAsOneOrNull() == null
                }.associateBy { it.id }
                if (existingVariantByRow.values.any { it.value !in activeVariants }) {
                    return@transactionWithResult RecipeImportApplyResult.Invalid("A selected existing recipe is no longer available. Refresh the import preview.")
                }
                val prepared = mutableListOf<Triple<StagedRecipeImport, String, String?>>()
                val incomingByIdentity = mutableMapOf<String, StagedRecipeImport>()
                var skipped = 0

                for (recipe in preview.recipes) {
                    val sourceRecordId = recipe.sourceRecordId?.trim()?.takeIf(String::isNotEmpty)
                        ?: contentImportSourceId(sourceName, recipe)
                    val identity = "${sourceName.lowercase()}\u0000$sourceRecordId"
                    val previousInFile = incomingByIdentity[identity]
                    if (previousInFile != null) {
                        if (!sameImportedRecipe(previousInFile, recipe)) {
                            return@transactionWithResult RecipeImportApplyResult.Invalid(
                                "Source record '$sourceRecordId' appears with different recipe data. No rows were imported.",
                            )
                        }
                        skipped++
                        continue
                    }
                    incomingByIdentity[identity] = recipe

                    val existingSource = existingSources.firstOrNull {
                        it.source_name.equals(sourceName, ignoreCase = true) && it.source_record_id == sourceRecordId
                    }
                    if (existingSource != null) {
                        val existingVariant = existingVariants[existingSource.variant_id]
                            ?: return@transactionWithResult RecipeImportApplyResult.Invalid("An existing source record points to a missing recipe.")
                        val selectedExistingVariant = existingVariantByRow[recipe.rowNumber]?.value
                        val storedFingerprint = importFingerprintFromSourceNotes(existingSource.modifications)
                        val contentUnchanged = if (storedFingerprint != null) {
                            storedFingerprint == recipeImportFingerprint(recipe)
                        } else {
                            val existingLines = queries.selectRecipeIngredients(existingVariant.id).executeAsList().map {
                                RecipeIngredientDraft(it.canonical_name, it.amount_value, it.amount_unit, it.preparation, it.optional != 0L)
                            }
                            sameImportedRecipe(
                                recipe,
                                existingVariant.title,
                                existingVariant.instructions,
                                existingVariant.servings,
                                runCatching { RecipeStyle.valueOf(existingVariant.style) }.getOrDefault(RecipeStyle.OTHER),
                                existingLines,
                            )
                        }
                        if (!contentUnchanged || (selectedExistingVariant != null && selectedExistingVariant != existingVariant.id)) {
                            return@transactionWithResult RecipeImportApplyResult.Invalid(
                                "Source record '$sourceRecordId' was already imported with different content. No rows were imported.",
                            )
                        }
                        skipped++
                    } else {
                        val selectedExistingVariant = existingVariantByRow[recipe.rowNumber]?.value
                        if (selectedExistingVariant != null) {
                            val target = activeVariants.getValue(selectedExistingVariant)
                            val selectedFamily = existingFamilyByGroup[recipe.familyGroupKey]?.value
                            if (selectedFamily != null && selectedFamily != target.family_id) {
                                return@transactionWithResult RecipeImportApplyResult.Invalid(
                                    "The selected recipe and family belong to different groups. Choose one association or clear the family mapping.",
                                )
                            }
                            val existingLines = queries.selectRecipeIngredients(target.id).executeAsList().map {
                                RecipeIngredientDraft(it.canonical_name, it.amount_value, it.amount_unit, it.preparation, it.optional != 0L)
                            }
                            val targetStyle = runCatching { RecipeStyle.valueOf(target.style) }.getOrDefault(RecipeStyle.OTHER)
                            if (!hasSameRecipeFormulation(recipe, target.servings, targetStyle, existingLines)) {
                                return@transactionWithResult RecipeImportApplyResult.Invalid(
                                    "The selected existing recipe has a different measured formulation. No rows were imported.",
                                )
                            }
                        }
                        prepared += Triple(recipe, sourceRecordId, selectedExistingVariant)
                    }
                }

                val familyIdsByGroup = existingFamilyByGroup.mapValuesTo(mutableMapOf()) { it.value.value }
                var imported = 0
                for ((recipe, sourceRecordId, existingVariantId) in prepared) {
                    if (existingVariantId != null) {
                        val sourceId = newUuidV7(nowMillis + imported + 900)
                        queries.insertRecipeSource(
                            sourceId,
                            existingVariantId,
                            sourceName,
                            sourceRecordId,
                            provenance.sourceUrl?.trim()?.takeIf(String::isNotEmpty),
                            licenseName,
                            attribution,
                            importedRecipeSourceNotes(recipe),
                            nowMillis,
                        )
                        writeRecipeSourceRevision(sourceId, memberId, nowMillis)
                        imported++
                        continue
                    }
                    val familyId = familyIdsByGroup[recipe.familyGroupKey] ?: newUuidV7(nowMillis + imported).also { id ->
                        queries.insertRecipeFamily(id, recipe.familyName, nowMillis)
                        writeRevision(id, "COCKTAIL_FAMILY", memberId, nowMillis, jsonObject("name" to jsonString(recipe.familyName)))
                        familyIdsByGroup[recipe.familyGroupKey] = id
                    }
                    val cleanLines = recipe.ingredientLines.map { line ->
                        line.copy(name = line.name.trim(), unit = line.unit?.trim()?.takeIf(String::isNotEmpty), preparation = line.preparation?.trim()?.takeIf(String::isNotEmpty))
                    }
                    val variantId = newUuidV7(nowMillis + imported + 10)
                    queries.insertRecipeVariant(variantId, familyId, recipe.title.trim(), recipe.instructions.trim(), "", recipe.servings, recipe.style.name, nowMillis)
                    val uniqueIngredientNames = cleanLines.map(RecipeIngredientDraft::name).distinctBy { it.lowercase() }
                    uniqueIngredientNames.forEachIndexed { index, name ->
                        queries.insertIngredientIgnore(newUuidV7(nowMillis + imported + index + 100), name, "Other", nowMillis)
                    }
                    val ingredientIds = uniqueIngredientNames.associate { name -> name.lowercase() to queries.selectIngredientsByName(name).executeAsOne() }
                    cleanLines.forEachIndexed { index, line ->
                        queries.insertRecipeIngredient(
                            id = newUuidV7(nowMillis + imported + index + 500),
                            variant_id = variantId,
                            ingredient_id = ingredientIds.getValue(line.name.lowercase()),
                            amount_value = line.amount,
                            amount_unit = line.unit,
                            preparation = line.preparation,
                            optional = if (line.optional) 1L else 0L,
                            sort_order = index.toLong(),
                        )
                    }
                    val ingredientPayload = "[${cleanLines.joinToString(",") { line ->
                        jsonObject(
                            "name" to jsonString(line.name),
                            "amount" to (line.amount?.toString() ?: "null"),
                            "unit" to (line.unit?.let(::jsonString) ?: "null"),
                            "preparation" to (line.preparation?.let(::jsonString) ?: "null"),
                            "optional" to line.optional.toString(),
                        )
                    }}]"
                    val revisionId = writeRevision(
                        variantId,
                        "RECIPE_VARIANT",
                        memberId,
                        nowMillis,
                        jsonObject(
                            "familyId" to jsonString(familyId),
                            "title" to jsonString(recipe.title.trim()),
                            "instructions" to jsonString(recipe.instructions.trim()),
                            "style" to jsonString(recipe.style.name),
                            "servings" to recipe.servings.toString(),
                            "ingredients" to ingredientPayload,
                        ),
                    )
                    queries.updateRecipeVariantRevision(revisionId, variantId)
                    val sourceId = newUuidV7(nowMillis + imported + 900)
                    queries.insertRecipeSource(
                        sourceId,
                        variantId,
                        sourceName,
                        sourceRecordId,
                        provenance.sourceUrl?.trim()?.takeIf(String::isNotEmpty),
                        licenseName,
                        attribution,
                        importedRecipeSourceNotes(recipe),
                        nowMillis,
                    )
                    writeRecipeSourceRevision(sourceId, memberId, nowMillis)
                    imported++
                }
                // Preserve the ability to create a valid backup after the transaction commits.
                bundleStore.export(nowMillis)
                RecipeImportApplyResult.Applied(imported, skipped)
            }
        } catch (exception: Exception) {
            RecipeImportApplyResult.Invalid("Import was rolled back: ${exception.message ?: "database validation failed"}.")
        }
    }

    private fun createRecipeLines(
        title: String,
        ingredientLines: List<RecipeIngredientDraft>,
        instructions: String,
        style: RecipeStyle,
        existingFamilyId: CocktailFamilyId?,
        servings: Double,
        nowMillis: Long,
        copySourcesFromVariant: String? = null,
    ): RecipeVariantId? {
        val cleanTitle = title.trim()
        val cleanLines = ingredientLines.map { line ->
            line.copy(name = line.name.trim(), unit = line.unit?.trim()?.takeIf(String::isNotEmpty), preparation = line.preparation?.trim()?.takeIf(String::isNotEmpty))
        }.filter { it.name.isNotEmpty() }
        if (cleanTitle.isEmpty() || cleanLines.isEmpty() || !servings.isFinite() || servings <= 0.0 ||
            cleanLines.any { it.amount != null && (!it.amount.isFinite() || it.amount <= 0.0) }
        ) return null
        val cleanIngredients = cleanLines.map(RecipeIngredientDraft::name).distinctBy { it.lowercase() }
        var createdId: String? = null
        database.transaction {
            val householdId = queries.selectFirstHousehold().executeAsOne().id
            val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
            val familyId = existingFamilyId?.value ?: newUuidV7(nowMillis).also {
                queries.insertRecipeFamily(it, cleanTitle, nowMillis)
                writeRevision(it, "COCKTAIL_FAMILY", memberId, nowMillis, jsonObject("name" to jsonString(cleanTitle)))
            }
            val variantId = newUuidV7(nowMillis)
            createdId = variantId
            queries.insertRecipeVariant(variantId, familyId, cleanTitle, instructions.trim(), "", servings, style.name, nowMillis)
            cleanIngredients.forEachIndexed { index, name ->
                queries.insertIngredientIgnore(newUuidV7(nowMillis + index + 1), name, "Other", nowMillis)
            }
            val ingredientIds = cleanIngredients.associate { name -> name.lowercase() to queries.selectIngredientsByName(name).executeAsOne() }
            cleanLines.forEachIndexed { index, line ->
                queries.insertRecipeIngredient(
                    id = newUuidV7(nowMillis + index + 100),
                    variant_id = variantId,
                    ingredient_id = ingredientIds.getValue(line.name.lowercase()),
                    amount_value = line.amount,
                    amount_unit = line.unit,
                    preparation = line.preparation,
                    optional = if (line.optional) 1L else 0L,
                    sort_order = index.toLong(),
                )
            }
            val ingredientPayload = "[${cleanLines.joinToString(",") { line ->
                jsonObject(
                    "name" to jsonString(line.name),
                    "amount" to (line.amount?.toString() ?: "null"),
                    "unit" to (line.unit?.let(::jsonString) ?: "null"),
                    "preparation" to (line.preparation?.let(::jsonString) ?: "null"),
                    "optional" to line.optional.toString(),
                )
            }}]"
            val revisionId = writeRevision(
                variantId,
                "RECIPE_VARIANT",
                memberId,
                nowMillis,
                jsonObject(
                    "familyId" to jsonString(familyId),
                    "title" to jsonString(cleanTitle),
                    "instructions" to jsonString(instructions.trim()),
                    "style" to jsonString(style.name),
                    "servings" to servings.toString(),
                    "ingredients" to ingredientPayload,
                ),
            )
            queries.updateRecipeVariantRevision(revisionId, variantId)
            copySourcesFromVariant?.let { sourceVariantId ->
                queries.selectRecipeSourcesForVariant(sourceVariantId).executeAsList().forEachIndexed { index, source ->
                    val copiedSourceId = newUuidV7(nowMillis + index + 500)
                    val copiedRecordId = "household-copy:$variantId:${source.id}"
                    val copiedNotes = copySourceModifications(source.modifications, source.id, source.source_record_id)
                    queries.insertRecipeSource(
                        copiedSourceId, variantId, source.source_name, copiedRecordId,
                        source.source_url, source.license_name, source.attribution, copiedNotes, source.imported_at,
                    )
                    writeRecipeSourceRevision(copiedSourceId, memberId, nowMillis)
                }
            }
        }
        return createdId?.let(::RecipeVariantId)
    }

    /** Edits the current recipe variant in place while retaining its prior immutable revision. */
    fun editRecipeVariant(
        variantId: RecipeVariantId,
        title: String,
        ingredientLines: List<RecipeIngredientDraft>,
        instructions: String,
        servings: Double,
        style: RecipeStyle,
        nowMillis: Long,
        targetFamilyId: CocktailFamilyId? = null,
    ): Boolean {
        val existing = recipes().firstOrNull { it.id == variantId } ?: return false
        if (existing.sourceKind == "CATALOG") return false
        val cleanTitle = title.trim()
        val cleanInstructions = instructions.trim()
        val cleanLines = ingredientLines.map { line ->
            line.copy(
                name = line.name.trim(),
                unit = line.unit?.trim()?.takeIf(String::isNotEmpty),
                preparation = line.preparation?.trim()?.takeIf(String::isNotEmpty),
            )
        }.filter { it.name.isNotEmpty() }
        if (cleanTitle.isEmpty() || cleanLines.isEmpty() || !servings.isFinite() || servings <= 0.0 ||
            cleanLines.any { it.amount != null && (!it.amount.isFinite() || it.amount <= 0.0) }
        ) return false

        val householdId = queries.selectFirstHousehold().executeAsOne().id
        val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
        var edited = false
        database.transaction {
            if (queries.selectTombstone(variantId.value, "RECIPE_VARIANT").executeAsOneOrNull() != null) return@transaction
            val familyId = targetFamilyId?.value ?: existing.familyId.value
            val activeFamilyIds = queries.selectRecipeFamilies().executeAsList().mapTo(mutableSetOf()) { it.family_id }
            if (familyId !in activeFamilyIds) return@transaction
            cleanLines.map(RecipeIngredientDraft::name).distinctBy { it.lowercase() }.forEachIndexed { index, name ->
                queries.insertIngredientIgnore(newUuidV7(nowMillis + index + 1), name, "Other", nowMillis)
            }
            val ingredientIds = cleanLines.map(RecipeIngredientDraft::name).distinctBy { it.lowercase() }
                .associate { name -> name.lowercase() to queries.selectIngredientsByName(name).executeAsOne() }
            val availableLineIds = queries.selectAllRecipeIngredientsForBundle().executeAsList()
                .filter { it.variant_id == variantId.value }
                .groupBy { it.ingredient_id }
                .mapValues { (_, rows) -> rows.map { it.id }.toMutableList() }
            queries.deleteRecipeIngredientsForVariant(variantId.value)
            cleanLines.forEachIndexed { index, line ->
                val ingredientId = ingredientIds.getValue(line.name.lowercase())
                val existingLineId = availableLineIds[ingredientId]?.removeFirstOrNull()
                queries.insertRecipeIngredient(
                    id = existingLineId ?: newUuidV7(nowMillis + index + 100),
                    variant_id = variantId.value,
                    ingredient_id = ingredientId,
                    amount_value = line.amount,
                    amount_unit = line.unit,
                    preparation = line.preparation,
                    optional = if (line.optional) 1L else 0L,
                    sort_order = index.toLong(),
                )
            }
            val ingredientPayload = "[${cleanLines.joinToString(",") { line ->
                jsonObject(
                    "name" to jsonString(line.name),
                    "amount" to (line.amount?.toString() ?: "null"),
                    "unit" to (line.unit?.let(::jsonString) ?: "null"),
                    "preparation" to (line.preparation?.let(::jsonString) ?: "null"),
                    "optional" to line.optional.toString(),
                )
            }}]"
            val revisionId = writeRevision(
                variantId.value,
                "RECIPE_VARIANT",
                memberId,
                nowMillis,
                jsonObject(
                    "familyId" to jsonString(familyId),
                    "title" to jsonString(cleanTitle),
                    "instructions" to jsonString(cleanInstructions),
                    "style" to jsonString(style.name),
                    "servings" to servings.toString(),
                    "ingredients" to ingredientPayload,
                ),
            )
            queries.updateRecipeVariantWithFamily(familyId, cleanTitle, cleanInstructions, servings, style.name, revisionId, variantId.value)
            edited = true
        }
        return edited
    }

    /** Creates a sibling variant in the same explicit cocktail family and carries source attribution forward. */
    fun duplicateRecipeVariant(variantId: RecipeVariantId, nowMillis: Long): RecipeVariantId? {
        val sourceRecipe = recipes().firstOrNull { it.id == variantId } ?: return null
        val duplicateId = createRecipeLines(
            title = "${sourceRecipe.title} (copy)",
            ingredientLines = sourceRecipe.ingredients.map {
                RecipeIngredientDraft(it.name, it.amount, it.unit, it.preparation, it.optional)
            },
            instructions = sourceRecipe.instructions,
            style = sourceRecipe.style,
            existingFamilyId = sourceRecipe.familyId,
            servings = sourceRecipe.servings,
            nowMillis = nowMillis,
            copySourcesFromVariant = variantId.value,
        ) ?: return null
        return duplicateId
    }

    fun addTastingNote(
        variantId: RecipeVariantId,
        memberId: String,
        rating: Int?,
        note: String,
        locationId: String?,
        nowMillis: Long,
    ) {
        database.transaction {
            val noteId = newUuidV7(nowMillis)
            val cleanedNote = note.trim()
            queries.insertTastingNote(noteId, variantId.value, memberId, locationId, rating?.toLong(), cleanedNote, nowMillis)
            val revisionId = writeRevision(
                noteId,
                "TASTING_NOTE",
                memberId,
                nowMillis,
                jsonObject(
                    "variantId" to jsonString(variantId.value),
                    "memberId" to jsonString(memberId),
                    "locationId" to (locationId?.let(::jsonString) ?: "null"),
                    "rating" to (rating?.toString() ?: "null"),
                    "note" to jsonString(cleanedNote),
                ),
            )
            queries.updateTastingNoteRevision(revisionId, noteId)
        }
    }

    fun tastingNotes(variantId: RecipeVariantId): List<TastingNote> =
        queries.selectTastingNotes(variantId.value).executeAsList().map {
            TastingNote(it.id, it.display_name, it.rating?.toInt(), it.note, it.created_at)
        }

    fun markRecipeMade(variantId: RecipeVariantId, memberId: String, locationId: String?, nowMillis: Long): Boolean {
        if (recipes().none { it.id == variantId } || members().none { it.id == memberId }) return false
        if (locationId != null && locations().none { it.id == locationId }) return false
        database.transaction {
            val eventId = newUuidV7(nowMillis)
            queries.insertDrinkEvent(eventId, variantId.value, memberId, locationId, nowMillis, null)
            val revisionId = writeRevision(
                eventId,
                "DRINK_EVENT",
                memberId,
                nowMillis,
                jsonObject(
                    "variantId" to jsonString(variantId.value),
                    "memberId" to jsonString(memberId),
                    "locationId" to (locationId?.let(::jsonString) ?: "null"),
                    "madeAt" to nowMillis.toString(),
                ),
            )
            queries.updateDrinkEventRevision(revisionId, eventId)
        }
        return true
    }

    fun recentlyMade(limit: Int = 10): List<RecentDrink> = queries.selectRecentlyMade(limit.coerceIn(1, 100).toLong()).executeAsList().map {
        RecentDrink(it.id, RecipeVariantId(it.variant_id), it.title, it.display_name, it.made_at, it.location_name)
    }

    /** Hides a household recipe variant while retaining its rows and an exportable deletion revision. */
    fun archiveRecipeVariant(variantId: RecipeVariantId, nowMillis: Long): Boolean {
        val recipe = recipes().firstOrNull { it.id == variantId } ?: return false
        val householdId = queries.selectFirstHousehold().executeAsOne().id
        val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
        var archived = false
        database.transaction {
            if (queries.selectTombstone(variantId.value, "RECIPE_VARIANT").executeAsOneOrNull() != null) return@transaction
            val revisionId = writeRevision(
                recordId = variantId.value,
                recordType = "RECIPE_VARIANT",
                memberId = memberId,
                nowMillis = nowMillis,
                payload = jsonObject(
                    "deleted" to "true",
                    "recordId" to jsonString(variantId.value),
                    "recordType" to jsonString("RECIPE_VARIANT"),
                    "familyId" to jsonString(recipe.familyId.value),
                ),
            )
            queries.insertTombstone(variantId.value, "RECIPE_VARIANT", revisionId, nowMillis)
            archived = true
        }
        return archived
    }

    fun shopSuggestions(pantry: List<PantryEntry>): List<ShopSuggestion> {
        val variants = recipes()
        val families = variants.groupBy { it.familyId }.map { (familyId, familyVariants) ->
            CocktailFamily(
                id = familyId,
                canonicalName = familyVariants.first().title,
                variants = familyVariants.map { variant ->
                    RecipeVariant(
                        id = variant.id,
                        familyId = variant.familyId,
                        title = variant.title,
                        ingredients = variant.ingredients.map { RecipeIngredient(it.ingredientId, it.optional) },
                    )
                },
            )
        }
        val candidates = queries.selectSpiritCandidates().executeAsList()
        val namesById = candidates.associate { it.id to it.canonical_name }
        val unlocks = rankSpiritUnlocks(
            families = families,
            availableIngredients = pantry.filter { it.level != InventoryLevel.OUT }.map { it.ingredientId }.toSet(),
            spiritCandidates = namesById.keys.map(::IngredientId).toSet(),
        )
        return unlocks.filter { it.newlyMakeableFamilies > 0 }.mapNotNull { unlock ->
            namesById[unlock.spiritId.value]?.let { ShopSuggestion(it, unlock.newlyMakeableFamilies) }
        }
    }

    fun pantry(locationId: String): List<PantryEntry> =
        queries.selectPantryForLocation(locationId).executeAsList().map {
            PantryEntry(
                inventoryId = it.inventory_id,
                ingredientId = IngredientId(it.ingredient_id),
                name = it.canonical_name,
                category = it.category,
                drinkCategory = it.drink_category,
                level = InventoryLevel.valueOf(it.level),
                productId = it.product_id,
                productName = it.product_name,
                brand = it.brand,
                barcode = it.barcode,
                photoData = it.photo_data,
                bottleSize = it.bottle_quantity,
                abvPercent = it.abv_percent,
            )
        }

    fun searchReferenceProducts(query: String): List<ReferenceProductMatch> = ReferenceProductStore(database).searchNames(query)

    fun referenceProductForBarcode(barcode: String): ReferenceProductMatch? = ReferenceProductStore(database).lookup(barcode)

    fun referenceImageForBarcode(barcode: String): ReferenceProductMatch? = ReferenceProductStore(database).lookupImage(barcode)

    /** Fill only missing fields after the user reviews a match. Recheck the current row inside the transaction. */
    fun applyReferenceToSavedBottle(inventoryId: String, reviewed: ReferenceProductMatch): Boolean =
        database.transactionWithResult {
            val inventory = queries.selectInventoryById(inventoryId).executeAsOneOrNull()
                ?: return@transactionWithResult false
            val productId = inventory.product_id ?: return@transactionWithResult false
            val product = queries.selectProductById(productId).executeAsOneOrNull()
                ?: return@transactionWithResult false
            val barcode = product.barcode ?: return@transactionWithResult false
            if (referenceProductForBarcode(barcode) != reviewed) return@transactionWithResult false
            val reference = reviewed.product
            val productName = product.product_name.ifBlank { reference.displayName }
            val brand = product.brand?.takeUnless(String::isBlank) ?: reviewed.suggestedBrand ?: product.brand
            if (productName != product.product_name || brand != product.brand) {
                queries.updateProduct(product.ingredient_id, brand, productName, barcode, productId)
            }
            val quantity = product.bottle_quantity?.takeUnless(String::isBlank) ?: reference.quantity ?: product.bottle_quantity
            val abv = product.abv_percent?.takeUnless(String::isBlank) ?: reference.abv?.let { "$it%" } ?: product.abv_percent
            if (quantity != product.bottle_quantity || abv != product.abv_percent) {
                queries.updateProductPackageFacts(quantity, abv, productId)
            }
            true
        }

    fun validateReferenceProducts(text: String): ReferenceProductPack = ReferenceProductStore(database).validate(text)

    fun installReferenceProducts(text: String): Int = ReferenceProductStore(database).install(text)

    fun referenceCatalogueIsAtLeast(sourceId: String, date: String, revision: Long): Boolean {
        val row = database.referenceProductsQueries.catalog(sourceId).executeAsOneOrNull() ?: return false
        return row.source_date > date || row.source_date == date && row.revision >= revision
    }

    /** Comparison only: preserve native short codes and existing stored/scanned representations. */
    private fun householdBarcodeKey(barcode: String): String? = normalizeGtinForLookup(barcode)?.let {
        if (it.length == 8) it else it.padStart(14, '0')
    }

    fun localProductForBarcode(barcode: String): LocalProductBarcodeMatch? {
        val normalized = householdBarcodeKey(barcode) ?: return null
        val product = queries.selectProductsForBarcodeLookup().executeAsList().firstOrNull {
            householdBarcodeKey(it.barcode) == normalized
        } ?: return ReferenceProductStore(database).lookup(barcode)?.let { match ->
            val row = match.product
            LocalProductBarcodeMatch(
                productId = null,
                ingredientId = null,
                ingredientName = row.displayName,
                category = if (row.category == "Spirits") "Spirit" else row.category,
                brand = match.suggestedBrand,
                productName = row.displayName,
                barcode = barcode,
                quantity = row.quantity,
                abvPercent = row.abv?.let { "$it%" },
                referenceSource = "${match.source.providerLabel} · ${match.source.sourceDate} · ${match.source.attribution}" +
                    row.abvReviewNote?.let { " · $it" }.orEmpty(),
                drinkCategory = row.sourceClass.ifBlank { row.subcategory },
            )
        }
        return LocalProductBarcodeMatch(
            productId = product.product_id,
            ingredientId = IngredientId(product.ingredient_id),
            ingredientName = product.ingredient_name,
            category = product.category,
            brand = product.brand,
            productName = product.product_name,
            barcode = product.barcode,
            quantity = product.bottle_quantity,
            abvPercent = product.abv_percent,
            hasUserPhoto = queries.selectProductById(product.product_id).executeAsOne().photo_data != null,
        )
    }

    /** Returns the newest unfinished intake session so an interrupted scan can resume. */
    fun openBottleIntakeSession(): BottleIntakeSession? =
        queries.selectOpenBottleIntakeSession().executeAsOneOrNull()?.let { mapBottleIntakeSession(it.id, it.status, it.location_id, it.default_level, it.created_at, it.updated_at, it.confirmed_count) }

    fun startBottleIntakeSession(locationId: String, defaultLevel: InventoryLevel, nowMillis: Long): BottleIntakeSession {
        val session = queries.selectOpenBottleIntakeSession().executeAsOneOrNull()
        if (session != null) return mapBottleIntakeSession(session.id, session.status, session.location_id, session.default_level, session.created_at, session.updated_at, session.confirmed_count)
        val id = newUuidV7(nowMillis)
        queries.insertBottleIntakeSession(id, locationId, defaultLevel.name, nowMillis, nowMillis)
        return queries.selectBottleIntakeSession(id).executeAsOne().let { mapBottleIntakeSession(it.id, it.status, it.location_id, it.default_level, it.created_at, it.updated_at, it.confirmed_count) }
    }

    fun setBottleIntakeHome(sessionId: String, locationId: String, nowMillis: Long): Boolean {
        queries.updateBottleIntakeSessionHome(locationId, nowMillis, sessionId)
        queries.updateBottleIntakeDraftsHome(locationId, sessionId)
        return queries.selectBottleIntakeSession(sessionId).executeAsOneOrNull()?.status == "OPEN"
    }

    fun setBottleIntakeDefaultLevel(sessionId: String, level: InventoryLevel, nowMillis: Long): Boolean {
        queries.updateBottleIntakeSessionDefaultLevel(level.name, nowMillis, sessionId)
        queries.updateBottleIntakeDraftsLevel(level.name, sessionId)
        return queries.selectBottleIntakeSession(sessionId).executeAsOneOrNull()?.status == "OPEN"
    }

    fun addBottleIntakeDraft(
        sessionId: String,
        ingredientName: String,
        category: String,
        locationId: String,
        level: InventoryLevel,
        nowMillis: Long,
        barcode: String? = null,
        brand: String? = null,
        productName: String? = null,
        photoJpeg: ByteArray? = null,
        quantity: String? = null,
        abvPercent: String? = null,
        quantityEdited: Boolean = false,
        abvPercentEdited: Boolean = false,
        drinkCategory: String = "",
    ): BottleIntakeDraft? {
        val session = queries.selectBottleIntakeSession(sessionId).executeAsOneOrNull() ?: return null
        if (session.status != "OPEN") return null
        val name = ingredientName.trim()
        val cleanedBarcode = barcode?.trim()?.takeIf(String::isNotEmpty)
        if (name.isEmpty() || (cleanedBarcode != null && normalizeGtinForLookup(cleanedBarcode) == null)) return null
        if (photoJpeg != null && (photoJpeg.size > MAX_PRODUCT_PHOTO_BYTES || !isProductPhotoJpeg(photoJpeg))) return null
        if (!isValidBottleQuantity(quantity) || !isValidBottleAbv(abvPercent)) return null
        val position = maxOf(session.confirmed_count, queries.selectNextBottleIntakePosition(sessionId).executeAsOne())
        val id = newUuidV7(nowMillis)
        queries.insertBottleIntakeDraft(
            id, sessionId, position, cleanedBarcode, null, name, category.trim().ifEmpty { "Other" },
            brand?.trim()?.takeIf(String::isNotEmpty), productName?.trim()?.takeIf(String::isNotEmpty),
            photoJpeg, photoJpeg?.let(::photoSha256), normalizeBottleQuantity(quantity), normalizeBottleAbv(abvPercent),
            if (quantityEdited) 1L else 0L, if (abvPercentEdited) 1L else 0L, locationId, level.name, nowMillis, drinkCategory.trim(),
        )
        return queries.selectBottleIntakeDraft(id, sessionId).executeAsOne().let { mapBottleIntakeDraft(it.id, it.session_id, it.position, it.barcode, it.product_id, it.ingredient_name, it.category, it.brand, it.product_name, it.photo_data, it.photo_sha256, it.bottle_quantity, it.abv_percent, it.bottle_quantity_edited != 0L, it.abv_percent_edited != 0L, it.location_id, it.level, it.created_at, it.drink_category) }
    }

    /** Only an explicit category edit writes this field; stale OCR/web snapshots cannot reset it. */
    fun updateBottleIntakeDrinkCategory(sessionId: String, draftId: String, value: String): Boolean {
        if (queries.selectBottleIntakeSession(sessionId).executeAsOneOrNull()?.status != "OPEN") return false
        queries.updateDraftDrinkCategory(value, draftId, sessionId)
        return queries.selectBottleIntakeDraft(draftId, sessionId).executeAsOneOrNull() != null
    }

    fun updateBottleIntakeDraft(draft: BottleIntakeDraft): Boolean {
        val photo = draft.photoData
        if (photo != null && (photo.size > MAX_PRODUCT_PHOTO_BYTES || !isProductPhotoJpeg(photo) ||
                !photoSha256(photo).equals(draft.photoSha256, ignoreCase = true))) return false
        if (!isValidBottleQuantity(draft.quantity) || !isValidBottleAbv(draft.abvPercent)) return false
        queries.updateBottleIntakeDraft(
            draft.barcode, draft.productId, draft.ingredientName.trim(), draft.category.trim().ifEmpty { "Other" },
            draft.brand?.trim()?.takeIf(String::isNotEmpty), draft.productName?.trim()?.takeIf(String::isNotEmpty),
            photo, draft.photoSha256, normalizeBottleQuantity(draft.quantity), normalizeBottleAbv(draft.abvPercent),
            if (draft.quantityEdited) 1L else 0L, if (draft.abvPercentEdited) 1L else 0L,
            draft.locationId, draft.level.name, draft.id, draft.sessionId,
        )
        return queries.selectBottleIntakeDraft(draft.id, draft.sessionId).executeAsOneOrNull() != null
    }

    fun removeBottleIntakeDraft(sessionId: String, draftId: String): Boolean {
        val existed = queries.selectBottleIntakeDraft(draftId, sessionId).executeAsOneOrNull() != null
        if (existed) queries.deleteBottleIntakeDraft(draftId, sessionId)
        return existed
    }

    fun cancelBottleIntakeSession(sessionId: String): Boolean = database.transactionWithResult {
        val session = queries.selectBottleIntakeSession(sessionId).executeAsOneOrNull() ?: return@transactionWithResult false
        if (session.status != "OPEN") return@transactionWithResult false
        queries.deleteBottleIntakeDrafts(sessionId)
        queries.deleteBottleIntakeSession(sessionId)
        true
    }

    /**
     * Accepts one reviewed physical bottle. Inventory write, provenance, acceptance receipt,
     * and draft removal happen in one transaction so a repeated tap cannot add a second bottle.
     */
    fun acceptBottleIntakeDraft(
        sessionId: String,
        draftId: String,
        nowMillis: Long,
        productSources: List<ProductFactSourceDraft> = emptyList(),
    ): BottleIntakeCommitResult = database.transactionWithResult {
        queries.selectBottleIntakeAcceptance(draftId).executeAsOneOrNull()?.let { accepted ->
            if (accepted.session_id == sessionId) {
                return@transactionWithResult BottleIntakeCommitResult.AlreadyAccepted(
                    accepted.inventory_id,
                    queries.selectBottleIntakeDrafts(sessionId).executeAsList().size,
                )
            }
            return@transactionWithResult BottleIntakeCommitResult.Invalid("This bottle draft belongs to another intake session.")
        }
        val session = queries.selectBottleIntakeSession(sessionId).executeAsOneOrNull()
            ?: return@transactionWithResult BottleIntakeCommitResult.Invalid("Intake session no longer exists.")
        if (session.status != "OPEN") return@transactionWithResult BottleIntakeCommitResult.Invalid("This intake session is already closed.")
        val draft = queries.selectBottleIntakeDraft(draftId, sessionId).executeAsOneOrNull()
            ?: return@transactionWithResult BottleIntakeCommitResult.Invalid("This bottle is no longer waiting for review.")
        if (productSources.anyNot(::isValidProductFactSourceDraft)) {
            return@transactionWithResult BottleIntakeCommitResult.Invalid("A product source note is incomplete.")
        }
        val draftError = validateBottleIntakeDraft(draft, productSources)
        if (draftError != null) return@transactionWithResult BottleIntakeCommitResult.Invalid(draftError)

        var matchedProductId: String? = null
        val barcode = draft.barcode
        if (barcode != null) {
            val normalized = householdBarcodeKey(barcode)
                ?: return@transactionWithResult BottleIntakeCommitResult.Invalid("This bottle barcode is invalid.")
            val stored = queries.selectProductsForBarcodeDeduplication().executeAsList().firstOrNull {
                it.barcode?.let(::householdBarcodeKey) == normalized
            }
            if (stored != null) {
                val targetIngredient = queries.selectIngredientByNameAndCategory(
                    draft.ingredient_name.trim(), draft.category.trim(),
                ).executeAsOneOrNull()
                    ?: return@transactionWithResult BottleIntakeCommitResult.Invalid("This barcode already belongs to a different ingredient. Correct the bottle or clear its barcode.")
                if (stored.ingredient_id != targetIngredient) {
                    return@transactionWithResult BottleIntakeCommitResult.Invalid("This barcode already belongs to a different ingredient. Correct the bottle or clear its barcode.")
                }
                matchedProductId = stored.id
            }
        }

        val householdId = queries.selectFirstHousehold().executeAsOne().id
        val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
        val inventoryId = writeBottleDraft(draft, matchedProductId, memberId, nowMillis, productSources)
            ?: error("Bottle intake validation failed during single-bottle acceptance.")
        queries.insertBottleIntakeAcceptance(draftId, sessionId, inventoryId, nowMillis)
        queries.deleteBottleIntakeDraft(draftId, sessionId)
        queries.incrementBottleIntakeAcceptedCount(nowMillis, sessionId)
        BottleIntakeCommitResult.Accepted(
            inventoryId = inventoryId,
            remainingDraftCount = queries.selectBottleIntakeDrafts(sessionId).executeAsList().size,
        )
    }

    /** Promotes all drafts atomically; a confirmed marker makes retries idempotent. */
    fun confirmBottleIntakeSession(
        sessionId: String,
        nowMillis: Long,
        productSourcesByDraftId: Map<String, List<ProductFactSourceDraft>> = emptyMap(),
    ): BottleIntakeCommitResult = database.transactionWithResult {
        val session = queries.selectBottleIntakeSession(sessionId).executeAsOneOrNull()
            ?: return@transactionWithResult BottleIntakeCommitResult.Invalid("Intake session no longer exists.")
        if (session.status == "CONFIRMED") return@transactionWithResult BottleIntakeCommitResult.AlreadyConfirmed(session.confirmed_count.toInt())
        val drafts = queries.selectBottleIntakeDrafts(sessionId).executeAsList()
        if (drafts.isEmpty() && session.confirmed_count == 0L) return@transactionWithResult BottleIntakeCommitResult.Invalid("Add at least one bottle before confirming.")
        if (productSourcesByDraftId.keys.any { draftId -> drafts.none { it.id == draftId } } ||
            productSourcesByDraftId.values.flatten().anyNot(::isValidProductFactSourceDraft)
        ) return@transactionWithResult BottleIntakeCommitResult.Invalid("A product source note is incomplete or belongs to another bottle.")
        for (draft in drafts) {
            val sources = productSourcesByDraftId[draft.id].orEmpty()
            validateBottleIntakeDraft(draft, sources)?.let { return@transactionWithResult BottleIntakeCommitResult.Invalid(it) }
        }
        val draftBarcodes = mutableMapOf<String, Pair<String, String>>()
        for (draft in drafts) {
            if (draft.ingredient_name.isBlank()) return@transactionWithResult BottleIntakeCommitResult.Invalid("A bottle needs an ingredient name before confirmation.")
            if (draft.photo_data != null && (draft.photo_data.size > MAX_PRODUCT_PHOTO_BYTES || !isProductPhotoJpeg(draft.photo_data) ||
                    !photoSha256(draft.photo_data).equals(draft.photo_sha256, ignoreCase = true))) {
                return@transactionWithResult BottleIntakeCommitResult.Invalid("A label photo is invalid. Remove it or capture it again.")
            }
            val barcode = draft.barcode ?: continue
            val normalized = householdBarcodeKey(barcode)
                ?: return@transactionWithResult BottleIntakeCommitResult.Invalid("A draft barcode is invalid.")
            val identity = draft.ingredient_name.trim().lowercase() to draft.category.trim().lowercase()
            val earlier = draftBarcodes[normalized]
            if (earlier == null) draftBarcodes[normalized] = identity
            if (earlier != null && earlier != identity) {
                return@transactionWithResult BottleIntakeCommitResult.Invalid("The same barcode is assigned to different ingredients. Review the drafts before confirming.")
            }
            val stored = queries.selectProductsForBarcodeDeduplication().executeAsList().firstOrNull {
                it.barcode?.let(::householdBarcodeKey) == normalized
            }
            if (stored != null) {
                val target = queries.selectIngredientByNameAndCategory(draft.ingredient_name.trim(), draft.category.trim()).executeAsOneOrNull()
                    ?: return@transactionWithResult BottleIntakeCommitResult.Invalid("This barcode already belongs to a different ingredient. Correct the draft or clear its barcode.")
                if (stored.ingredient_id != target) return@transactionWithResult BottleIntakeCommitResult.Invalid("This barcode already belongs to a different ingredient. Correct the draft or clear its barcode.")
            }
        }
        val householdId = queries.selectFirstHousehold().executeAsOne().id
        val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
        for (draft in drafts) {
            val product = draft.barcode?.let { barcode ->
                val normalized = householdBarcodeKey(barcode) ?: return@transactionWithResult BottleIntakeCommitResult.Invalid("A draft barcode is invalid.")
                queries.selectProductsForBarcodeDeduplication().executeAsList().firstOrNull { householdBarcodeKey(it.barcode.orEmpty()) == normalized }
            }
            if (writeBottleDraft(
                    draft,
                    product?.id,
                    memberId,
                    nowMillis,
                    productSourcesByDraftId[draft.id].orEmpty(),
                ) == null) {
                error("Bottle intake validation failed during atomic commit.")
            }
        }
        val totalConfirmed = session.confirmed_count + drafts.size
        queries.confirmBottleIntakeSession(nowMillis, totalConfirmed, sessionId)
        queries.deleteBottleIntakeDrafts(sessionId)
        BottleIntakeCommitResult.Confirmed(totalConfirmed.toInt())
    }

    private fun mapBottleIntakeSession(id: String, status: String, locationId: String, defaultLevel: String, createdAt: Long, updatedAt: Long, confirmedCount: Long): BottleIntakeSession = BottleIntakeSession(
        id = id, status = BottleIntakeSessionStatus.valueOf(status), locationId = locationId,
        defaultLevel = InventoryLevel.valueOf(defaultLevel), createdAt = createdAt, updatedAt = updatedAt,
        confirmedCount = confirmedCount.toInt(), drafts = queries.selectBottleIntakeDrafts(id).executeAsList().map {
            mapBottleIntakeDraft(it.id, it.session_id, it.position, it.barcode, it.product_id, it.ingredient_name, it.category, it.brand, it.product_name, it.photo_data, it.photo_sha256, it.bottle_quantity, it.abv_percent, it.bottle_quantity_edited != 0L, it.abv_percent_edited != 0L, it.location_id, it.level, it.created_at, it.drink_category)
        },
    )

    private fun mapBottleIntakeDraft(id: String, sessionId: String, position: Long, barcode: String?, productId: String?, ingredientName: String, category: String, brand: String?, productName: String?, photoData: ByteArray?, photoSha256: String?, quantity: String?, abvPercent: String?, quantityEdited: Boolean, abvPercentEdited: Boolean, locationId: String, level: String, createdAt: Long, drinkCategory: String): BottleIntakeDraft = BottleIntakeDraft(
        id = id, sessionId = sessionId, position = position, barcode = barcode, productId = productId,
        ingredientName = ingredientName, category = category, brand = brand, productName = productName,
        photoData = photoData, photoSha256 = photoSha256, quantity = quantity, abvPercent = abvPercent,
        quantityEdited = quantityEdited, abvPercentEdited = abvPercentEdited, locationId = locationId,
        level = InventoryLevel.valueOf(level), createdAt = createdAt, drinkCategory = drinkCategory,
    )

    private fun validateBottleIntakeDraft(
        draft: Bottle_intake_draft,
        sources: List<ProductFactSourceDraft>,
    ): String? {
        if (draft.ingredient_name.isBlank()) return "A bottle needs an ingredient name before it can be accepted."
        if (draft.photo_data != null && (draft.photo_data.size > MAX_PRODUCT_PHOTO_BYTES || !isProductPhotoJpeg(draft.photo_data) ||
                !photoSha256(draft.photo_data).equals(draft.photo_sha256, ignoreCase = true))) {
            return "A label photo is invalid. Remove it or capture it again."
        }
        if (!isValidBottleQuantity(draft.bottle_quantity) || !isValidBottleAbv(draft.abv_percent)) {
            return "Bottle size or ABV needs a valid value."
        }
        val normalizedBarcode = draft.barcode?.let(::normalizeGtinForLookup)
        if (draft.barcode != null && normalizedBarcode == null) return "This bottle barcode is invalid."
        if (sources.isNotEmpty() && normalizedBarcode == null) {
            return "Product source notes can only be saved with a scanned product barcode."
        }
        if (sources.any { source ->
                when (source.fieldName) {
                    "product_name" -> source.fieldValue != draft.product_name && source.fieldValue != draft.ingredient_name
                    "brand" -> source.fieldValue != draft.brand
                    "quantity" -> source.fieldValue != draft.bottle_quantity
                    "abv_percent" -> normalizeBottleAbv(source.fieldValue) != normalizeBottleAbv(draft.abv_percent)
                    else -> true
                }
            }) {
            return "A source suggestion no longer matches the bottle details being saved."
        }
        return null
    }

    private fun writeBottleDraft(
        draft: Bottle_intake_draft,
        matchedProductId: String?,
        memberId: String,
        nowMillis: Long,
        sourceFacts: List<ProductFactSourceDraft>,
    ): String? {
        val ingredientName = draft.ingredient_name.trim()
        val category = draft.category.trim().ifEmpty { "Other" }
        val exact = queries.selectIngredientByNameAndCategory(ingredientName, category).executeAsOneOrNull()
        val sameName = if (exact == null && queries.countIngredientsByName(ingredientName).executeAsOne() == 1L)
            queries.selectIngredientsByName(ingredientName).executeAsOneOrNull() else null
        val target = exact ?: sameName
        if (matchedProductId != null && (target == null || queries.selectProductById(matchedProductId).executeAsOne().ingredient_id != target)) return null
        val ingredientId = exact ?: sameName ?: newUuidV7(nowMillis + draft.position + 1).also {
            queries.insertIngredientIgnore(it, ingredientName, category, nowMillis)
        }
        writeRevision(ingredientId, "INGREDIENT", memberId, nowMillis, jsonObject("name" to jsonString(ingredientName), "category" to jsonString(category)))
        val productId = matchedProductId ?: if (draft.barcode != null || draft.photo_data != null || draft.brand != null || draft.product_name != null || draft.bottle_quantity != null || draft.abv_percent != null) {
            val barcode = draft.barcode
            val id = newUuidV7(nowMillis + draft.position + 2)
            queries.insertProductIgnore(id, ingredientId, draft.brand, draft.product_name ?: ingredientName, barcode, nowMillis)
            id
        } else null
        if (productId != null && matchedProductId == null) {
            val product = queries.selectProductById(productId).executeAsOneOrNull()
            if (product != null) {
                queries.updateProduct(ingredientId, draft.brand ?: product.brand, draft.product_name ?: product.product_name, draft.barcode ?: product.barcode, productId)
                queries.updateProductPackageFacts(draft.bottle_quantity, draft.abv_percent, productId)
                if (draft.photo_data != null) queries.updateProductPhoto("image/jpeg", draft.photo_data, draft.photo_sha256, productId)
                writeRevision(productId, "PRODUCT", memberId, nowMillis, jsonObject("id" to jsonString(productId), "ingredientId" to jsonString(ingredientId), "brand" to nullableJsonString(draft.brand), "productName" to jsonString(draft.product_name ?: ingredientName), "barcode" to (draft.barcode?.let(::jsonString) ?: "null"), "photoSha256" to (draft.photo_sha256?.let(::jsonString) ?: "null"), "bottleQuantity" to nullableJsonString(draft.bottle_quantity), "abvPercent" to nullableJsonString(draft.abv_percent), "createdAt" to nowMillis.toString()))
            }
        } else if (productId != null && (draft.photo_data != null || draft.bottle_quantity_edited != 0L || draft.abv_percent_edited != 0L)) {
            val existing = queries.selectProductById(productId).executeAsOne()
            if (draft.bottle_quantity_edited != 0L || draft.abv_percent_edited != 0L) {
                queries.updateProductPackageFacts(
                    if (draft.bottle_quantity_edited != 0L) draft.bottle_quantity else existing.bottle_quantity,
                    if (draft.abv_percent_edited != 0L) draft.abv_percent else existing.abv_percent,
                    productId,
                )
            }
            if (draft.photo_data != null) queries.updateProductPhoto("image/jpeg", draft.photo_data, draft.photo_sha256, productId)
            val product = queries.selectProductById(productId).executeAsOne()
            writeRevision(productId, "PRODUCT", memberId, nowMillis, jsonObject("id" to jsonString(productId), "ingredientId" to jsonString(product.ingredient_id), "brand" to nullableJsonString(product.brand), "productName" to jsonString(product.product_name), "barcode" to (product.barcode?.let(::jsonString) ?: "null"), "photoSha256" to (product.photo_sha256?.let(::jsonString) ?: "null"), "bottleQuantity" to nullableJsonString(product.bottle_quantity), "abvPercent" to nullableJsonString(product.abv_percent), "createdAt" to product.created_at.toString()))
        }
        val reference = draft.barcode?.let { ReferenceProductStore(database).lookup(it) }
        val referenceFacts = reference?.let { match ->
            listOf(
                "product_name" to draft.product_name, "brand" to draft.brand,
                "quantity" to draft.bottle_quantity, "abv_percent" to draft.abv_percent,
            ).filter { (field, value) -> value != null && when (field) {
                    "product_name" -> value == match.product.name || value == match.product.displayName
                    "brand" -> value == match.suggestedBrand
                    "quantity" -> value == match.product.quantity
                    else -> value == match.product.abv?.let { "$it%" }
                } }.map { (field, value) -> ProductFactSourceDraft(
                    match.source.providerLabel, "Versioned reference data", match.source.sourceDate,
                    match.source.sourceUrl, field, value!!,
                    "SKU ${match.product.recordId}; raw UPC ${match.product.rawUpc}; GTIN ${match.product.gtin14}; ${match.source.sourceDate}; $field: $value; ${match.source.attribution}",
                    match.source.licenseTitle,
                ) }
        }.orEmpty()
        val acceptedSources = (sourceFacts + referenceFacts).distinct()
        if (acceptedSources.isNotEmpty()) {
            if (productId == null) return null
            acceptedSources.forEachIndexed { index, fact ->
                val sourceId = newUuidV7(nowMillis + draft.position * 100L + index + 1L)
                queries.insertProductSourceIgnore(
                    sourceId, productId, fact.retrievalProvider, fact.extractionProvider, fact.extractionModel,
                    fact.sourceUrl, fact.fieldName, fact.fieldValue, fact.evidenceQuote, fact.licenseName, nowMillis,
                )
            }
            val product = queries.selectProductById(productId).executeAsOne()
            val payload = jsonObject(
                "id" to jsonString(productId),
                "ingredientId" to jsonString(product.ingredient_id),
                "brand" to nullableJsonString(product.brand),
                "productName" to jsonString(product.product_name),
                "barcode" to (product.barcode?.let(::jsonString) ?: "null"),
                "photoSha256" to (product.photo_sha256?.let(::jsonString) ?: "null"),
                "bottleQuantity" to nullableJsonString(product.bottle_quantity),
                "abvPercent" to nullableJsonString(product.abv_percent),
                "createdAt" to product.created_at.toString(),
                "sourceEvidence" to productSourceEvidenceJson(productId),
            )
            writeRevision(productId, "PRODUCT", memberId, nowMillis, payload)
        }
        return writeInventory(draft.location_id, ingredientId, InventoryLevel.valueOf(draft.level), memberId, nowMillis, productId, draft.drink_category.trim())
    }

    fun productFactSources(productId: String): List<ProductFactSource> = queries.selectProductSourcesForProduct(productId).executeAsList().map { row ->
        ProductFactSource(
            id = row.id, productId = row.product_id, retrievalProvider = row.retrieval_provider,
            extractionProvider = row.extraction_provider, extractionModel = row.extraction_model,
            sourceUrl = row.source_url, fieldName = row.field_name, fieldValue = row.field_value,
            evidenceQuote = row.evidence_quote, licenseName = row.license_name, createdAt = row.created_at,
        )
    }

    private fun productSourceEvidenceJson(productId: String): String = Json.encodeToString(
        JsonArray.serializer(),
        buildJsonArray {
            productFactSources(productId).forEach { source ->
                add(buildJsonObject {
                    put("id", JsonPrimitive(source.id))
                    put("productId", JsonPrimitive(source.productId))
                    put("retrievalProvider", JsonPrimitive(source.retrievalProvider))
                    put("extractionProvider", JsonPrimitive(source.extractionProvider))
                    put("extractionModel", JsonPrimitive(source.extractionModel))
                    put("sourceUrl", JsonPrimitive(source.sourceUrl))
                    put("fieldName", JsonPrimitive(source.fieldName))
                    put("fieldValue", JsonPrimitive(source.fieldValue))
                    put("evidenceQuote", JsonPrimitive(source.evidenceQuote))
                    put("licenseName", source.licenseName?.let(::JsonPrimitive) ?: JsonNull)
                    put("createdAt", JsonPrimitive(source.createdAt))
                })
            }
        },
    )

    private fun isValidProductFactSourceDraft(source: ProductFactSourceDraft): Boolean =
        source.retrievalProvider.isNotBlank() && source.retrievalProvider.length <= 120 &&
            source.extractionProvider.isNotBlank() && source.extractionProvider.length <= 120 &&
            source.extractionModel.isNotBlank() && source.extractionModel.length <= 128 &&
            source.sourceUrl.length in 9..2048 && source.sourceUrl.startsWith("https://", ignoreCase = true) &&
            source.sourceUrl.substringAfter("https://").substringBefore('/').isNotBlank() &&
            '@' !in source.sourceUrl.substringAfter("https://").substringBefore('/') &&
            source.fieldName in setOf("product_name", "brand", "quantity", "abv_percent", "photo_sha256") &&
            source.fieldValue.isNotBlank() && source.fieldValue.length <= 120 &&
            (source.fieldName != "photo_sha256" || source.fieldValue.matches(Regex("[0-9a-f]{64}"))) &&
            source.evidenceQuote.isNotBlank() && source.evidenceQuote.length <= 320 &&
            source.evidenceQuote.contains(source.fieldValue, ignoreCase = true) &&
            (source.licenseName == null || source.licenseName.length <= 120)

    private fun List<ProductFactSourceDraft>.anyNot(predicate: (ProductFactSourceDraft) -> Boolean): Boolean = any { !predicate(it) }

    fun addIngredient(
        name: String,
        category: String,
        level: InventoryLevel,
        locationId: String,
        nowMillis: Long,
        barcode: String? = null,
        brand: String? = null,
        productName: String? = null,
        productPhotoJpeg: ByteArray? = null,
        drinkCategory: String = "",
    ): Boolean {
        val cleanedName = name.trim()
        val cleanedCategory = category.trim().ifEmpty { "Other" }
        if (cleanedName.isEmpty()) return false
        val originalBarcode = barcode?.trim()?.takeIf(String::isNotEmpty)
        val normalizedBarcode = originalBarcode?.let(::normalizeGtinForLookup)
        if (originalBarcode != null && normalizedBarcode == null) return false
        if (productPhotoJpeg != null && (productPhotoJpeg.size > MAX_PRODUCT_PHOTO_BYTES || !isProductPhotoJpeg(productPhotoJpeg))) return false
        val cleanedBrand = brand?.trim()?.takeIf(String::isNotEmpty)
        val cleanedProductName = productName?.trim()?.takeIf(String::isNotEmpty) ?: cleanedName

        return database.transactionWithResult {
            val householdId = queries.selectFirstHousehold().executeAsOne().id
            val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
            val exactId = queries.selectIngredientByNameAndCategory(cleanedName, cleanedCategory).executeAsOneOrNull()
            val sameNameId = if (exactId == null && queries.countIngredientsByName(cleanedName).executeAsOne() == 1L) {
                queries.selectIngredientsByName(cleanedName).executeAsOneOrNull()
            } else null
            val matchingProduct = normalizedBarcode?.let { normalized ->
                queries.selectProductsForBarcodeDeduplication().executeAsList().firstOrNull { product ->
                    product.barcode?.let(::householdBarcodeKey) == householdBarcodeKey(normalized)
                }
            }
            val targetIngredientId = exactId ?: sameNameId
            if (matchingProduct != null && targetIngredientId != matchingProduct.ingredient_id) {
                return@transactionWithResult false
            }
            val ingredientId = exactId ?: run {
                if (sameNameId != null) {
                    queries.updateIngredientCategory(cleanedCategory, sameNameId)
                    sameNameId
                } else {
                    queries.insertIngredientIgnore(newUuidV7(nowMillis), cleanedName, cleanedCategory, nowMillis)
                    queries.selectIngredientByNameAndCategory(cleanedName, cleanedCategory).executeAsOne()
                }
            }
            writeRevision(ingredientId, "INGREDIENT", memberId, nowMillis, jsonObject("name" to jsonString(cleanedName), "category" to jsonString(cleanedCategory)))
            var linkedProductId: String? = matchingProduct?.id
            if (originalBarcode != null || productPhotoJpeg != null || cleanedBrand != null || !productName.isNullOrBlank()) {
                val existingProduct = matchingProduct?.let { queries.selectProductById(it.id).executeAsOneOrNull() }
                val productId = existingProduct?.id ?: newUuidV7(nowMillis + 1)
                val productBarcode = originalBarcode ?: existingProduct?.barcode
                if (existingProduct == null) {
                    queries.insertProductIgnore(productId, ingredientId, cleanedBrand, cleanedProductName, productBarcode, nowMillis)
                }
                queries.updateProduct(ingredientId, cleanedBrand ?: existingProduct?.brand, cleanedProductName, productBarcode, productId)
                if (productPhotoJpeg != null) {
                    queries.updateProductPhoto("image/jpeg", productPhotoJpeg, photoSha256(productPhotoJpeg), productId)
                }
                val storedProduct = queries.selectProductById(productId).executeAsOne()
                linkedProductId = productId
                val productPayload = jsonObject(
                    "id" to jsonString(productId),
                    "ingredientId" to jsonString(ingredientId),
                    "brand" to nullableJsonString(cleanedBrand),
                    "productName" to jsonString(cleanedProductName),
                    "barcode" to (storedProduct.barcode?.let(::jsonString) ?: "null"),
                    "photoSha256" to (storedProduct.photo_sha256?.let(::jsonString) ?: "null"),
                    "createdAt" to storedProduct.created_at.toString(),
                )
                writeRevision(productId, "PRODUCT", memberId, nowMillis, productPayload)
            }
            writeInventory(locationId, ingredientId, level, memberId, nowMillis, linkedProductId, drinkCategory.trim())
            true
        }
    }

    fun updateInventoryLevel(
        ingredientId: IngredientId,
        locationId: String,
        level: InventoryLevel,
        nowMillis: Long,
    ) {
        database.transaction {
            val householdId = queries.selectFirstHousehold().executeAsOne().id
            val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
            val existing = queries.selectInventoryForIngredient(locationId, ingredientId.value).executeAsList()
            if (existing.isEmpty()) {
                writeInventory(locationId, ingredientId.value, level, memberId, nowMillis, null)
            } else {
                queries.updateAllInventoryForIngredient(level.name, nowMillis, memberId, locationId, ingredientId.value)
                existing.forEach { bottle ->
                    writeRevision(
                        bottle.id,
                        "INVENTORY_ITEM",
                        memberId,
                        nowMillis,
                        inventoryPayload(locationId, ingredientId.value, bottle.product_id, level, bottle.drink_category),
                    )
                }
            }
        }
    }

    /** Update this exact product, never a different brand that shares the recipe ingredient. */
    fun updateSavedBottlePhoto(inventoryId: String, photo: ByteArray, nowMillis: Long): Boolean {
        if (photo.size > MAX_PRODUCT_PHOTO_BYTES || !isProductPhotoJpeg(photo)) return false
        return editSavedProduct(inventoryId, nowMillis) { productId ->
            queries.updateProductPhoto("image/jpeg", photo, photoSha256(photo), productId)
        }
    }

    /** Product editing does not change its barcode or the ingredient used for recipe matching. */
    fun updateSavedBottleDetails(
        inventoryId: String,
        bottleName: String,
        brand: String,
        quantity: String,
        abv: String,
        nowMillis: Long,
    ): Boolean {
        val name = bottleName.trim()
        val size = normalizeBottleQuantity(quantity)
        val strength = normalizeBottleAbv(abv)?.let { if (it.endsWith("%")) it else "$it%" }
        if (name.isBlank() || !isValidBottleQuantity(size) || !isValidBottleAbv(strength)) return false
        return editSavedProduct(inventoryId, nowMillis) { productId ->
            val product = queries.selectProductById(productId).executeAsOne()
            queries.updateProduct(product.ingredient_id, brand.trim().ifBlank { null }, name, product.barcode, productId)
            queries.updateProductPackageFacts(size, strength, productId)
        }
    }

    private fun editSavedProduct(
        inventoryId: String,
        nowMillis: Long,
        update: (String) -> Unit,
    ): Boolean = database.transactionWithResult {
        val bottle = queries.selectInventoryById(inventoryId).executeAsOneOrNull() ?: return@transactionWithResult false
        val householdId = queries.selectFirstHousehold().executeAsOne().id
        val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
        val productId = bottle.product_id ?: newUuidV7(nowMillis).also { id ->
            val ingredient = queries.selectIngredientNameById(bottle.ingredient_id).executeAsOneOrNull() ?: return@transactionWithResult false
            queries.insertProductIgnore(id, bottle.ingredient_id, null, ingredient, null, nowMillis)
            val level = InventoryLevel.valueOf(bottle.level)
            queries.updateInventoryById(id, level.name, nowMillis, memberId, inventoryId)
            writeRevision(inventoryId, "INVENTORY_ITEM", memberId, nowMillis,
                inventoryPayload(bottle.location_id, bottle.ingredient_id, id, level, bottle.drink_category))
        }
        update(productId)
        val product = queries.selectProductById(productId).executeAsOne()
        writeRevision(productId, "PRODUCT", memberId, nowMillis, jsonObject(
            "id" to jsonString(productId),
            "ingredientId" to jsonString(product.ingredient_id),
            "brand" to nullableJsonString(product.brand),
            "productName" to jsonString(product.product_name),
            "barcode" to nullableJsonString(product.barcode),
            "photoSha256" to nullableJsonString(product.photo_sha256),
            "bottleQuantity" to nullableJsonString(product.bottle_quantity),
            "abvPercent" to nullableJsonString(product.abv_percent),
            "createdAt" to product.created_at.toString(),
        ))
        true
    }

    fun updateBottleLevel(inventoryId: String, level: InventoryLevel, nowMillis: Long): Boolean = database.transactionWithResult {
        val bottle = queries.selectInventoryById(inventoryId).executeAsOneOrNull() ?: return@transactionWithResult false
        val householdId = queries.selectFirstHousehold().executeAsOne().id
        val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
        queries.updateInventoryById(bottle.product_id, level.name, nowMillis, memberId, inventoryId)
        writeRevision(inventoryId, "INVENTORY_ITEM", memberId, nowMillis, inventoryPayload(bottle.location_id, bottle.ingredient_id, bottle.product_id, level, bottle.drink_category))
        true
    }

    /** Edits one physical bottle, without changing shared ingredient matching. Empty means cleared. */
    fun updateBottleDrinkCategory(inventoryId: String, category: String, nowMillis: Long): Boolean = database.transactionWithResult {
        val bottle = queries.selectInventoryById(inventoryId).executeAsOneOrNull() ?: return@transactionWithResult false
        val householdId = queries.selectFirstHousehold().executeAsOne().id
        val memberId = preferredMemberId() ?: queries.selectFirstMember(householdId).executeAsOne().id
        val value = category.trim()
        queries.updateBottleDrinkCategory(value, nowMillis, memberId, inventoryId)
        writeRevision(inventoryId, "INVENTORY_ITEM", memberId, nowMillis,
            inventoryPayload(bottle.location_id, bottle.ingredient_id, bottle.product_id, InventoryLevel.valueOf(bottle.level), value))
        true
    }

    private fun writeInventory(
        locationId: String,
        ingredientId: String,
        level: InventoryLevel,
        memberId: String,
        nowMillis: Long,
        productId: String?,
        drinkCategory: String = "",
    ): String {
        val inventoryId = newUuidV7(nowMillis)
        queries.insertInventory(inventoryId, locationId, ingredientId, productId, level.name, nowMillis, memberId)
        queries.updateBottleDrinkCategory(drinkCategory, nowMillis, memberId, inventoryId)
        writeRevision(
            inventoryId,
            "INVENTORY_ITEM",
            memberId,
            nowMillis,
            inventoryPayload(locationId, ingredientId, productId, level, drinkCategory),
        )
        return inventoryId
    }

    private fun inventoryPayload(locationId: String, ingredientId: String, productId: String?, level: InventoryLevel, drinkCategory: String): String =
        jsonObject(
            "locationId" to jsonString(locationId),
            "ingredientId" to jsonString(ingredientId),
            "productId" to (productId?.let(::jsonString) ?: "null"),
            "level" to jsonString(level.name),
            "drinkCategory" to jsonString(drinkCategory),
        )

    private fun writeRevision(
        recordId: String,
        recordType: String,
        memberId: String,
        nowMillis: Long,
        payload: String,
    ): String {
        val revisionId = newUuidV7(nowMillis)
        val parentRevisionId = queries.selectLatestRecordRevision(recordId, recordType).executeAsOneOrNull()
        val deviceId = queries.selectLocalPreference("device_id").executeAsOneOrNull()
            ?: newUuidV7(nowMillis + 1).also { queries.setLocalPreference("device_id", it) }
        queries.insertRecordRevision(revisionId, recordId, recordType, memberId, deviceId, nowMillis, 1L, payload)
        parentRevisionId?.let { queries.insertRevisionParent(revisionId, it) }
        return revisionId
    }
}

private const val AUTO_HOME_SELECTION_KEY = "automatic_home_selection"
private const val AUTO_HOME_SELECTION_OVERRIDE_KEY = "automatic_home_selection_overridden"
private const val MIN_HOME_RADIUS_METERS = 50.0
private const val MAX_HOME_RADIUS_METERS = 10_000.0

sealed interface CatalogInstallResult {
    data class Installed(val added: Int, val alreadyPresent: Int) : CatalogInstallResult
    data class Invalid(val reason: String) : CatalogInstallResult
}

private fun homeAreaKey(locationId: String, coordinate: String): String = "home_area:$locationId:$coordinate"

private fun jsonObject(vararg fields: Pair<String, String>): String =
    fields.joinToString(prefix = "{", postfix = "}") { (name, encodedValue) -> "${jsonString(name)}:$encodedValue" }

private fun jsonString(value: String): String = buildString {
    append('"')
    value.forEach { character ->
        when (character) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (character.code < 0x20) {
                append("\\u")
                append(character.code.toString(16).padStart(4, '0'))
            } else append(character)
        }
    }
    append('"')
}

private fun nullableJsonString(value: String?): String = value?.let(::jsonString) ?: "null"

private fun contentImportSourceId(sourceName: String, recipe: StagedRecipeImport): String {
    val parts = buildList {
        add(sourceName.trim().lowercase())
        add(recipe.title.trim())
        add(recipe.instructions.trim())
        add(recipe.servings.toString())
        add(recipe.style.name)
        add(recipe.familyName.trim().lowercase())
        recipe.ingredientLines.forEach { line ->
            add(line.name.trim())
            add(line.amount?.toString().orEmpty())
            add(line.unit.orEmpty())
            add(line.optional.toString())
            add(line.preparation.orEmpty())
        }
    }
    val canonical = parts.joinToString("") { "${it.length}#$it" }
    var hash = -3750763034362895579L
    canonical.encodeToByteArray().forEach { byte ->
        hash = (hash xor (byte.toInt() and 0xff).toLong()) * 1099511628211L
    }
    return "content-v1-${hash.toString(16)}"
}

private fun recipeImportFingerprint(recipe: StagedRecipeImport): String = contentImportSourceId("recipe-import", recipe)

private fun importedRecipeSourceNotes(recipe: StagedRecipeImport): String {
    val ingredients = "[${recipe.ingredientLines.joinToString(",") { line ->
        jsonObject(
            "name" to jsonString(line.name.trim()),
            "amount" to (line.amount?.toString() ?: "null"),
            "unit" to (line.unit?.let(::jsonString) ?: "null"),
            "preparation" to (line.preparation?.let(::jsonString) ?: "null"),
            "optional" to line.optional.toString(),
        )
    }}]"
    return jsonObject(
        "importFormat" to jsonString("cocktails.recipe-file-import.v1"),
        "importFingerprint" to jsonString(recipeImportFingerprint(recipe)),
        "sourceTitle" to jsonString(recipe.title),
        "sourceInstructions" to jsonString(recipe.instructions),
        "sourceStyle" to jsonString(recipe.style.name),
        "sourceServings" to recipe.servings.toString(),
        "sourceFamily" to jsonString(recipe.familyName),
        "sourceIngredients" to ingredients,
        "associationState" to jsonString("LINKED"),
        "normalization" to jsonString("Mapped from a user-provided file; any target-variant association was explicitly selected by the household."),
    )
}

private fun importFingerprintFromSourceNotes(modifications: String?): String? = try {
    modifications?.let { Json.parseToJsonElement(it).jsonObject["importFingerprint"]?.jsonPrimitive?.contentOrNull }
} catch (_: Exception) {
    null
}

private fun parseImportedSourceNotes(modifications: String?): StagedRecipeImport? {
    return try {
    val notes = modifications?.let { Json.parseToJsonElement(it).jsonObject } ?: return null
    if (notes["importFormat"]?.jsonPrimitive?.contentOrNull != "cocktails.recipe-file-import.v1") return null
    val title = notes["sourceTitle"]?.jsonPrimitive?.contentOrNull ?: return null
    val style = notes["sourceStyle"]?.jsonPrimitive?.contentOrNull?.let { RecipeStyle.valueOf(it) } ?: return null
    val ingredients = notes["sourceIngredients"]?.jsonArray?.map { element ->
        val line = element.jsonObject
        val amountField = line["amount"] ?: return null
        val amount = if (amountField == JsonNull) null else amountField.jsonPrimitive.doubleOrNull ?: return null
        fun optionalText(key: String): String? {
            val value = line[key] ?: return null
            return if (value == JsonNull) null else value.jsonPrimitive.contentOrNull ?: return null
        }
        RecipeIngredientDraft(
            name = line["name"]?.jsonPrimitive?.contentOrNull ?: return null,
            amount = amount,
            unit = optionalText("unit"),
            preparation = optionalText("preparation"),
            optional = line["optional"]?.jsonPrimitive?.booleanOrNull ?: return null,
        )
    } ?: return null
    StagedRecipeImport(
        rowNumber = 0,
        title = title,
        ingredientLines = ingredients,
        instructions = notes["sourceInstructions"]?.jsonPrimitive?.contentOrNull ?: return null,
        servings = notes["sourceServings"]?.jsonPrimitive?.doubleOrNull ?: return null,
        style = style,
        familyName = notes["sourceFamily"]?.jsonPrimitive?.contentOrNull ?: title,
        familyGroupKey = "source-association",
        sourceRecordId = null,
    )
} catch (_: Exception) {
    null
}
}

private fun sourceAssociationLinked(modifications: String?): Boolean = try {
    modifications?.let { Json.parseToJsonElement(it).jsonObject["associationState"]?.jsonPrimitive?.contentOrNull } != "UNLINKED"
} catch (_: Exception) { true }

private fun parseSourceHistoryUrl(modifications: String?): String? = try {
    modifications?.let { Json.parseToJsonElement(it).jsonObject["historyUrl"]?.jsonPrimitive?.contentOrNull }
} catch (_: Exception) { null }

private fun parseSourceModificationDisplay(modifications: String?): String? = try {
    modifications?.let { Json.parseToJsonElement(it).jsonObject["modifications"]?.jsonPrimitive?.contentOrNull }
        ?: modifications?.takeUnless { it.startsWith("{") }
} catch (_: Exception) { null }

private fun parseSourceOriginalIngredients(modifications: String?): String? = try {
    modifications?.let { Json.parseToJsonElement(it).jsonObject["originalIngredients"]?.jsonPrimitive?.contentOrNull }
} catch (_: Exception) { null }

private fun parseSourceLicenseUrl(modifications: String?): String? = try {
    modifications?.let { Json.parseToJsonElement(it).jsonObject["licenseUrl"]?.jsonPrimitive?.contentOrNull }
} catch (_: Exception) { null }

private fun parseSourceRepositoryUrl(modifications: String?): String? = try {
    modifications?.let { Json.parseToJsonElement(it).jsonObject["repositoryUrl"]?.jsonPrimitive?.contentOrNull }
} catch (_: Exception) { null }

private fun parseSourceRepositoryRevision(modifications: String?): String? = try {
    modifications?.let { Json.parseToJsonElement(it).jsonObject["repositoryRevision"]?.jsonPrimitive?.contentOrNull }
} catch (_: Exception) { null }

private fun copySourceModifications(modifications: String?, sourceId: String, sourceRecordId: String?): String {
    val original = try {
        modifications?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
    } catch (_: Exception) {
        JsonObject(mapOf("originalModifications" to JsonPrimitive(modifications.orEmpty())))
    }
    val copy = JsonObject(original + mapOf(
        "associationState" to JsonPrimitive("LINKED"),
        "copiedFromSourceId" to JsonPrimitive(sourceId),
        "copiedFromRecordId" to (sourceRecordId?.let(::JsonPrimitive) ?: JsonNull),
    ))
    return Json.encodeToString(JsonObject.serializer(), copy)
}

private fun withSourceAssociationState(modifications: String?, linked: Boolean): String {
    val existing = try {
        modifications?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
    } catch (_: Exception) {
        buildJsonObject { modifications?.let { put("previousModifications", JsonPrimitive(it)) } }
    }
    return Json.encodeToString(JsonObject.serializer(), JsonObject(existing + ("associationState" to JsonPrimitive(if (linked) "LINKED" else "UNLINKED"))))
}

private fun sameImportedRecipe(first: StagedRecipeImport, second: StagedRecipeImport): Boolean =
    sameImportedRecipe(first, second.title, second.instructions, second.servings, second.style, second.ingredientLines)

private fun sameImportedRecipe(
    staged: StagedRecipeImport,
    title: String,
    instructions: String,
    servings: Double,
    style: RecipeStyle,
    ingredientLines: List<RecipeIngredientDraft>,
): Boolean = staged.title.trim() == title.trim() &&
    staged.instructions.trim() == instructions.trim() &&
    staged.servings == servings &&
    staged.style == style &&
    staged.ingredientLines == ingredientLines

private fun favoriteRecordId(memberId: String, familyId: String): String =
    "${memberId.length}#$memberId${familyId.length}#$familyId"

/** Deliberately conservative: punctuation/case aliases only, no guessed brand or recipe equivalences. */
private fun catalogFamilyKey(name: String): String = when (val key = name.lowercase().filter { it.isLetterOrDigit() }) {
    "classicmartini", "drymartini" -> "drymartini"
    else -> key
}

private fun sourceMetadataString(notes: String, key: String): String? = try {
    Json.parseToJsonElement(notes).jsonObject[key]?.jsonPrimitive?.contentOrNull
} catch (_: Exception) { null }
