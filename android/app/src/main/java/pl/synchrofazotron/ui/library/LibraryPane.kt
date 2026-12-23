package pl.synchrofazotron.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import pl.synchrofazotron.R
import pl.synchrofazotron.core.net.LmsItem
import pl.synchrofazotron.ui.theme.Spacing

/** What a row can do; a null action hides its button. */
class RowActions(
    val onPlay: (LmsItem) -> Unit,
    val onPlayAll: ((LmsItem) -> Unit)? = null,
    /** The heart: into the favorites, or out of them when it is [hearted]. */
    val onHeart: ((LmsItem) -> Unit)? = null,
    val hearted: (LmsItem) -> Boolean = { false },
)

/**
 * The list browser shared by radio, TIDAL and Jellyfin: search box, way back,
 * covers, headers, skeleton rows. [active] = this page is the visible one, so
 * the system back button belongs to it. [idle] replaces the list of a pane that
 * only searches, until something is typed.
 */
@Composable
fun LibraryPane(
    library: Library,
    active: Boolean,
    rootTitle: String,
    actions: RowActions,
    searchHint: String = "",
    emptyText: String = stringResource(R.string.radio_empty),
    failedText: (String) -> String = { it },
    titleOf: (LmsItem) -> String = { it.title },
    idle: (@Composable () -> Unit)? = null,
) {
    LaunchedEffect(library) { if (idle == null) library.browse.ensureLoaded() }
    BackHandler(enabled = active && library.canGoBack) { library.back() }

    Column(Modifier.fillMaxSize()) {
        if (library.searchable) {
            SearchField(library.query, searchHint, library::search)
        }
        if (idle != null && !library.searching) {
            idle()
            return@Column
        }
        val stack = library.current
        if (stack.canGoBack) {
            val parent = stack.levels[stack.levels.size - 2].item
            TextButton(
                onClick = stack::back,
                modifier = Modifier.padding(horizontal = Spacing.xs3),
            ) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.back))
                Text(
                    parent?.let(titleOf) ?: if (library.searching) stringResource(R.string.radio_search) else rootTitle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        LevelList(stack, actions, emptyText, failedText, titleOf)
    }
}

@Composable
fun SearchField(query: String, hint: String, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        singleLine = true,
        placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = if (query.isEmpty()) null else {
            {
                IconButton(onClick = { onChange("") }) {
                    Icon(Icons.Filled.Close, stringResource(R.string.search_clear))
                }
            }
        },
        shape = RoundedCornerShape(14.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xs, vertical = Spacing.xs3),
    )
}

@Composable
private fun LevelList(
    stack: BrowseStack,
    actions: RowActions,
    emptyText: String,
    failedText: (String) -> String,
    titleOf: (LmsItem) -> String,
) {
    val level = stack.top
    val items = level?.list?.items.orEmpty()
    when {
        // the search box was just typed into: nothing asked yet
        level == null || (items.isEmpty() && level.loading) -> SkeletonRows()
        level.failed && items.isEmpty() -> EmptyState(
            icon = Icons.Filled.CloudOff,
            title = failedText(level.message).ifEmpty { stringResource(R.string.library_unavailable) },
        ) {
            OutlinedButton(onClick = stack::refresh) { Text(stringResource(R.string.retry)) }
        }
        items.isEmpty() -> EmptyState(icon = Icons.Filled.MusicNote, title = emptyText)
        else -> LazyColumn(
            state = level.scroll,
            contentPadding = PaddingValues(bottom = Spacing.xs),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(items) { item ->
                if (item.header) HeaderRow(titleOf(item)) else ItemRow(item, titleOf(item), actions, onOpen = stack::open)
            }
            if (stack.hasMore(level)) {
                item {
                    OutlinedButton(
                        enabled = !level.loadingMore,
                        onClick = stack::more,
                        modifier = Modifier.fillMaxWidth().padding(Spacing.xs),
                    ) {
                        Text(
                            if (level.loadingMore) stringResource(R.string.library_loading)
                            else stringResource(R.string.library_more, items.size, level.list?.total ?: 0),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderRow(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = Spacing.sm, end = Spacing.sm, top = Spacing.sm, bottom = Spacing.xs3),
    )
}

@Composable
private fun ItemRow(item: LmsItem, title: String, actions: RowActions, onOpen: (LmsItem) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = item.browsable || item.playable) {
                if (item.browsable) onOpen(item) else actions.onPlay(item)
            }
            .heightIn(min = 60.dp)
            .padding(start = Spacing.sm, end = Spacing.xs2, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(item)
        Column(Modifier.weight(1f).padding(horizontal = Spacing.xs)) {
            Text(
                title,
                maxLines = if (item.subtitle.isEmpty()) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
            )
            if (item.subtitle.isNotEmpty()) {
                Text(
                    item.subtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (item.playall && actions.onPlayAll != null) {
            RowButton(Icons.Filled.PlayArrow, R.string.play_all) { actions.onPlayAll.invoke(item) }
        }
        if (actions.onHeart != null) {
            val hearted = actions.hearted(item)
            if (hearted) RowButton(Icons.Filled.Favorite, R.string.radio_fav_remove) { actions.onHeart.invoke(item) }
            else if (item.fav != null) RowButton(Icons.Filled.FavoriteBorder, R.string.radio_fav_add) { actions.onHeart.invoke(item) }
        }
        if (item.browsable) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = Spacing.xs3),
            )
        }
    }
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        modifier = Modifier.padding(horizontal = Spacing.sm),
    )
}

@Composable
private fun RowButton(icon: ImageVector, label: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, stringResource(label)) }
}

@Composable
private fun Cover(item: LmsItem) {
    Box(
        Modifier.size(46.dp).clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        // stays visible under a cover that fails to load
        Icon(
            if (item.browsable && !item.playall) Icons.Filled.Folder else Icons.Filled.MusicNote,
            null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(20.dp),
        )
        if (item.icon.isNotEmpty()) {
            AsyncImage(
                model = if (item.icon.startsWith("/")) LocalDeviceUrl.current + item.icon else item.icon,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Ghost rows fading out downwards: we never know how many will come. */
@Composable
private fun SkeletonRows() {
    Column(Modifier.fillMaxWidth()) {
        repeat(5) { i ->
            Row(
                Modifier.fillMaxWidth().alpha(1f - i * 0.19f).height(60.dp).padding(horizontal = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val ghost = MaterialTheme.colorScheme.surfaceContainerHigh
                Box(Modifier.size(46.dp).background(ghost, RoundedCornerShape(8.dp)))
                Box(
                    Modifier.padding(start = Spacing.xs).fillMaxWidth(0.7f - i * 0.06f).height(14.dp)
                        .background(ghost, RoundedCornerShape(7.dp)),
                )
            }
        }
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    sub: String = "",
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth().padding(Spacing.base),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.xs2),
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
        Text(title, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        if (sub.isNotEmpty()) {
            Text(
                sub,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        action?.invoke()
    }
}
