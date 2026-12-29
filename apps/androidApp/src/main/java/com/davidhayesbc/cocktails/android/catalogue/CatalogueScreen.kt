package com.davidhayesbc.cocktails.android.catalogue

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.davidhayesbc.cocktails.core.model.HomeLocation
import com.davidhayesbc.cocktails.core.model.PantryEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class HomePantry(context: Context, homeId: String) {
    private val preferences = context.getSharedPreferences(
        "recipe_pantry_" + digest(homeId.toByteArray()), Context.MODE_PRIVATE
    )
    var items: Set<String>
        get() = preferences.getStringSet("items", null).orEmpty().toSet()
        set(value) { preferences.edit().putStringSet("items", value.toSet()).apply() }

    fun choices() = preferences.all.mapNotNull { (key, value) ->
        if (key.startsWith("bottle.") && value is String) key.removePrefix("bottle.") to value else null
    }.toMap()

    fun choose(key: String, id: String?) {
        preferences.edit().putString("bottle.$key", id).apply()
    }
}

private const val LIBRARY = "Catalogue"
private const val PANTRY = "Pantry"
private const val BAR = "Bottle matches"
private const val MANAGE = "Manage"
private const val NOTICES = "Sources"
private const val DETAILS = "Recipe"
private const val PICK = "Match ingredient"
private const val READY = "Make now"
private const val ALL = "All"
private const val ONE = "Missing one"
private val spacing = Arrangement.spacedBy(10.dp)

@Composable
internal fun CatalogueScreen(
    modifier: Modifier, home: HomeLocation?, entries: List<PantryEntry>, readyOnly: Boolean,
    onClose: () -> Unit,
    initialScreen: String = LIBRARY,
) {
    val context = LocalContext.current.applicationContext
    val updates = remember(context) { CatalogueUpdates(context) }
    val store = updates.store
    val scope = rememberCoroutineScope()
    var index by remember { mutableStateOf<RecipeIndex?>(null) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf(false) }
    var screen by rememberSaveable(home?.id) { mutableStateOf(initialScreen) }
    suspend fun update(stay: Boolean = false, action: () -> RecipeIndex?) {
        busy = true
        error = null
        try {
            index = withContext(Dispatchers.IO) { action() }
            if (!stay) screen = initialScreen
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Couldn't open the catalogue. Choose a complete schema 8 review ZIP from a trusted source. Your bar is unchanged."
        } finally {
            busy = false
        }
    }
    LaunchedEffect(store) {
        val restored = screen
        update { store.current() }
        if (index != null) screen = restored
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            update { requireNotNull(context.contentResolver.openInputStream(uri)).use(updates::importZip) }
        }
    }
    fun back() {
        when (screen) {
            PICK -> screen = BAR
            initialScreen, LIBRARY -> onClose()
            else -> screen = initialScreen
        }
    }
    BackHandler { back() }
    val loaded = index
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = spacing) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = { back() }) { Text("‹ Back") }
            Column(Modifier.weight(1f)) {
                Text(screen, style = MaterialTheme.typography.titleLarge)
                Text(home?.name ?: "No home selected", style = MaterialTheme.typography.bodySmall)
            }
            if (!busy && loaded != null && screen == LIBRARY) TextButton(onClick = { screen = MANAGE }) { Text(MANAGE) }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        when {
            busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
            loaded == null || screen == MANAGE -> Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = spacing,
            ) {
                Text(if (loaded == null) "Bring your recipe collection offline" else
                    loaded.formulas.size.toString() + " recipes installed", style = MaterialTheme.typography.headlineSmall)
                CatalogueConnection(
                    state = updates.state(), installed = loaded != null,
                    sync = { token, daily -> scope.launch {
                        update(stay = true) { updates.check(token, daily); store.current() }
                    } },
                    setDaily = { enabled -> scope.launch {
                        update(stay = true) { updates.setDaily(enabled); loaded }
                    } },
                    disconnect = { scope.launch { update(stay = true) { updates.disconnect(); loaded } } },
                )
                if (loaded != null) Button(onClick = onClose) { Text("Back to cocktails") }
                Text("You can also import a trusted review ZIP. Importing pauses automatic updates.")
                OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.testTag("catalogue-install")) {
                    Text(if (loaded == null) "Choose catalogue ZIP" else "Update from ZIP")
                }
                if (loaded != null) {
                    Text("An update replaces the catalogue for all homes and keeps your pantry choices.")
                    OutlinedButton(onClick = { screen = NOTICES }) { Text("Sources and licences") }
                    TextButton(onClick = { remove = true }) { Text("Remove catalogue") }
                }
            }
            screen == NOTICES -> Text(loaded.notices, modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()))
            home == null -> Text("Choose a home on Make to match your bottles and pantry.")
            else -> key(home.id, loaded) {
                CatalogueContent(loaded, home.id, entries, readyOnly, screen) { screen = it }
            }
        }
    }
    if (remove) AlertDialog(onDismissRequest = { remove = false }, title = { Text("Remove offline catalogue?") },
        text = { Text("This disconnects updates and removes the saved token. Your bar, personal recipes and pantry selections will be kept.") },
        confirmButton = { TextButton(onClick = {
            remove = false
            scope.launch { update { updates.remove(); null } }
        }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { remove = false }) { Text("Cancel") } })
}

