package de.fernfahrer.fahrtenbuch.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import de.fernfahrer.fahrtenbuch.data.TruckBluetooth
import de.fernfahrer.fahrtenbuch.work.TruckBluetoothDevices

/**
 * Einstellung „Erinnerung über LKW-Bluetooth“: gekoppeltes Gerät des LKW wählen oder ausschalten.
 * Gilt nur für dieses Gerät (z. B. das Tablet im LKW).
 */
@Composable
internal fun TruckBluetoothSetting(truck: TruckBluetooth?, onChange: (TruckBluetooth?) -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    var devices by remember { mutableStateOf<List<TruckBluetooth>?>(null) }

    fun openPicker() {
        val list = TruckBluetoothDevices.bonded(context)
        when {
            list == null -> onMessage("Dieses Gerät hat kein Bluetooth.")
            list.isEmpty() && truck == null -> onMessage("Keine gekoppelten Bluetooth-Geräte gefunden. Bitte zuerst in den Android-Einstellungen mit dem LKW koppeln.")
            else -> devices = list
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openPicker() else onMessage("Ohne „Geräte in der Nähe“ kann die App das LKW-Bluetooth nicht erkennen.")
    }

    Column {
        Text("Erinnerung über LKW-Bluetooth", style = MaterialTheme.typography.titleSmall)
        Text(
            "Verbindet sich dieses Gerät mit dem Bluetooth des LKW und es läuft keine Arbeit, fragt die App " +
                "„Arbeit beginnen?“. Wird die Verbindung getrennt (LKW aus), während die Arbeit läuft, fragt sie, " +
                "ob die Arbeit noch läuft – „Arbeit beenden“ öffnet die App mit der km-Abfrage. Gilt nur für dieses Gerät.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.padding(top = 8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Bluetooth, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text(truck?.name ?: "Aus", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = {
                val p = TruckBluetoothDevices.permission
                if (p != null && !TruckBluetoothDevices.hasPermission(context)) permission.launch(p) else openPicker()
            }) { Text(if (truck == null) "Gerät wählen" else "Ändern") }
        }
    }

    devices?.let { list ->
        AlertDialog(
            onDismissRequest = { devices = null },
            icon = { Icon(Icons.Rounded.Bluetooth, null) },
            title = { Text("Bluetooth des LKW") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    item { DeviceRow("Aus", selected = truck == null) { onChange(null); devices = null } }
                    items(list, key = { it.address }) { d ->
                        DeviceRow(d.name, selected = truck?.address.equals(d.address, ignoreCase = true)) {
                            onChange(d)
                            devices = null
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { devices = null }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun DeviceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
