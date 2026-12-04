package co.dbdigital.alfred.ui.reminders

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.ui.theme.AlfredTheme

/** The Reminders screen: tap to finish (or skip a repeating one), swipe to cancel. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemindersScreen(onBack: () -> Unit, vm: RemindersViewModel = hiltViewModel()) {
    val colors = AlfredTheme.colors
    val rows by vm.rows.collectAsStateWithLifecycle()
    Column(
        Modifier.fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 20.dp),
    ) {
        Row(
            Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                .clickable(role = Role.Button, onClick = onBack)
                .semantics { contentDescription = "Back" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null, tint = colors.text)
        }
        Text(
            "Reminders",
            style = MaterialTheme.typography.headlineMedium,
            color = colors.text,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        if (rows.isEmpty()) {
            Text(NO_REMINDERS_MESSAGE, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues(),
        ) {
            items(rows, key = { it.id }) { row ->
                val dismiss = rememberSwipeToDismissBoxState(
                    confirmValueChange = { value ->
                        if (value != SwipeToDismissBoxValue.Settled) vm.cancel(row.id)
                        value != SwipeToDismissBoxValue.Settled
                    },
                )
                SwipeToDismissBox(
                    state = dismiss,
                    enableDismissFromStartToEnd = false,
                    backgroundContent = {
                        Row(
                            Modifier.fillMaxSize().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) { Text("Cancel", color = colors.error) }
                    },
                ) {
                    Column(Modifier.fillMaxWidth().background(colors.background)) {
                        Column(
                            Modifier.fillMaxWidth()
                                .defaultMinSize(minHeight = 58.dp)
                                .clickable(role = Role.Button) { vm.tap(row.id) }
                                .padding(vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(row.text, style = MaterialTheme.typography.bodyLarge, color = colors.text)
                            val detail = listOfNotNull(row.whenLabel, row.repeatLabel)
                                .joinToString(" · ")
                            if (detail.isNotEmpty()) {
                                Text(
                                    detail,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontWeight = if (row.overdue) FontWeight.Medium else FontWeight.Normal,
                                    ),
                                    color = if (row.overdue) colors.error else colors.textMuted,
                                )
                            }
                        }
                        HorizontalDivider(color = colors.hairline)
                    }
                }
            }
        }
    }
}
