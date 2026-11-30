package com.example.androidappbuild.logo

import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.network.CellularRegistration
import java.text.Normalizer
import kotlin.math.abs

/**
 * Vector shapes used to generate carrier emblems and network status icons.
 */
enum class EmblemStyle {
    SIGNAL_WAVES,
    SHIELD_MONOGRAM,
    RING_MARK,
    SQUARE_MARK,
    NO_SERVICE,
    AIRPLANE_MODE,
}

/**
 * Visual specification derived from a carrier name and used as the basis for logo rendering/caching.
 */
data class ProviderBrandSpec(
    val cacheKey: String,
    val monogram: String,
    val primaryColor: Int,
    val secondaryColor: Int,
    val style: EmblemStyle,
)

/** Generates an emblem from the carrier name and scopes the artwork cache by market. */
object ProviderLogoCatalog {
    private val nameCharacters = Regex("[^\\p{L}\\p{N}\\p{M}]")
    private val nameWords = Regex("[\\p{L}\\p{N}\\p{M}]+")
    private val countryCode = Regex("[a-z]{2}")
    private val mobileCountryCode = Regex("[0-9]{3}")

    fun normalizeKey(providerName: String): String =
        Normalizer.normalize(providerName, Normalizer.Form.NFKC)
            .lowercase()
            .replace(nameCharacters, "")
            .ifEmpty { "unknown" }

    fun cacheKeyFor(carrier: CarrierIdentity): String {
        if (carrier.isAirplaneMode) return "status_airplane_mode"
        if (carrier.registration == CellularRegistration.NOT_REGISTERED) return "status_no_service"
        if (!carrier.hasCarrierName) return "status_unknown_carrier"
        val brand = normalizeKey(carrier.displayName)
        val mcc = carrier.mcc?.takeIf(mobileCountryCode::matches)
        val country = carrier.countryIso?.lowercase()?.takeIf(countryCode::matches)
        return when {
            mcc != null -> "mcc${mcc}_$brand"
            country != null -> "country${country}_$brand"
            else -> brand
        }
    }

    fun resolveBrandSpec(carrier: CarrierIdentity): ProviderBrandSpec = when {
        carrier.isAirplaneMode -> ProviderBrandSpec(
            cacheKey = "status_airplane_mode",
            monogram = "",
            primaryColor = 0xFF94A3B8.toInt(),
            secondaryColor = 0xFFCBD5E1.toInt(),
            style = EmblemStyle.AIRPLANE_MODE,
        )
        carrier.registration == CellularRegistration.NOT_REGISTERED -> ProviderBrandSpec(
            cacheKey = "status_no_service",
            monogram = "",
            primaryColor = 0xFF94A3B8.toInt(),
            secondaryColor = 0xFFCBD5E1.toInt(),
            style = EmblemStyle.NO_SERVICE,
        )
        !carrier.hasCarrierName -> ProviderBrandSpec(
            cacheKey = "status_unknown_carrier",
            monogram = "?",
            primaryColor = 0xFF94A3B8.toInt(),
            secondaryColor = 0xFFCBD5E1.toInt(),
            style = EmblemStyle.SQUARE_MARK,
        )
        else -> resolveBrandSpec(carrier.displayName)
    }

    fun resolveBrandSpec(providerName: String): ProviderBrandSpec =
        buildDynamicFallback(providerName, normalizeKey(providerName))

    private fun buildDynamicFallback(providerName: String, normalizedKey: String): ProviderBrandSpec {
        val hash = normalizedKey.hashCode() and Int.MAX_VALUE
        val hue = (hash % 360).toFloat()
        val primary = hslToArgb(hue, 0.68f, 0.48f)
        val secondary = hslToArgb((hue + 28f) % 360f, 0.72f, 0.62f)
        val styles = listOf(
            EmblemStyle.SIGNAL_WAVES,
            EmblemStyle.SHIELD_MONOGRAM,
            EmblemStyle.RING_MARK,
            EmblemStyle.SQUARE_MARK,
        )
        return ProviderBrandSpec(
            cacheKey = normalizedKey,
            monogram = extractMonogram(providerName),
            primaryColor = primary,
            secondaryColor = secondary,
            style = styles[hash % styles.size],
        )
    }

    private fun extractMonogram(providerName: String): String {
        val words = nameWords.findAll(Normalizer.normalize(providerName, Normalizer.Form.NFKC))
            .map { it.value }
            .take(3)
            .toList()
        if (words.isEmpty()) return "?"
        if (words.size == 1) {
            return words[0].take(2).uppercase()
        }
        return words.take(3).joinToString("") { it.first().uppercaseChar().toString() }
    }

    private fun hslToArgb(hueDeg: Float, saturation: Float, lightness: Float): Int {
        val c = (1f - abs(2f * lightness - 1f)) * saturation
        val x = c * (1f - abs((hueDeg / 60f) % 2f - 1f))
        val m = lightness - c / 2f
        val (r1, g1, b1) = when {
            hueDeg < 60f -> Triple(c, x, 0f)
            hueDeg < 120f -> Triple(x, c, 0f)
            hueDeg < 180f -> Triple(0f, c, x)
            hueDeg < 240f -> Triple(0f, x, c)
            hueDeg < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((r1 + m) * 255f).toInt().coerceIn(0, 255)
        val g = ((g1 + m) * 255f).toInt().coerceIn(0, 255)
        val b = ((b1 + m) * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
