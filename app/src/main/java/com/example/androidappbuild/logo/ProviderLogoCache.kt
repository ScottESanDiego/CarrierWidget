package com.example.androidappbuild.logo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.example.androidappbuild.network.CarrierIdentity
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.Properties
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Origin of a cached or rendered provider logo bitmap.
 */
enum class LogoSource {
    REMOTE,
    PROCEDURAL,
    PROCEDURAL_NOT_FOUND,
}

/**
 * Summary statistics for the persistent disk logo cache.
 */
data class LogoCacheStats(
    val entryCount: Int,
    val totalBytes: Long,
    val maxEntries: Int,
    val maxBytes: Long,
)

/**
 * Result of looking up, fetching from cache, or generating a translucent provider logo.
 */
data class CachedLogoResult(
    val bitmap: Bitmap,
    val cacheKey: String,
    val fromCache: Boolean,
    val source: LogoSource,
    val diskFile: File,
    val expiresAtMs: Long,
    val needsRemoteRefresh: Boolean,
    val artworkRevision: String,
    val sourceUrl: String? = null,
)

/**
 * Two-level (in-memory LRU + persistent `filesDir/provider_logos/` PNG + `.meta` sidecar) cache
 * with TTL stale-while-revalidate semantics and disk LRU eviction.
 */
