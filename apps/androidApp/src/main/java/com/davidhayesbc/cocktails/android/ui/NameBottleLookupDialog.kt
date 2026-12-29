package com.davidhayesbc.cocktails.android.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.davidhayesbc.cocktails.android.product.*
import com.davidhayesbc.cocktails.core.data.ReferenceProductMatch
import com.davidhayesbc.cocktails.core.model.BottleIntakeDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The only normal online intake entry point. Typing runs local search; web search
 * and image download require distinct taps. One source at a time, no auto retry.
 * A user confirms a particular market/size/strength rather than binding a UPC
 * based on a similar product name. A source URL is retained, never an invented URL.
 */
@Composable
internal fun NameBottleLookupDialog(
    draft: BottleIntakeDraft,
    localSearch: (String) -> List<ReferenceProductMatch>,
    searchProvider: WebSearchProvider?,
    pageProvider: WebPageContentProvider?,
    extract: suspend (WebPageText) -> BottleDetailExtractionResult,
    modelAvailable: Boolean,
    onChooseLocal: (ReferenceProductMatch) -> Boolean,
    onChooseWeb: (ReviewedNameMatch) -> Boolean,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    var query by rememberSaveable(draft.id) {
        mutableStateOf(listOfNotNull(draft.brand, draft.productName ?: draft.ingredientName.takeUnless { it == "Unidentified bottle" })
            .distinct().joinToString(" "))
    }
    val local by produceState<List<ReferenceProductMatch>?>(null, query) {
        value = null
        delay(150)
        value = if (query.trim().length < 3) emptyList() else withContext(Dispatchers.IO) { localSearch(query) }
    }
    var hits by remember { mutableStateOf<List<WebSearchHit>>(emptyList()) }
    var page by remember { mutableStateOf<WebPageText?>(null) }
    var suggestions by remember { mutableStateOf<BottleDetailSuggestions?>(null) }
    var selected by remember { mutableStateOf<Set<BottleFactField>>(emptySet()) }
    var permission by remember { mutableStateOf(false) }
    var image by remember { mutableStateOf<ByteArray?>(null) }
    var selectedImage by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf<Job?>(null) }
    var generation by remember { mutableStateOf(0L) }

    fun resetSource() {
        page = null; suggestions = null; selected = emptySet()
        permission = false; image = null; selectedImage = false
    }
    fun runLookup(block: suspend () -> Unit) {
        val token = ++generation
        request?.cancel()
        busy = true
        status = null
        request = scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { status = "Could not complete this request. Your draft is unchanged." }
            finally { if (generation == token) busy = false }
        }
    }
    fun dismiss() { generation++; request?.cancel(); onDismiss() }

    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text("Find bottle by name") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()).testTag("name-lookup-scroll"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    query, { query = it; hits = emptyList(); resetSource(); status = null },
                    label = { Text("Brand, bottle name, size") }, singleLine = true, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().testTag("name-lookup-query"),
                )
                Text("Match the exact product, size and strength. Different markets can use the same name.", style = MaterialTheme.typography.bodySmall)
                Text("Offline catalogue", style = MaterialTheme.typography.titleSmall)
                val localMatches = local
                if (localMatches == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (localMatches.isEmpty()) Text(if (query.trim().length < 3) "Enter at least three characters." else "No local matches.", style = MaterialTheme.typography.bodySmall)
                else localMatches.take(12).forEach { match ->
                    Column(Modifier.fillMaxWidth().clickable(enabled = !busy) {
                        if (!onChooseLocal(match)) status = "Could not save this match. Your draft is unchanged."
                    }.padding(vertical = 7.dp)) {
                        Text(match.product.displayName, fontWeight = FontWeight.SemiBold)
                        Text(listOfNotNull(match.product.quantity, match.product.abv?.let { "$it%" }, match.source.providerLabel).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider()
                Text("Not in the catalogue?", style = MaterialTheme.typography.titleSmall)
                Text("Search sends only the name you enter. Choose a result before extracting details. No label photo or barcode is sent.", style = MaterialTheme.typography.bodySmall)
                Button(
                    enabled = !busy && searchProvider != null && bottleNameSearchQuery(query) != null,
                    onClick = {
                        val terms = bottleNameSearchQuery(query) ?: return@Button
                        resetSource(); hits = emptyList()
                        runLookup {
                            when (val result = searchProvider?.search(terms, 5)) {
                                is WebSearchResult.Found -> {
                                    hits = result.hits
                                    if (hits.isEmpty()) status = "No web results. Try a more specific name."
                                }
                                else -> status = "Web search unavailable. Check your Firecrawl settings or continue manually."
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth().testTag("name-lookup-web-search"),
                ) { Text("Search web by name") }
                if (searchProvider == null) Text("Enable Firecrawl in More for optional web lookup.", style = MaterialTheme.typography.bodySmall)
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick = { generation++; request?.cancel(); busy = false; status = "Cancelled. Your draft is unchanged." }) { Text("Cancel request") }
                }
                hits.forEach { hit ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(hit.title, fontWeight = FontWeight.SemiBold)
                        Text(hit.url, style = MaterialTheme.typography.bodySmall)
                        hit.snippet?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        OutlinedButton(
                            enabled = !busy && pageProvider != null,
                            onClick = {
                                resetSource()
                                runLookup {
                                    val found = pageProvider?.fetch(hit.url) as? WebPageResult.Found
                                    if (found == null) { status = "Could not read this source."; return@runLookup }
                                    page = found.page
                                    if (modelAvailable) {
                                        val result = extract(found.page)
                                        if (result is BottleDetailExtractionResult.Found) {
                                            suggestions = result.suggestions
                                            // Do not preselect replacements for existing user-entered facts.
                                            // All other fields still need the user's explicit confirmation.
                                            selected = result.suggestions.facts.filter { fact ->
                                                fact.field !in result.suggestions.unresolvedFields && when (fact.field) {
                                                    BottleFactField.PRODUCT_NAME -> draft.ingredientName == "Unidentified bottle" || draft.ingredientName.isBlank()
                                                    BottleFactField.BRAND -> draft.brand.isNullOrBlank()
                                                    BottleFactField.QUANTITY -> draft.quantity.isNullOrBlank() && !draft.quantityEdited
                                                    BottleFactField.ABV_PERCENT -> draft.abvPercent.isNullOrBlank() && !draft.abvPercentEdited
                                                }
                                            }.map { it.field }.toSet()
                                        } else status = "No supported AI suggestions. Open the source and enter details manually."
                                    } else status = "Enable a text AI provider in More for structured suggestions. You can still open the source."
                                }
                            }, modifier = Modifier.fillMaxWidth().testTag("name-lookup-select-source"),
                        ) { Text("Review this product") }
                    }
                }
                page?.let { source ->
                    HorizontalDivider()
                    Text(source.title ?: "Selected product", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { normalizePublicHttpsUrl(source.sourceUrl)?.let { url -> runCatching { uriHandler.openUri(url) } } }) { Text("Open source page") }
                    Text("This is a name match, not a barcode match. Check the actual bottle, including country, volume and ABV.", style = MaterialTheme.typography.bodySmall)
                    suggestions?.let { result ->
                        Text("Select matching details", style = MaterialTheme.typography.titleSmall)
                        result.facts.filterNot { it.field in result.unresolvedFields }.forEach { fact ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = fact.field in selected,
                                    onCheckedChange = { checked -> selected = if (checked) selected + fact.field else selected - fact.field },
                                    modifier = Modifier.testTag("name-lookup-fact-${fact.field.wireValue}"),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text("${fact.field.label}: ${fact.value}", fontWeight = FontWeight.SemiBold)
                                    Text(fact.quote, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        if (result.unresolvedFields.isNotEmpty()) Text("Unclear or conflicting details were not suggested.", style = MaterialTheme.typography.bodySmall)
                    }
                    if (draft.photoData == null && source.productImageUrl != null) {
                        Text("Product image from this page", style = MaterialTheme.typography.titleSmall)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = permission, onCheckedChange = { permission = it; if (!it) { image = null; selectedImage = false } }, enabled = !busy)
                            Text("I have permission to use this image in my bar.", style = MaterialTheme.typography.bodySmall)
                        }
                        if (permission) OutlinedButton(enabled = !busy, onClick = {
                            selectedImage = false
                            runLookup {
                                val raw = ProductImagePreview.download(source.productImageUrl)
                                image = raw?.let { withContext(Dispatchers.Default) { runCatching { compressProductPhoto(it) }.getOrNull() } }
                                if (image == null) status = "Image unavailable or not supported. Continue without it."
                            }
                        }) { Text("Preview source image") }
                        image?.let { bytes ->
                            val bitmap = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
                            bitmap?.let { Image(it, "Web product image", Modifier.fillMaxWidth().heightIn(max = 150.dp)) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(selectedImage, { selectedImage = it })
                                Text("Use this exact bottle image")
                            }
                        }
                    } else if (draft.photoData != null) Text("Your own label photo will be kept.", style = MaterialTheme.typography.bodySmall)
                    else Text("No source image available. Use the source link or take a label photo.", style = MaterialTheme.typography.bodySmall)

                    // If only the image is needed, retain the source even without model facts.
                    val result = suggestions ?: BottleDetailSuggestions("Manual source review", "No model", source.sourceUrl, emptyList(), retrievalProvider = source.provider)
                    Button(
                        onClick = {
                            if (!onChooseWeb(ReviewedNameMatch(result, selected, image.takeIf { selectedImage }, source.productImageUrl.takeIf { selectedImage })))
                                status = "Could not save this selection. Your draft is unchanged."
                        },
                        enabled = !busy && (selected.isNotEmpty() || selectedImage && permission && image != null),
                        modifier = Modifier.fillMaxWidth().testTag("name-lookup-apply"),
                    ) { Text("Use selected details") }
                }
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        confirmButton = { TextButton(onClick = ::dismiss) { Text("Close") } },
    )
}
