package co.dbdigital.alfred.ui.home

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import co.dbdigital.alfred.ui.lists.ListsOverview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val CALENDAR_PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

private fun Context.granted(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

private fun Context.findActivity(): Activity? {
    var c = this
    while (c is android.content.ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Tries each intent in turn; an unresolvable one falls through to the next. */
private fun Context.startFirstAvailable(vararg intents: Intent) {
    for (intent in intents) {
        try {
            startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
            // try the next fallback
        } catch (_: SecurityException) {
            // try the next fallback
        }
    }
}

private fun Context.openAppDetails() = startFirstAvailable(
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
    Intent(Settings.ACTION_SETTINGS),
)

private fun Context.openExactAlarmSettings() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        startFirstAvailable(
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", packageName, null)),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
        )
    } else {
        openAppDetails()
    }
}

private fun Context.openAssistantSettings() = startFirstAvailable(
    Intent("android.settings.MANAGE_DEFAULT_APPS_SETTINGS"),
    Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
    Intent(Settings.ACTION_SETTINGS),
)

@Composable
fun HomeScreen(onOpenSettings: () -> Unit, onOpenList: (String) -> Unit, vm: HomeViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val apiKeySet by vm.apiKeySet.collectAsStateWithLifecycle()
    val serverConfigured by vm.serverConfigured.collectAsStateWithLifecycle()
    var setupExpanded by rememberSaveable { mutableStateOf(false) }
    var mic by remember { mutableStateOf(context.granted(Manifest.permission.RECORD_AUDIO)) }
    var calendar by remember { mutableStateOf(CALENDAR_PERMISSIONS.all { context.granted(it) }) }
    var isDefault by remember { mutableStateOf(readIsDefaultAssistant(context)) }
    var notifications by remember { mutableStateOf(readNotificationsGranted(context)) }
    var exactAlarms by remember { mutableStateOf(readExactAlarmsAllowed(context)) }
    var texts by remember { mutableStateOf(TEXTS_PERMISSIONS.all { context.granted(it) }) }

    fun refresh() {
        mic = context.granted(Manifest.permission.RECORD_AUDIO)
        calendar = CALENDAR_PERMISSIONS.all { context.granted(it) }
        isDefault = readIsDefaultAssistant(context)
        notifications = readNotificationsGranted(context)
        exactAlarms = readExactAlarmsAllowed(context)
        texts = TEXTS_PERMISSIONS.all { context.granted(it) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    val notificationsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    val calendarLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
    val textsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    LaunchedEffect(Unit) {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (shouldAutoAskNotifications(Build.VERSION.SDK_INT, notifications, askedBefore(context, permission))) {
            markAsked(context, permission)
            notificationsLauncher.launch(permission)
        }
    }

    // Once denied with no rationale on offer, the system will not show the dialog again.
    fun permanentlyDenied(vararg permissions: String): Boolean {
        val activity = context.findActivity() ?: return false
        return permissions.any {
            !context.granted(it) && !activity.shouldShowRequestPermissionRationale(it) && askedBefore(context, it)
        }
    }

    val status = SetupStatus(mic, calendar, apiKeySet, isDefault, serverConfigured, notifications, exactAlarms, texts)

    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Alfred", style = MaterialTheme.typography.headlineMedium)
        if (status.complete) {
            TextButton(onClick = { setupExpanded = !setupExpanded }) { Text("Setup") }
        } else {
            Text("Finish these steps to get Alfred ready.", style = MaterialTheme.typography.bodyMedium)
        }
        if (!status.complete || setupExpanded) {

            SetupRow("Microphone", "So Alfred can hear you.", status.micGranted, "Allow microphone") {
                if (permanentlyDenied(Manifest.permission.RECORD_AUDIO)) context.openAppDetails()
                else {
                    markAsked(context, Manifest.permission.RECORD_AUDIO)
                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            SetupRow("Calendar", "So Alfred can read and add events.", status.calendarGranted, "Allow calendar") {
                if (permanentlyDenied(*CALENDAR_PERMISSIONS)) context.openAppDetails()
                else {
                    CALENDAR_PERMISSIONS.forEach { markAsked(context, it) }
                    calendarLauncher.launch(CALENDAR_PERMISSIONS)
                }
            }
            SetupRow("API key", "Your Anthropic key, stored encrypted on this phone.", status.apiKeySet, "Add API key", onOpenSettings)
            SetupRow(
                "Default assistant",
                when (status.isDefaultAssistant) {
                    true -> "Alfred is your digital assistant."
                    false -> "Make Alfred answer the side key."
                    null -> "Check in Settings that Alfred is your digital assistant."
                },
                status.isDefaultAssistant == true,
                "Set as digital assistant",
            ) { context.openAssistantSettings() }
            SetupRow(
                "Alfred server",
                "So Alfred can keep your lists.",
                status.serverConfigured,
                "Add server",
                onOpenSettings,
            )

            SetupRow(
                "Notifications",
                "So reminders and birthdays can show up.",
                status.notificationsGranted,
                "Allow notifications",
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || permanentlyDenied(Manifest.permission.POST_NOTIFICATIONS)) {
                    context.openAppDetails()
                } else {
                    markAsked(context, Manifest.permission.POST_NOTIFICATIONS)
                    notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            SetupRow(
                "Exact alarms",
                "So reminders fire on the minute.",
                status.exactAlarmsAllowed,
                "Allow exact alarms",
            ) { context.openExactAlarmSettings() }
            SetupRow(
                "Texts",
                if (status.textsGranted) "Alfred can read and send texts and find your contacts."
                else "So Alfred can read and send texts and find your contacts. Android blocks this for sideloaded " +
                    "apps until you allow it: App info → ⋮ → Allow restricted settings, then come back and tap Allow texts.",
                status.textsGranted,
                "Allow texts",
            ) {
                // A blocked (restricted) request returns denied with no rationale, so the next tap opens App info.
                if (permanentlyDenied(*TEXTS_PERMISSIONS)) context.openAppDetails()
                else {
                    TEXTS_PERMISSIONS.forEach { markAsked(context, it) }
                    textsLauncher.launch(TEXTS_PERMISSIONS)
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Side key on Samsung", style = MaterialTheme.typography.titleSmall)
                    Text("Settings → Advanced features → Side button → Press and hold → Digital assistant")
                }
            }
        }

        ListsOverview(onOpenList = onOpenList)

        Button(onClick = onOpenSettings, Modifier.fillMaxWidth()) { Text("Settings") }
    }
}

@Composable
private fun SetupRow(title: String, detail: String, done: Boolean, actionLabel: String, onAction: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall)
            }
            if (done) Text("✓", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
            else Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}

// shouldShowRequestPermissionRationale is also false before the first ask, so remember we have asked.
private fun prefs(context: Context) = context.getSharedPreferences("setup", Context.MODE_PRIVATE)
private fun askedBefore(context: Context, permission: String) = prefs(context).getBoolean(permission, false)
private fun markAsked(context: Context, permission: String) = prefs(context).edit().putBoolean(permission, true).apply()
