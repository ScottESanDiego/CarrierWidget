package com.example.androidappbuild.logo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.example.androidappbuild.network.CarrierIdentity
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties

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
        val isStatusIcon = carrier.isAirplaneMode || !carrier.hasCellularService

        synchronized(lock) {
            val now = clock()
            if (grayscale) {
                val grayEntry = memoryCache.get(grayMemKey)
                if (grayEntry != null && !grayEntry.bitmap.isRecycled && diskFile.isFile) {
                    val updatedMeta = LogoMetadata(
                        source = grayEntry.source,
                        createdAtMs = grayEntry.createdAtMs,
                        lastAccessedAtMs = now,
                        expiresAtMs = grayEntry.expiresAtMs,
                        sourceUrl = grayEntry.sourceUrl,
                    )
                    persistMetadata(updatedMeta, metaFile)
                    return CachedLogoResult(
                        bitmap = grayEntry.bitmap,
                        cacheKey = fullKey,
                        fromCache = true,
                        source = grayEntry.source,
                        diskFile = diskFile,
                        expiresAtMs = grayEntry.expiresAtMs,
                        needsRemoteRefresh = if (isStatusIcon) {
                            false
                        } else {
                            computeNeedsRemoteRefresh(grayEntry.source, grayEntry.expiresAtMs, now)
                        },
                        sourceUrl = grayEntry.sourceUrl,
                    )
                }
            }

            val memEntry = memoryCache.get(memKey)
            if (memEntry != null && !memEntry.bitmap.isRecycled && diskFile.isFile) {
                val updatedMeta = LogoMetadata(
                    source = memEntry.source,
                    createdAtMs = memEntry.createdAtMs,
                    lastAccessedAtMs = now,
                    expiresAtMs = memEntry.expiresAtMs,
                    sourceUrl = memEntry.sourceUrl,
                )
                persistMetadata(updatedMeta, metaFile)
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
                    source = memEntry.source,
                    diskFile = diskFile,
                    expiresAtMs = memEntry.expiresAtMs,
                    needsRemoteRefresh = if (isStatusIcon) {
                        false
                    } else {
                        computeNeedsRemoteRefresh(memEntry.source, memEntry.expiresAtMs, now)
                    },
                    sourceUrl = memEntry.sourceUrl,
                )
            }

            if (diskFile.isFile) {
                val decoded = BitmapFactory.decodeFile(diskFile.absolutePath)
                if (decoded != null) {
                    val existingMeta = readMetadata(metaFile)
                    val meta = if (existingMeta != null) {
                        existingMeta.copy(lastAccessedAtMs = now)
                    } else {
                        val created = diskFile.lastModified().takeIf { it > 0L } ?: now
                        LogoMetadata(
                            source = LogoSource.PROCEDURAL,
                            createdAtMs = created,
                            lastAccessedAtMs = now,
                            expiresAtMs = now + if (isStatusIcon) remoteTtlMs else fallbackTtlMs,
                            sourceUrl = null,
                        )
                    }
                    persistMetadata(meta, metaFile)
                    val colorEntry = MemoryEntry(
                        bitmap = decoded,
                        source = meta.source,
                        createdAtMs = meta.createdAtMs,
                        expiresAtMs = meta.expiresAtMs,
                        sourceUrl = meta.sourceUrl,
                    )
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
            persistPng(rendered, diskFile)
            persistMetadata(meta, metaFile)
            val colorEntry = MemoryEntry(
                bitmap = rendered,
                source = LogoSource.PROCEDURAL,
                createdAtMs = now,
                expiresAtMs = expiresAtMs,
                sourceUrl = null,
            )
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
            persistPng(rendered, diskFile)
            persistMetadata(meta, metaFile)
            val colorEntry = MemoryEntry(
                bitmap = rendered,
                source = LogoSource.REMOTE,
                createdAtMs = now,
                expiresAtMs = expiresAtMs,
                sourceUrl = sourceUrl,
            )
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
                sourceUrl = sourceUrl,
            )
        }
    }

    /**
     * Records a negative remote lookup result so the procedural fallback is retained for [fallbackTtlMs].
     */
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
            val memEntry = memoryCache.get(memKey)
            val diskBitmap = if (memEntry != null && !memEntry.bitmap.isRecycled) {
                memEntry.bitmap
            } else if (diskFile.isFile) {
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
            if (!diskFile.isFile) {
                persistPng(bitmap, diskFile)
            }

            val existingMeta = readMetadata(metaFile)
            val createdAtMs = existingMeta?.createdAtMs ?: memEntry?.createdAtMs ?: now
            val meta = LogoMetadata(
                source = LogoSource.PROCEDURAL_NOT_FOUND,
                createdAtMs = createdAtMs,
                lastAccessedAtMs = now,
                expiresAtMs = expiresAtMs,
                sourceUrl = null,
            )
            persistMetadata(meta, metaFile)
            memoryCache.put(
                memKey,
                MemoryEntry(
                    bitmap = bitmap,
                    source = LogoSource.PROCEDURAL_NOT_FOUND,
                    createdAtMs = createdAtMs,
                    expiresAtMs = expiresAtMs,
                    sourceUrl = null,
                ),
            )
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

        val sorted = pngFiles.map { pngFile ->
            val baseName = pngFile.name.removeSuffix(".png")
            val metaFile = File(cacheDir, "$baseName.meta")
            val lastAccessedAtMs = readMetadata(metaFile)?.lastAccessedAtMs ?: pngFile.lastModified()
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
        "${baseKey}_${widthPx}x${heightPx}_a${alpha}_v5"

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

    private fun persistPng(bitmap: Bitmap, targetFile: File) {
        if (!cacheDir.exists() && !cacheDir.mkdirs()) return
        val tmpFile = File(cacheDir, "${targetFile.name}.tmp")
        try {
            FileOutputStream(tmpFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (targetFile.exists()) {
                targetFile.delete()
            }
            tmpFile.renameTo(targetFile)
        } catch (_: Exception) {
            tmpFile.delete()
        }
    }

    private fun persistMetadata(meta: LogoMetadata, targetFile: File) {
        if (!cacheDir.exists() && !cacheDir.mkdirs()) return
        val tmpFile = File(cacheDir, "${targetFile.name}.tmp")
        val props = Properties().apply {
            setProperty(PROP_SOURCE, meta.source.name)
            setProperty(PROP_CREATED_AT_MS, meta.createdAtMs.toString())
            setProperty(PROP_LAST_ACCESSED_AT_MS, meta.lastAccessedAtMs.toString())
            setProperty(PROP_EXPIRES_AT_MS, meta.expiresAtMs.toString())
            if (!meta.sourceUrl.isNullOrBlank()) {
                setProperty(PROP_SOURCE_URL, meta.sourceUrl)
            }
        }
        try {
            FileOutputStream(tmpFile).use { out ->
                props.store(out, null)
            }
            if (targetFile.exists()) {
                targetFile.delete()
            }
            tmpFile.renameTo(targetFile)
        } catch (_: Exception) {
            tmpFile.delete()
        }
    }

    private fun readMetadata(metaFile: File): LogoMetadata? {
        if (!metaFile.isFile) return null
        val props = Properties()
        return try {
            FileInputStream(metaFile).use { input ->
                props.load(input)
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
            )
        } catch (_: Exception) {
            null
        }
    }

    private data class MemoryEntry(
        val bitmap: Bitmap,
        val source: LogoSource,
        val createdAtMs: Long,
        val expiresAtMs: Long,
        val sourceUrl: String?,
    )

    private data class LogoMetadata(
        val source: LogoSource,
        val createdAtMs: Long,
        val lastAccessedAtMs: Long,
        val expiresAtMs: Long,
        val sourceUrl: String?,
    )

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

        private val lock = Any()
        private val memoryCache = LruCache<String, MemoryEntry>(16)
    }
}
