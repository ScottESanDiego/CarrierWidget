package com.example.androidappbuild.widget

import android.content.Context
import com.example.androidappbuild.network.NetworkSnapshot

/**
 * Persists a compact fingerprint of meaningful network state so debounced widget refreshes
 * skip redundant RemoteViews/logo work when only noisy fields changed.
 */
class WidgetStateStore(context: Context) {
    private val appContext = context.applicationContext ?: context
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun hasMeaningfulChange(
        snapshot: NetworkSnapshot,
        settings: WidgetSettings = WidgetSettings(),
    ): Boolean = fingerprint(snapshot, settings) != prefs.getString(KEY_LAST_FINGERPRINT, null)

    fun saveSnapshot(
        snapshot: NetworkSnapshot,
        settings: WidgetSettings = WidgetSettings(),
    ) {
        prefs.edit().putString(KEY_LAST_FINGERPRINT, fingerprint(snapshot, settings)).apply()
    }

    internal fun hasArtworkChange(revision: String): Boolean =
        revision != prefs.getString(KEY_DISPLAYED_ARTWORK, null)

    internal fun saveRenderedSnapshot(snapshot: NetworkSnapshot, settings: WidgetSettings, artworkRevision: String) {
        prefs.edit()
            .putString(KEY_LAST_FINGERPRINT, fingerprint(snapshot, settings))
            .putString(KEY_DISPLAYED_ARTWORK, artworkRevision)
            .apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_LAST_FINGERPRINT).remove(KEY_DISPLAYED_ARTWORK).apply()
    }

    companion object {
        const val PREFS_NAME = "carrier_widget_state"
        const val KEY_LAST_FINGERPRINT = "last_fingerprint"
        private const val KEY_DISPLAYED_ARTWORK = "displayed_artwork"
        private const val RENDERING_VERSION = 7

        fun fingerprint(
            snapshot: NetworkSnapshot,
            settings: WidgetSettings = WidgetSettings(),
        ): String {
            val carrier = snapshot.carrier
            val wifi = snapshot.wifi
            val channelPart = wifi.channelInfo?.let { "${it.channel}@${it.band}" }.orEmpty()
            val mloPart = wifi.displayMloLinks.joinToString(",") {
                "${it.channel}@${it.band}@${it.frequencyMhz ?: -1}@${it.state.name}"
            }
            return listOf(
                carrier.displayName.trim(),
                carrier.mccMnc.orEmpty(),
                carrier.isRoaming.toString(),
                carrier.hasCellularService.toString(),
                carrier.isAirplaneMode.toString(),
                carrier.registration.name,
                carrier.mobileNetworkType.orEmpty(),
                snapshot.simCarrier?.displayName.orEmpty(),
                snapshot.simCarrier?.mccMnc.orEmpty(),
                snapshot.simCarrier?.registration?.name.orEmpty(),
                settings.isGrayscaleIcon.toString(),
                settings.useSimProviderForIcon.toString(),
                wifi.connected.toString(),
                wifi.ssid.orEmpty(),
                (wifi.frequencyMhz ?: -1).toString(),
                channelPart,
                mloPart,
            ).joinToString(separator = "|", prefix = "$RENDERING_VERSION|") { field ->
                // Length-prefix fields so delimiters inside SSIDs or carrier names cannot collide.
                "${field.length}:$field"
            }
        }
    }
}
