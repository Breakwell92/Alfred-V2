package co.dbdigital.alfred.ui.tools

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.data.Effort
import co.dbdigital.alfred.data.MAX_HEADS_UP_DAYS
import co.dbdigital.alfred.ui.components.AlfredCard
import co.dbdigital.alfred.ui.components.AlfredTextField
import co.dbdigital.alfred.ui.components.PrimaryButton
import co.dbdigital.alfred.ui.components.SecondaryButton
import co.dbdigital.alfred.ui.components.SectionHeader
import co.dbdigital.alfred.ui.theme.AlfredTheme
import kotlinx.coroutines.launch

/** A text field the setup buttons can scroll to and focus. */
private class FieldTarget {
    val focus = FocusRequester()
    @OptIn(ExperimentalFoundationApi::class)
    val bringIntoView = BringIntoViewRequester()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ToolsScreen(onBack: () -> Unit, vm: ToolsViewModel = hiltViewModel()) {
    val loaded by vm.settings.collectAsStateWithLifecycle()
    val serverPing by vm.serverPing.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val apiKeyField = remember { FieldTarget() }
    val serverField = remember { FieldTarget() }
    // Re-check whenever the saved server changes (including the first load).
    LaunchedEffect(loaded?.serverUrl, loaded?.serverToken) { if (loaded != null) vm.checkServer() }

    fun jumpTo(target: FieldTarget) {
        scope.launch {
            target.bringIntoView.bringIntoView()
            target.focus.requestFocus()
        }
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Box(
            Modifier.size(44.dp).clickable(onClick = onBack),
            contentAlignment = Alignment.CenterStart,
        ) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = AlfredTheme.colors.textMuted)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Tools", style = MaterialTheme.typography.displaySmall, color = AlfredTheme.colors.text)
            Text(
                "What Alfred can reach, and how.",
                style = MaterialTheme.typography.bodyMedium,
                color = AlfredTheme.colors.textMuted,
            )
        }
        val s = loaded ?: return@Column

        StatusCard(s.model, serverState(s.serverUrl, s.serverToken, serverPing))

        NameSection(s.userName, vm::setUserName)

        Section("Setup") {
            SetupSection(
                apiKeySet = !s.apiKey.isNullOrBlank(),
                serverConfigured = !s.serverUrl.isNullOrBlank() && !s.serverToken.isNullOrBlank(),
                onAddApiKey = { jumpTo(apiKeyField) },
                onAddServer = { jumpTo(serverField) },
            )
        }

        Section("Claude") {
            // Edited values are keyed on the stored value so they reset after a save/reload.
            var apiKey by remember(s.apiKey) { mutableStateOf(s.apiKey.orEmpty()) }
            var show by remember { mutableStateOf(false) }
            AlfredTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = "Anthropic API key",
                modifier = Modifier.fillMaxWidth().target(apiKeyField),
                visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PrimaryButton(
                    text = if (apiKey.isBlank()) "Clear key" else "Save key",
                    onClick = { vm.setApiKey(apiKey) },
                    enabled = apiKey.trim() != s.apiKey.orEmpty(),
                )
                ShowHide(show) { show = it }
            }

            var model by remember(s.model) { mutableStateOf(s.model) }
            AlfredTextField(value = model, onValueChange = { model = it }, label = "Model", modifier = Modifier.fillMaxWidth())
            PrimaryButton(
                text = "Save model",
                onClick = { if (model.isNotBlank()) vm.setModel(model.trim()) else model = s.model },
                enabled = model.trim() != s.model,
            )

            FieldLabel("Effort")
            EffortPicker(s.effort, vm::setEffort)
        }

        Section("Alfred server") { ServerSection(vm, s.serverUrl, s.serverToken, serverField) }

        Section("Voice") { VoicePicker(vm, s.voiceName) }

        Section("Calendar") { CalendarPicker(vm, s.defaultCalendarId) }

        Section("Birthdays") { HeadsUpControl(s.birthdayHeadsUpDays, vm::setBirthdayHeadsUpDays) }

        Spacer(Modifier.size(16.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.target(t: FieldTarget) = bringIntoViewRequester(t.bringIntoView).focusRequester(t.focus)

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader(title)
        AlfredCard(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = AlfredTheme.colors.textMuted)
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = AlfredTheme.colors.textMuted)
}

@Composable
private fun ShowHide(show: Boolean, onChange: (Boolean) -> Unit) {
    TextButton(onClick = { onChange(!show) }) {
        Text(if (show) "Hide" else "Show", color = AlfredTheme.colors.accent)
    }
}

/** Model, server and speech at a glance. */
@Composable
private fun StatusCard(model: String, server: ServerState) {
    val colors = AlfredTheme.colors
    AlfredCard(Modifier.fillMaxWidth()) {
        StatusRow("Model", model)
        HorizontalDivider(color = colors.hairline)
        StatusRow(
            "Alfred server",
            when (server) {
                ServerState.NOT_SET_UP -> "Not set up"
                ServerState.CHECKING -> "Checking…"
                ServerState.ONLINE -> "Online"
                ServerState.OFFLINE -> "Offline"
            },
            dot = server == ServerState.ONLINE,
        )
        HorizontalDivider(color = colors.hairline)
        StatusRow("Speech", "Android built-in")
    }
}

