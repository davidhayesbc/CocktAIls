package com.davidhayesbc.cocktails.android.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.davidhayesbc.cocktails.android.catalogue.*
import com.davidhayesbc.cocktails.core.model.*
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext

internal enum class CocktailsFilter(val label: String) { READY("Make now"), ONE("Missing one"), ALL("All"), FAVORITES("Favorites") }

@Composable
internal fun UnifiedRecipeBrowser(
    modifier: Modifier,
    locations: List<HomeLocation>,
    homeId: String,
    selectHome: (String) -> Unit,
    addHome: () -> Unit,
    locationMessage: String?,
    result: UnifiedCocktails?,
    loading: Boolean,
    catalogueInstalled: Boolean,
    favorite: (CocktailVersion) -> Boolean,
    toggleFavorite: (CocktailVersion) -> Unit,
    open: (CocktailVersion) -> Unit,
    openManage: () -> Unit,
    addRecipe: () -> Unit,
    addBottle: () -> Unit,
    stockEmpty: Boolean,
    starterBusy: Boolean,
    starterMessage: String?,
    installStarter: () -> Unit,
    notices: () -> Unit,
    initialFilter: CocktailsFilter,
    recentDrinks: List<RecentDrink>,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(initialFilter) }
    val families = result?.families.orEmpty()
    val text = normalizeLabel(query)
    val visible = families.mapNotNull { family ->
        val found = family.versions.firstOrNull { version ->
            (text.isEmpty() || text in version.drink.formula.search ||
                version.personal?.sources?.any { source -> source.catalogDescription?.contains(query, ignoreCase = true) == true } == true) &&
                when (filter) {
                    CocktailsFilter.READY -> version.drink.missing.isEmpty()
                    CocktailsFilter.ONE -> family.best.drink.missing.isNotEmpty() && version.drink.missing.size == 1
                    CocktailsFilter.FAVORITES -> favorite(version)
                    CocktailsFilter.ALL -> true
                }
        }
        found?.let { family to it }
    }
    val listState = rememberLazyListState()
    val recent = recentDrinks.filter { result?.versions?.containsKey(UnifiedCocktails.personalKey(it.recipeId.value)) == true }.take(5)
    val showRecent = query.isBlank() && filter == CocktailsFilter.ALL && recent.isNotEmpty()
    val browserStatus = if (loading) "Loading cocktails" else "${visible.size} of ${families.size} cocktails"
    LazyColumn(modifier.fillMaxSize().testTag("recipe-browser-scroll").semantics { stateDescription = browserStatus }, state = listState,
        contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(key = "header") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { BarHeading("Cocktails") }
                TextButton(onClick = addRecipe) { Text("＋ Add recipe") }
            }
            HomePicker(locations, homeId, selectHome, addHome)
            locationMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (!catalogueInstalled && !loading) OutlinedButton(onClick = openManage,
                modifier = Modifier.fillMaxWidth().testTag("open-catalogue")) { Text("Connect offline catalogue") }
        }
        item(key = "search") {
            OutlinedTextField(query, { query = it; if (it.isNotBlank() && filter == CocktailsFilter.READY) filter = CocktailsFilter.ALL },
                label = { Text("Search recipes or ingredients") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("recipe-search"))
        }
        item(key = "filters") {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CocktailsFilter.entries.forEach { mode ->
                    FilterChip(selected = filter == mode, onClick = { filter = mode }, label = { Text(mode.label) })
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            else Text(visible.size.toString() + " of " + families.size + " cocktails · " + families.count { it.best.drink.missing.isEmpty() } + " makeable",
                style = MaterialTheme.typography.labelLarge)
        }
        if (stockEmpty) item(key = "empty-stock") {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Column(Modifier.padding(14.dp)) {
                    Text("Start with your bar", style = MaterialTheme.typography.titleMedium)
                    Text("Add bottles and pantry ingredients to see what you can make.")
                    TextButton(onClick = addBottle, modifier = Modifier.testTag("make-add-first-bottle")) { Text("Add your first bottle") }
                }
            }
        }
        // With no full catalogue, keep the starter controls in a fixed position
        // above the recipes. Adding 56 recipes must not move the completion
        // message out of view or force a jump through the entire collection.
        if (!catalogueInstalled) item(key = "starter") {
            StarterCollectionCard(starterBusy, starterMessage, installStarter, notices)
        }
        if (showRecent) item(key = "recent") {
            Text("Recently made", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                recent.forEach { item ->
                    TextButton(onClick = { result?.versions?.get(UnifiedCocktails.personalKey(item.recipeId.value))?.let(open) }) { Text(item.title) }
                }
            }
        }
        if (visible.isEmpty()) item(key = "nothing") {
            Text(if (loading) "Loading your cocktails…" else if (filter == CocktailsFilter.READY) "Nothing ready yet. Try Missing one or All."
                else "No cocktails match. Try another search or filter.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else items(visible, key = { it.first.key }) { (family, version) ->
            Card(onClick = { open(version) }, modifier = Modifier.fillMaxWidth().testTag("recipe-family-" + family.key),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(version.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).testTag("recipe-family-title"))
                        IconButton(onClick = { toggleFavorite(version) }, modifier = Modifier.semantics {
                            contentDescription = if (favorite(version)) "Remove favorite" else "Add favorite"
                        }) { Text(if (favorite(version)) "★" else "☆", style = MaterialTheme.typography.titleLarge) }
                    }
                    Text(listOf(version.drink.status, version.source, if (family.versions.size > 1) family.versions.size.toString() + " versions" else "")
                        .filter(String::isNotBlank).joinToString(" · "), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    if (version.drink.missing.isNotEmpty()) Text("Needs " + version.drink.missing.take(3).joinToString { it.pour.label },
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (catalogueInstalled) item(key = "starter") {
            StarterCollectionCard(starterBusy, starterMessage, installStarter, notices)
        }
    }
}

@Composable
private fun StarterCollectionCard(busy: Boolean, message: String?, install: () -> Unit, notices: () -> Unit) {
    Card {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Offline starter collection", style = MaterialTheme.typography.titleMedium)
            Text("56 starter versions, including mocktails. Existing recipes and notes are kept.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = notices, modifier = Modifier.testTag("starter-source-notices")) { Text("Source notices") }
            OutlinedButton(onClick = install, enabled = !busy,
                modifier = Modifier.testTag("install-starter-collection")) { Text(if (busy) "Adding…" else "Add or update starter collection") }
            if (!busy) message?.let { Text(it, modifier = Modifier.testTag("starter-collection-message").semantics { liveRegion = LiveRegionMode.Polite }) }
        }
    }
}

@Composable
internal fun UnifiedCatalogueDetail(
    modifier: Modifier,
    result: UnifiedCocktails,
    index: RecipeIndex,
    selected: CocktailVersion,
    favorite: Boolean,
    toggleFavorite: () -> Unit,
    changeVersion: (CocktailVersion) -> Unit,
    notes: List<CatalogueNote>,
    members: List<MemberProfile>,
    addNote: () -> Unit,
    made: () -> Unit,
    notices: () -> Unit,
    back: () -> Unit,
) {
    val versions = result.families.firstOrNull { it.key == selected.familyKey }?.versions.orEmpty()
    var madeFeedback by remember(selected.key) { mutableStateOf(false) }
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        BarHeading("Recipe", back)
        DrinkDetails(index, listOf(selected.drink), selected.drink.formula.id, result.pantryStock,
            {}, notices, extra = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = toggleFavorite) { Text(if (favorite) "★ Favorited" else "☆ Favorite") }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { made(); madeFeedback = true }) { Text(if (madeFeedback) "Made it again" else "Made it") }
                }
                if (versions.size > 1) {
                    Text("Versions · best fit first", style = MaterialTheme.typography.labelLarge)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        versions.forEach { version ->
                            FilterChip(version.key == selected.key, { changeVersion(version) }, label = { Text(version.source + " · " + version.drink.status) })
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Tasting notes", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = addNote) { Text("＋ Add note") }
                }
                notes.filterNot { it.made }.forEach { note ->
                    val member = members.firstOrNull { it.id == note.member }?.name ?: "Household member"
                    Text(member + (note.rating?.let { " · $it/5" } ?: ""), style = MaterialTheme.typography.labelMedium)
                    if (note.text.isNotBlank()) Text(note.text)
                }
            })
    }
}

