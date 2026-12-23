package pl.synchrofazotron.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import pl.synchrofazotron.R
import pl.synchrofazotron.core.PanelSession
import pl.synchrofazotron.ui.theme.Spacing

/**
 * Persistent top chrome: ring mark (tap = Now), where the music plays (tap =
 * choose another place), [actions] of that place, cog.
 */
@Composable
fun Header(
    place: String,
    onPhone: Boolean,
    offline: Boolean,
    onHome: () -> Unit,
    onPickPlace: () -> Unit,
    onToggleSettings: () -> Unit,
    isSettings: Boolean,
    actions: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xs, vertical = Spacing.xs2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RingMark(
            modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onHome),
            size = 34.dp,
        )
        val ink = if (offline) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        // the box takes the free width, the tappable name only what it needs
        Box(Modifier.weight(1f).padding(horizontal = Spacing.xs3)) {
            Row(
                Modifier.clip(RoundedCornerShape(12.dp))
                    .clickable(onClickLabel = stringResource(R.string.place_title), onClick = onPickPlace)
                    .padding(Spacing.xs2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (onPhone) Icons.Filled.PhoneAndroid else Icons.Filled.Speaker, null,
                    tint = ink, modifier = Modifier.size(18.dp),
                )
                Text(
                    if (offline) stringResource(R.string.now_reconnecting) else place,
                    style = MaterialTheme.typography.titleSmall,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = Spacing.xs3).weight(1f, fill = false),
                )
                Icon(Icons.Filled.KeyboardArrowDown, null, tint = ink, modifier = Modifier.size(20.dp))
            }
        }
        actions()
        FramedIconButton(
            onClick = onToggleSettings,
            icon = Icons.Filled.Settings,
            contentDescription = stringResource(R.string.settings_title),
            active = isSettings,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

/** The top of "now playing": close, and where it plays (tap = choose). */
@Composable
fun NowTop(place: String, onPickPlace: () -> Unit, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.xs, vertical = Spacing.xs2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.now_close), Modifier.size(28.dp))
        }
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                .clickable(onClickLabel = stringResource(R.string.place_title), onClick = onPickPlace)
                .padding(vertical = Spacing.xs3),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.now_plays_on),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(place, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(18.dp))
            }
        }
        Box(Modifier.size(48.dp))                       // keeps the middle in the middle
    }
}

/** Opens the device's pairing window; lit while it is open or a phone is connected. */
@Composable
fun PairButton(session: PanelSession) {
    val status by session.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val secs = status?.pairSecondsLeft ?: 0
    if (secs > 0) {
        Text(
            "${secs}s",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(end = 6.dp),
        )
    }
    FramedIconButton(
        onClick = { scope.launch { session.pair() } },
        icon = Icons.Filled.Bluetooth,
        contentDescription = stringResource(R.string.bt_pair),
        active = secs > 0 || status?.connected.orEmpty().isNotEmpty(),
    )
}
