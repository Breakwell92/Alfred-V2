package co.dbdigital.alfred.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.data.Effort
import co.dbdigital.alfred.data.MAX_HEADS_UP_DAYS
import co.dbdigital.alfred.ui.tools.SetupSection

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val loaded by vm.settings.collectAsStateWithLifecycle()
    val s = loaded
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(onClick = onBack) { Text("Back") }
        Text("Settings")
        if (s == null) return@Column

        // The API key and server rows' buttons point at the fields below on this same screen.
        SetupSection(
            apiKeySet = !s.apiKey.isNullOrBlank(),
            serverConfigured = !s.serverUrl.isNullOrBlank() && !s.serverToken.isNullOrBlank(),
            onOpenSettings = {},
        )

        // Edited values are keyed on the stored value so they reset after a save/reload.
        var apiKey by remember(s.apiKey) { mutableStateOf(s.apiKey.orEmpty()) }
        var show by remember { mutableStateOf(false) }
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text("Anthropic API key") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = { TextButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") } },
        )
        Button(onClick = { vm.setApiKey(apiKey) }, enabled = apiKey.trim() != s.apiKey.orEmpty()) {
            Text(if (apiKey.isBlank()) "Clear key" else "Save key")
        }

        var model by remember(s.model) { mutableStateOf(s.model) }
        OutlinedTextField(
            value = model,
            onValueChange = { model = it },
            label = { Text("Model") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = { if (model.isNotBlank()) vm.setModel(model.trim()) else model = s.model },
            enabled = model.trim() != s.model,
        ) { Text("Save model") }

        Text("Effort")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            Effort.entries.forEachIndexed { i, e ->
                SegmentedButton(
                    selected = s.effort == e,
                    onClick = { vm.setEffort(e) },
                    shape = SegmentedButtonDefaults.itemShape(i, Effort.entries.size),
                ) { Text(e.name.lowercase().replaceFirstChar { it.uppercase() }) }
            }
        }

        HeadsUpControl(s.birthdayHeadsUpDays, vm::setBirthdayHeadsUpDays)

        ServerSection(vm, s.serverUrl, s.serverToken)

        VoicePicker(vm, s.voiceName)

        CalendarPicker(vm, s.defaultCalendarId)
    }
}

/** "Off" at 0, otherwise "7 days before". */
internal fun headsUpLabel(days: Int) = when (days) {
    0 -> "Off"
    1 -> "1 day before"
    else -> "$days days before"
}

@Composable
private fun HeadsUpControl(days: Int, onChange: (Int) -> Unit) {
    Text("Birthday heads-up")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        OutlinedButton(onClick = { onChange(days - 1) }, enabled = days > 0) { Text("-") }
        Text(headsUpLabel(days))
        OutlinedButton(onClick = { onChange(days + 1) }, enabled = days < MAX_HEADS_UP_DAYS) { Text("+") }
    }
}

@Composable
private fun ServerSection(vm: SettingsViewModel, savedUrl: String?, savedToken: String?) {
    val status by vm.serverStatus.collectAsStateWithLifecycle()
    var url by remember(savedUrl) { mutableStateOf(savedUrl.orEmpty()) }
    var token by remember(savedToken) { mutableStateOf(savedToken.orEmpty()) }
    var show by remember { mutableStateOf(false) }
    Text("Alfred server")
    OutlinedTextField(
        value = url,
        onValueChange = { url = it },
        label = { Text("Server address") },
        placeholder = { Text("mac.tailnet.ts.net") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = token,
        onValueChange = { token = it },
        label = { Text("Server token") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = { TextButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") } },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = { vm.saveServer(url, token) },
            enabled = url.trim() != savedUrl.orEmpty() || token.trim() != savedToken.orEmpty(),
        ) { Text("Save server") }
        OutlinedButton(
            onClick = { vm.testConnection(url, token) },
            enabled = url.isNotBlank() && token.isNotBlank(),
        ) { Text("Test connection") }
    }
    status?.let { Text(it) }
}

@Composable
private fun VoicePicker(vm: SettingsViewModel, selected: String?) {
    LaunchedEffect(Unit) { vm.loadVoices() }
    val voices by vm.voices.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val label = voices?.firstOrNull { it.name == selected }?.label ?: "Phone default"
    Text("Alfred's voice")
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text(label) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Phone default") }, onClick = { vm.chooseVoice(null); open = false })
            voices.orEmpty().forEach { v ->
                DropdownMenuItem(text = { Text(v.label) }, onClick = { vm.chooseVoice(v.name); open = false })
            }
        }
    }
    if (voices?.isEmpty() == true) Text("No UK voices found. Check the phone's text-to-speech settings.")
    else Text("Picking a voice plays a sample.")
}

@Composable
private fun CalendarPicker(vm: SettingsViewModel, selectedId: Long?) {
    val context = LocalContext.current
    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
        PackageManager.PERMISSION_GRANTED
    LaunchedEffect(granted) { if (granted) vm.loadCalendars() }
    Text("Default calendar for new events")
    if (!granted) {
        Text("Allow calendar access in the setup steps above first.")
        return
    }
    val cals by vm.writableCalendars.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val label = cals?.firstOrNull { it.id == selectedId }
        ?.let { "${it.name} (${it.accountName})" } ?: "Automatic"
    Box {
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text(label) }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        DropdownMenuItem(text = { Text("Automatic") }, onClick = { vm.setDefaultCalendar(null); open = false })
        cals.orEmpty().forEach { c ->
            DropdownMenuItem(
                text = { Text("${c.name} (${c.accountName})") },
                onClick = { vm.setDefaultCalendar(c.id); open = false },
            )
        }
    }
    }
}
