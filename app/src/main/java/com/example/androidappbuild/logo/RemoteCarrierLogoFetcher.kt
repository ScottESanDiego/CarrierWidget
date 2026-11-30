package com.example.androidappbuild.logo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import com.example.androidappbuild.network.CarrierIdentity
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLConnection
import java.net.URLEncoder
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/**
 * Minimal HTTP byte fetcher abstraction for remote carrier logo lookups.
 */
fun interface HttpFetcher {
    @Throws(IOException::class)
    fun getBytes(url: String): ByteArray?
}

/**
 * Result of resolving and downloading a square carrier logo across the 4-tier discovery waterfall.
 */
sealed interface LogoFetchResult {
    data class Success(val bitmap: Bitmap, val sourceUrl: String) : LogoFetchResult
    data object NotFound : LogoFetchResult
    data class NetworkError(val message: String) : LogoFetchResult
}

/**
 * One artwork lookup's HTTP transport, with a shared time budget across its requests.
 */
class UrlConnectionHttpFetcher(
    private val openConnection: (URL) -> URLConnection = URL::openConnection,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
) : HttpFetcher {
    private val deadlineMs = elapsedRealtime() + LOOKUP_BUDGET_MS

    @Throws(IOException::class)
    override fun getBytes(url: String): ByteArray? {
        var currentUrl = URL(url)
        for (hop in 0..MAX_REDIRECT_HOPS) {
            val timeLeft = timeLeftMs()
            val connection = (openConnection(currentUrl) as? HttpURLConnection)
                ?: throw IOException("Unsupported URL protocol: ${currentUrl.protocol}")
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.connectTimeout = minOf(CONNECT_TIMEOUT_MS, timeLeft)
            connection.readTimeout = minOf(READ_TIMEOUT_MS, timeLeft)
            connection.instanceFollowRedirects = false

            try {
                val code = connection.responseCode
                timeLeftMs()
                if (code in REDIRECT_CODES) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank() || hop == MAX_REDIRECT_HOPS) {
                        return null
                    }
                    currentUrl = URL(currentUrl, location)
                    continue
                }
                if (code == 408 || code == 429 || code >= 500) {
                    throw IOException("Artwork HTTP request failed ($code)")
                }
                if (code !in 200..299) {
                    return null
                }
                if (connection.contentLengthLong > MAX_PAYLOAD_BYTES) {
                    return null
                }
                connection.readTimeout = minOf(READ_TIMEOUT_MS, timeLeftMs())
                return readBoundedBytes(connection.inputStream, MAX_PAYLOAD_BYTES)
            } finally {
                connection.disconnect()
            }
        }
        return null
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray? {
        input.use { stream ->
            val buffer = ByteArray(8192)
            val output = ByteArrayOutputStream()
            var total = 0
            while (true) {
                timeLeftMs()
                val read = stream.read(buffer)
                timeLeftMs()
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    return null
                }
                output.write(buffer, 0, read)
            }
            return output.toByteArray()
        }
    }

    private fun timeLeftMs(): Int {
        val remaining = deadlineMs - elapsedRealtime()
        if (Thread.currentThread().isInterrupted || remaining <= 0) {
            throw SocketTimeoutException("Carrier artwork lookup timed out or stopped")
        }
        return remaining.toInt()
    }

    companion object {
        const val USER_AGENT = "CarrierWidgetAndroid/1.0 (https://github.com/local/carrier-widget)"
        const val CONNECT_TIMEOUT_MS = 5_000
        const val READ_TIMEOUT_MS = 8_000
        internal const val LOOKUP_BUDGET_MS = 20_000L
        const val MAX_REDIRECT_HOPS = 4
        const val MAX_PAYLOAD_BYTES = 2 * 1024 * 1024

        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}

/**
 * Fetches square official mobile carrier logos worldwide using a strict 4-tier square-only waterfall:
 * 1. Wikidata entity search (`wbsearchentities`) + `P8972`/square `P154` claims (`aspectRatio <= 1.45`),
 * 2. Official carrier `512×512` square app icon via the iTunes Search API,
 * 3. Wikimedia Commons square icon search (`list=search&srnamespace=6`, `aspectRatio <= 1.35`),
 * 4. Strict square enforcement (`decodeSquareBitmap` on every downloaded bitmap; returns
 *    [LogoFetchResult.NotFound] instead of wide wordmarks so the square procedural mark is kept).
 */
