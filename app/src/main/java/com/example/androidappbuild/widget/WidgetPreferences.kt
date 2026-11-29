package com.example.androidappbuild.widget

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Snapshot of user-configurable widget icon settings.
 */
data class WidgetSettings(
    val isGrayscaleIcon: Boolean = false,
    val useSimProviderForIcon: Boolean = false,
)

/**
 * Persistent SharedPreferences store for widget icon appearance and provider source settings.
 */
class WidgetPreferences(context: Context) {
    private val prefs: SharedPreferences =
        (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isGrayscaleIcon: Boolean
        get() = prefs.getBoolean(KEY_GRAYSCALE_ICON, false)
        set(value) {
            prefs.edit { putBoolean(KEY_GRAYSCALE_ICON, value) }
        }

    var useSimProviderForIcon: Boolean
        get() = prefs.getBoolean(KEY_USE_SIM_PROVIDER_FOR_ICON, false)
        set(value) {
            prefs.edit { putBoolean(KEY_USE_SIM_PROVIDER_FOR_ICON, value) }
        }

    fun getSettings(): WidgetSettings = WidgetSettings(
        isGrayscaleIcon = isGrayscaleIcon,
        useSimProviderForIcon = useSimProviderForIcon,
    )

    companion object {
        const val PREFS_NAME = "carrier_widget_prefs"
        private const val KEY_GRAYSCALE_ICON = "grayscale_icon"
        private const val KEY_USE_SIM_PROVIDER_FOR_ICON = "use_sim_provider_for_icon"
    }
}
