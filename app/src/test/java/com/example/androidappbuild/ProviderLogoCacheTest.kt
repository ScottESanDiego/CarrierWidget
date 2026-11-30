package com.example.androidappbuild

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.logo.LogoSource
import com.example.androidappbuild.logo.ProviderLogoCache
import com.example.androidappbuild.logo.ProviderLogoCatalog
import com.example.androidappbuild.logo.ProviderLogoRenderer
import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.network.CellularRegistration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.Properties
import kotlin.math.abs

/**
 * Tests dynamic brand resolution, translucent bitmap generation, market keying,
 * TTL stale-while-revalidate semantics, and persistent disk LRU caching.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProviderLogoCacheTest {
    private lateinit var context: Context
    private lateinit var cache: ProviderLogoCache

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cache = ProviderLogoCache(context)
        cache.clearCache()
    }

    @Test
    fun `resolves known and arbitrary provider specs deterministically`() {
        val tmobile = ProviderLogoCatalog.resolveBrandSpec("T-Mobile")
        assertEquals("tmobile", tmobile.cacheKey)
        assertEquals("TM", tmobile.monogram)
        assertEquals("mintmobile", ProviderLogoCatalog.resolveBrandSpec("Mint Mobile").cacheKey)
        assertEquals("日本通信", ProviderLogoCatalog.resolveBrandSpec("日本通信").cacheKey)

        val custom1 = ProviderLogoCatalog.resolveBrandSpec("Acme Wireless")
        val custom2 = ProviderLogoCatalog.resolveBrandSpec("Acme Wireless")
        val other = ProviderLogoCatalog.resolveBrandSpec("NorthStar Cellular")
        assertEquals(custom1, custom2)
        assertEquals("AW", custom1.monogram)
        assertNotEquals(custom1.cacheKey, other.cacheKey)
    }

    @Test
    fun `uses neutral artwork for unknown registration and keeps a reported carrier logo`() {
        val noService = cache.getImmediate(CarrierIdentity.noService())
        val unknown = cache.getImmediate(CarrierIdentity.unknownService())
        val reported = cache.getImmediate(
            CarrierIdentity(
                displayName = "Reported Carrier",
                hasCellularService = false,
                registration = CellularRegistration.UNKNOWN,
            ),
        )

        assertNotEquals(noService.cacheKey, unknown.cacheKey)
        assertFalse(unknown.needsRemoteRefresh)
        assertNotEquals(unknown.cacheKey, reported.cacheKey)
        assertTrue(reported.needsRemoteRefresh)
    }

    @Test
    fun `stores disk cache under filesDir provider_logos and generates translucent procedural logo`() {
        val expectedDir = File(context.filesDir, "provider_logos")
        val first = cache.getOrGenerate("T-Mobile")

        assertFalse(first.fromCache)
        assertEquals(LogoSource.PROCEDURAL, first.source)
        assertTrue(first.needsRemoteRefresh)
        assertTrue(first.diskFile.exists())
        assertEquals(expectedDir, first.diskFile.parentFile)
        assertFalse(first.diskFile.absolutePath.startsWith(context.cacheDir.absolutePath))
        assertTrue(metaFileFor(first.diskFile).exists())
        assertEquals(Bitmap.Config.ARGB_8888, first.bitmap.config)
        assertEquals(360, first.bitmap.width)
        assertEquals(360, first.bitmap.height)
        assertTrue(first.cacheKey.endsWith("_360x360_a72_v6"))

        // Corner pixels outside the centered emblem must remain completely transparent.
        assertEquals(0, Color.alpha(first.bitmap.getPixel(0, 0)))
        assertTrue(
            "Expected translucent pixels (alpha in 1..80) in generated provider logo",
            hasTranslucentPixels(first.bitmap),
        )

        // Normalized variant ("TMobile") should hit the cached T-Mobile logo and still request remote refresh.
        val second = cache.getOrGenerate("TMobile")
        assertTrue(second.fromCache)
        assertEquals(LogoSource.PROCEDURAL, second.source)
        assertTrue(second.needsRemoteRefresh)
        assertEquals(first.cacheKey, second.cacheKey)

        // Switching providers should generate a distinct logo and cache it as well.
        val verizonFirst = cache.getOrGenerate("Verizon")
        assertFalse(verizonFirst.fromCache)
        assertNotEquals(first.cacheKey, verizonFirst.cacheKey)

        val verizonSecond = cache.getOrGenerate("Verizon")
        assertTrue(verizonSecond.fromCache)

        cache.clearCache()
        assertFalse(first.diskFile.exists())
        assertFalse(metaFileFor(first.diskFile).exists())
        val afterClear = cache.getOrGenerate("T-Mobile")
        assertFalse(afterClear.fromCache)
    }

    @Test
    fun `logo key separates markets and shares a brand across network codes in the same market`() {
        val telekomDe = CarrierIdentity(
            displayName = "T-Mobile",
            mcc = "262",
            mnc = "01",
            countryIso = "de",
        )
        val tmobileUs = CarrierIdentity(
            displayName = "T-Mobile",
            mcc = "310",
            mnc = "260",
            countryIso = "us",
        )

        val deResult = cache.getImmediate(telekomDe)
        val usResult = cache.getImmediate(tmobileUs)

        assertFalse(deResult.fromCache)
        assertFalse(usResult.fromCache)
        assertNotEquals(deResult.cacheKey, usResult.cacheKey)
        assertNotEquals(deResult.diskFile, usResult.diskFile)
        assertTrue(deResult.cacheKey.startsWith("mcc262_"))
        assertTrue(usResult.cacheKey.startsWith("mcc310_"))
        assertTrue(cache.getImmediate(telekomDe).fromCache)
        val otherNetwork = cache.getImmediate(tmobileUs.copy(mnc = "240"))
        assertTrue(otherNetwork.fromCache)
        assertEquals(usResult.cacheKey, otherNetwork.cacheKey)
        assertFalse(bitmapsDiffer(usResult.bitmap, otherNetwork.bitmap))
    }

    @Test
    fun `ignores artwork cached under the old per-network key`() {
        val mint = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val poisoned = cache.storeRemoteLogo(CarrierIdentity("Mint Mobile"), mint, "https://example.com/mint.png")
        val oldTmobileKey = File(poisoned.diskFile.parentFile, "mcc310240_tmobile_360x360_a72_v5.png")
        poisoned.diskFile.copyTo(oldTmobileKey)

        val tmobile = CarrierIdentity("T-Mobile", mcc = "310", mnc = "240")
        val first = cache.getImmediate(tmobile)
        val afterHandoff = cache.getImmediate(tmobile.copy(mnc = "260"))

        assertEquals(LogoSource.PROCEDURAL, first.source)
        assertFalse(first.fromCache)
        assertEquals(first.cacheKey, afterHandoff.cacheKey)
        assertFalse(bitmapsDiffer(first.bitmap, afterHandoff.bitmap))
        assertTrue(bitmapsDiffer(first.bitmap, poisoned.bitmap))
    }

    @Test
    fun `storeRemoteLogo converts opaque bitmap to translucent overlay and enforces 30 day TTL`() {
        var nowMs = 1_700_000_000_000L
        val timedCache = ProviderLogoCache(context, clock = { nowMs })
        val carrier = CarrierIdentity(displayName = "Orange", mcc = "208", mnc = "01", countryIso = "fr")
        val remoteUrl = "https://commons.wikimedia.org/wiki/Special:FilePath/Orange_logo.svg?width=360"

        val opaqueSource = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xFFFF7900.toInt())
        }

        val stored = timedCache.storeRemoteLogo(carrier, opaqueSource, remoteUrl)
        assertEquals(LogoSource.REMOTE, stored.source)
        assertFalse(stored.needsRemoteRefresh)
        assertEquals(remoteUrl, stored.sourceUrl)
        assertEquals(360, stored.bitmap.width)
        assertEquals(360, stored.bitmap.height)
        assertTrue(stored.cacheKey.endsWith("_360x360_a72_v6"))
        assertEquals(0, Color.alpha(stored.bitmap.getPixel(0, 0)))
        assertTrue(
            "Expected center of scaled opaque remote logo to become translucent (alpha in 1..80)",
            Color.alpha(stored.bitmap.getPixel(stored.bitmap.width / 2, stored.bitmap.height / 2)) in 1..80,
        )

        // +29 days: still fresh
        nowMs += 29L * DAY_MS
        val at29Days = timedCache.getImmediate(carrier)
        assertTrue(at29Days.fromCache)
        assertEquals(LogoSource.REMOTE, at29Days.source)
        assertFalse(at29Days.needsRemoteRefresh)
        assertEquals(remoteUrl, at29Days.sourceUrl)

        // +31 days total: stale-while-revalidate returns cached remote bitmap immediately but flags refresh
        nowMs += 2L * DAY_MS
        val at31Days = timedCache.getImmediate(carrier)
        assertTrue(at31Days.fromCache)
        assertEquals(LogoSource.REMOTE, at31Days.source)
        assertTrue(at31Days.needsRemoteRefresh)
        assertEquals(remoteUrl, at31Days.sourceUrl)
    }

    @Test
    fun `failed first artwork write does not record success or a negative entry`() {
        val carrier = CarrierIdentity("First Write Carrier")
        val cacheKey = cache.cacheKeyFor(carrier)
        val diskFile = File(context.filesDir, "provider_logos/$cacheKey.png")
        assertTrue(diskFile.mkdirs())
        val source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            assertThrows(IOException::class.java) {
                cache.storeRemoteLogo(carrier, source, "https://example.test/first.png")
            }
            assertThrows(IOException::class.java) { cache.markRemoteNotFound(carrier) }
            assertFalse(metaFileFor(diskFile).exists())
            assertTrue(cache.needsRemoteRefresh(cacheKey))
        } finally {
            source.recycle()
            diskFile.delete()
        }
    }

    @Test
    fun `failed image replacement preserves the previous pixels and original expiry`() {
        var nowMs = 1_700_000_000_000L
        val timedCache = ProviderLogoCache(context, clock = { nowMs })
        val carrier = CarrierIdentity("Replacement Carrier")
        val oldUrl = "https://example.test/old.png"
        val old = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val replacement = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        try {
            val original = timedCache.storeRemoteLogo(carrier, old, oldUrl)
            val originalPixels = original.diskFile.readBytes()
            val sidecar = metaFileFor(original.diskFile)
            val originalMetadata = sidecar.readBytes()
            val temporaryPath = File(original.diskFile.parentFile, "${original.diskFile.name}.tmp")
            assertTrue(temporaryPath.mkdir())
            nowMs = original.expiresAtMs

            assertThrows(IOException::class.java) {
                timedCache.storeRemoteLogo(carrier, replacement, "https://example.test/replacement.png")
            }

            assertTrue(originalPixels.contentEquals(original.diskFile.readBytes()))
            assertTrue(originalMetadata.contentEquals(sidecar.readBytes()))
            assertTrue(timedCache.needsRemoteRefresh(original.cacheKey))
            val retained = timedCache.getImmediate(carrier)
            assertEquals(oldUrl, retained.sourceUrl)
            assertEquals(original.expiresAtMs, retained.expiresAtMs)
            assertTrue(retained.needsRemoteRefresh)
        } finally {
            old.recycle()
            replacement.recycle()
        }
    }

    @Test
    fun `a failure staging metadata does not replace the committed artwork pair`() {
        var nowMs = 1_700_000_000_000L
        val timedCache = ProviderLogoCache(context, clock = { nowMs })
        val carrier = CarrierIdentity("Metadata Write Carrier")
        val source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val replacement = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        try {
            val oldUrl = "https://example.test/old.png"
            val original = timedCache.storeRemoteLogo(carrier, source, oldUrl)
            val originalPixels = original.diskFile.readBytes()
            val sidecar = metaFileFor(original.diskFile)
            val originalMetadata = sidecar.readBytes()
            assertTrue(File(sidecar.parentFile, "${sidecar.name}.tmp").mkdir())
            nowMs = original.expiresAtMs

            assertThrows(IOException::class.java) {
                timedCache.storeRemoteLogo(carrier, replacement, "https://example.test/replacement.png")
            }

            assertTrue(originalPixels.contentEquals(original.diskFile.readBytes()))
            assertTrue(originalMetadata.contentEquals(sidecar.readBytes()))
            assertEquals(original.artworkRevision, timedCache.artworkRevision(original.cacheKey))
            assertTrue(timedCache.needsRemoteRefresh(original.cacheKey))
        } finally {
            source.recycle()
            replacement.recycle()
        }
    }

    @Test
    fun `legacy metadata is accepted until a PNG replacement is newer than its sidecar`() {
        val carrier = CarrierIdentity("Legacy Sidecar Carrier")
        val source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val replacement = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        try {
            val original = cache.storeRemoteLogo(carrier, source, "https://example.test/old.png")
            val sidecar = metaFileFor(original.diskFile)
            val legacy = Properties().apply { sidecar.inputStream().use { load(it) } }
            legacy.remove("pngStamp")
            sidecar.outputStream().use { legacy.store(it, null) }
            Files.setLastModifiedTime(original.diskFile.toPath(), FileTime.fromMillis(10_000))
            Files.setLastModifiedTime(sidecar.toPath(), FileTime.fromMillis(20_000))

            assertFalse(cache.needsRemoteRefresh(original.cacheKey))

            original.diskFile.outputStream().use { assertTrue(replacement.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            Files.setLastModifiedTime(original.diskFile.toPath(), FileTime.fromMillis(30_000))

            assertTrue(cache.needsRemoteRefresh(original.cacheKey))
            val recovered = cache.getImmediate(carrier)
            assertEquals(Color.BLUE, recovered.bitmap.getPixel(32, 32))
            assertEquals(null, recovered.sourceUrl)
            assertTrue(recovered.needsRemoteRefresh)
        } finally {
            source.recycle()
            replacement.recycle()
        }
    }

    @Test
    fun `storeRemoteLogo applies translucent squircle mask to full-bleed opaque 512x512 icon`() {
        val carrier = CarrierIdentity(displayName = "T-Mobile", mcc = "310", mnc = "260", countryIso = "us")
        val remoteUrl = "https://is1-ssl.mzstatic.com/image/thumb/Purple/512x512bb.jpg"
        val fullBleedOpaque = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xFFE20074.toInt())
        }

        val stored = cache.storeRemoteLogo(carrier, fullBleedOpaque, remoteUrl)
        assertEquals(360, stored.bitmap.width)
        assertEquals(360, stored.bitmap.height)
        assertTrue(stored.cacheKey.endsWith("_360x360_a72_v6"))

        // Corner of full-bleed 360x360 destRect is clipped out by the 22% squircle round-rect mask.
        assertEquals(0, Color.alpha(stored.bitmap.getPixel(0, 0)))
        assertEquals(0, Color.alpha(stored.bitmap.getPixel(1, 1)))

        // Mid-edge pixels reach the full 360x360 bounds (100% fill) with translucent alpha (~72).
        val topMidAlpha = Color.alpha(stored.bitmap.getPixel(180, 2))
        val leftMidAlpha = Color.alpha(stored.bitmap.getPixel(2, 180))
        assertTrue("Expected translucent top-edge alpha in 1..80, got $topMidAlpha", topMidAlpha in 1..80)
        assertTrue("Expected translucent left-edge alpha in 1..80, got $leftMidAlpha", leftMidAlpha in 1..80)

        // Center of the icon is drawn with translucent alpha (~28%, alpha = 72).
        val centerAlpha = Color.alpha(stored.bitmap.getPixel(180, 180))
        assertTrue("Expected translucent center alpha in 1..80, got $centerAlpha", centerAlpha in 1..80)
    }

    @Test
    fun `markRemoteNotFound caches negative lookup for 24 hours`() {
        var nowMs = 1_700_000_000_000L
        val timedCache = ProviderLogoCache(context, clock = { nowMs })
        val carrier = CarrierIdentity(displayName = "Local MVNO", mcc = "310", mnc = "999", countryIso = "us")

        timedCache.markRemoteNotFound(carrier)
        val immediate = timedCache.getImmediate(carrier)
        assertTrue(immediate.fromCache)
        assertEquals(LogoSource.PROCEDURAL_NOT_FOUND, immediate.source)
        assertFalse(immediate.needsRemoteRefresh)

        // +23 hours: still within negative cache TTL
        nowMs += 23L * HOUR_MS
        val at23Hours = timedCache.getImmediate(carrier)
        assertEquals(LogoSource.PROCEDURAL_NOT_FOUND, at23Hours.source)
        assertFalse(at23Hours.needsRemoteRefresh)

        // +25 hours total: negative TTL expired
        nowMs += 2L * HOUR_MS
        val at25Hours = timedCache.getImmediate(carrier)
        assertEquals(LogoSource.PROCEDURAL_NOT_FOUND, at25Hours.source)
        assertTrue(at25Hours.needsRemoteRefresh)
    }

    @Test
    fun `disk LRU evicts least recently accessed png and meta pairs when exceeding maxDiskEntries`() {
        var nowMs = 1_000_000L
        val lruCache = ProviderLogoCache(
            context = context,
            clock = { nowMs },
            maxDiskEntries = 3,
        )

        val alpha = CarrierIdentity("Alpha")
        val bravo = CarrierIdentity("Bravo")
        val charlie = CarrierIdentity("Charlie")
        val delta = CarrierIdentity("Delta")

        val alphaRes = lruCache.getImmediate(alpha)
        nowMs += 1_000L
        val bravoRes = lruCache.getImmediate(bravo)
        nowMs += 1_000L
        val charlieRes = lruCache.getImmediate(charlie)

        // Touch Alpha so Bravo becomes the least recently accessed entry.
        nowMs += 1_000L
        val touchedAlpha = lruCache.getImmediate(alpha)
        assertTrue(touchedAlpha.fromCache)

        // Inserting Delta should evict Bravo (.png + .meta) while retaining Alpha, Charlie, Delta.
        nowMs += 1_000L
        val deltaRes = lruCache.getImmediate(delta)

        assertFalse(bravoRes.diskFile.exists())
        assertFalse(metaFileFor(bravoRes.diskFile).exists())

        assertTrue(alphaRes.diskFile.exists())
        assertTrue(metaFileFor(alphaRes.diskFile).exists())
        assertTrue(charlieRes.diskFile.exists())
        assertTrue(metaFileFor(charlieRes.diskFile).exists())
        assertTrue(deltaRes.diskFile.exists())
        assertTrue(metaFileFor(deltaRes.diskFile).exists())

        val stats = lruCache.getStats()
        assertEquals(3, stats.entryCount)
        assertEquals(3, stats.maxEntries)
    }

    @Test
    fun `expiry checks and frequent cache hits do not write cache metadata`() {
        var now = 1_000L
        val timedCache = ProviderLogoCache(context, clock = { now })
        val carrier = CarrierIdentity("Carrier One")
        timedCache.markRemoteNotFound(carrier)
        val cached = timedCache.getImmediate(carrier)
        val sidecar = metaFileFor(cached.diskFile)
        fun lastAccessed() = sidecar.inputStream().use {
            Properties().apply { load(it) }.getProperty("lastAccessedAtMs").toLong()
        }

        now += 60_000L
        assertFalse(timedCache.needsRemoteRefresh(cached.cacheKey))
        timedCache.getImmediate(carrier)
        timedCache.getImmediate(carrier, grayscale = true)
        assertEquals(1_000L, lastAccessed())

        now += HOUR_MS
        assertFalse(timedCache.needsRemoteRefresh(cached.cacheKey))
        assertEquals(1_000L, lastAccessed())
        timedCache.getImmediate(carrier, grayscale = true)
        assertEquals(now, lastAccessed())
    }

    @Test
    fun `clearing the cache invalidates writes from an already running download`() {
        val carrier = CarrierIdentity("Carrier One")
        val oldGeneration = cache.cacheGeneration()
        cache.clearCache()

        assertFalse(cache.applyIfCurrent(oldGeneration) { cache.markRemoteNotFound(carrier) })
        assertEquals(0, cache.getStats().entryCount)
        assertTrue(cache.applyIfCurrent(cache.cacheGeneration()) { cache.markRemoteNotFound(carrier) })
        assertEquals(1, cache.getStats().entryCount)
    }

    @Test
    fun `negative refresh retains earlier official artwork and retries after fallback TTL`() {
        var now = 1_000L
        val timedCache = ProviderLogoCache(context, clock = { now }, remoteTtlMs = 100L, fallbackTtlMs = 10L)
        val carrier = CarrierIdentity("Carrier One")
        val raw = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        raw.eraseColor(Color.RED)
        val remote = timedCache.storeRemoteLogo(carrier, raw, "https://example.test/logo.png")
        now += 100L
        assertTrue(timedCache.needsRemoteRefresh(remote.cacheKey))
        timedCache.markRemoteNotFound(carrier)
        val retained = timedCache.getImmediate(carrier)

        assertEquals(LogoSource.REMOTE, retained.source)
        assertEquals(remote.sourceUrl, retained.sourceUrl)
        assertEquals(remote.artworkRevision, retained.artworkRevision)
        assertFalse(bitmapsDiffer(remote.bitmap, retained.bitmap))
        assertFalse(retained.needsRemoteRefresh)
        now += 10L
        assertTrue(timedCache.needsRemoteRefresh(remote.cacheKey))
    }

    @Test
    fun `getStats and clearCache report accurate disk usage and wipe entries`() {
        val emptyStats = cache.getStats()
        assertEquals(0, emptyStats.entryCount)
        assertEquals(0L, emptyStats.totalBytes)

        cache.getImmediate(CarrierIdentity("Verizon"))
        cache.getImmediate(CarrierIdentity("AT&T"))

        val populatedStats = cache.getStats()
        assertEquals(2, populatedStats.entryCount)
        assertTrue(populatedStats.totalBytes > 0L)
        assertEquals(ProviderLogoCache.DEFAULT_MAX_DISK_ENTRIES, populatedStats.maxEntries)
        assertEquals(ProviderLogoCache.DEFAULT_MAX_DISK_BYTES, populatedStats.maxBytes)

        cache.clearCache()
        val clearedStats = cache.getStats()
        assertEquals(0, clearedStats.entryCount)
        assertEquals(0L, clearedStats.totalBytes)
    }

    @Test
    fun `no service and airplane mode render distinct translucent status icons without remote refresh`() {
        val noServiceCarrier = CarrierIdentity(
            displayName = "No Service",
            hasCellularService = false,
        )
        val airplaneCarrier = CarrierIdentity(
            displayName = "Airplane Mode",
            hasCellularService = false,
            isAirplaneMode = true,
        )

        val noServiceResult = cache.getImmediate(noServiceCarrier)
        assertFalse(noServiceResult.fromCache)
        assertEquals(LogoSource.PROCEDURAL, noServiceResult.source)
        assertTrue(noServiceResult.cacheKey.contains("status_no_service"))
        assertFalse(noServiceResult.needsRemoteRefresh)
        assertEquals(0, Color.alpha(noServiceResult.bitmap.getPixel(0, 0)))
        assertTrue(
            "Expected translucent pixels in no-service status icon",
            hasTranslucentPixels(noServiceResult.bitmap),
        )

        val noServiceCached = cache.getImmediate(noServiceCarrier)
        assertTrue(noServiceCached.fromCache)
        assertFalse(noServiceCached.needsRemoteRefresh)

        val airplaneResult = cache.getImmediate(airplaneCarrier)
        assertFalse(airplaneResult.fromCache)
        assertEquals(LogoSource.PROCEDURAL, airplaneResult.source)
        assertTrue(airplaneResult.cacheKey.contains("status_airplane_mode"))
        assertFalse(airplaneResult.needsRemoteRefresh)
        assertEquals(0, Color.alpha(airplaneResult.bitmap.getPixel(0, 0)))
        assertTrue(
            "Expected translucent pixels in airplane-mode status icon",
            hasTranslucentPixels(airplaneResult.bitmap),
        )

        val airplaneCached = cache.getImmediate(airplaneCarrier)
        assertTrue(airplaneCached.fromCache)
        assertFalse(airplaneCached.needsRemoteRefresh)

        assertTrue(
            "Expected airplane-mode and no-service status icons to have distinct pixels",
            bitmapsDiffer(noServiceResult.bitmap, airplaneResult.bitmap),
        )
    }

    @Test
    fun `getImmediate with grayscale returns translucent greyscale bitmap without altering color cache`() {
        val carrier = CarrierIdentity(displayName = "T-Mobile", mcc = "310", mnc = "260", countryIso = "us")

        val grayResult = cache.getImmediate(carrier, grayscale = true)
        assertFalse(grayResult.fromCache)
        assertEquals(0, Color.alpha(grayResult.bitmap.getPixel(0, 0)))

        var nonTransparentGrayPixels = 0
        for (y in 0 until grayResult.bitmap.height step 2) {
            for (x in 0 until grayResult.bitmap.width step 2) {
                val px = grayResult.bitmap.getPixel(x, y)
                val alpha = Color.alpha(px)
                assertTrue("Expected translucent alpha <= 72, got $alpha", alpha <= 72)
                if (alpha > 0) {
                    nonTransparentGrayPixels++
                    val r = Color.red(px)
                    val g = Color.green(px)
                    val b = Color.blue(px)
                    assertTrue(
                        "Expected greyscale pixel at ($x,$y), got rgb=($r,$g,$b)",
                        abs(r - g) <= 1 && abs(g - b) <= 1 && abs(r - b) <= 1,
                    )
                }
            }
        }
        assertTrue("Expected non-transparent greyscale pixels in rendered logo", nonTransparentGrayPixels > 0)

        // Subsequent grayscale call hits L1 cache directly.
        val grayCached = cache.getImmediate(carrier, grayscale = true)
        assertTrue(grayCached.fromCache)
        assertEquals(grayResult.cacheKey, grayCached.cacheKey)

        // Color version stays intact in cache and shares the single canonical disk entry.
        val colorResult = cache.getImmediate(carrier, grayscale = false)
        assertTrue(colorResult.fromCache)
        assertEquals(grayResult.cacheKey, colorResult.cacheKey)
        assertEquals(grayResult.diskFile, colorResult.diskFile)
        assertEquals(1, cache.getStats().entryCount)

        var foundChromaticPixel = false
        for (y in 0 until colorResult.bitmap.height step 2) {
            for (x in 0 until colorResult.bitmap.width step 2) {
                val px = colorResult.bitmap.getPixel(x, y)
                if (Color.alpha(px) > 0) {
                    val r = Color.red(px)
                    val g = Color.green(px)
                    val b = Color.blue(px)
                    if (abs(r - g) > 10 || abs(g - b) > 10 || abs(r - b) > 10) {
                        foundChromaticPixel = true
                        break
                    }
                }
            }
            if (foundChromaticPixel) break
        }
        assertTrue("Expected color cache version to retain chromatic pixels", foundChromaticPixel)
    }

    @Test
    fun `renderRemoteBitmap trims transparent and white padding and scales content to fill full bounds`() {
        // 1. Transparent padding around a 200x100 (2:1) colored rectangle inside 400x400 canvas.
        val transparentPadded = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        Canvas(transparentPadded).drawRect(
            100f,
            150f,
            300f,
            250f,
            Paint().apply { color = 0xFF00A8E0.toInt() },
        )
        assertEquals(Rect(100, 150, 300, 250), ProviderLogoRenderer.trimWhitespaceBounds(transparentPadded))

        val renderedTransparent = ProviderLogoRenderer.renderRemoteBitmap(transparentPadded, 360, 360, 72)
        // Trimmed 2:1 content scales to 360x180 centered vertically (y in 90..269).
        assertTrue(
            "Expected left edge of trimmed 2:1 logo to reach full width",
            Color.alpha(renderedTransparent.getPixel(2, 180)) in 1..80,
        )
        assertTrue(
            "Expected right edge of trimmed 2:1 logo to reach full width",
            Color.alpha(renderedTransparent.getPixel(357, 180)) in 1..80,
        )
        assertEquals(0, Color.alpha(renderedTransparent.getPixel(180, 10)))
        assertEquals(0, Color.alpha(renderedTransparent.getPixel(180, 350)))

        // 2. Opaque white padding around a 160x160 (1:1) colored emblem inside 400x400 canvas.
        val whitePadded = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        Canvas(whitePadded).drawRect(
            120f,
            120f,
            280f,
            280f,
            Paint().apply { color = 0xFFE60000.toInt() },
        )
        assertEquals(Rect(120, 120, 280, 280), ProviderLogoRenderer.trimWhitespaceBounds(whitePadded))

        val renderedWhite = ProviderLogoRenderer.renderRemoteBitmap(whitePadded, 360, 360, 72)
        assertTrue(
            "Expected top edge of trimmed 1:1 white-padded logo to reach full height",
            Color.alpha(renderedWhite.getPixel(180, 4)) in 1..80,
        )
        assertTrue(
            "Expected left edge of trimmed 1:1 white-padded logo to reach full width",
            Color.alpha(renderedWhite.getPixel(4, 180)) in 1..80,
        )
    }

    @Test
    fun `toGrayscale lifts dark colors to light greyscale while preserving alpha and white contrast`() {
        val source = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(source)
        // Left half: T-Mobile magenta (#E20074) at alpha 72
        canvas.drawRect(
            10f,
            10f,
            50f,
            90f,
            Paint().apply { color = 0x48E20074 },
        )
        // Right half: pure white (#FFFFFF) at alpha 72
        canvas.drawRect(
            50f,
            10f,
            90f,
            90f,
            Paint().apply { color = 0x48FFFFFF },
        )

        val gray = ProviderLogoRenderer.toGrayscale(source)

        // Transparent border remains completely transparent.
        assertEquals(0, Color.alpha(gray.getPixel(5, 5)))

        val magentaGray = gray.getPixel(30, 50)
        val mAlpha = Color.alpha(magentaGray)
        val mR = Color.red(magentaGray)
        val mG = Color.green(magentaGray)
        val mB = Color.blue(magentaGray)
        assertEquals(72, mAlpha)
        assertTrue("Expected lifted magenta luminance >= 135, got $mR", mR >= 135)
        assertTrue(
            "Expected pure greyscale for magenta, got rgb=($mR,$mG,$mB)",
            abs(mR - mG) <= 1 && abs(mG - mB) <= 1 && abs(mR - mB) <= 1,
        )

        val whiteGray = gray.getPixel(70, 50)
        val wAlpha = Color.alpha(whiteGray)
        val wR = Color.red(whiteGray)
        val wG = Color.green(whiteGray)
        val wB = Color.blue(whiteGray)
        assertEquals(72, wAlpha)
        assertTrue("Expected lifted white luminance >= 220, got $wR", wR >= 220)
        assertTrue(
            "Expected pure greyscale for white, got rgb=($wR,$wG,$wB)",
            abs(wR - wG) <= 1 && abs(wG - wB) <= 1 && abs(wR - wB) <= 1,
        )
        assertTrue(
            "Expected crisp internal contrast between white ($wR) and magenta ($mR)",
            wR - mR >= 50,
        )
    }

    private fun bitmapsDiffer(first: Bitmap, second: Bitmap): Boolean {
        if (first.width != second.width || first.height != second.height) return true
        for (y in 0 until first.height step 4) {
            for (x in 0 until first.width step 4) {
                if (first.getPixel(x, y) != second.getPixel(x, y)) {
                    return true
                }
            }
        }
        return false
    }

    private fun hasTranslucentPixels(bitmap: Bitmap): Boolean {
        var foundTranslucent = false
        for (y in 0 until bitmap.height step 4) {
            for (x in 0 until bitmap.width step 4) {
                val pixelAlpha = Color.alpha(bitmap.getPixel(x, y))
                if (pixelAlpha > 80) {
                    return false
                }
                if (pixelAlpha in 1..80) {
                    foundTranslucent = true
                }
            }
        }
        return foundTranslucent
    }

    private fun metaFileFor(pngFile: File): File =
        File(pngFile.parentFile, pngFile.name.removeSuffix(".png") + ".meta")

    companion object {
        private const val HOUR_MS = 60L * 60 * 1000
        private const val DAY_MS = 24L * HOUR_MS
    }
}
