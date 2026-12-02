package co.dbdigital.alfred.ui.home

import android.content.Context
import android.provider.Settings

/** [isDefaultAssistant] is null when it cannot be determined. */
data class SetupStatus(
    val micGranted: Boolean,
    val calendarGranted: Boolean,
    val apiKeySet: Boolean,
    val isDefaultAssistant: Boolean?,
)

/** Compares the flattened `voice_interaction_service` component's package with ours. */
fun isOurAssistant(flattenedComponent: String?, ourPackage: String): Boolean? {
    if (flattenedComponent == null) return null
    if (!flattenedComponent.contains('/')) return false
    return flattenedComponent.substringBefore('/') == ourPackage
}

fun readIsDefaultAssistant(context: Context): Boolean? = try {
    val value = Settings.Secure.getString(context.contentResolver, "voice_interaction_service")
    isOurAssistant(value, context.packageName)
} catch (e: Exception) {
    null
}
