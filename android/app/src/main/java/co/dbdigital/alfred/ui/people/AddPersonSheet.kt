package co.dbdigital.alfred.ui.people

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState

/** A bottom sheet that adds a person: name, optional relationship and optional birthday. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPersonSheet(vm: PeopleViewModel, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var relationship by rememberSaveable { mutableStateOf("") }
    var month by rememberSaveable { mutableStateOf<Int?>(null) }
    var day by rememberSaveable { mutableStateOf<Int?>(null) }
    var year by rememberSaveable { mutableStateOf("") }
    val message by vm.message.collectAsState()
    val birthdayMessage by vm.birthdayMessage.collectAsState()
    DisposableEffect(Unit) { onDispose { vm.clearMessage(); vm.clearBirthdayMessage() } }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).navigationBarsPadding().imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Add someone", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = name,
                onValueChange = { name = it; vm.clearMessage() },
                label = { Text("Name") },
                singleLine = true,
                isError = message != null,
                supportingText = message?.let { { Text(it) } },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = relationship,
                onValueChange = { relationship = it },
                label = { Text("Relationship (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            BirthdayFields(
                month, day, year,
                onMonth = { month = it; vm.clearBirthdayMessage() },
                onDay = { day = it; vm.clearBirthdayMessage() },
                onYear = { year = it; vm.clearBirthdayMessage() },
                error = birthdayMessage,
            )
            Button(
                onClick = { vm.addPerson(name, relationship, month, day, year, onAdded = onDismiss) },
                enabled = name.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Add") }
        }
    }
}
