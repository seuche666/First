package de.fernfahrer.fahrtenbuch.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.fernfahrer.fahrtenbuch.sync.SyncSetup
import de.fernfahrer.fahrtenbuch.sync.SyncState
import de.fernfahrer.fahrtenbuch.sync.SyncStatusText
import de.fernfahrer.fahrtenbuch.ui.components.SectionCard
import kotlinx.coroutines.delay

/** Einstellungen → „Abgleich“: Tablet und Handy über die eigene NAS (PocketBase, nur Tailscale). */
@Composable
internal fun SyncSection(vm: SyncViewModel = viewModel(factory = SyncViewModel.Factory)) {
    val account by vm.account.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val pending by vm.pending.collectAsStateWithLifecycle(0)
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val confirm by vm.confirm.collectAsStateWithLifecycle()
    var confirmLogout by remember { mutableStateOf(false) }

    SectionCard(title = "Abgleich", icon = Icons.Rounded.CloudSync) {
        val acc = account
        if (acc == null) {
            LoginForm(vm, busy != null)
        } else {
            // „vor 2 Min.“ jede halbe Minute aktualisieren
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(Unit) {
                while (true) {
                    delay(30_000)
                    now = System.currentTimeMillis()
                }
            }
            // Angemeldet, aber noch kein Abgleich gelaufen
            val shown = if (state is SyncState.Off) SyncState.Ok(0) else state
            val status = SyncStatusText.describe(shown, pending, now)
            Text(
                status.title,
                style = MaterialTheme.typography.titleSmall,
                color = if (status.problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            status.detail?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Angemeldet als ${acc.email} · ${acc.serverUrl}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(onClick = vm::syncNow, enabled = busy == null, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Rounded.Sync, null)
                Spacer(Modifier.width(8.dp))
                Text("Jetzt abgleichen")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { confirmLogout = true }, enabled = busy == null, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.AutoMirrored.Rounded.Logout, null)
                Spacer(Modifier.width(8.dp))
                Text("Abmelden")
            }
        }
        busy?.let {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
        }
        message?.let { (text, error) ->
            Spacer(Modifier.height(10.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
    }

    confirm?.let { plan ->
        val (title, text, action) = when (plan) {
            SyncSetup.Plan.UPLOAD_ALL -> Triple(
                "Daten auf die NAS hochladen?",
                "Auf der NAS liegt noch nichts. Die Daten dieses Geräts werden zuerst gesichert " +
                    "(Download/Fahrtenbuch) und dann hochgeladen.\n\nZeichnet dieses Gerät die Strecke auf, " +
                    "bleibt es das Aufzeichnungsgerät, und seine Erinnerungen gehen aus – sie kommen dann auf " +
                    "dem zweiten Gerät.",
                "Hochladen",
            )
            SyncSetup.Plan.DOWNLOAD -> Triple(
                "Daten von der NAS holen?",
                "Auf der NAS liegen schon Daten. Sie werden auf dieses Gerät geholt.",
                "Holen",
            )
            SyncSetup.Plan.ASK_REPLACE -> Triple(
                "Daten auf diesem Gerät ersetzen?",
                "Auf der NAS liegen schon Daten. Daten auf diesem Gerät durch die Daten von der NAS " +
                    "ersetzen? Vorher wird gesichert (Download/Fahrtenbuch).\n\nDie Daten auf der NAS " +
                    "werden dabei nicht verändert.",
                "Ersetzen",
            )
        }
        AlertDialog(
            onDismissRequest = vm::cancelSetup,
            icon = { Icon(Icons.Rounded.CloudSync, null) },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = vm::confirmSetup) { Text(action) } },
            dismissButton = { TextButton(onClick = vm::cancelSetup) { Text("Abbrechen") } },
        )
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            icon = { Icon(Icons.AutoMirrored.Rounded.Logout, null) },
            title = { Text("Abmelden?") },
            text = {
                Text(
                    "Die Daten bleiben auf diesem Gerät und auf der NAS. Es wird nur nicht mehr abgeglichen. " +
                        "Noch nicht hochgeladene Änderungen werden beim nächsten Anmelden nicht automatisch übernommen.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    vm.logout()
                }) { Text("Abmelden") }
            },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun LoginForm(vm: SyncViewModel, busy: Boolean) {
    val address by vm.address.collectAsStateWithLifecycle()
    val email by vm.email.collectAsStateWithLifecycle()
    val password by vm.password.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Tablet und Handy mit denselben Daten: Der Abgleich läuft über deine eigene PocketBase auf der NAS, " +
                "nur über Tailscale. Ohne Abgleich bleiben alle Daten nur auf diesem Gerät.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = address,
            onValueChange = { vm.address.value = it.trim() },
            label = { Text("Server-Adresse") },
            placeholder = { Text("100.x.x.x:8091") },
            supportingText = { Text("Tailscale-Adresse der NAS, Port 8091") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
        )
        OutlinedButton(onClick = vm::test, enabled = !busy && address.isNotBlank(), modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Icon(Icons.Rounded.NetworkCheck, null)
            Spacer(Modifier.width(8.dp))
            Text("Testen")
        }
        OutlinedTextField(
            value = email,
            onValueChange = { vm.email.value = it },
            label = { Text("E-Mail") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
        )
        OutlinedTextField(
            value = password,
            onValueChange = { vm.password.value = it },
            label = { Text("Passwort") },
            supportingText = { Text("Wird verschlüsselt auf diesem Gerät gespeichert.") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
        )
        FilledTonalButton(
            onClick = vm::login,
            enabled = !busy && address.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            Icon(Icons.Rounded.CloudSync, null)
            Spacer(Modifier.width(8.dp))
            Text("Anmelden")
        }
    }
}
