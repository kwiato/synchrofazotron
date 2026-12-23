package pl.synchrofazotron.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.synchrofazotron.R
import pl.synchrofazotron.core.net.PanelClient
import pl.synchrofazotron.core.prefs.KnownDevice
import pl.synchrofazotron.ui.theme.Spacing

/**
 * "Where should it play?", like the Cast button: this phone or a device at home.
 * [current] = the address of the device playing now, null = this phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaceSheet(
    devices: List<KnownDevice>,
    current: String?,
    moving: Boolean,
    onPhone: () -> Unit,
    onDevice: (KnownDevice) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    // asked when the sheet opens: is anybody there? (missing = still asking)
    val alive = remember { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(devices) {
        devices.forEach { d ->
            launch {
                alive[d.url] = withContext(Dispatchers.IO) {
                    val c = PanelClient(d.url)
                    try { c.health() } finally { c.close() }
                }
            }
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.fillMaxWidth().padding(bottom = Spacing.sm)) {
            Text(
                stringResource(R.string.place_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = Spacing.sm),
            )
            // phone -> home takes the music along, so say it before the tap
            if (moving) {
                Text(
                    stringResource(R.string.place_moves),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.sm),
                )
            }
            PlaceRow(
                Icons.Filled.PhoneAndroid, stringResource(R.string.place_phone),
                stringResource(R.string.place_phone_note), selected = current == null, onClick = onPhone,
            )
            devices.forEach { d ->
                val up = alive[d.url]
                PlaceRow(
                    Icons.Filled.Speaker, d.name,
                    when (up) {
                        null -> stringResource(R.string.place_checking)
                        true -> d.url.removePrefix("http://")
                        false -> stringResource(R.string.place_offline)
                    },
                    selected = d.url == current,
                    faded = up == false,
                    onClick = { onDevice(d) },
                )
            }
            HorizontalDivider(Modifier.padding(vertical = Spacing.xs3))
            PlaceRow(Icons.Filled.Add, stringResource(R.string.place_add), "", selected = false, onClick = onAdd)
        }
    }
}

@Composable
private fun PlaceRow(
    icon: ImageVector,
    title: String,
    note: String,
    selected: Boolean,
    faded: Boolean = false,
    onClick: () -> Unit,
) {
    val ink: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (faded) 0.5f else 1f)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = ink)
        Column(Modifier.weight(1f).padding(horizontal = Spacing.xs)) {
            Text(title, color = ink, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
            if (note.isNotEmpty()) {
                Text(
                    note, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (selected) Icon(Icons.Filled.Check, stringResource(R.string.place_selected), Modifier.size(20.dp))
    }
}
