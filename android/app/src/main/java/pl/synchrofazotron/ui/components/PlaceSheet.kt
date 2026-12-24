package pl.synchrofazotron.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.synchrofazotron.R
import pl.synchrofazotron.core.net.Found
import pl.synchrofazotron.core.net.PanelClient
import pl.synchrofazotron.core.net.Source
import pl.synchrofazotron.core.play.PhonePlayer
import pl.synchrofazotron.core.play.Tidal
import pl.synchrofazotron.core.prefs.KnownDevice
import pl.synchrofazotron.ui.theme.Spacing

/**
 * "Where should it play?", like the Cast button: this phone or a device at home.
 * [current] = the key of the device chosen now, null = this phone.
 *
 * Tapping a row only switches the app; what plays anywhere plays on, because who
 * started the music does not tell who is listening. "Move here", the right part
 * of a row, brings the music there and stops it where it was: to a device what
 * plays on this phone, to this phone what plays on the [current] device.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaceSheet(
    known: State<List<KnownDevice>>,
    current: String?,
    onPhone: (take: Boolean) -> Unit,
    onTidal: (track: String, from: String) -> Unit,
    onDevice: (KnownDevice, take: Boolean) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    val devices by known
    // asked when the sheet opens: is anybody there? (missing = still asking)
    val found = remember { mutableStateMapOf<String, Found?>() }
    val here = devices.firstOrNull { it.url == current }
    val context = LocalContext.current
    val heard = remember { mutableStateMapOf<String, Source?>() }   // what plays there; null = nothing
    var canTake by remember { mutableStateOf(false) }               // could the phone go on with it?
    val phone = remember { PhonePlayer.get(context) }
    val own by phone.track.collectAsState()
    val mine = own?.takeIf { it.playing }
    LaunchedEffect(devices.map { it.url }) {
        devices.forEach { d ->
            launch {
                val at = d.find()
                found[d.url] = at
                if (at == null) return@launch
                val c = PanelClient(at.address)
                try {
                    val status = withContext(Dispatchers.IO) { runCatching { c.status() }.getOrNull() } ?: return@launch
                    heard[d.url] = status.sources.firstOrNull { it.playing }
                    if (d.url != current) return@launch
                    val q = withContext(Dispatchers.IO) { runCatching { c.queue() }.getOrNull() }
                    canTake = q != null && q.playing && phone.canTake(q)
                } finally { c.close() }
            }
        }
    }
    val tidal = heard[current]?.tidal.orEmpty().takeIf { it.isNotEmpty() && Tidal.installed(context) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.fillMaxWidth().padding(bottom = Spacing.sm)) {
            Text(
                stringResource(R.string.place_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = Spacing.sm),
            )
            PlaceRow(
                Icons.Filled.PhoneAndroid, stringResource(R.string.place_phone),
                mine?.let { stringResource(R.string.place_plays, it.title) } ?: stringResource(R.string.place_phone_note),
                selected = current == null,
                onMoveHere = if (canTake) ({ onPhone(true) }) else null,
                onClick = { onPhone(false) },
            )
            if (tidal != null && here != null) {
                PlaceRow(
                    Icons.Filled.Waves, stringResource(R.string.place_tidal),
                    stringResource(R.string.place_take_note, here.name),
                    selected = false, onClick = { onTidal(tidal, found[here.url]?.address ?: here.address) },
                )
            }
            devices.forEach { d ->
                val asked = d.url in found
                val at = found[d.url]?.address
                PlaceRow(
                    Icons.Filled.Speaker, d.name,
                    when {
                        d.url in heard -> heard[d.url]?.let { stringResource(R.string.place_plays, it.detail.ifBlank { it.name }) }
                            ?: stringResource(R.string.place_quiet)
                        asked && at == null -> stringResource(R.string.place_offline)
                        else -> stringResource(R.string.place_checking)
                    },
                    selected = d.url == current,
                    faded = asked && at == null,
                    onMoveHere = if (mine != null && at != null) ({ onDevice(d, true) }) else null,
                    onClick = { onDevice(d, false) },
                )
            }
            HorizontalDivider(Modifier.padding(vertical = Spacing.xs3))
            PlaceRow(Icons.Filled.Add, stringResource(R.string.place_add), "", selected = false, onClick = onAdd)
        }
    }
}

/** Two targets side by side: the place itself and, after a line, [onMoveHere]. */
@Composable
private fun PlaceRow(
    icon: ImageVector,
    title: String,
    note: String,
    selected: Boolean,
    faded: Boolean = false,
    onMoveHere: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val ink: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (faded) 0.5f else 1f)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).fillMaxHeight().clickable(onClick = onClick)
                .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = ink)
            Column(Modifier.weight(1f).padding(horizontal = Spacing.xs)) {
                Text(title, color = ink, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                if (note.isNotEmpty()) {
                    Text(
                        note, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (selected) Icon(Icons.Filled.Check, stringResource(R.string.place_selected), Modifier.size(20.dp))
        }
        if (onMoveHere != null) {
            VerticalDivider(Modifier.padding(vertical = Spacing.xs))
            Column(
                Modifier.widthIn(min = 112.dp).fillMaxHeight().clickable(onClick = onMoveHere)
                    .padding(horizontal = Spacing.xs),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(painterResource(R.drawable.ic_music_move_here), null)
                Text(stringResource(R.string.place_move_here), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}
