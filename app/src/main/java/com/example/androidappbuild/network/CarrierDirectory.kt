package com.example.androidappbuild.network

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** On-demand, process-wide cache of the public AOSP carrier identification directory. */
internal object CarrierDirectory {
    const val ACTION_UPDATED = "com.example.androidappbuild.CARRIER_DIRECTORY_UPDATED"

    private const val TAG = "AndroidAppbuild"
    private const val SOURCE_URL = "https://android.googlesource.com/platform/packages/providers/" +
        "TelephonyProvider/+/main/assets/latest_carrier_id/carrier_list.textpb?format=TEXT"
    private const val FILE_NAME = "aosp_carrier_directory.textpb"
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val HTTP_TIMEOUT_MS = 5_000
    private const val DOWNLOAD_TIMEOUT_MS = 10_000L
    private val refreshAfterMs = TimeUnit.DAYS.toMillis(7)
    private val retentionMs = TimeUnit.DAYS.toMillis(14)
    private val retryAfterMs = TimeUnit.MINUTES.toMillis(15)
    private val executor = Executors.newSingleThreadExecutor()

    @Volatile private var cached: CachedDirectory? = null
    private var nextAttemptElapsedMs = 0L

    fun nameFor(context: Context, operatorCode: String?, countryIso: String?): String? {
        if (operatorCode == null) return null
        refreshIfDue(context.applicationContext)
        val name = cached?.usableNames(System.currentTimeMillis())?.get(operatorCode) ?: return null
        return carrierDirectoryDisplayName(name, countryIso)
    }

    @Synchronized
    private fun refreshIfDue(appContext: Context) {
        if (SystemClock.elapsedRealtime() < nextAttemptElapsedMs) return
        nextAttemptElapsedMs = Long.MAX_VALUE
        executor.execute { refresh(appContext) }
    }

    private fun refresh(appContext: Context) {
        var delayMs = retryAfterMs
        try {
            val cacheFile = AtomicFile(File(appContext.filesDir, FILE_NAME))
            if (cached == null) {
                readCache(cacheFile)?.let { publish(appContext, it) }
            }

            val now = System.currentTimeMillis()
            val existing = cached
            if (existing != null && now - existing.updatedAtMs in 0 until refreshAfterMs) {
                delayMs = refreshAfterMs - (now - existing.updatedAtMs)
                return
            }

            val textProto = download()
            val names = parseCarrierDirectory(textProto.inputStream().reader(Charsets.UTF_8))
            if (names.isEmpty()) throw IOException("Empty carrier directory")
            publish(appContext, CachedDirectory(names, System.currentTimeMillis()))
            delayMs = refreshAfterMs
            try {
                writeCache(cacheFile, textProto)
            } catch (e: IOException) {
                Log.w(TAG, "CarrierDirectory: cache write failed (${e.javaClass.simpleName})")
            }
            Log.i(TAG, "CarrierDirectory: directory updated (${names.size} network entries)")
        } catch (e: IOException) {
            Log.w(TAG, "CarrierDirectory: update failed (${e.javaClass.simpleName})")
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "CarrierDirectory: invalid directory response (${e.javaClass.simpleName})")
        } finally {
            synchronized(this) {
                nextAttemptElapsedMs = SystemClock.elapsedRealtime() + delayMs
            }
        }
    }

    private fun download(): ByteArray {
        val connection = URL(SOURCE_URL).openConnection() as HttpsURLConnection
        val deadline = SystemClock.elapsedRealtime() + DOWNLOAD_TIMEOUT_MS
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = HTTP_TIMEOUT_MS
            connection.readTimeout = HTTP_TIMEOUT_MS
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("Directory HTTP request failed")
            }
            val encoded = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (SystemClock.elapsedRealtime() >= deadline) {
                        throw IOException("Carrier directory download timed out")
                    }
                    if (count == -1) break
                    if (encoded.size() + count > MAX_BYTES) {
                        throw IOException("Carrier directory exceeds size limit")
                    }
                    encoded.write(buffer, 0, count)
                }
            }
            return Base64.getMimeDecoder().decode(encoded.toByteArray())
        } finally {
            connection.disconnect()
        }
    }

    private fun readCache(file: AtomicFile): CachedDirectory? {
        return try {
            file.openRead().use { input ->
                val updatedAt = file.baseFile.lastModified()
                if (System.currentTimeMillis() - updatedAt !in 0 until retentionMs) return null
                val bytes = input.readNBytes(MAX_BYTES + 1)
                if (bytes.size > MAX_BYTES) return null
                val names = parseCarrierDirectory(bytes.inputStream().reader(Charsets.UTF_8))
                names.takeIf { it.isNotEmpty() }?.let { CachedDirectory(it, updatedAt) }
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun writeCache(file: AtomicFile, data: ByteArray) {
        val output = file.startWrite()
        try {
            output.write(data)
            file.finishWrite(output)
        } catch (e: IOException) {
            file.failWrite(output)
            throw e
        }
    }

    private fun publish(context: Context, next: CachedDirectory) {
        val previousNames = cached?.usableNames(System.currentTimeMillis())
        cached = next
        if (previousNames != next.names) {
            context.sendBroadcast(Intent(ACTION_UPDATED).setPackage(context.packageName))
        }
    }

    private data class CachedDirectory(val names: Map<String, String>, val updatedAtMs: Long) {
        fun usableNames(nowMs: Long): Map<String, String>? =
            names.takeIf { nowMs - updatedAtMs in 0 until retentionMs }
    }
}

private val isoCountries by lazy { Locale.getISOCountries().toSet() }

internal fun carrierDirectoryDisplayName(name: String, countryIso: String?): String {
    val suffix = name.substringAfterLast(" - ", "")
    val country = countryIso?.uppercase()?.takeIf { it.isNotBlank() }
    val isCountryQualifier = if (country == null) suffix in isoCountries else suffix == country
    return if (isCountryQualifier) name.substringBeforeLast(" - ") else name
}
