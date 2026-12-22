package pl.synchrofazotron.ui.library

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pl.synchrofazotron.core.net.LmsItem
import pl.synchrofazotron.core.net.LmsList

/** One opened folder: what it holds and where it was scrolled to. */
class Level(val item: LmsItem?) {
    var list by mutableStateOf<LmsList?>(null)
        internal set
    var loading by mutableStateOf(false)
        internal set
    var failed by mutableStateOf(false)
        internal set
    /** Why it failed, when the source said so (a plugin's message key). */
    var message by mutableStateOf("")
        internal set
    var loadingMore by mutableStateOf(false)
        internal set
    val scroll = LazyListState()
}

/**
 * Drill-down through a tree of lists. Every level keeps its content and scroll
 * position, so going back is instant and lands where you left. [load] gets the
 * opened items from the top down plus the offset for paged lists; null means no
 * answer.
 */
class BrowseStack(
    private val scope: CoroutineScope,
    private val load: suspend (path: List<LmsItem>, start: Int) -> LmsList?,
) {
    val levels = mutableStateListOf<Level>()
    private var job: Job? = null

    val top: Level? get() = levels.lastOrNull()
    val canGoBack: Boolean get() = levels.size > 1

    /** First visit loads the root; later ones keep what is there. */
    fun ensureLoaded() {
        val t = top
        if (t == null) { levels.add(Level(null)); refresh() }
        else if (t.failed && !t.loading) refresh()
    }

    fun open(item: LmsItem) {
        levels.add(Level(item))
        refresh()
    }

    fun back() {
        if (!canGoBack) return
        job?.cancel()
        levels.removeAt(levels.lastIndex)
        // left while it was still loading, the level below may be empty
        if (top?.list == null) refresh()
    }

    fun clear() {
        job?.cancel()
        levels.clear()
    }

    fun refresh() {
        val level = top ?: return
        job?.cancel()
        level.loading = true
        job = scope.launch {
            val r = load(path(), 0)
            level.loading = false
            if (r == null || !r.ok || r.error.isNotEmpty()) {
                level.failed = true
                level.message = r?.message.orEmpty()
            } else {
                level.failed = false
                level.message = ""
                level.list = r
            }
        }
    }

    fun hasMore(level: Level): Boolean =
        level.list?.let { it.items.isNotEmpty() && it.total > it.items.size } == true

    fun more() {
        val level = top ?: return
        val have = level.list ?: return
        if (level.loadingMore || level.loading) return
        level.loadingMore = true
        job = scope.launch {
            val r = load(path(), have.items.size)
            level.loadingMore = false
            if (r != null && r.ok) {
                // an empty page ends the list, whatever the total claimed
                level.list = if (r.items.isEmpty()) have.copy(total = have.items.size)
                else have.copy(items = have.items + r.items, total = r.total)
            }
        }.also { j -> j.invokeOnCompletion { level.loadingMore = false } }
    }

    private fun path() = levels.mapNotNull { it.item }
}

/**
 * A browsable source with an optional search. Typing shows the results with
 * their own drill-down; clearing the box returns to where browsing was left.
 */
class Library(
    private val scope: CoroutineScope,
    browse: suspend (path: List<LmsItem>, start: Int) -> LmsList?,
    private val find: (suspend (q: String, path: List<LmsItem>) -> LmsList?)? = null,
) {
    val browse = BrowseStack(scope, browse)
    val results = BrowseStack(scope) { path, _ -> find?.invoke(query.trim(), path) }
    var query by mutableStateOf("")
        private set
    private var typing: Job? = null

    val searchable: Boolean get() = find != null
    val searching: Boolean get() = query.isNotBlank()
    val current: BrowseStack get() = if (searching) results else browse
    val canGoBack: Boolean get() = current.canGoBack || query.isNotEmpty()

    fun search(q: String) {
        val same = q.trim() == query.trim()
        query = q
        if (same) return
        typing?.cancel()
        results.clear()
        if (q.isBlank()) return
        typing = scope.launch {
            delay(400)                      // do not ask on every letter
            results.ensureLoaded()
        }
    }

    fun back() {
        if (current.canGoBack) current.back() else search("")
    }
}
