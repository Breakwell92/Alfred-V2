package co.dbdigital.alfred.ui.home

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import android.provider.Settings

/** [isDefaultAssistant] is null when it cannot be determined. */
data class SetupStatus(
    val micGranted: Boolean,
    val calendarGranted: Boolean,
    val apiKeySet: Boolean,
    val isDefaultAssistant: Boolean?,
    val serverConfigured: Boolean,
    val notificationsGranted: Boolean,
    val exactAlarmsAllowed: Boolean,
    /** READ_SMS, SEND_SMS and READ_CONTACTS, which a sideloaded Alfred only gets after "Allow restricted settings". */
    val textsGranted: Boolean,
) {
    /** Everything is in place; an unknown default-assistant state does not hold setup back. */
    val complete: Boolean
        get() = micGranted && calendarGranted && apiKeySet && isDefaultAssistant != false && serverConfigured &&
            notificationsGranted && exactAlarmsAllowed && textsGranted

    /** How many steps are still to do, counted the same way as [complete]. */
    val stepsLeft: Int
        get() = listOf(
            micGranted, calendarGranted, apiKeySet, isDefaultAssistant != false, serverConfigured,
            notificationsGranted, exactAlarmsAllowed, textsGranted,
        ).count { !it }
}

/** What the Texts row asks for: reading and sending texts, and contacts to name and find people. */
val TEXTS_PERMISSIONS = arrayOf(
    Manifest.permission.READ_SMS,
    Manifest.permission.SEND_SMS,
    Manifest.permission.READ_CONTACTS,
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

/** POST_NOTIFICATIONS is a runtime permission from API 33; before that it is always granted. */
fun readNotificationsGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/** canScheduleExactAlarms exists from API 31; before that exact alarms are always allowed. */
fun readExactAlarmsAllowed(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()

/**
 * The notification permission is asked for once by itself, the first time the app opens without
 * it (API 33+, where it is a runtime permission); after that only the setup row asks.
 */
fun shouldAutoAskNotifications(sdkInt: Int, granted: Boolean, askedBefore: Boolean): Boolean =
    sdkInt >= Build.VERSION_CODES.TIRAMISU && !granted && !askedBefore
