package com.davidhayesbc.cocktails.android.product

import com.davidhayesbc.cocktails.core.data.ReferenceProductMatch
import com.davidhayesbc.cocktails.core.model.titleCaseBottleMetadata

internal data class BottleDraftSuggestionFields(
    val ingredientName: String,
    val productName: String,
    val brand: String,
    val quantity: String = "",
    val abvPercent: String = "",
)

/** Fills only untouched fields; an explicitly cleared field stays cleared across retries. */
internal fun mergeBottleSuggestionFields(
    current: BottleDraftSuggestionFields,
    suggestedName: String,
    suggestedBrand: String,
    editedFields: Set<BottleDraftField>,
    suggestedQuantity: String = "",
    suggestedAbvPercent: String = "",
    conflictingFields: Set<BottleFactField> = emptySet(),
): BottleDraftSuggestionFields = BottleDraftSuggestionFields(
    ingredientName = if (BottleFactField.PRODUCT_NAME in conflictingFields && BottleDraftField.INGREDIENT_NAME !in editedFields) "Unidentified bottle" else if (
        BottleDraftField.INGREDIENT_NAME !in editedFields &&
        (current.ingredientName.isBlank() || current.ingredientName == "Unidentified bottle")
    ) titleCaseBottleMetadata(suggestedName).ifBlank { current.ingredientName } else current.ingredientName,
    productName = if (BottleFactField.PRODUCT_NAME in conflictingFields && BottleDraftField.PRODUCT_NAME !in editedFields) "" else if (BottleDraftField.PRODUCT_NAME !in editedFields) current.productName.ifBlank { titleCaseBottleMetadata(suggestedName) } else current.productName,
    brand = if (BottleFactField.BRAND in conflictingFields && BottleDraftField.BRAND !in editedFields) "" else if (BottleDraftField.BRAND !in editedFields) current.brand.ifBlank { titleCaseBottleMetadata(suggestedBrand) } else current.brand,
    quantity = if (BottleFactField.QUANTITY in conflictingFields && BottleDraftField.QUANTITY !in editedFields) "" else if (BottleDraftField.QUANTITY !in editedFields) current.quantity.ifBlank { suggestedQuantity } else current.quantity,
    abvPercent = if (BottleFactField.ABV_PERCENT in conflictingFields && BottleDraftField.ABV_PERCENT !in editedFields) "" else if (BottleDraftField.ABV_PERCENT !in editedFields) current.abvPercent.ifBlank { suggestedAbvPercent } else current.abvPercent,
)

// Upgrade old, unaccepted catalogue matches without rewriting custom or explicitly cleared fields.
internal fun refreshVerifiedCatalogueDraft(
    current: BottleDraftSuggestionFields,
    match: ReferenceProductMatch,
    editedFields: Set<BottleDraftField>,
): BottleDraftSuggestionFields {
    val product = match.product
    val matchesName = current.ingredientName in setOf(product.name, product.displayName) ||
        current.productName in setOf(product.name, product.displayName)
    if (!matchesName) return current
    return current.copy(
        ingredientName = if (current.ingredientName == product.name && BottleDraftField.INGREDIENT_NAME !in editedFields) product.displayName else current.ingredientName,
        productName = if (current.productName == product.name && BottleDraftField.PRODUCT_NAME !in editedFields) product.displayName else current.productName,
        brand = if (BottleDraftField.BRAND !in editedFields && current.brand.isBlank()) match.suggestedBrand.orEmpty() else current.brand,
    )
}