class ProviderLogoCache(
    context: Context,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxDiskEntries: Int = DEFAULT_MAX_DISK_ENTRIES,
    private val maxDiskBytes: Long = DEFAULT_MAX_DISK_BYTES,
    private val remoteTtlMs: Long = DEFAULT_REMOTE_TTL_MS,
    private val fallbackTtlMs: Long = DEFAULT_FALLBACK_TTL_MS,
) {
    private val cacheDir = File((context.applicationContext ?: context).filesDir, "provider_logos")

    internal fun cacheKeyFor(carrier: CarrierIdentity): String =
        buildFullKey(ProviderLogoCatalog.cacheKeyFor(carrier), DEFAULT_WIDTH_PX, DEFAULT_HEIGHT_PX, DEFAULT_ALPHA)

    /** Checks expiry without decoding an image or writing access metadata. */
    internal fun needsRemoteRefresh(cacheKey: String): Boolean {
        synchronized(lock) {
            val stamp = pngStamp(File(cacheDir, "$cacheKey.png")) ?: return true
            val meta = metadataFor(cacheKey, stamp)
            return meta == null || computeNeedsRemoteRefresh(meta.source, meta.expiresAtMs, clock())
        }
    }

    internal fun artworkRevision(cacheKey: String): String? {
        synchronized(lock) {
            val stamp = pngStamp(File(cacheDir, "$cacheKey.png")) ?: return null
            return artworkRevision(cacheKey, metadataFor(cacheKey, stamp), stamp)
        }
    }

    private fun metadataFor(cacheKey: String, stamp: String): LogoMetadata? {
        val key = memoryKey(cacheKey)
        return matchingMemoryEntry(key, stamp)?.metadata ?: matchingMemoryEntry(grayscaleMemoryKey(key), stamp)?.metadata
            ?: readMetadata(File(cacheDir, "$cacheKey.meta"), stamp)
    }

    private fun artworkRevision(cacheKey: String, metadata: LogoMetadata?, stamp: String?): String =
        "$cacheKey/${metadata?.artworkId.orEmpty()}/${stamp.orEmpty()}"

    private fun matchingMemoryEntry(key: String, stamp: String?): MemoryEntry? =
        stamp?.let { memoryCache.get(key)?.takeIf { entry -> entry.pngStamp == stamp && !entry.bitmap.isRecycled } }

    internal fun cacheGeneration(): Long = synchronized(lock) { generation }

    internal fun applyIfCurrent(expectedGeneration: Long, update: () -> Unit): Boolean {
        synchronized(lock) {
            if (expectedGeneration != generation) return false
            update()
            return true
        }
    }

    /**
     * Returns an immediately usable logo from L1 memory, L2 disk, or dynamic procedural rendering.
     * Never blocks on network; reports [CachedLogoResult.needsRemoteRefresh] for stale-while-revalidate.
     */
    fun getImmediate(
        carrier: CarrierIdentity,
        widthPx: Int = DEFAULT_WIDTH_PX,
        heightPx: Int = DEFAULT_HEIGHT_PX,
        alpha: Int = DEFAULT_ALPHA,
        grayscale: Boolean = false,
    ): CachedLogoResult {
        val baseKey = ProviderLogoCatalog.cacheKeyFor(carrier)
        val fullKey = buildFullKey(baseKey, widthPx, heightPx, alpha)
        val diskFile = File(cacheDir, "$fullKey.png")
        val metaFile = File(cacheDir, "$fullKey.meta")
        val memKey = memoryKey(fullKey)
        val grayMemKey = grayscaleMemoryKey(memKey)
        val isStatusIcon = !carrier.hasCarrierName

        synchronized(lock) {
            val now = clock()
            val diskStamp = pngStamp(diskFile)
            if (grayscale) {
                val grayEntry = matchingMemoryEntry(grayMemKey, diskStamp)
                if (grayEntry != null) {
                    val meta = grayEntry.metadata
                    touchAccess(meta, now, metaFile, checkNotNull(diskStamp))
                    return CachedLogoResult(
                        bitmap = grayEntry.bitmap,
                        cacheKey = fullKey,
                        fromCache = true,
                        source = meta.source,
                        diskFile = diskFile,
                        expiresAtMs = meta.expiresAtMs,
                        needsRemoteRefresh = if (isStatusIcon) {
                            false
                        } else {
                            computeNeedsRemoteRefresh(meta.source, meta.expiresAtMs, now)
                        },
                        artworkRevision = artworkRevision(fullKey, meta, diskStamp),
                        sourceUrl = meta.sourceUrl,
                    )
                }
            }

            val memEntry = matchingMemoryEntry(memKey, diskStamp)
            if (memEntry != null) {
                val meta = memEntry.metadata
                touchAccess(meta, now, metaFile, checkNotNull(diskStamp))
                val resultBitmap = if (grayscale) {
                    val grayBitmap = ProviderLogoRenderer.toGrayscale(memEntry.bitmap)
                    memoryCache.put(grayMemKey, memEntry.copy(bitmap = grayBitmap))
                    grayBitmap
                } else {
                    memEntry.bitmap
                }
                return CachedLogoResult(
                    bitmap = resultBitmap,
                    cacheKey = fullKey,
                    fromCache = true,
                    source = meta.source,
                    diskFile = diskFile,
                    expiresAtMs = meta.expiresAtMs,
                    needsRemoteRefresh = if (isStatusIcon) {
                        false
                    } else {
                        computeNeedsRemoteRefresh(meta.source, meta.expiresAtMs, now)
                    },
                    artworkRevision = artworkRevision(fullKey, meta, diskStamp),
                    sourceUrl = meta.sourceUrl,
                )
            }

            if (diskStamp != null) {
                val decoded = BitmapFactory.decodeFile(diskFile.absolutePath)
                if (decoded != null) {
                    val existingMeta = readMetadata(metaFile, diskStamp)
                    val meta = existingMeta ?: run {
                        val created = diskFile.lastModified().takeIf { it > 0L } ?: now
                        LogoMetadata(
                            source = LogoSource.PROCEDURAL,
                            createdAtMs = created,
                            lastAccessedAtMs = now,
                            expiresAtMs = now + if (isStatusIcon) remoteTtlMs else fallbackTtlMs,
                            sourceUrl = null,
                            artworkId = existingArtworkId(created, LogoSource.PROCEDURAL),
                        )
                    }
                    if (existingMeta == null) persistMetadata(meta, metaFile, diskStamp)
                    else touchAccess(meta, now, metaFile, diskStamp)
                    val colorEntry = MemoryEntry(decoded, meta, diskStamp)
                    memoryCache.put(memKey, colorEntry)
                    val resultBitmap = if (grayscale) {
                        val grayBitmap = ProviderLogoRenderer.toGrayscale(decoded)
                        memoryCache.put(grayMemKey, colorEntry.copy(bitmap = grayBitmap))
                        grayBitmap
                    } else {
                        decoded
                    }
                    return CachedLogoResult(
                        bitmap = resultBitmap,
                        cacheKey = fullKey,
                        fromCache = true,
                        source = meta.source,
                        diskFile = diskFile,
                        expiresAtMs = meta.expiresAtMs,
                        needsRemoteRefresh = if (isStatusIcon) {
                            false
                        } else {
                            computeNeedsRemoteRefresh(meta.source, meta.expiresAtMs, now)
                        },
                        artworkRevision = artworkRevision(fullKey, meta, diskStamp),
                        sourceUrl = meta.sourceUrl,
                    )
                }
            }

            val spec = ProviderLogoCatalog.resolveBrandSpec(carrier)
            val rendered = ProviderLogoRenderer.render(spec, widthPx, heightPx, alpha)
            val expiresAtMs = now + if (isStatusIcon) remoteTtlMs else fallbackTtlMs
            val meta = LogoMetadata(
                source = LogoSource.PROCEDURAL,
                createdAtMs = now,
                lastAccessedAtMs = now,
                expiresAtMs = expiresAtMs,
                sourceUrl = null,
            )
            val writtenStamp = persistArtwork(rendered, diskFile, meta, metaFile)
            val colorEntry = MemoryEntry(rendered, meta, writtenStamp)
            memoryCache.put(memKey, colorEntry)
            val resultBitmap = if (grayscale) {
                val grayBitmap = ProviderLogoRenderer.toGrayscale(rendered)
                memoryCache.put(grayMemKey, colorEntry.copy(bitmap = grayBitmap))
                grayBitmap
            } else {
                memoryCache.remove(grayMemKey)
                rendered
            }
            enforceDiskLruLocked()
            return CachedLogoResult(
                bitmap = resultBitmap,
                cacheKey = fullKey,
                fromCache = false,
                source = LogoSource.PROCEDURAL,
                diskFile = diskFile,
                expiresAtMs = expiresAtMs,
                needsRemoteRefresh = !isStatusIcon,
                artworkRevision = artworkRevision(fullKey, meta, writtenStamp),
                sourceUrl = null,
            )
        }
    }

    /**
     * Convenience overload for callers supplying only a carrier display name.
     */
    fun getOrGenerate(
        providerName: String,
        widthPx: Int = DEFAULT_WIDTH_PX,
        heightPx: Int = DEFAULT_HEIGHT_PX,
        alpha: Int = DEFAULT_ALPHA,
        grayscale: Boolean = false,
    ): CachedLogoResult = getImmediate(CarrierIdentity(providerName), widthPx, heightPx, alpha, grayscale)

    /**
     * Scales and persists a remotely fetched logo with uniform translucency and [remoteTtlMs] TTL.
     */
    @Throws(IOException::class)
    fun storeRemoteLogo(
        carrier: CarrierIdentity,
        rawBitmap: Bitmap,
        sourceUrl: String,
        widthPx: Int = DEFAULT_WIDTH_PX,
        heightPx: Int = DEFAULT_HEIGHT_PX,
        alpha: Int = DEFAULT_ALPHA,
        grayscale: Boolean = false,
    ): CachedLogoResult {
        val baseKey = ProviderLogoCatalog.cacheKeyFor(carrier)
        val fullKey = buildFullKey(baseKey, widthPx, heightPx, alpha)
        val diskFile = File(cacheDir, "$fullKey.png")
        val metaFile = File(cacheDir, "$fullKey.meta")
        val memKey = memoryKey(fullKey)
        val grayMemKey = grayscaleMemoryKey(memKey)
        val rendered = ProviderLogoRenderer.renderRemoteBitmap(rawBitmap, widthPx, heightPx, alpha)

        synchronized(lock) {
            val now = clock()
            val expiresAtMs = now + remoteTtlMs
            val meta = LogoMetadata(
                source = LogoSource.REMOTE,
                createdAtMs = now,
                lastAccessedAtMs = now,
                expiresAtMs = expiresAtMs,
                sourceUrl = sourceUrl,
            )
            val writtenStamp = persistArtwork(rendered, diskFile, meta, metaFile)
            if (writtenStamp == null) {
                rendered.recycle()
                throw IOException("Could not commit carrier artwork")
            }
            val colorEntry = MemoryEntry(rendered, meta, writtenStamp)
            memoryCache.put(memKey, colorEntry)
            val resultBitmap = if (grayscale) {
                val grayBitmap = ProviderLogoRenderer.toGrayscale(rendered)
                memoryCache.put(grayMemKey, colorEntry.copy(bitmap = grayBitmap))
                grayBitmap
            } else {
                memoryCache.remove(grayMemKey)
                rendered
            }
            enforceDiskLruLocked()
            return CachedLogoResult(
                bitmap = resultBitmap,
                cacheKey = fullKey,
                fromCache = false,
                source = LogoSource.REMOTE,
                diskFile = diskFile,
                expiresAtMs = expiresAtMs,
                needsRemoteRefresh = false,
                artworkRevision = artworkRevision(fullKey, meta, writtenStamp),
                sourceUrl = sourceUrl,
            )
        }
    }

    /**
     * Records a negative lookup for [fallbackTtlMs], retaining a previously retrieved logo.
     */
    @Throws(IOException::class)
    fun markRemoteNotFound(
        carrier: CarrierIdentity,
        widthPx: Int = DEFAULT_WIDTH_PX,
        heightPx: Int = DEFAULT_HEIGHT_PX,
        alpha: Int = DEFAULT_ALPHA,
    ) {
        val baseKey = ProviderLogoCatalog.cacheKeyFor(carrier)
        val fullKey = buildFullKey(baseKey, widthPx, heightPx, alpha)
        val diskFile = File(cacheDir, "$fullKey.png")
        val metaFile = File(cacheDir, "$fullKey.meta")
        val memKey = memoryKey(fullKey)

        synchronized(lock) {
            val now = clock()
            val expiresAtMs = now + fallbackTtlMs
            val diskStamp = pngStamp(diskFile)
            val memEntry = matchingMemoryEntry(memKey, diskStamp)
            val diskBitmap = if (memEntry != null) {
                memEntry.bitmap
            } else if (diskStamp != null) {
                BitmapFactory.decodeFile(diskFile.absolutePath)
            } else {
                null
            }
            val bitmap = diskBitmap ?: ProviderLogoRenderer.render(
                ProviderLogoCatalog.resolveBrandSpec(carrier),
                widthPx,
                heightPx,
                alpha,
            )
            val existingMeta = memEntry?.metadata ?: diskStamp?.let { readMetadata(metaFile, it) }
            val remote = existingMeta?.takeIf { it.source == LogoSource.REMOTE && diskBitmap != null }
            val meta = LogoMetadata(
                source = remote?.source ?: LogoSource.PROCEDURAL_NOT_FOUND,
                createdAtMs = existingMeta?.createdAtMs ?: now,
                lastAccessedAtMs = now,
                expiresAtMs = expiresAtMs,
                sourceUrl = remote?.sourceUrl,
                artworkId = existingMeta?.artworkId?.takeIf { diskBitmap != null } ?: UUID.randomUUID().toString(),
            )
            val writtenStamp = if (diskBitmap == null) {
                persistArtwork(bitmap, diskFile, meta, metaFile)
            } else {
                diskStamp?.takeIf { persistMetadata(meta, metaFile, it) }
            }
            if (writtenStamp == null) {
                if (memEntry == null) bitmap.recycle()
                throw IOException("Could not record carrier artwork lookup")
            }
            memoryCache.put(memKey, MemoryEntry(bitmap, meta, writtenStamp))
            memoryCache.remove(grayscaleMemoryKey(memKey))
            enforceDiskLruLocked()
        }
    }

    /**
     * Returns current entry count and total disk bytes (`.png` + `.meta`) in `provider_logos/`.
     */
    fun getStats(): LogoCacheStats {
        synchronized(lock) {
            val files = cacheDir.listFiles().orEmpty()
            val entryCount = files.count { it.isFile && it.name.endsWith(".png") }
            val totalBytes = files
                .filter { it.isFile && (it.name.endsWith(".png") || it.name.endsWith(".meta")) }
                .sumOf { it.length() }
            return LogoCacheStats(
                entryCount = entryCount,
                totalBytes = totalBytes,
                maxEntries = maxDiskEntries,
                maxBytes = maxDiskBytes,
            )
        }
    }

    /**
     * Clears L1 entries for this directory and deletes cached `.png`, `.meta`, and `.tmp` files.
     */
    fun clearCache() {
        synchronized(lock) {
            generation++
            val prefix = "${cacheDir.absolutePath}::"
            memoryCache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { memoryCache.remove(it) }
            if (cacheDir.exists()) {
                cacheDir.listFiles()?.forEach { file ->
                    if (file.isFile && (file.name.endsWith(".png") || file.name.endsWith(".meta") || file.name.endsWith(".tmp"))) {
                        file.delete()
                    }
                }
            }
        }
    }

    /**
     * Evicts oldest-accessed `.png` + `.meta` pairs until both entry count and total bytes are within limits.
     */
    fun enforceDiskLru() {
        synchronized(lock) {
            enforceDiskLruLocked()
        }
    }

    private fun enforceDiskLruLocked() {
        if (!cacheDir.exists()) return
        val allFiles = cacheDir.listFiles().orEmpty()
        val pngFiles = allFiles.filter { it.isFile && it.name.endsWith(".png") }
        var count = pngFiles.size
        var totalBytes = allFiles
            .filter { it.isFile && (it.name.endsWith(".png") || it.name.endsWith(".meta")) }
            .sumOf { it.length() }

        if (count <= maxDiskEntries && totalBytes <= maxDiskBytes) {
            return
        }

        val memory = memoryCache.snapshot()
        val sorted = pngFiles.map { pngFile ->
            val baseName = pngFile.name.removeSuffix(".png")
            val metaFile = File(cacheDir, "$baseName.meta")
            val key = memoryKey(baseName)
            val meta = pngStamp(pngFile)?.let { stamp ->
                (memory[key] ?: memory[grayscaleMemoryKey(key)])
                    ?.takeIf { it.pngStamp == stamp }?.metadata ?: readMetadata(metaFile, stamp)
            }
            val lastAccessedAtMs = meta?.lastAccessedAtMs ?: pngFile.lastModified()
            DiskEntry(
                baseName = baseName,
                pngFile = pngFile,
                metaFile = metaFile,
                lastAccessedAtMs = lastAccessedAtMs,
            )
        }.sortedWith(compareBy<DiskEntry> { it.lastAccessedAtMs }.thenBy { it.baseName })

        var index = 0
        while ((count > maxDiskEntries || totalBytes > maxDiskBytes) && index < sorted.size) {
            val entry = sorted[index++]
            val pngBytes = if (entry.pngFile.isFile) entry.pngFile.length() else 0L
            val metaBytes = if (entry.metaFile.isFile) entry.metaFile.length() else 0L
            entry.pngFile.delete()
            if (entry.metaFile.isFile) {
                entry.metaFile.delete()
            }
            val evictedMemKey = memoryKey(entry.baseName)
            memoryCache.remove(evictedMemKey)
            memoryCache.remove(grayscaleMemoryKey(evictedMemKey))
            count--
            totalBytes = (totalBytes - pngBytes - metaBytes).coerceAtLeast(0L)
        }
    }

    private fun buildFullKey(baseKey: String, widthPx: Int, heightPx: Int, alpha: Int): String =
        "${baseKey}_${widthPx}x${heightPx}_a${alpha}_v6"

    private fun memoryKey(fullKey: String): String = "${cacheDir.absolutePath}::$fullKey"

    private fun grayscaleMemoryKey(memKey: String): String = "$memKey::gray"

    private fun computeNeedsRemoteRefresh(
        source: LogoSource,
        expiresAtMs: Long,
        now: Long,
    ): Boolean = when (source) {
        LogoSource.REMOTE -> now >= expiresAtMs
        LogoSource.PROCEDURAL_NOT_FOUND -> now >= expiresAtMs
        LogoSource.PROCEDURAL -> true
    }

    private fun touchAccess(meta: LogoMetadata, now: Long, file: File, stamp: String) {
        meta.lastAccessedAtMs = now
        if (now - meta.lastPersistedAccessAtMs !in 0 until ACCESS_WRITE_INTERVAL_MS) {
            persistMetadata(meta, file, stamp)
        }
    }

    private fun persistArtwork(bitmap: Bitmap, pngFile: File, meta: LogoMetadata, metaFile: File): String? {
        if (!cacheDir.exists() && !cacheDir.mkdirs()) return null
        if (pngFile.isDirectory || metaFile.isDirectory) return null

        val pngTemp = File(cacheDir, "${pngFile.name}.tmp")
        val metaTemp = File(cacheDir, "${metaFile.name}.tmp")
        return try {
            FileOutputStream(pngTemp).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IOException("Could not encode carrier artwork")
                }
            }
            val stamp = pngStamp(pngTemp) ?: return null
            writeMetadata(meta, metaTemp, stamp)
            // Publish only after both files are staged. If interrupted between renames, the
            // next read can still display the new PNG without trusting the old sidecar.
            if (!pngTemp.renameTo(pngFile) || !metaTemp.renameTo(metaFile)) return null
            meta.lastPersistedAccessAtMs = meta.lastAccessedAtMs
            stamp
        } catch (_: Exception) {
            null
        } finally {
            pngTemp.delete()
            metaTemp.delete()
        }
    }

    // Include the file identity so a committed PNG can be recognized before its metadata is replaced.
    private fun pngStamp(file: File): String? = try {
        val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        if (attrs.isRegularFile) {
            "${attrs.fileKey()}:${attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS)}:${attrs.size()}"
        } else null
    } catch (_: IOException) {
        null
    }

    private fun persistMetadata(meta: LogoMetadata, targetFile: File, stamp: String): Boolean {
        if (!cacheDir.exists() && !cacheDir.mkdirs()) return false
        val tmpFile = File(cacheDir, "${targetFile.name}.tmp")
        return try {
            writeMetadata(meta, tmpFile, stamp)
            if (!tmpFile.renameTo(targetFile)) return false
            meta.lastPersistedAccessAtMs = meta.lastAccessedAtMs
            true
        } catch (_: Exception) {
            false
        } finally {
            tmpFile.delete()
        }
    }

    private fun writeMetadata(meta: LogoMetadata, targetFile: File, stamp: String) {
        val props = Properties().apply {
            setProperty(PROP_SOURCE, meta.source.name)
            setProperty(PROP_CREATED_AT_MS, meta.createdAtMs.toString())
            setProperty(PROP_LAST_ACCESSED_AT_MS, meta.lastAccessedAtMs.toString())
            setProperty(PROP_EXPIRES_AT_MS, meta.expiresAtMs.toString())
            setProperty(PROP_ARTWORK_ID, meta.artworkId)
            setProperty(PROP_PNG_STAMP, stamp)
            if (!meta.sourceUrl.isNullOrBlank()) {
                setProperty(PROP_SOURCE_URL, meta.sourceUrl)
            }
        }
        FileOutputStream(targetFile).use { out ->
            props.store(out, null)
        }
    }

    private fun readMetadata(metaFile: File, stamp: String): LogoMetadata? {
        if (!metaFile.isFile) return null
        val props = Properties()
        return try {
            FileInputStream(metaFile).use { input ->
                props.load(input)
            }
            val savedStamp = props.getProperty(PROP_PNG_STAMP)
            if (savedStamp == null) {
                // Older releases wrote the sidecar after the PNG. An older sidecar can
                // only describe pixels from before a replacement that was interrupted.
                val pngFile = File(metaFile.parentFile, "${metaFile.nameWithoutExtension}.png")
                if (Files.getLastModifiedTime(metaFile.toPath()) < Files.getLastModifiedTime(pngFile.toPath())) {
                    return null
                }
            } else if (savedStamp != stamp) {
                return null
            }
            val source = props.getProperty(PROP_SOURCE)?.let { LogoSource.valueOf(it) } ?: return null
            val createdAtMs = props.getProperty(PROP_CREATED_AT_MS)?.toLongOrNull() ?: return null
            val lastAccessedAtMs = props.getProperty(PROP_LAST_ACCESSED_AT_MS)?.toLongOrNull() ?: return null
            val expiresAtMs = props.getProperty(PROP_EXPIRES_AT_MS)?.toLongOrNull() ?: return null
            val sourceUrl = props.getProperty(PROP_SOURCE_URL)?.takeIf { it.isNotBlank() }
            LogoMetadata(
                source = source,
                createdAtMs = createdAtMs,
                lastAccessedAtMs = lastAccessedAtMs,
                expiresAtMs = expiresAtMs,
                sourceUrl = sourceUrl,
                artworkId = props.getProperty(PROP_ARTWORK_ID) ?: existingArtworkId(createdAtMs, source),
            )
        } catch (_: Exception) {
            null
        }
    }

    private data class MemoryEntry(
        val bitmap: Bitmap,
        val metadata: LogoMetadata,
        val pngStamp: String?,
    )

    private fun existingArtworkId(createdAtMs: Long, source: LogoSource): String =
        "$createdAtMs-${source == LogoSource.REMOTE}"

    private data class LogoMetadata(
        val source: LogoSource,
        val createdAtMs: Long,
        var lastAccessedAtMs: Long,
        val expiresAtMs: Long,
        val sourceUrl: String?,
        val artworkId: String = UUID.randomUUID().toString(),
    ) {
        var lastPersistedAccessAtMs: Long = lastAccessedAtMs
    }

    private data class DiskEntry(
        val baseName: String,
        val pngFile: File,
        val metaFile: File,
        val lastAccessedAtMs: Long,
    )

    companion object {
        const val DEFAULT_WIDTH_PX = 360
        const val DEFAULT_HEIGHT_PX = 360
        const val DEFAULT_ALPHA = 72
        const val DEFAULT_MAX_DISK_ENTRIES = 50
        const val DEFAULT_MAX_DISK_BYTES = 20L * 1024 * 1024
        const val DEFAULT_REMOTE_TTL_MS = 30L * 24 * 60 * 60 * 1000
        const val DEFAULT_FALLBACK_TTL_MS = 24L * 60 * 60 * 1000

        private const val PROP_SOURCE = "source"
        private const val PROP_CREATED_AT_MS = "createdAtMs"
        private const val PROP_LAST_ACCESSED_AT_MS = "lastAccessedAtMs"
        private const val PROP_EXPIRES_AT_MS = "expiresAtMs"
        private const val PROP_SOURCE_URL = "sourceUrl"
        private const val PROP_ARTWORK_ID = "artworkId"
        private const val PROP_PNG_STAMP = "pngStamp"
        private const val ACCESS_WRITE_INTERVAL_MS = 15L * 60 * 1000
        private const val MAX_MEMORY_BYTES = 4 * 1024 * 1024

        private val lock = Any()
        private var generation: Long = 0
        private val memoryCache = object : LruCache<String, MemoryEntry>(MAX_MEMORY_BYTES) {
            override fun sizeOf(key: String, value: MemoryEntry): Int = value.bitmap.allocationByteCount
        }
    }
}
