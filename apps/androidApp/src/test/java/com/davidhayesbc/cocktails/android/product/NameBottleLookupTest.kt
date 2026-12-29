package com.davidhayesbc.cocktails.android.product

import com.davidhayesbc.cocktails.core.interchange.photoSha256
import com.davidhayesbc.cocktails.core.model.BottleIntakeDraft
import com.davidhayesbc.cocktails.core.model.InventoryLevel
import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class NameBottleLookupTest {
    private val photo = byteArrayOf(1, 2, 3)
    private val draft = BottleIntakeDraft("d", "s", 1, "3163933575001", null,
        "Dubonnet Rouge", "Wine", "Dubonnet", "Dubonnet Rouge", photo, photoSha256(photo),
        "750 mL", "14.8%", true, true, "h", InventoryLevel.FULL, 1)
    private val usVariant = BottleDetailSuggestions("Test model", "fixture", "https://example.com/us/dubonnet",
        listOf(BottleFactEvidence(BottleFactField.PRODUCT_NAME, "Dubonnet Rouge", "Dubonnet Rouge 750 mL"),
            BottleFactEvidence(BottleFactField.ABV_PERCENT, "19%", "Dubonnet Rouge 19%")),
        retrievalProvider = "Fixture")

    @Test fun queryIsNameOnlyAndRejectsBlankPlaceholderAndBarcode() {
        assertEquals("Dubonnet Rouge 750 mL Canada bottle", bottleNameSearchQuery(" Dubonnet Rouge 750 mL Canada "))
        assertEquals("Dubonnet Rouge bottle", bottleNameSearchQuery("Dubonnet Rouge 3163933575001"))
        assertNull(bottleNameSearchQuery("3163933575001"))
        assertNull(bottleNameSearchQuery("Unidentified bottle"))
        assertNull(bottleNameSearchQuery(" "))
    }

    @Test fun unselectedUsVariantNeverChangesCanadianStrengthOrPhoto() {
        val result = reviewedNameDraft(draft, ReviewedNameMatch(usVariant, setOf(BottleFactField.PRODUCT_NAME),
            byteArrayOf(4, 5), "https://example.com/19pct.jpg"))
        assertEquals(draft.barcode, result.barcode)
        assertEquals("750 mL", result.quantity)
        assertEquals("14.8%", result.abvPercent)
        assertArrayEquals(photo, result.photoData)
        assertEquals(draft.photoSha256, result.photoSha256)
    }

    @Test fun selectedFieldsOnlyAndPhotoAreUserConfirmedWithProvenance() {
        val blank = draft.copy(photoData = null, photoSha256 = null, abvPercent = null, abvPercentEdited = false)
        val source = "https://example.com/19pct.jpg"
        val result = reviewedNameDraft(blank, ReviewedNameMatch(usVariant, setOf(BottleFactField.ABV_PERCENT), photo, source))
        assertEquals("19%", result.abvPercent)
        assertEquals(blank.barcode, result.barcode)
        val reviewed = usVariant.copy(reviewedByName = true, reviewedImageUrl = source, reviewedImageSha256 = result.photoSha256,
            facts = usVariant.facts.filter { it.field == BottleFactField.ABV_PERCENT })
        val facts = acceptedProductSourcesForBottle(result, reviewed)
        assertEquals(setOf("abv_percent", "photo_sha256"), facts.map { it.fieldName }.toSet())
        assertEquals(source, facts.single { it.fieldName == "photo_sha256" }.sourceUrl)
        assertTrue(acceptedProductSourcesForBottle(result, usVariant).isEmpty())
        assertFalse(acceptedProductSourcesForBottle(result.copy(photoSha256 = "different"), reviewed).any { it.fieldName == "photo_sha256" })
    }

    @Test fun productImageRejectsPrivateAndReservedAddresses() {
        listOf("127.0.0.1", "10.0.0.1", "172.16.4.1", "192.168.1.1", "169.254.169.254",
            "100.64.0.1", "192.0.2.1", "198.51.100.1", "203.0.113.1", "224.0.0.1", "::1", "fd00::1").forEach {
            assertFalse(it, isPublicProductImageAddress(InetAddress.getByName(it)))
        }
        assertTrue(isPublicProductImageAddress(InetAddress.getByName("8.8.8.8")))
    }
}
