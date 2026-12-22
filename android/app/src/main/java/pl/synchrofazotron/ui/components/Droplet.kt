package pl.synchrofazotron.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import pl.synchrofazotron.core.Notice
import pl.synchrofazotron.core.Tone

/**
 * Feedback pill (the web app's Droplet), pinned near the top. Slides and scales
 * in; when it goes away is up to the caller. [busy] = a job is running: a
 * spinner in place of the icon.
 */
@Composable
fun Droplet(notice: Notice?, busy: Boolean = false, modifier: Modifier = Modifier) {
    // keep the last message while the pill animates out
    var last by remember { mutableStateOf(Notice() to false) }
    SideEffect { if (notice != null) last = notice to busy }
    val (n, spin) = if (notice != null) notice to busy else last

    AnimatedVisibility(
        visible = notice != null,
        enter = slideInVertically { -it } + fadeIn() + scaleIn(initialScale = 0.85f),
        exit = slideOutVertically { -it } + fadeOut() + scaleOut(targetScale = 0.85f),
        modifier = modifier,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            shape = RoundedCornerShape(24.dp),
            shadowElevation = 8.dp,
        ) {
            Row(
                Modifier.widthIn(max = 360.dp).animateContentSize().padding(horizontal = 18.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (spin) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current,
                        modifier = Modifier.size(18.dp),
                    )
                } else {
                    Icon(
                        when (n.tone) {
                            Tone.Good -> Icons.Filled.Check
                            Tone.Danger -> Icons.Filled.Close
                            else -> Icons.Filled.PriorityHigh
                        },
                        null,
                        tint = when (n.tone) {
                            Tone.Good -> StatusGood
                            Tone.Danger -> StatusDanger
                            Tone.Warn -> StatusWarn
                            Tone.Neutral -> LocalContentColor.current
                        },
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    n.res?.let { if (n.arg.isEmpty()) stringResource(it) else stringResource(it, n.arg) } ?: n.text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
        }
    }
}
