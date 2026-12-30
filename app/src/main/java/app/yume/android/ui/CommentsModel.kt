package app.yume.android.ui

import androidx.compose.runtime.*
import app.yume.android.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal typealias CommentLoader = suspend (Discussion, Int, Int?) -> Api.CommentsPage
internal val LocalCommentLoader = staticCompositionLocalOf<CommentLoader> { Api::comments }

internal enum class CommentSort(val title: String) { NEW("Новые"), POPULAR("Популярные") }

internal class CommentCursor {
    var page by mutableIntStateOf(1)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var finished by mutableStateOf(false)
    var previous = emptySet<Int>()
    var refreshFailed = false
}

internal class CommentsModel(val target: Discussion, private val fetch: CommentLoader) {
    val rows = mutableStateMapOf<Int, CommentItem>()
    val expanded = mutableStateMapOf<Int, Boolean>()
    val liked = mutableStateMapOf<Int, Boolean>()
    val voting = mutableStateMapOf<Int, Boolean>()
    var sort by mutableStateOf(CommentSort.NEW)
    var replyTo by mutableStateOf<CommentItem?>(null)
    var draft by mutableStateOf("")
    var sendError by mutableStateOf<String?>(null)
    var sending by mutableStateOf(false)
    private val positions = mutableMapOf<CommentSort, Pair<Int, Int>>()
    fun position(order: CommentSort) = positions[order] ?: (0 to 0)
    fun savePosition(order: CommentSort, index: Int, offset: Int) {
        positions[order] = index to offset
    }
    private val branches = mutableStateMapOf<Int, CommentCursor>()
    var main by mutableStateOf(CommentCursor())
        private set
    private var generation = 0

    fun branch(id: Int) = branches[id]
    fun threads() = rows.values.groupBy { it.parent?.takeIf(rows::containsKey) }
    fun roots(threads: Map<Int?, List<CommentItem>>): List<CommentItem> = threads[null].orEmpty().sortedWith(
        when (sort) {
            CommentSort.NEW -> compareByDescending<CommentItem> { it.created }.thenByDescending { it.id }
            CommentSort.POPULAR -> compareByDescending<CommentItem> { it.up }.thenByDescending { it.created }.thenByDescending { it.id }
        }
    )

    fun detach() {
        generation++
        main.loading = false
        for (cursor in branches.values) cursor.loading = false
        sending = false
        voting.clear()
    }

    fun invalidate() {
        detach()
        main = CommentCursor()
        branches.clear()
    }

    suspend fun open() {
        if (main.page == 1 && main.error == null) more()
    }

    suspend fun more(parent: Int? = null, refresh: Boolean = false) {
        val cursor = if (parent == null) main else branches.getOrPut(parent) { CommentCursor() }
        if (cursor.loading || (cursor.finished && !refresh && !cursor.refreshFailed)) return
        val ticket = generation
        val reload = refresh || cursor.refreshFailed
        val page = if (reload) 1 else cursor.page
        cursor.loading = true
        cursor.error = null
        try {
            target.session.checkCurrent()
            val result = fetch(target, page, parent)
            currentCoroutineContext().ensureActive()
            target.session.checkCurrent()
            if (ticket != generation) return
            val ids = result.items.map { it.id }.toSet()
            val repeated = ids == cursor.previous && !reload
            for (row in result.items) {
                val old = rows[row.id]
                rows[row.id] = if (old?.parent != null && row.parent == null) row.copy(parent = old.parent) else row
            }
            cursor.refreshFailed = false
            if (!reload || cursor.page == 1) {
                cursor.previous = ids
                cursor.page++
                cursor.finished = result.hasNext == false || (result.hasNext == null && (ids.isEmpty() || repeated))
            } else if (result.hasNext == true) cursor.finished = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (ticket == generation && target.session === Sessions.current) {
                cursor.refreshFailed = reload
                cursor.error = if (e is ApiException) e.message ?: "Ошибка запроса"
                    else "Не удалось загрузить обсуждение"
            }
        } finally {
            if (ticket == generation) cursor.loading = false
        }
    }

    suspend fun like(c: CommentItem) {
        if (c.id in voting || c.id in liked) return
        val ticket = generation
        voting[c.id] = true
        try {
            val error = AuthStore.like(c.id, target.session)
            currentCoroutineContext().ensureActive()
            if (ticket == generation) {
                if (error == null) liked[c.id] = true
                sendError = error
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (ticket == generation) sendError = "Не удалось оценить комментарий" }
        finally { if (ticket == generation) voting.remove(c.id) }
    }

    suspend fun send(invalidate: () -> Unit) {
        if (sending || draft.isBlank()) return
        val ticket = generation
        val parent = replyTo
        sending = true
        try {
            var root = parent
            var level = if (parent == null) 0 else 1
            val path = mutableSetOf<Int>()
            while (root != null && path.add(root.id) && level < 24) {
                root = root.parent?.let(rows::get) ?: break
                level++
            }
            val destination = if (target.type == "chapter" && target.session.site.isManga && target.postPage == null)
                target.copy(postPage = parent?.postPage ?: root?.postPage) else target
            val error = AuthStore.sendComment(draft.trim(), destination, parent?.id, root?.id, level)
            currentCoroutineContext().ensureActive()
            if (ticket != generation) return
            sendError = error
            if (error == null) {
                draft = ""
                replyTo = null
                invalidate()
                if (parent != null) {
                    expanded[parent.id] = true
                    if (parent.replyCount == 0) rows[parent.id] = parent.copy(replyCount = 1)
                }
                more(parent?.id, refresh = true)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (ticket == generation) sendError = "Отправка не подтверждена. Проверьте обсуждение." }
        finally { if (ticket == generation) sending = false }
    }
}

// Bound retained lists to this screen and session. No draft or private discussion is written to disk.
internal class DiscussionCache {
    private val models = LinkedHashMap<Discussion, CommentsModel>(16, .75f, true)
    fun get(target: Discussion, loader: CommentLoader): CommentsModel {
        val model = models.getOrPut(target) { CommentsModel(target, loader) }
        if (models.size > 16) models.remove(models.keys.first())?.detach()
        return model
    }

    fun invalidateOthers(target: Discussion) {
        for ((key, model) in models) if (key != target && key.type == target.type && key.postId == target.postId) {
            model.invalidate()
        }
    }
}
