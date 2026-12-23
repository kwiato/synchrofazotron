package pl.synchrofazotron.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pl.synchrofazotron.ui.theme.Spacing

val NAV_HEIGHT = 64.dp

class NavItem(val id: String, val label: String, val icon: ImageVector)

/**
 * Bottom navigation: the music sources in one floating pill, and [aside], what
 * is not a source (the visualizer), as a round button of its own next to it.
 */
@Composable
fun BottomNav(
    items: List<NavItem>,
    aside: NavItem?,
    active: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().height(NAV_HEIGHT),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs2),
    ) {
        Surface(
            color = scheme.surfaceContainer,
            contentColor = scheme.onSurface,
            shape = RoundedCornerShape(percent = 50),
            shadowElevation = 6.dp,
            modifier = Modifier.weight(1f).fillMaxHeight(),
        ) {
            val index = items.indexOfFirst { it.id == active }
            // read while drawing: the slide costs no recomposition
            val at = animateFloatAsState(index.coerceAtLeast(0).toFloat(), label = "nav")
            val shown = animateFloatAsState(if (index >= 0) 1f else 0f, label = "navShown")
            val thumb = scheme.surfaceContainerHighest
            Row(
                Modifier.fillMaxSize().padding(5.dp).drawBehind {
                    val w = size.width / items.size
                    drawRoundRect(
                        color = thumb,
                        alpha = shown.value,
                        topLeft = Offset(w * at.value, 0f),
                        size = Size(w, size.height),
                        cornerRadius = CornerRadius(size.height / 2),
                    )
                },
            ) {
                items.forEach { item ->
                    val on = item.id == active
                    Column(
                        Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(percent = 50)).clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onChange(item.id) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        val ink = if (on) scheme.onSurface else scheme.onSurfaceVariant
                        Icon(item.icon, null, tint = ink, modifier = Modifier.size(22.dp))
                        Text(
                            item.label,
                            color = ink,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        }
        if (aside != null) {
            val on = aside.id == active
            Surface(
                onClick = { onChange(aside.id) },
                color = if (on) scheme.onSurface else scheme.surfaceContainer,
                contentColor = if (on) scheme.surface else scheme.onSurface,
                shape = CircleShape,
                shadowElevation = 6.dp,
                modifier = Modifier.size(NAV_HEIGHT),
            ) {
                Box(contentAlignment = Alignment.Center) { Icon(aside.icon, aside.label, Modifier.size(24.dp)) }
            }
        }
    }
}
