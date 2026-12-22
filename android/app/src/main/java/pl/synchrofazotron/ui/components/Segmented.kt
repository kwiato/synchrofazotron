package pl.synchrofazotron.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pl.synchrofazotron.ui.theme.Spacing

/**
 * Segmented pill control matching the web panel's mono tabs: an inverse-surface
 * track (near-black on light, near-white on dark) with the active segment as a
 * surface-coloured thumb that slides between positions. Inactive labels are
 * muted; the active one takes the surface ink. Used for the Now/Radio/Viz tabs,
 * the Settings sections, and the viz engine picker. Segment widths follow the
 * label lengths, so five tabs still fit on a phone.
 */
@Composable
fun SegTabs(
    items: List<Pair<String, String>>, // (id, label)
    active: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = true,
    compact: Boolean = false,
) {
    val selected = items.indexOfFirst { it.first == active }.coerceAtLeast(0)
    val pill = RoundedCornerShape(percent = 50)
    Surface(
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shape = pill,
        modifier = if (fillWidth) modifier.fillMaxWidth() else modifier,
    ) {
        val weights = items.map { it.second.length.coerceAtLeast(3) + 3f }
        val total = weights.sum()
        // fractions of the track, read while drawing: the slide costs no recomposition
        val width = animateFloatAsState(weights[selected] / total, label = "segWidth")
        val start = animateFloatAsState(weights.take(selected).sum() / total, label = "segThumb")
        val thumb = MaterialTheme.colorScheme.surface
        Box(
            Modifier.padding(Spacing.xs3).height(if (compact) 30.dp else 38.dp).drawBehind {
                drawRoundRect(
                    color = thumb,
                    topLeft = Offset(size.width * start.value, 0f),
                    size = Size(size.width * width.value, size.height),
                    cornerRadius = CornerRadius(size.height / 2),
                )
            },
        ) {
            Row(Modifier.fillMaxSize()) {
                items.forEachIndexed { i, (id, label) ->
                    val isSel = i == selected
                    Box(
                        modifier = Modifier
                            .weight(weights[i])
                            .fillMaxHeight()
                            .clip(pill)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { onChange(id) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            style = LocalTextStyle.current.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = if (compact || items.size > 4) 13.sp else 14.sp,
                            ),
                            color = if (isSel) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.60f)
                            },
                            modifier = Modifier.padding(horizontal = 2.dp),
                        )
                    }
                }
            }
        }
    }
}