@Composable
internal fun ColumnScope.CatalogueContent(
    index: RecipeIndex, homeId: String, entries: List<PantryEntry>, readyOnly: Boolean, screen: String,
    navigate: (String) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val local = remember(homeId) { HomePantry(context, homeId) }
    var selected by remember { mutableStateOf(local.items.intersect(index.names.keys)) }
    var choices by remember { mutableStateOf(local.choices()) }
    var bottleKey by rememberSaveable { mutableStateOf("") }
    var recipe by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(if (readyOnly) READY else ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    val listState = key(filter, query) { rememberLazyListState() }
    val bottles by produceState<List<BottleResult>?>(null, index, entries, choices) {
        value = null
        value = withContext(Dispatchers.Default) { index.bottles.resolve(entries, choices) }
    }
    val bar = bottles
    if (bar == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val held = bar.mapNotNull { it.ingredient }.toSet()
    when (screen) {
        PANTRY -> {
            PantryActions(index, selected) { updated ->
                selected = updated
                local.items = (local.items - index.names.keys) + updated
            }
            IngredientPicker(index, selected, null) { id ->
                selected = if (id in selected) selected - id else selected + id
                local.items = (local.items - index.names.keys) + selected
            }
        }
        PICK -> {
            val target = bar.find { it.key == bottleKey && it.editable }
            if (target == null) Text("Bottle changed. Go back and select it again.")
            else IngredientPicker(index, emptySet(), target.title) { id ->
                local.choose(target.key, id)
                choices = local.choices()
                navigate(BAR)
            }
        }
        BAR -> LazyColumn(Modifier.weight(1f), verticalArrangement = spacing) {
            item { Text("Only bottles in stock at this home are shown. Confirm uncertain matches here. Correct barcode or size conflicts in My Bar.") }
            items(bar.sortedBy { it.ingredient != null }, key = { it.key }) { result ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text(result.title, style = MaterialTheme.typography.titleMedium)
                        Text(listOfNotNull(result.ingredient?.let(index.names::get), result.basis).joinToString(" · "))
                        if (result.editable) Row {
                            TextButton(onClick = { bottleKey = result.key; navigate(PICK) }) { Text("Choose ingredient") }
                            if (result.key in choices) TextButton(onClick = {
                                local.choose(result.key, null)
                                choices = local.choices()
                            }) { Text("Reset") }
                        }
                    }
                }
            }
        }
        else -> {
            val stock = held + selected
            val ranked by produceState<List<List<Drink>>?>(null, stock) {
                value = null
                value = withContext(Dispatchers.Default) { index.match(stock) }
            }
            val families = ranked
            if (families == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (screen == DETAILS) {
                val variants = families.find { group -> group.any { it.formula.id == recipe } }
                if (variants == null) Text("This version is no longer available.")
                else DrinkDetails(index, variants, recipe, selected - held, { recipe = it }, { navigate(NOTICES) })
            } else {
                val visible = remember(query, filter, families) {
                    val text = normalizeLabel(query)
                    families.mapNotNull { group ->
                        val drink = group.firstOrNull { option ->
                            (text.isEmpty() || text in option.formula.search) && when (filter) {
                                READY -> option.missing.isEmpty()
                                ONE -> option.missing.size == 1 && group.first().missing.isNotEmpty()
                                else -> true
                            }
                        }
                        drink?.let { it to group.size }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    OutlinedButton(onClick = { navigate(PANTRY) }, modifier = Modifier.testTag("catalogue-pantry")) {
                        Text("Pantry · " + selected.size)
                    }
                    TextButton(onClick = { navigate(BAR) }) { Text("Bottles · " + bar.count { it.ingredient != null } + "/" + bar.size) }
                }
                OutlinedTextField(query, { query = it }, singleLine = true, label = { Text("Cocktail or ingredient") },
                    modifier = Modifier.fillMaxWidth().testTag("catalogue-search"))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = spacing) {
                    for (mode in listOf(ALL, READY, ONE)) FilterChip(filter == mode, { filter = mode }, label = { Text(mode) })
                }
                Text(visible.size.toString() + " of " + families.size + " cocktails · " + families.count { it.first().missing.isEmpty() } + " makeable",
                    style = MaterialTheme.typography.labelLarge)
                if (visible.isEmpty()) Text("No matches here. Try All or check the pantry and bottle matches.")
                LazyColumn(Modifier.weight(1f).testTag("catalogue-results"), state = listState, verticalArrangement = spacing,
                    contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(visible, key = { it.first.formula.family }) { (drink, count) ->
                        Card(onClick = { recipe = drink.formula.id; navigate(DETAILS) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(drink.formula.title, style = MaterialTheme.typography.titleLarge)
                                Text(drink.status + " · " + sourceName(drink.formula.source) +
                                    if (count > 1) " · $count versions" else "", color = MaterialTheme.colorScheme.primary)
                                if (drink.missing.isNotEmpty()) Text(drink.missing.take(3).joinToString { it.pour.label },
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

private val basics = listOf("water", "sugar", "club-soda", "lemon", "lemon-juice", "lime", "lime-juice",
    "orange", "orange-juice", "egg", "egg-white", "egg-yolk")
private val everyday = basics + listOf("ginger-beer", "honey", "simple-syrup")

@Composable
private fun ColumnScope.IngredientPicker(index: RecipeIndex, selected: Set<String>, bottle: String?, choose: (String) -> Unit) {
    var query by rememberSaveable(bottle) { mutableStateOf("") }
    val items = remember(index) {
        index.names.keys.filterNot { it.startsWith("decent-category/") || it.startsWith("iba/") }
            .sortedBy { index.names.getValue(it).lowercase() }
    }
    val common = remember(index) { everyday.filter { it in index.names } + items.filter { it !in everyday } }
    val visible = remember(query, bottle, index) {
        val text = normalizeLabel(query)
        (if (bottle == null) common else items).filter { text in normalizeLabel(index.names.getValue(it)) || text in normalizeLabel(it) }
    }
    Text(bottle ?: "Changes save for this home. Select fruit, juice and egg parts separately.")
    OutlinedTextField(query, { query = it }, label = { Text("Find ingredient") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    if (bottle == null) Text(selected.size.toString() + " selected", style = MaterialTheme.typography.labelLarge)
    key(query) {
        LazyColumn(Modifier.weight(1f)) {
            items(visible, key = { it }) { id ->
                val checked = id in selected
                val action = if (bottle == null) Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = { choose(id) })
                    else Modifier.clickable { choose(id) }
                Row(Modifier.fillMaxWidth().then(action).testTag("ingredient-$id").padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (bottle == null) Checkbox(checked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                    Column {
                        Text(index.names.getValue(id), style = MaterialTheme.typography.titleMedium)
                        Text(id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

internal fun sourceName(id: String) = when (id) {
    "bar" -> "Bar Assistant"
    "iba" -> "IBA snapshot"
    "decent-pdt" -> "PDT"
    "decent-deathco" -> "Death & Co"
    else -> id
}

@Composable
internal fun ColumnScope.DrinkDetails(
    index: RecipeIndex, variants: List<Drink>, recipe: String, pantry: Set<String>,
    select: (String) -> Unit, notices: () -> Unit,
    extra: @Composable (() -> Unit)? = null,
) {
    val drink = variants.first { it.formula.id == recipe }
    val spec = drink.formula
    var servings by rememberSaveable(spec.id) { mutableStateOf(spec.servings ?: 1.0) }
    fun amount(pour: Pour): String {
        val base = spec.servings ?: return pour.amount
        val quantity = pour.quantity ?: return pour.amount
        if (pour.unit in listOf("topup", "as written") || pour.unit.isBlank()) return pour.amount
        fun format(value: Double) = java.text.DecimalFormat("0.##").format(value * servings / base)
        val range = pour.maxQuantity?.takeUnless { it == quantity }?.let { "–" + format(it) }.orEmpty()
        return format(quantity) + range + " " + pour.unit
    }
    fun name(id: String) = index.names[id] ?: id
    fun stock(id: String) = name(id) + if (id in pantry) " · Pantry" else ""
    key(recipe) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = spacing) {
            Text(spec.title, style = MaterialTheme.typography.headlineMedium)
            Text(drink.status + " · " + sourceName(spec.source) + " · Evidence score " + spec.score + "/100")
            if (variants.size > 1) {
                Text("Versions · best fit first", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = spacing) {
                    variants.forEach { other ->
                        FilterChip(other == drink, { select(other.formula.id) },
                            label = { Text(sourceName(other.formula.source) + " · " + other.status) })
                    }
                }
            }
            if (spec.glass.isNotBlank()) Text("Glass · " + spec.glass)
            extra?.invoke()
            if (spec.servings != null) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Servings", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { servings = (servings - 0.5).coerceAtLeast(0.5) }, enabled = servings > 0.5) { Text("−") }
                Text(java.text.DecimalFormat("0.##").format(servings))
                IconButton(onClick = { servings = (servings + 0.5).coerceAtMost(24.0) }, enabled = servings < 24.0) { Text("+") }
            } else Text("Yield is not specified; quantities are shown as written.", style = MaterialTheme.typography.bodySmall)
            Text("Ingredients", style = MaterialTheme.typography.titleLarge)
            drink.lines.forEach { (pour, offer) ->
                Column(Modifier.fillMaxWidth()) {
                    Text(listOf(amount(pour), pour.label, pour.note, if (pour.optional) "Optional" else "")
                        .filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.titleMedium)
                    val match = when (offer.kind) {
                        Fit.MISSING -> if (pour.optional) "Not stocked" else "Missing"
                        Fit.PREPARE -> "Prepare " + name(offer.held)
                        else -> offer.kind.label + " · " + stock(offer.held)
                    }
                    Text(match, color = if (!pour.optional && offer.kind == Fit.MISSING)
                        MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                    if (offer.reason.isNotBlank()) Text(offer.reason, style = MaterialTheme.typography.bodySmall)
                    if (pour.choices.size > 1) Text(pour.choices.joinToString(" or ") { name(it) })
                }
            }
            for (step in drink.steps) {
                HorizontalDivider()
                Text("Prepare " + name(step.prep.id), style = MaterialTheme.typography.titleMedium)
                step.prep.inputs.zip(step.inputs).forEach { (input, offer) ->
                    Text(input.amount + " · " + stock(offer.held) +
                        if (offer.kind == Fit.EQUIVALENT) " (equivalent for " + name(input.id) + ")" else "")
                }
                Text(step.prep.method)
                Text(step.prep.details, style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
            Text("Method", style = MaterialTheme.typography.titleLarge)
            Text(spec.instructions)
            if (spec.garnish.isNotBlank()) Text("Garnish · " + spec.garnish)
            Text("Source", style = MaterialTheme.typography.titleMedium)
            listOf(spec.citation, spec.origin, spec.review).filter(String::isNotBlank).forEach {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = notices) { Text("Sources and licences") }
        }
    }
}

@Composable
private fun PantryActions(index: RecipeIndex, selected: Set<String>, save: (Set<String>) -> Unit) {
    var action by remember { mutableStateOf<String?>(null) }
    val additions = basics.filter { it in index.names && it !in selected }
    Row(horizontalArrangement = spacing) {
        OutlinedButton(enabled = additions.isNotEmpty(), onClick = { action = "Add basics" },
            modifier = Modifier.testTag("catalogue-add-basics")) { Text("Add basics") }
        TextButton(enabled = selected.isNotEmpty(), onClick = { action = "Clear pantry" }) { Text("Clear pantry") }
    }
    action?.let { title ->
        val clear = title == "Clear pantry"
        AlertDialog(
            onDismissRequest = { action = null },
            title = { Text("$title for this home?") },
            text = { Text(if (clear) "Remove all pantry checks here. Your bottles will stay unchanged."
                else additions.joinToString { index.names.getValue(it) }) },
            confirmButton = { TextButton(onClick = {
                save(if (clear) emptySet() else selected + additions)
                action = null
            }) { Text(if (clear) "Clear" else "Add") } },
            dismissButton = { TextButton(onClick = { action = null }) { Text("Cancel") } },
        )
    }
}
