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
import androidx.compose.material.icons.filled.MoveDown
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.synchrofazotron.R
import pl.synchrofazotron.core.net.Found
import pl.synchrofazotron.core.net.PanelClient
import pl.synchrofazotron.core.play.PhonePlayer
import pl.synchrofazotron.core.play.Tidal
import pl.synchrofazotron.core.prefs.KnownDevice
import pl.synchrofazotron.core.prefs.phoneId
import pl.synchrofazotron.ui.theme.Spacing

/**
 * "Where should it play?", like the Cast button: this phone or a device at home.
 * [current] = the key of the device chosen now, null = this phone. [onPhone] with
 * true = and take the music from that device, whoever started it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaceSheet(
    known: State<List<KnownDevice>>,
    current: String?,
    moving: Boolean,
    onPhone: (take: Boolean) -> Unit,
    onTidal: (track: String, from: String) -> Unit,
    onDevice: (KnownDevice) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    val devices by known
    // asked when the sheet opens: is anybody there? (missing = still asking)
    val found = remember { mutableStateMapOf<String, Found?>() }
    val here = devices.firstOrNull { it.url == current }
    val context = LocalContext.current
    // what the device plays: does it come along to the phone?
    var music by remember { mutableStateOf(Music.None) }
    var tidal by remember { mutableStateOf("") }
    LaunchedEffect(here?.address) {
        if (here == null) return@LaunchedEffect
        val phone = PhonePlayer.get(context)
        val (q, playing) = withContext(Dispatchers.IO) {
            val c = PanelClient(here.address)
            try {
                runCatching { c.queue() }.getOrNull() to
                    runCatching { c.status().sources.firstOrNull { it.playing } }.getOrNull()
            } finally { c.close() }
        }
        music = when {
            playing == null -> Music.None
            q == null || !q.playing || !phone.canTake(q) -> Music.Stays
            q.owner == phoneId(context) -> Music.Moves
            else -> Music.CanMove
        }
        tidal = playing?.tidal.orEmpty().takeIf { Tidal.installed(context) }.orEmpty()
    }
    LaunchedEffect(devices.map { it.url }) {
        devices.forEach { d ->
            launch {
                found[d.url] = d.find()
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
                when (music) {
                    Music.Moves -> stringResource(R.string.place_comes, here?.name.orEmpty())
                    Music.Stays, Music.CanMove -> stringResource(R.string.place_stays, here?.name.orEmpty())
                    Music.None -> stringResource(R.string.place_phone_note)
                },
                selected = current == null, onClick = { onPhone(false) },
            )
            if (tidal.isNotEmpty() && here != null) {
                PlaceRow(
                    Icons.Filled.Waves, stringResource(R.string.place_tidal),
                    stringResource(R.string.place_take_note, here.name),
                    selected = false, onClick = { onTidal(tidal, here.address) },
                )
            }
            if (music == Music.CanMove) {
                PlaceRow(
                    Icons.Filled.MoveDown, stringResource(R.string.place_take),
                    stringResource(R.string.place_take_note, here?.name.orEmpty()),
                    selected = false, onClick = { onPhone(true) },
                )
            }
            devices.forEach { d ->
                val asked = d.url in found
                val at = found[d.url]?.address
                PlaceRow(
                    Icons.Filled.Speaker, d.name,
                    when {
                        at != null -> at.removePrefix("http://")
                        asked -> stringResource(R.string.place_offline)
                        else -> stringResource(R.string.place_checking)
                    },
                    selected = d.url == current,
                    faded = asked && at == null,
                    onClick = { onDevice(d) },
                )
            }
            HorizontalDivider(Modifier.padding(vertical = Spacing.xs3))
            PlaceRow(Icons.Filled.Add, stringResource(R.string.place_add), "", selected = false, onClick = onAdd)
        }
    }
}

/** The music on the device when this phone is picked instead of it. */
private enum class Music { None, Stays, CanMove, Moves }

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
