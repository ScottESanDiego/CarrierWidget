package com.example.androidappbuild.logo

import com.example.androidappbuild.network.CarrierIdentity
import kotlin.math.abs

/**
 * Vector emblem shapes rendered dynamically for known and unknown mobile providers.
 */
enum class EmblemStyle {
    TMOBILE_MARK,
    VERIZON_CHECK,
    ATT_GLOBE,
    GOOGLE_FI,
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

/**
 * Maps carrier names (such as "T-Mobile", "Verizon", "AT&T", or arbitrary MVNOs) to brand styles.
 */
object ProviderLogoCatalog {
    private val TIM_WORD_REGEX = Regex("\\btim\\b", RegexOption.IGNORE_CASE)

    fun normalizeKey(providerName: String): String {
        val cleaned = providerName.lowercase().replace(Regex("[^a-z0-9]"), "")
        return cleaned.ifEmpty { "unknown" }
    }

    fun cacheKeyFor(carrier: CarrierIdentity): String {
        if (carrier.isAirplaneMode) return "status_airplane_mode"
        if (!carrier.hasCellularService) return "status_no_service"
        val spec = resolveBrandSpec(carrier.displayName)
        val mccMnc = carrier.mccMnc
        return if (mccMnc != null) {
            "mcc${mccMnc}_${spec.cacheKey}"
        } else {
            spec.cacheKey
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
        !carrier.hasCellularService -> ProviderBrandSpec(
            cacheKey = "status_no_service",
            monogram = "",
            primaryColor = 0xFF94A3B8.toInt(),
            secondaryColor = 0xFFCBD5E1.toInt(),
            style = EmblemStyle.NO_SERVICE,
        )
        else -> resolveBrandSpec(carrier.displayName)
    }

    fun resolveBrandSpec(providerName: String): ProviderBrandSpec {
        val key = normalizeKey(providerName)
        return when {
            key.contains("tmobile") || key == "tmo" -> ProviderBrandSpec(
                cacheKey = "tmobile",
                monogram = "T",
                primaryColor = 0xFFE20074.toInt(),
                secondaryColor = 0xFFFF4DA6.toInt(),
                style = EmblemStyle.TMOBILE_MARK,
            )
            key.contains("verizon") || key == "vzw" -> ProviderBrandSpec(
                cacheKey = "verizon",
                monogram = "V",
                primaryColor = 0xFFCD040B.toInt(),
                secondaryColor = 0xFFFF3B30.toInt(),
                style = EmblemStyle.VERIZON_CHECK,
            )
            key == "att" || key.contains("atandt") || key.startsWith("att") -> ProviderBrandSpec(
                cacheKey = "att",
                monogram = "AT&T",
                primaryColor = 0xFF009FDB.toInt(),
                secondaryColor = 0xFF4CC9F0.toInt(),
                style = EmblemStyle.ATT_GLOBE,
            )
            key.contains("googlefi") || key.contains("projectfi") || key == "fi" -> ProviderBrandSpec(
                cacheKey = "googlefi",
                monogram = "Fi",
                primaryColor = 0xFF4285F4.toInt(),
                secondaryColor = 0xFF34A853.toInt(),
                style = EmblemStyle.GOOGLE_FI,
            )
            key.contains("mint") -> ProviderBrandSpec(
                cacheKey = "mint",
                monogram = "M",
                primaryColor = 0xFF51A367.toInt(),
                secondaryColor = 0xFF81C784.toInt(),
                style = EmblemStyle.SHIELD_MONOGRAM,
            )
            key.contains("visible") -> ProviderBrandSpec(
                cacheKey = "visible",
                monogram = "V",
                primaryColor = 0xFF0F15D4.toInt(),
                secondaryColor = 0xFF5C6BC0.toInt(),
                style = EmblemStyle.SIGNAL_WAVES,
            )
            key.contains("usmobile") -> ProviderBrandSpec(
                cacheKey = "usmobile",
                monogram = "USM",
                primaryColor = 0xFF4F46E5.toInt(),
                secondaryColor = 0xFF818CF8.toInt(),
                style = EmblemStyle.SIGNAL_WAVES,
            )
            key.contains("vodafone") -> ProviderBrandSpec(
                cacheKey = "vodafone",
                monogram = "V",
                primaryColor = 0xFFE60000.toInt(),
                secondaryColor = 0xFFFF5252.toInt(),
                style = EmblemStyle.RING_MARK,
            )
            key.contains("orange") -> ProviderBrandSpec(
                cacheKey = "orange",
                monogram = "O",
                primaryColor = 0xFFFF7900.toInt(),
                secondaryColor = 0xFFFFB74D.toInt(),
                style = EmblemStyle.SQUARE_MARK,
            )
            key == "o2" || key.contains("o2uk") || key.contains("o2de") -> ProviderBrandSpec(
                cacheKey = "o2",
                monogram = "O2",
                primaryColor = 0xFF0019A5.toInt(),
                secondaryColor = 0xFF3F51B5.toInt(),
                style = EmblemStyle.RING_MARK,
            )
            key.contains("cricket") -> ProviderBrandSpec(
                cacheKey = "cricket",
                monogram = "C",
                primaryColor = 0xFF59B337.toInt(),
                secondaryColor = 0xFF8BC34A.toInt(),
                style = EmblemStyle.SHIELD_MONOGRAM,
            )
            key.contains("metro") -> ProviderBrandSpec(
                cacheKey = "metro",
                monogram = "M",
                primaryColor = 0xFF5E2B97.toInt(),
                secondaryColor = 0xFF9575CD.toInt(),
                style = EmblemStyle.SQUARE_MARK,
            )
            key.contains("rogers") -> ProviderBrandSpec(
                cacheKey = "rogers",
                monogram = "R",
                primaryColor = 0xFFDA291C.toInt(),
                secondaryColor = 0xFFEF5350.toInt(),
                style = EmblemStyle.RING_MARK,
            )
            key.contains("bell") -> ProviderBrandSpec(
                cacheKey = "bell",
                monogram = "B",
                primaryColor = 0xFF00549A.toInt(),
                secondaryColor = 0xFF42A5F5.toInt(),
                style = EmblemStyle.SHIELD_MONOGRAM,
            )
            key.contains("telus") -> ProviderBrandSpec(
                cacheKey = "telus",
                monogram = "T",
                primaryColor = 0xFF4B286D.toInt(),
                secondaryColor = 0xFF66CC00.toInt(),
                style = EmblemStyle.SIGNAL_WAVES,
            )
            key.contains("nttdocomo") || key.contains("docomo") -> ProviderBrandSpec(
                cacheKey = "nttdocomo",
                monogram = "d",
                primaryColor = 0xFFCC0033.toInt(),
                secondaryColor = 0xFFFF4D6D.toInt(),
                style = EmblemStyle.SIGNAL_WAVES,
            )
            key.contains("softbank") -> ProviderBrandSpec(
                cacheKey = "softbank",
                monogram = "SB",
                primaryColor = 0xFF8A8D8F.toInt(),
                secondaryColor = 0xFFB0B3B5.toInt(),
                style = EmblemStyle.SQUARE_MARK,
            )
            key == "au" || key == "kddi" -> ProviderBrandSpec(
                cacheKey = "kddi",
                monogram = "au",
                primaryColor = 0xFFFF5000.toInt(),
                secondaryColor = 0xFFFF8547.toInt(),
                style = EmblemStyle.SQUARE_MARK,
            )
            key.contains("swisscom") -> ProviderBrandSpec(
                cacheKey = "swisscom",
                monogram = "SC",
                primaryColor = 0xFF001155.toInt(),
                secondaryColor = 0xFFE1001A.toInt(),
                style = EmblemStyle.RING_MARK,
            )
            key.contains("telekom") || key.contains("deutschetelekom") -> ProviderBrandSpec(
                cacheKey = "telekom",
                monogram = "T",
                primaryColor = 0xFFE20074.toInt(),
                secondaryColor = 0xFFFF4DA6.toInt(),
                style = EmblemStyle.TMOBILE_MARK,
            )
            key.contains("telstra") -> ProviderBrandSpec(
                cacheKey = "telstra",
                monogram = "T",
                primaryColor = 0xFF0064D2.toInt(),
                secondaryColor = 0xFFFF6B00.toInt(),
                style = EmblemStyle.SHIELD_MONOGRAM,
            )
            key.contains("optus") -> ProviderBrandSpec(
                cacheKey = "optus",
                monogram = "O",
                primaryColor = 0xFF00A3AD.toInt(),
                secondaryColor = 0xFF4DD0E1.toInt(),
                style = EmblemStyle.RING_MARK,
            )
            key.contains("singtel") -> ProviderBrandSpec(
                cacheKey = "singtel",
                monogram = "S",
                primaryColor = 0xFFED1B24.toInt(),
                secondaryColor = 0xFFFF5252.toInt(),
                style = EmblemStyle.SIGNAL_WAVES,
            )
            key.contains("sktelecom") -> ProviderBrandSpec(
                cacheKey = "sktelecom",
                monogram = "SK",
                primaryColor = 0xFFEA002C.toInt(),
                secondaryColor = 0xFFFF7A00.toInt(),
                style = EmblemStyle.SIGNAL_WAVES,
            )
            key.contains("movistar") -> ProviderBrandSpec(
                cacheKey = "movistar",
                monogram = "M",
                primaryColor = 0xFF019DF4.toInt(),
                secondaryColor = 0xFF4FC3F7.toInt(),
                style = EmblemStyle.RING_MARK,
            )
            key == "tim" ||
                key.contains("timbrasil") ||
                key.contains("timitalia") ||
                TIM_WORD_REGEX.containsMatchIn(providerName) -> ProviderBrandSpec(
                cacheKey = "tim",
                monogram = "TIM",
                primaryColor = 0xFF004691.toInt(),
                secondaryColor = 0xFFE30613.toInt(),
                style = EmblemStyle.SIGNAL_WAVES,
            )
            key.contains("sfr") -> ProviderBrandSpec(
                cacheKey = "sfr",
                monogram = "SFR",
                primaryColor = 0xFFE2001A.toInt(),
                secondaryColor = 0xFFFF5252.toInt(),
                style = EmblemStyle.SQUARE_MARK,
            )
            key.contains("bouygues") -> ProviderBrandSpec(
                cacheKey = "bouygues",
                monogram = "BT",
                primaryColor = 0xFF009DCC.toInt(),
                secondaryColor = 0xFF4DD0E1.toInt(),
                style = EmblemStyle.SIGNAL_WAVES,
            )
            key == "android" -> ProviderBrandSpec(
                cacheKey = "android",
                monogram = "A",
                primaryColor = 0xFF3DDC84.toInt(),
                secondaryColor = 0xFF00BFA5.toInt(),
                style = EmblemStyle.SIGNAL_WAVES,
            )
            else -> buildDynamicFallback(providerName, key)
        }
    }

    private fun buildDynamicFallback(providerName: String, normalizedKey: String): ProviderBrandSpec {
        val hash = abs(normalizedKey.hashCode())
        val hue = (hash % 360).toFloat()
        val primary = hslToArgb(hue, 0.68f, 0.48f)
        val secondary = hslToArgb((hue + 28f) % 360f, 0.72f, 0.62f)
        val styles = listOf(
            EmblemStyle.SIGNAL_WAVES,
            EmblemStyle.SHIELD_MONOGRAM,
            EmblemStyle.RING_MARK,
        )
        return ProviderBrandSpec(
            cacheKey = "dyn_$normalizedKey",
            monogram = extractMonogram(providerName),
            primaryColor = primary,
            secondaryColor = secondary,
            style = styles[hash % styles.size],
        )
    }

    private fun extractMonogram(providerName: String): String {
        val words = providerName.trim()
            .split(Regex("[^A-Za-z0-9]+"))
            .filter { it.isNotEmpty() }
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