class RemoteCarrierLogoFetcher(
    private val http: HttpFetcher,
) {
    fun fetchLogo(carrier: CarrierIdentity): LogoFetchResult {
        if (!carrier.hasCarrierName) {
            Log.d(TAG, "RemoteCarrierLogoFetcher: skipping lookup without a current carrier")
            return LogoFetchResult.NotFound
        }
        val rawName = carrier.displayName.trim()
        if (rawName.isEmpty()) {
            return LogoFetchResult.NotFound
        }

        Log.d(TAG, "RemoteCarrierLogoFetcher: fetching logo for '$rawName' (country=${carrier.countryIso})")
        var lastIoException: IOException? = null
        val onIoError: (IOException) -> Unit = { e -> lastIoException = e }

        // Tier 1: Wikidata square emblems (P8972 / near-square P154).
        fetchFromWikidataSquareEmblems(rawName, carrier.countryIso, onIoError)?.let {
            Log.d(TAG, "RemoteCarrierLogoFetcher: hit tier=Wikidata for '$rawName' url=${it.sourceUrl}")
            return it
        }

        // Tier 2: Official carrier 512x512 square app icon via iTunes Search API.
        fetchFromItunesAppIcons(rawName, carrier.countryIso, onIoError)?.let {
            Log.d(TAG, "RemoteCarrierLogoFetcher: hit tier=iTunes for '$rawName' url=${it.sourceUrl}")
            return it
        }

        // Tier 3: Wikimedia Commons square icon search.
        fetchFromCommonsSquareSearch(rawName, onIoError)?.let {
            Log.d(TAG, "RemoteCarrierLogoFetcher: hit tier=Commons for '$rawName' url=${it.sourceUrl}")
            return it
        }

        // Tier 4: Strict square enforcement — never fall back to wide wordmarks.
        return lastIoException?.let {
            val message = it.message ?: "Network error"
            Log.w(TAG, "RemoteCarrierLogoFetcher: NetworkError for '$rawName': $message")
            LogoFetchResult.NetworkError(message)
        } ?: run {
            Log.d(TAG, "RemoteCarrierLogoFetcher: NotFound for '$rawName'")
            LogoFetchResult.NotFound
        }
    }

    private fun fetchFromWikidataSquareEmblems(
        rawName: String,
        countryIso: String?,
        onIoError: (IOException) -> Unit,
    ): LogoFetchResult.Success? {
        return try {
            var candidates = searchCandidates(rawName, rawName, countryIso)
            if (candidates.isEmpty()) {
                candidates = searchCandidates("$rawName mobile", rawName, countryIso)
            }
            if (candidates.isEmpty()) {
                candidates = searchCandidates("$rawName telecom", rawName, countryIso)
            }
            if (candidates.isEmpty()) {
                return null
            }

            val topCandidates = candidates
                .sortedByDescending { it.score }
                .take(MAX_CANDIDATE_ATTEMPTS)

            for (candidate in topCandidates) {
                val claims = fetchLogoClaims(candidate.qid)
                if (claims.isEmpty()) continue

                val imageInfoByTitle = fetchCommonsImageInfo(claims.map { it.filename })
                val qualifyingImages = claims
                    .map { claim ->
                        scoreImageCandidate(claim, imageInfoByTitle[normalizeCommonsTitle(claim.filename)])
                    }
                    .filter { image ->
                        (image.aspectRatio != null && image.aspectRatio <= MAX_ACCEPTABLE_ASPECT_RATIO) ||
                            (image.aspectRatio == null && image.isSmallIcon)
                    }
                    .groupBy { normalizeCommonsTitle(it.filename) }
                    .values
                    .mapNotNull { group -> group.maxByOrNull { it.score } }
                    .sortedByDescending { it.score }

                for (imageCandidate in qualifyingImages) {
                    val bitmap = downloadSquareBitmap(imageCandidate.imageUrl, onIoError) ?: continue
                    return LogoFetchResult.Success(bitmap = bitmap, sourceUrl = imageCandidate.imageUrl)
                }
            }
            null
        } catch (e: IOException) {
            onIoError(e)
            null
        }
    }

    private fun fetchFromItunesAppIcons(
        rawName: String,
        countryIso: String?,
        onIoError: (IOException) -> Unit,
    ): LogoFetchResult.Success? {
        val normalizedIso = countryIso
            ?.trim()
            ?.takeIf { COUNTRY_ISO_REGEX.matches(it) }
            ?.lowercase()

        val candidates = if (normalizedIso != null) {
            queryItunesSquareIcons(rawName, normalizedIso, onIoError)
                .ifEmpty { queryItunesSquareIcons(rawName, null, onIoError) }
        } else {
            queryItunesSquareIcons(rawName, null, onIoError)
        }

        for (candidate in candidates) {
            val bitmap = downloadSquareBitmap(candidate.imageUrl, onIoError) ?: continue
            return LogoFetchResult.Success(bitmap = bitmap, sourceUrl = candidate.imageUrl)
        }
        return null
    }

    private fun queryItunesSquareIcons(
        rawName: String,
        countryCode: String?,
        onIoError: (IOException) -> Unit,
    ): List<ItunesAppCandidate> {
        val encodedTerm = URLEncoder.encode(rawName, "UTF-8")
        val searchUrl = buildString {
            append("https://itunes.apple.com/search?term=")
            append(encodedTerm)
            append("&entity=software&limit=")
            append(ITUNES_SEARCH_LIMIT)
            if (!countryCode.isNullOrEmpty()) {
                append("&country=")
                append(countryCode)
            }
        }
        val bytes = try {
            http.getBytes(searchUrl) ?: return emptyList()
        } catch (e: IOException) {
            onIoError(e)
            return emptyList()
        }

        val results = try {
            JSONObject(bytes.toString(Charsets.UTF_8)).optJSONArray("results") ?: return emptyList()
        } catch (_: JSONException) {
            return emptyList()
        }

        val qualifying = mutableListOf<ItunesAppCandidate>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val trackName = item.optNonNullString("trackName").trim()
            val sellerName = item.optNonNullString("sellerName").trim()
            val primaryGenreName = item.optNonNullString("primaryGenreName").trim()
            val artworkUrl512 = item.optNonNullString("artworkUrl512").trim()
            val artworkUrl100 = item.optNonNullString("artworkUrl100").trim()
            val imageUrl = artworkUrl512.ifEmpty { artworkUrl100 }
            if (imageUrl.isEmpty()) continue

            val sellerMatch = matchesCarrierToken(sellerName, rawName, isFileTitle = false)
            val trackMatch = matchesCarrierToken(trackName, rawName, isFileTitle = false)
            if (!sellerMatch && !trackMatch) continue

            var score = 0
            if (sellerMatch) score += 60
            if (trackMatch) score += 30
            if (isPrimaryAccountApp(trackName, rawName)) score += 20
            if (primaryGenreName.equals("Utilities", ignoreCase = true)) score += 15
            val trackLower = trackName.lowercase()
            if (ITUNES_ANCILLARY_KEYWORDS.any { trackLower.contains(it) }) score -= 15

            qualifying.add(ItunesAppCandidate(imageUrl = imageUrl, score = score))
        }
        return qualifying.sortedByDescending { it.score }
    }

    private fun isPrimaryAccountApp(
        trackName: String,
        rawName: String,
    ): Boolean {
        if (ProviderLogoCatalog.normalizeKey(trackName) == ProviderLogoCatalog.normalizeKey(rawName)) return true
        val trimmed = trackName.trim()
        val lower = trimmed.lowercase()
        val prefixLen = when {
            lower.startsWith("my ") -> 3
            lower.startsWith("mój ") -> 4
            else -> return false
        }
        val remainder = trimmed.substring(prefixLen).trim()
        return remainder.isNotEmpty() && matchesCarrierToken(remainder, rawName, isFileTitle = false)
    }

    private fun fetchFromCommonsSquareSearch(
        rawName: String,
        onIoError: (IOException) -> Unit,
    ): LogoFetchResult.Success? {
        return try {
            val candidates = searchCommonsSquareIcons(rawName).sortedByDescending { it.score }
            for (imageCandidate in candidates) {
                val bitmap = downloadSquareBitmap(imageCandidate.imageUrl, onIoError) ?: continue
                return LogoFetchResult.Success(bitmap = bitmap, sourceUrl = imageCandidate.imageUrl)
            }
            null
        } catch (e: IOException) {
            onIoError(e)
            null
        }
    }

    private fun downloadSquareBitmap(
        imageUrl: String,
        onIoError: (IOException) -> Unit,
    ): Bitmap? {
        val imageBytes = try {
            http.getBytes(imageUrl) ?: return null
        } catch (e: IOException) {
            onIoError(e)
            return null
        }
        return decodeSquareBitmap(imageBytes)
    }

    internal fun decodeSquareBitmap(bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val sampleSize = logoSampleSize(options.outWidth, options.outHeight) ?: return null
        options.inJustDecodeBounds = false
        options.inSampleSize = sampleSize
        options.inPreferredConfig = Bitmap.Config.ARGB_8888
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    internal fun logoSampleSize(width: Int, height: Int): Int? {
        val aspectRatio = computeAspectRatio(width, height) ?: return null
        if (aspectRatio > MAX_ACCEPTABLE_ASPECT_RATIO || width.toLong() * height > MAX_SOURCE_LOGO_PIXELS) {
            return null
        }

        val shortest = min(width, height)
        var sampleSize = 1
        // BitmapFactory prefers powers of two. Keep enough pixels on both axes for the renderer.
        while (shortest / (sampleSize * 2) >= TARGET_LOGO_WIDTH_PX) {
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun searchCandidates(
        searchQuery: String,
        carrierDisplayName: String,
        countryIso: String?,
    ): List<ScoredCandidate> {
        val encodedQuery = URLEncoder.encode(searchQuery, "UTF-8")
        val searchUrl =
            "https://www.wikidata.org/w/api.php?action=wbsearchentities" +
                "&search=$encodedQuery&language=en&limit=$SEARCH_LIMIT&format=json"
        val bytes = http.getBytes(searchUrl) ?: return emptyList()
        val json = try {
            JSONObject(bytes.toString(Charsets.UTF_8))
        } catch (_: JSONException) {
            return emptyList()
        }
        val searchArray = json.optJSONArray("search") ?: return emptyList()

        val qualifying = mutableListOf<ScoredCandidate>()
        for (i in 0 until searchArray.length()) {
            val item = searchArray.optJSONObject(i) ?: continue
            val qid = item.optNonNullString("id").trim()
            if (qid.isEmpty()) continue
            val label = item.optNonNullString("label").trim()
            val alias = item.optJSONObject("match")?.optNonNullString("text").orEmpty()
            if (!matchesCarrierToken(label, carrierDisplayName, isFileTitle = false) &&
                !matchesCarrierToken(alias, carrierDisplayName, isFileTitle = false)
            ) continue
            val description = item.optNonNullString("description").trim()
            scoreCandidate(
                qid = qid,
                label = label,
                description = description,
                carrierDisplayName = carrierDisplayName,
                countryIso = countryIso,
            )?.let { qualifying.add(it) }
        }
        return qualifying
    }

    private fun scoreCandidate(
        qid: String,
        label: String,
        description: String,
        carrierDisplayName: String,
        countryIso: String?,
    ): ScoredCandidate? {
        val combined = "${label.lowercase()} ${description.lowercase()}".trim()

        val negativeCount = countNegativeMatches(combined)
        if (negativeCount > 0) {
            return null
        }

        val telecomCount = TELECOM_KEYWORDS.count { combined.contains(it) }
        val secondaryCount = SECONDARY_KEYWORDS.count { combined.contains(it) }
        val hasPrimaryAcceptanceSecondary = ACCEPTANCE_SECONDARY_KEYWORDS.any { combined.contains(it) }
        val isExactLabelMatch = label.equals(carrierDisplayName, ignoreCase = true)
        val isUnambiguousName = carrierDisplayName.contains(' ') || carrierDisplayName.contains('-')

        var score = telecomCount * 10 + secondaryCount * 3
        if (isExactLabelMatch) {
            score += 2
        }
        if (matchesCountryBoost(combined, countryIso)) {
            score += 4
        }

        val accepted = score >= 0 && (
            telecomCount > 0 ||
                hasPrimaryAcceptanceSecondary ||
                (isUnambiguousName && isExactLabelMatch)
            )
        if (!accepted) {
            return null
        }
        return ScoredCandidate(qid = qid, score = score)
    }

    private fun countNegativeMatches(combinedLower: String): Int {
        var count = NEGATIVE_PHRASES.count { combinedLower.contains(it) }
        count += NEGATIVE_WORD_REGEX.findAll(combinedLower).count()
        return count
    }

    private fun matchesCountryBoost(combinedLower: String, countryIso: String?): Boolean {
        val normalizedIso = countryIso?.trim()?.lowercase().orEmpty()
        if (normalizedIso.isEmpty()) return false
        val terms = COUNTRY_TERMS[normalizedIso] ?: return false
        return terms.any { term ->
            if (term == "uk") {
                UK_WORD_REGEX.containsMatchIn(combinedLower)
            } else {
                combinedLower.contains(term)
            }
        }
    }

    private fun fetchLogoClaims(qid: String): List<LogoClaim> {
        val encodedQid = URLEncoder.encode(qid, "UTF-8")
        val claimsUrl =
            "https://www.wikidata.org/w/api.php?action=wbgetentities" +
                "&ids=$encodedQid&props=claims&format=json"
        val bytes = http.getBytes(claimsUrl) ?: return emptyList()
        return try {
            val root = JSONObject(bytes.toString(Charsets.UTF_8))
            val entities = root.optJSONObject("entities") ?: return emptyList()
            val entity = entities.optJSONObject(qid) ?: return emptyList()
            val claims = entity.optJSONObject("claims") ?: return emptyList()

            val byTitle = linkedMapOf<String, LogoClaim>()
            parsePropertyClaims(claims, PROPERTY_SMALL_LOGO, isSmallIcon = true, into = byTitle)
            parsePropertyClaims(claims, PROPERTY_LOGO, isSmallIcon = false, into = byTitle)
            byTitle.values.toList()
        } catch (_: JSONException) {
            emptyList()
        }
    }

    private fun parsePropertyClaims(
        claims: JSONObject,
        property: String,
        isSmallIcon: Boolean,
        into: MutableMap<String, LogoClaim>,
    ) {
        val statements = claims.optJSONArray(property) ?: return
        for (i in 0 until statements.length()) {
            val statement = statements.optJSONObject(i) ?: continue
            val rank = statement.optNonNullString("rank").trim()
            if (rank.equals("deprecated", ignoreCase = true)) {
                continue
            }
            val isPreferred = rank.equals("preferred", ignoreCase = true)
            val mainsnak = statement.optJSONObject("mainsnak") ?: continue
            val datavalue = mainsnak.optJSONObject("datavalue") ?: continue
            val filename = (datavalue.opt("value") as? String)?.trim().orEmpty()
            if (filename.isEmpty()) continue

            val key = normalizeCommonsTitle(filename)
            val existing = into[key]
            into[key] = if (existing == null) {
                LogoClaim(
                    filename = filename,
                    isSmallIcon = isSmallIcon,
                    isPreferred = isPreferred,
                )
            } else {
                existing.copy(
                    isSmallIcon = existing.isSmallIcon || isSmallIcon,
                    isPreferred = existing.isPreferred || isPreferred,
                )
            }
        }
    }

    private fun fetchCommonsImageInfo(filenames: List<String>): Map<String, CommonsImageInfo> {
        val distinctTitles = filenames
            .map { toFileTitle(it) }
            .distinct()
            .take(MAX_IMAGEINFO_TITLES)
        if (distinctTitles.isEmpty()) return emptyMap()

        val encodedTitles = URLEncoder.encode(distinctTitles.joinToString("|"), "UTF-8")
        val infoUrl =
            "https://commons.wikimedia.org/w/api.php?action=query" +
                "&titles=$encodedTitles&prop=imageinfo&iiprop=size|url" +
                "&iiurlwidth=$TARGET_LOGO_WIDTH_PX&format=json"
        val bytes = http.getBytes(infoUrl) ?: return emptyMap()

        return try {
            val root = JSONObject(bytes.toString(Charsets.UTF_8))
            val query = root.optJSONObject("query") ?: return emptyMap()

            val normalizedFromByTo = mutableMapOf<String, MutableList<String>>()
            val normalizedArray = query.optJSONArray("normalized")
            if (normalizedArray != null) {
                for (i in 0 until normalizedArray.length()) {
                    val norm = normalizedArray.optJSONObject(i) ?: continue
                    val from = norm.optNonNullString("from")
                    val to = norm.optNonNullString("to")
                    if (from.isNotEmpty() && to.isNotEmpty()) {
                        normalizedFromByTo
                            .getOrPut(normalizeCommonsTitle(to)) { mutableListOf() }
                            .add(normalizeCommonsTitle(from))
                    }
                }
            }

            val pages = query.optJSONObject("pages") ?: return emptyMap()
            val result = mutableMapOf<String, CommonsImageInfo>()
            val keys = pages.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val page = pages.optJSONObject(key) ?: continue
                if (page.has("missing")) continue
                val title = page.optNonNullString("title").trim()
                if (title.isEmpty()) continue
                val imageInfoArray = page.optJSONArray("imageinfo") ?: continue
                val imageInfo = imageInfoArray.optJSONObject(0) ?: continue

                val width = imageInfo.optInt("width", 0)
                val height = imageInfo.optInt("height", 0)
                val thumbUrl = imageInfo.optNonNullString("thumburl").trim().takeIf { it.isNotEmpty() }
                val url = imageInfo.optNonNullString("url").trim().takeIf { it.isNotEmpty() }

                val info = CommonsImageInfo(
                    width = width,
                    height = height,
                    thumbUrl = thumbUrl,
                    url = url,
                )
                val normTitle = normalizeCommonsTitle(title)
                result[normTitle] = info
                normalizedFromByTo[normTitle]?.forEach { fromNorm ->
                    result[fromNorm] = info
                }
            }
            result
        } catch (_: JSONException) {
            emptyMap()
        }
    }

    private fun scoreImageCandidate(
        claim: LogoClaim,
        info: CommonsImageInfo?,
    ): ScoredImageCandidate {
        val aspectRatio = if (info != null) computeAspectRatio(info.width, info.height) else null
        var score = 0
        if (claim.isSmallIcon) {
            score += 60
        }
        if (claim.isPreferred) {
            score += 10
        }
        score += squarenessScore(aspectRatio)
        score += filenameHintScore(claim.filename)

        return ScoredImageCandidate(
            filename = claim.filename,
            imageUrl = resolveDownloadUrl(claim.filename, info),
            score = score,
            aspectRatio = aspectRatio,
            isSmallIcon = claim.isSmallIcon,
        )
    }

    private fun searchCommonsSquareIcons(carrierName: String): List<ScoredImageCandidate> {
        val srsearch = "\"$carrierName\" (icon OR symbol OR logo)"
        val encodedSearch = URLEncoder.encode(srsearch, "UTF-8")
        val searchUrl =
            "https://commons.wikimedia.org/w/api.php?action=query&list=search" +
                "&srnamespace=6&srsearch=$encodedSearch&srlimit=$COMMONS_SEARCH_LIMIT&format=json"
        val bytes = http.getBytes(searchUrl) ?: return emptyList()
        val titles = try {
            val root = JSONObject(bytes.toString(Charsets.UTF_8))
            val query = root.optJSONObject("query") ?: return emptyList()
            val searchArray = query.optJSONArray("search") ?: return emptyList()
            val found = mutableListOf<String>()
            for (i in 0 until searchArray.length()) {
                val item = searchArray.optJSONObject(i) ?: continue
                val title = item.optNonNullString("title").trim()
                if (title.isNotEmpty() && matchesCarrierToken(title, carrierName)) {
                    found.add(title)
                }
            }
            found
        } catch (_: JSONException) {
            return emptyList()
        }
        if (titles.isEmpty()) return emptyList()

        val infoByTitle = fetchCommonsImageInfo(titles)
        val accepted = mutableListOf<ScoredImageCandidate>()
        for (title in titles) {
            val info = infoByTitle[normalizeCommonsTitle(title)] ?: continue
            val aspectRatio = computeAspectRatio(info.width, info.height) ?: continue
            if (aspectRatio > MAX_COMMONS_ICON_ASPECT_RATIO) continue

            val score = COMMONS_SEARCH_BASE_SCORE +
                squarenessScore(aspectRatio) +
                filenameHintScore(title)
            accepted.add(
                ScoredImageCandidate(
                    filename = title,
                    imageUrl = resolveDownloadUrl(title, info),
                    score = score,
                    aspectRatio = aspectRatio,
                    isSmallIcon = true,
                ),
            )
        }
        return accepted
    }

    private fun matchesCarrierToken(
        text: String,
        carrierName: String,
        isFileTitle: Boolean = true,
    ): Boolean {
        val normalizedBase = if (isFileTitle) {
            stripFilePrefix(text).substringBeforeLast('.')
        } else {
            text
        }
        val brand = nameWords(carrierName).joinToString("")
        if (brand.isEmpty()) return false
        val words = nameWords(normalizedBase).toList()
        if (brand.length == 1) return words.singleOrNull() == brand

        // Assemble complete words to handle spellings such as T-Mobile and TMobile.
        return words.indices.any { start ->
            var offset = 0
            for (index in start until words.size) {
                val word = words[index]
                if (!brand.startsWith(word, offset)) break
                offset += word.length
                if (offset == brand.length) return@any true
            }
            false
        }
    }

    private fun nameWords(value: String): Sequence<String> =
        NAME_WORDS.findAll(Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase())
            .map { it.value }

    private fun computeAspectRatio(width: Int, height: Int): Float? {
        if (width <= 0 || height <= 0) return null
        return max(width, height).toFloat() / min(width, height).toFloat()
    }

    private fun squarenessScore(aspectRatio: Float?): Int {
        if (aspectRatio == null) return 0
        return when {
            aspectRatio <= 1.25f -> 80
            aspectRatio <= 1.50f -> 45
            aspectRatio <= 1.80f -> 10
            else -> -(aspectRatio * 20f).toInt()
        }
    }

    private fun filenameHintScore(filename: String): Int {
        val lower = stripFilePrefix(filename).lowercase()
        val positiveSanitized = lower
            .replace("wordmark", " ")
            .replace("trademark", " ")
            .replace("watermark", " ")
        var score = 0
        if (POSITIVE_FILENAME_HINTS.any { positiveSanitized.contains(it) }) {
            score += 20
        }
        if (NEGATIVE_FILENAME_HINTS.any { lower.contains(it) }) {
            score -= 15
        }
        return score
    }

    private fun resolveDownloadUrl(filename: String, info: CommonsImageInfo?): String {
        val thumbUrl = info?.thumbUrl
        if (!thumbUrl.isNullOrEmpty()) {
            return thumbUrl
        }
        val rawUrl = info?.url
        if (!rawUrl.isNullOrEmpty() && isRasterImageUrl(rawUrl, filename)) {
            return rawUrl
        }
        return buildCommonsFilePathUrl(filename)
    }

    private fun isRasterImageUrl(url: String, filename: String): Boolean {
        val urlPath = url.substringBefore('?').lowercase()
        val cleanFilename = filename.trim().lowercase()
        return !urlPath.endsWith(".svg") && !cleanFilename.endsWith(".svg")
    }

    private fun toFileTitle(filename: String): String {
        val bare = stripFilePrefix(filename).trim()
        return "File:$bare"
    }

    private fun stripFilePrefix(title: String): String {
        val trimmed = title.trim()
        return if (trimmed.startsWith("File:", ignoreCase = true)) {
            trimmed.substring(5)
        } else {
            trimmed
        }
    }

    private fun normalizeCommonsTitle(title: String): String =
        stripFilePrefix(title)
            .replace('_', ' ')
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .lowercase()

    private fun buildCommonsFilePathUrl(filename: String): String {
        val cleanName = stripFilePrefix(filename).replace(' ', '_')
        val encodedFile = URLEncoder.encode(cleanName, "UTF-8")
            .replace("+", "%20")
        return "https://commons.wikimedia.org/wiki/Special:FilePath/$encodedFile?width=$TARGET_LOGO_WIDTH_PX"
    }

    private fun JSONObject.optNonNullString(key: String): String =
        if (isNull(key)) "" else optString(key, "")

    private data class ScoredCandidate(
        val qid: String,
        val score: Int,
    )

    private data class LogoClaim(
        val filename: String,
        val isSmallIcon: Boolean,
        val isPreferred: Boolean,
    )

    private data class CommonsImageInfo(
        val width: Int,
        val height: Int,
        val thumbUrl: String?,
        val url: String?,
    )

    private data class ScoredImageCandidate(
        val filename: String,
        val imageUrl: String,
        val score: Int,
        val aspectRatio: Float?,
        val isSmallIcon: Boolean,
    )

    private data class ItunesAppCandidate(
        val imageUrl: String,
        val score: Int,
    )

    companion object {
        private const val TAG = "AndroidAppbuild"
        private const val SEARCH_LIMIT = 8
        private const val ITUNES_SEARCH_LIMIT = 8
        private const val MAX_CANDIDATE_ATTEMPTS = 3
        private const val TARGET_LOGO_WIDTH_PX = 360
        private const val MAX_SOURCE_LOGO_PIXELS = 4096L * 4096
        private const val MAX_IMAGEINFO_TITLES = 50
        private const val COMMONS_SEARCH_LIMIT = 5
        private const val COMMONS_SEARCH_BASE_SCORE = 95
        private const val MAX_ACCEPTABLE_ASPECT_RATIO = 1.45f
        private const val MAX_COMMONS_ICON_ASPECT_RATIO = 1.35f

        private const val PROPERTY_SMALL_LOGO = "P8972"
        private const val PROPERTY_LOGO = "P154"

        private val ITUNES_ANCILLARY_KEYWORDS = listOf(
            "tv",
            "kids",
            "sign",
            "business",
            "smart home",
            "activearmor",
            "wallpaper",
            "ringtone",
            "speed test",
            "store locator",
            "prepaid",
        )

        private val POSITIVE_FILENAME_HINTS = listOf(
            "icon",
            "symbol",
            "square",
            "emblem",
            "mark",
            "app",
        )

        private val NEGATIVE_FILENAME_HINTS = listOf(
            "wordmark",
            "horizontal",
            "wide",
            "banner",
            "logotype",
        )

        private val NAME_WORDS = Regex("[\\p{L}\\p{N}\\p{M}]+")
        private val COUNTRY_ISO_REGEX = Regex("^[a-zA-Z]{2}$")
        private val WHITESPACE_REGEX = Regex("\\s+")

        private val TELECOM_KEYWORDS = listOf(
            "telecommunications",
            "telecom",
            "mobile network",
            "mobile phone",
            "wireless",
            "cellular",
            "carrier",
            "network operator",
            "mvno",
            "telephony",
            "mobile virtual",
        )

        private val SECONDARY_KEYWORDS = listOf(
            "company",
            "corporation",
            "subsidiary",
            "brand",
            "isp",
            "broadband",
            "communications",
        )

        private val ACCEPTANCE_SECONDARY_KEYWORDS = listOf(
            "company",
            "brand",
            "communications",
        )

        private val NEGATIVE_PHRASES = listOf(
            "mint (plant)",
        )

        private val NEGATIVE_WORD_REGEX = Regex(
            "\\b(fruit|fruits|citrus|color|colors|colour|colours|number|numbers|" +
                "integer|river|planet|film|album|song|plant|plants|herb|herbs)\\b",
        )

        private val UK_WORD_REGEX = Regex("\\buk\\b")

        private val COUNTRY_TERMS = mapOf(
            "us" to listOf("american", "united states", "u.s."),
            "de" to listOf("german", "germany"),
            "jp" to listOf("japanese", "japan"),
            "gb" to listOf("british", "united kingdom", "u.k.", "uk"),
            "uk" to listOf("british", "united kingdom", "u.k.", "uk"),
            "ch" to listOf("swiss", "switzerland"),
            "au" to listOf("australian", "australia"),
            "fr" to listOf("french", "france"),
            "ca" to listOf("canadian", "canada"),
            "it" to listOf("italian", "italy"),
            "es" to listOf("spanish", "spain"),
            "br" to listOf("brazilian", "brazil"),
            "kr" to listOf("south korean", "korean", "korea"),
            "sg" to listOf("singaporean", "singapore"),
            "in" to listOf("indian", "india"),
            "nl" to listOf("dutch", "netherlands"),
            "se" to listOf("swedish", "sweden"),
            "no" to listOf("norwegian", "norway"),
            "mx" to listOf("mexican", "mexico"),
            "pl" to listOf("polish", "poland"),
            "ie" to listOf("irish", "ireland"),
            "nz" to listOf("new zealand"),
            "at" to listOf("austrian", "austria"),
            "be" to listOf("belgian", "belgium"),
        )
    }
}
