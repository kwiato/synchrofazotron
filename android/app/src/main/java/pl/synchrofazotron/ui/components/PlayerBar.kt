package pl.synchrofazotron.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import pl.synchrofazotron.R
import pl.synchrofazotron.core.PanelSession
import pl.synchrofazotron.core.net.Source
import pl.synchrofazotron.core.net.StatusResponse
import pl.synchrofazotron.core.play.Deck
import pl.synchrofazotron.ui.theme.Spacing

/** The small player: what is on, play / pause, skip. A tap opens the card around it. */
@Composable
fun MiniPlayer(deck: Deck, onOpen: () -> Unit) {
    val track by deck.track.collectAsStateWithLifecycle()
    val pending by deck.pending.collectAsStateWithLifecycle()
    val p = track
    val on = p?.controllable == true
    Box(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxSize()
                .clickable(onClickLabel = stringResource(R.string.tab_now), onClick = onOpen)
                .padding(start = Spacing.sm, end = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs3),
        ) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                Eq(on = p?.playing == true)
                if (p?.art != null) {
                    AsyncImage(
                        model = p.art, contentDescription = null,
                        contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = Spacing.xs3)) {
                Text(
                    text = p?.title ?: stringResource(R.string.now_nothing),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!p?.subtitle.isNullOrEmpty()) {
                    Text(
                        text = p?.subtitle.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            PlayButton(
                p?.playing == true, pending, enabled = on, onClick = deck::toggle, size = 48.dp,
                container = MaterialTheme.colorScheme.inverseOnSurface,
                content = MaterialTheme.colorScheme.inverseSurface,
            )
            IconButton(enabled = on && p?.canSkip == true, onClick = deck::next) {
                Icon(Icons.Filled.SkipNext, stringResource(R.string.action_next))
            }
        }
    }
}

/** Play / pause; the ring turns between the tap and the player reacting. */
@Composable
fun PlayButton(
    playing: Boolean,
    pending: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    size: Dp,
    container: Color,
    content: Color,
) {
    Box(contentAlignment = Alignment.Center) {
        FilledIconButton(
            enabled = enabled,
            onClick = onClick,
            modifier = Modifier.size(size),
            colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
                containerColor = container, contentColor = content,
                // Material's own disabled colors vanish on the inverse bar
                disabledContainerColor = container.copy(alpha = 0.25f),
                disabledContentColor = content.copy(alpha = 0.6f),
            ),
        ) {
            Icon(
                if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(if (playing) R.string.action_pause else R.string.action_play),
                modifier = Modifier.size(size / 2),
            )
        }
        if (pending) {
            CircularProgressIndicator(strokeWidth = 2.5.dp, color = StatusGood, modifier = Modifier.size(size))
        }
    }
}

/** Slider in the bar's own ink, with a small round thumb and a thin track. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SlimSlider(
    value: Float,
    max: Float,
    onChange: (Float) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val ink = LocalContentColor.current
    Slider(
        value = value.coerceIn(0f, max),
        onValueChange = onChange,
        onValueChangeFinished = onDone,
        valueRange = 0f..max,
        enabled = enabled,
        thumb = {
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                if (enabled) Box(Modifier.size(14.dp).clip(CircleShape).background(ink))
            }
        },
        track = {
            val part = if (max > 0) (value / max).coerceIn(0f, 1f) else 0f
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(ink.copy(alpha = 0.28f))) {
                Box(Modifier.fillMaxWidth(part).height(4.dp).background(ink))
            }
        },
        modifier = modifier.height(32.dp),
    )
}

/** Wi-Fi and Bluetooth of the device at a glance. */
@Composable
fun GlanceRow(status: StatusResponse?, modifier: Modifier = Modifier) {
    val ssid = status?.wifiSsid.orEmpty()
    val secs = status?.pairSecondsLeft ?: 0
    val phones = status?.connected.orEmpty()
    val btText = when {
        secs > 0 -> stringResource(R.string.glance_bt_pairing, secs)
        phones.isNotEmpty() -> phones.joinToString { it.name }
        status?.btPowered == true -> stringResource(R.string.glance_bt_ready)
        else -> stringResource(R.string.glance_bt_off)
    }
    val btDot = when {
        secs > 0 -> StatusWarn
        phones.isNotEmpty() -> StatusGood
        status?.btPowered == true -> StatusNeutral
        else -> StatusDanger
    }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        GlanceItem(
            Icons.Filled.Wifi, if (ssid.isNotBlank()) StatusGood else StatusDanger,
            ssid.ifBlank { stringResource(R.string.glance_wifi_off) }, Modifier.weight(1f),
        )
        GlanceItem(Icons.Filled.Bluetooth, btDot, btText, Modifier.weight(1f))
    }
}

@Composable
fun VolumeRow(sourceId: String, value: Int, session: PanelSession) {
    Row(Modifier.fillMaxWidth().padding(top = Spacing.xs3), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.AutoMirrored.Filled.VolumeUp,
            contentDescription = stringResource(R.string.volume_label),
            modifier = Modifier.size(18.dp),
        )
        // heard while dragging: the session sends one change at a time
        SlimSlider(
            value = value.toFloat(),
            max = 100f,
            onChange = { session.setVolume(sourceId, it.toInt()) },
            onDone = {},
            modifier = Modifier.weight(1f).padding(horizontal = Spacing.xs2),
        )
        Text("$value%", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun SheetRow(source: Source, emphasized: Boolean = false, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = Spacing.xs3), verticalAlignment = Alignment.CenterVertically) {
        Eq(on = source.playing)
        Column(Modifier.weight(1f).padding(start = Spacing.xs2)) {
            Text("${source.name} — ${source.state}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (source.detail.isNotBlank()) {
                Text(source.detail, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (source.controllable && source.id.isNotBlank()) {
            val icon = if (source.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow
            if (emphasized) {
                // The followed source gets a solid white square button, like the web app.
                FilledIconButton(
                    onClick = onToggle,
                    shape = RoundedCornerShape(12.dp),
                    colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.inverseOnSurface,
                        contentColor = MaterialTheme.colorScheme.inverseSurface,
                    ),
                ) { Icon(icon, contentDescription = null) }
            } else {
                IconButton(onClick = onToggle) { Icon(icon, contentDescription = null) }
            }
        }
    }
}

@Composable
private fun GlanceItem(icon: ImageVector, dot: Color, text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Box(
            Modifier.padding(horizontal = 5.dp).size(7.dp).clip(CircleShape).background(dot),
        )
        Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