@Composable
internal fun UnifiedShopScreen(
    modifier: Modifier,
    location: HomeLocation?,
    pantry: List<PantryEntry>,
    result: UnifiedCocktails?,
    open: (CocktailVersion) -> Unit,
    back: () -> Unit,
) {
    val suggestions by produceState<List<CocktailShoppingSuggestion>?>(null, result) {
        value = null
        if (result != null) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val scope = currentCoroutineContext()
            result.shoppingSuggestions { scope.ensureActive() }
        }
    }
    val restock = pantry.filter { it.level == InventoryLevel.LOW || it.level == InventoryLevel.OUT }
    LazyColumn(modifier.fillMaxSize().testTag("shop-scroll"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { BarHeading("At the shop", back) }
        item { Text("Shopping for " + (location?.name ?: "your bar"), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { Text("Restock", style = MaterialTheme.typography.titleLarge) }
        if (restock.isEmpty()) item { Text("Nothing marked low or out.") }
        items(restock, key = { it.inventoryId }) { entry ->
            Text((entry.productName ?: entry.name) + " · " + if (entry.level == InventoryLevel.OUT) "Out" else "Low")
        }
        item { Text("One purchase unlocks", style = MaterialTheme.typography.titleLarge) }
        val rows = suggestions
        if (rows == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Checking cocktail versions…") }
        else if (rows.isEmpty()) item { Text("No one-purchase suggestions with the current bar.") }
        else items(rows, key = { it.ingredient }) { suggestion ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text(suggestion.name, style = MaterialTheme.typography.titleLarge)
                    Text(suggestion.families.size.toString() + " new cocktails", color = MaterialTheme.colorScheme.primary)
                    suggestion.families.take(3).forEach { family ->
                        val original = result?.versions?.get(family.best.key)
                        if (original != null) TextButton(onClick = { open(original) }) { Text(original.title) }
                    }
                }
            }
        }
    }
}
