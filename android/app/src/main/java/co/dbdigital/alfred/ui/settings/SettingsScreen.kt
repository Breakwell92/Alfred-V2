package co.dbdigital.alfred.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val loaded by vm.settings.collectAsStateWithLifecycle()
    val s = loaded
    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(onClick = onBack) { Text("Back") }
        Text("Settings")
        if (s == null) return@Column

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
            onValueChange = { model = it; if (it.isNotBlank()) vm.setModel(it.trim()) },
            label = { Text("Model") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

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
    }
}