@Composable
private fun StatusRow(label: String, value: String, dot: Boolean = false) {
    val colors = AlfredTheme.colors
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (dot) {
                Box(Modifier.size(16.dp).background(colors.accentSoft, CircleShape), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(8.dp).background(colors.accent, CircleShape))
                }
                Spacer(Modifier.width(6.dp))
            }
            Text(value, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = colors.text)
        }
    }
}

@Composable
private fun NameSection(saved: String?, onSave: (String?) -> Unit) {
    var name by remember(saved) { mutableStateOf(saved.orEmpty()) }
    Section("Your name") {
        AlfredTextField(
            value = name,
            onValueChange = { name = it },
            label = "What should Alfred call you?",
            placeholder = "Dan",
            modifier = Modifier.fillMaxWidth(),
        )
        PrimaryButton("Save name", onClick = { onSave(name) }, enabled = name.trim() != saved.orEmpty())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EffortPicker(selected: Effort, onSelect: (Effort) -> Unit) {
    val colors = AlfredTheme.colors
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        Effort.entries.forEachIndexed { i, e ->
            SegmentedButton(
                selected = selected == e,
                onClick = { onSelect(e) },
                shape = SegmentedButtonDefaults.itemShape(i, Effort.entries.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = colors.accentSoft,
                    activeContentColor = colors.accent,
                    activeBorderColor = colors.accentLine,
                    inactiveContainerColor = colors.surface,
                    inactiveContentColor = colors.textMuted,
                    inactiveBorderColor = colors.hairline,
                ),
            ) { Text(e.name.lowercase().replaceFirstChar { it.uppercase() }) }
        }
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
    FieldLabel("Birthday heads-up")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        SecondaryButton("-", onClick = { onChange(days - 1) }, enabled = days > 0)
        Text(headsUpLabel(days), style = MaterialTheme.typography.bodyLarge, color = AlfredTheme.colors.text)
        SecondaryButton("+", onClick = { onChange(days + 1) }, enabled = days < MAX_HEADS_UP_DAYS)
    }
}

@Composable
private fun ColumnScope.ServerSection(vm: ToolsViewModel, savedUrl: String?, savedToken: String?, addressField: FieldTarget) {
    val status by vm.serverStatus.collectAsStateWithLifecycle()
    var url by remember(savedUrl) { mutableStateOf(savedUrl.orEmpty()) }
    var token by remember(savedToken) { mutableStateOf(savedToken.orEmpty()) }
    var show by remember { mutableStateOf(false) }
    AlfredTextField(
        value = url,
        onValueChange = { url = it },
        label = "Server address",
        placeholder = "mac.tailnet.ts.net",
        modifier = Modifier.fillMaxWidth().target(addressField),
    )
    AlfredTextField(
        value = token,
        onValueChange = { token = it },
        label = "Server token",
        modifier = Modifier.fillMaxWidth(),
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
    )
    ShowHide(show) { show = it }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PrimaryButton(
            text = "Save server",
            onClick = { vm.saveServer(url, token) },
            enabled = url.trim() != savedUrl.orEmpty() || token.trim() != savedToken.orEmpty(),
        )
        SecondaryButton(
            text = "Test connection",
            onClick = { vm.testConnection(url, token) },
            enabled = url.isNotBlank() && token.isNotBlank(),
        )
    }
    status?.let { Hint(it) }
}

@Composable
private fun VoicePicker(vm: ToolsViewModel, selected: String?) {
    LaunchedEffect(Unit) { vm.loadVoices() }
    val voices by vm.voices.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val label = voices?.firstOrNull { it.name == selected }?.label ?: "Phone default"
    FieldLabel("Alfred's voice")
    Box {
        SecondaryButton(label, onClick = { open = true }, modifier = Modifier.fillMaxWidth())
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Phone default") }, onClick = { vm.chooseVoice(null); open = false })
            voices.orEmpty().forEach { v ->
                DropdownMenuItem(text = { Text(v.label) }, onClick = { vm.chooseVoice(v.name); open = false })
            }
        }
    }
    if (voices?.isEmpty() == true) Hint("No UK voices found. Check the phone's text-to-speech settings.")
    else Hint("Picking a voice plays a sample.")
}

@Composable
private fun CalendarPicker(vm: ToolsViewModel, selectedId: Long?) {
    val context = LocalContext.current
    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
        PackageManager.PERMISSION_GRANTED
    LaunchedEffect(granted) { if (granted) vm.loadCalendars() }
    FieldLabel("Default calendar for new events")
    if (!granted) {
        Hint("Allow calendar access in the setup steps above first.")
        return
    }
    val cals by vm.writableCalendars.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val label = cals?.firstOrNull { it.id == selectedId }
        ?.let { "${it.name} (${it.accountName})" } ?: "Automatic"
    Box {
        SecondaryButton(label, onClick = { open = true }, modifier = Modifier.fillMaxWidth())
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
