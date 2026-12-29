package com.davidhayesbc.cocktails.android.product

import com.davidhayesbc.cocktails.core.interchange.photoSha256
import com.davidhayesbc.cocktails.core.model.BottleIntakeDraft
import com.davidhayesbc.cocktails.core.model.titleCaseBottleMetadata
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException

/** User-entered words only. Scanned UPC/EAN is never part of this query. */
internal fun bottleNameSearchQuery(input: String): String? {
    val cleaned = input.replace(Regex("[\\p{Cntrl}]"), " ").trim().replace(Regex("\\s+"), " ")
    if (cleaned.length !in 3..240 || cleaned.equals("Unidentified bottle", true) ||
        cleaned.none(Char::isLetter)) return null
    // Remove long numeric identifiers even if copied into a mixed name query.
    val name = cleaned.replace(Regex("(?<!\\d)\\d{8,14}(?!\\d)"), "").trim().replace(Regex("\\s+"), " ")
    if (name.length < 3 || name.none(Char::isLetter)) return null
    return "$name bottle"
}

/** A source is chosen by the user, then individually confirmed facts can fill the draft. */
internal data class ReviewedNameMatch(
    val suggestions: BottleDetailSuggestions,
    val fields: Set<BottleFactField>,
    val imageJpeg: ByteArray? = null,
    val imageUrl: String? = null,
)

internal fun reviewedNameDraft(draft: BottleIntakeDraft, match: ReviewedNameMatch): BottleIntakeDraft {
    fun value(field: BottleFactField): String? = match.suggestions.facts
        .singleOrNull { it.field == field && it.field in match.fields && it.field !in match.suggestions.unresolvedFields && !it.fromLabelPhoto }
        ?.value?.takeIf(String::isNotBlank)
    val name = value(BottleFactField.PRODUCT_NAME)?.let(::titleCaseBottleMetadata)
    val photo = match.imageJpeg?.takeIf { draft.photoData == null && match.imageUrl != null }
    return draft.copy(
        ingredientName = name ?: draft.ingredientName,
        productName = name ?: draft.productName,
        brand = value(BottleFactField.BRAND)?.let(::titleCaseBottleMetadata) ?: draft.brand,
        quantity = value(BottleFactField.QUANTITY) ?: draft.quantity,
        abvPercent = value(BottleFactField.ABV_PERCENT) ?: draft.abvPercent,
        quantityEdited = draft.quantityEdited || value(BottleFactField.QUANTITY) != null,
        abvPercentEdited = draft.abvPercentEdited || value(BottleFactField.ABV_PERCENT) != null,
        photoData = photo ?: draft.photoData,
        photoSha256 = photo?.let(::photoSha256) ?: draft.photoSha256,
    )
}

/** Public IPv4 addresses only. Reject LAN, link-local, loopback, reserved, test and multicast ranges.
 * The checked DNS answers are the very addresses OkHttp connects to, not a second DNS resolution. */
internal fun isPublicProductImageAddress(address: InetAddress): Boolean {
    if (address !is Inet4Address || address.isAnyLocalAddress || address.isLoopbackAddress ||
        address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return false
    val octets = address.address.map { it.toInt() and 255 }
    val (a, b, c) = octets
    return a in 1..223 && a != 10 && a != 127 &&
        !(a == 100 && b in 64..127) && !(a == 169 && b == 254) &&
        !(a == 172 && b in 16..31) && !(a == 192 && (b == 0 || b == 168 || b == 88 && c == 99)) &&
        !(a == 198 && (b in 18..19 || b == 51 && c == 100)) &&
        !(a == 203 && b == 0 && c == 113)
}

/** Fetch only an explicitly selected, source-supplied image; never follow redirects or send credentials. */
internal object ProductImagePreview {
    private const val MAX_BYTES = 4 * 1024 * 1024
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).filter(::isPublicProductImageAddress)
                    .takeIf { it.isNotEmpty() }
                    ?: throw UnknownHostException("No public image address")
        }).build()

    suspend fun download(url: String): ByteArray? {
        val safe = normalizePublicHttpsUrl(url)?.takeIf { it.length <= 2048 } ?: return null
        // Reject literal IP hosts so they cannot bypass the DNS policy.
        val host = java.net.URI(safe).host ?: return null
        if (host.all { it.isDigit() || it == '.' }) return null
        return suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(safe).header("Accept", "image/jpeg, image/png, image/webp").build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(null)
                }
                override fun onResponse(call: Call, response: Response) {
                    val bytes = try {
                        response.use responseBody@{
                            val body = it.body ?: return@responseBody null
                            val type = body.contentType()?.toString()?.substringBefore(';')
                            if (!it.isSuccessful || type !in setOf("image/jpeg", "image/png", "image/webp") ||
                                body.contentLength() > MAX_BYTES) return@responseBody null
                            val output = ByteArrayOutputStream()
                            body.byteStream().use { stream ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = stream.read(buffer)
                                    if (count == -1) break
                                    if (output.size() + count > MAX_BYTES) return@responseBody null
                                    output.write(buffer, 0, count)
                                }
                            }
                            output.toByteArray()
                        }
                    } catch (_: Exception) { null }
                    if (continuation.isActive) continuation.resume(bytes)
                }
            })
        }
    }
}
