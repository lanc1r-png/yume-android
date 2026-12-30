@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.yume.android.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.yume.android.data.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun CommentsSheet(
    title: String, postId: Int, postType: String, open: Boolean,
    sourcePage: Int? = null, pageNumbers: List<Int> = emptyList(), onDismiss: () -> Unit,
) {
    val session = Sessions.current
    val cache = remember(session) { DiscussionCache() }
    var whole by remember(session, postType, postId) { mutableStateOf(false) }
    if (!open) return
    if (postId <= 0) {
        ModalBottomSheet(onDismissRequest = onDismiss) {
            CenterMessage("Идентификатор обсуждения недоступен", Modifier.padding(24.dp))
        }
        return
    }
    val available = remember(pageNumbers) { pageNumbers.distinct() }
    var selected by remember(session, postId, sourcePage) { mutableStateOf(sourcePage) }
    val page = selected?.takeIf { it in available }
    val target = Discussion(session, postId, postType, if (whole) null else page)
    val loader = LocalCommentLoader.current
    val model = remember(target) { cache.get(target, loader) }
    // A different chapter or episode must not reuse the previous dialog's subcomposition.
    key(session, postType, postId) {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
            Column(Modifier.navigationBarsPadding().imePadding().fillMaxWidth()) {
                Text(title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (page != null) {
                    val index = available.indexOf(page)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(!whole, { whole = false }, label = { Text("Эта страница") })
                        FilterChip(whole, { whole = true }, label = { Text("Вся глава") })
                    }
                    if (!whole) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(enabled = index > 0, onClick = { selected = available[index - 1] }) { Text("Назад") }
                        Text("Страница $page", style = MaterialTheme.typography.titleMedium)
                        TextButton(enabled = index < available.lastIndex, onClick = { selected = available[index + 1] }) { Text("Далее") }
                    }
                }
                key(target) { DiscussionBody(model) { cache.invalidateOthers(target) } }
            }
        }
    }
}

@Composable
private fun ColumnScope.DiscussionBody(model: CommentsModel, invalidate: () -> Unit) {
    val scope = rememberCoroutineScope()
    val order = model.sort
    val list = remember(model, order) {
        val (index, offset) = model.position(order)
        androidx.compose.foundation.lazy.LazyListState(index, offset)
    }
    DisposableEffect(list) {
        onDispose { model.savePosition(order, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset) }
    }
    DisposableEffect(model) { onDispose { model.detach() } }
    LaunchedEffect(model) { model.open() }
    LaunchedEffect(model, list) {
        snapshotFlow {
            val info = list.layoutInfo
            list.isScrollInProgress && list.firstVisibleItemIndex > 0 &&
                (info.visibleItemsInfo.lastOrNull()?.index ?: -1) >= info.totalItemsCount - 3
        }.collect { nearEnd ->
            if (nearEnd && model.main.error == null && model.rows.isNotEmpty()) model.more()
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (sort in CommentSort.entries) {
            FilterChip(model.sort == sort, { model.sort = sort }, label = { Text(sort.title) })
        }
    }
    if (model.target.session.access == null) {
        Text("Чтобы писать комментарии, войдите во вкладке «Профиль».",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        model.replyTo?.let { reply ->
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Ответ для " + reply.username, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                TextButton(enabled = !model.sending, onClick = { model.replyTo = null }) { Text("Отмена") }
            }
        }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(model.draft, { model.draft = it }, enabled = !model.sending,
                modifier = Modifier.weight(1f), placeholder = { Text("Ваш комментарий") }, maxLines = 3)
            TextButton(enabled = model.draft.isNotBlank() && !model.sending && !model.main.loading &&
                model.replyTo?.let { model.branch(it.id)?.loading } != true,
                onClick = { scope.launch { model.send(invalidate) } }) { Text("Отправить") }
        }
        model.sendError?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
    }
    val tree = model.threads()
    val roots = model.roots(tree)
    LazyColumn(state = list, modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 180.dp, max = 520.dp),
        contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (roots.isEmpty() && model.main.finished && model.main.error == null) {
            item { CenterMessage("Комментариев пока нет") }
        }
        for (root in roots) thread(root, tree, model, scope, 0)
        if (!model.main.finished || model.main.error != null || model.main.loading) {
            item(key = if (roots.isEmpty()) "initial" else "more") {
                More(model.main, null) { scope.launch { model.more() } }
            }
        }
    }
}

private fun LazyListScope.thread(
    c: CommentItem, tree: Map<Int?, List<CommentItem>>, model: CommentsModel, scope: CoroutineScope, depth: Int,
) {
    val children = tree[c.id].orEmpty()
    val count = maxOf(c.replyCount, children.size)
    val expanded = model.expanded[c.id] == true
    item(key = c.id) {
        Surface(Modifier.fillMaxWidth().padding(start = (depth.coerceAtMost(2) * 16).dp),
            shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    RemoteImage(c.avatar, Modifier.size(36.dp).clip(CircleShape))
                    Column(Modifier.weight(1f)) {
                        Text(c.username, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(c.date, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text(c.text, style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    val liked = model.liked[c.id] == true
                    TextButton(enabled = model.target.session.access != null && c.id !in model.voting && !liked,
                        onClick = { scope.launch { model.like(c) } }) { Text("👍 " + (c.up + if (liked) 1 else 0)) }
                    if (c.down > 0) Text("👎 " + c.down, style = MaterialTheme.typography.labelMedium)
                    if (model.target.session.access != null) TextButton(enabled = !model.sending,
                        onClick = { model.replyTo = c }) { Text("Ответить") }
                    if (count > 0 && depth < 24) TextButton(onClick = {
                        model.expanded[c.id] = !expanded
                        if (!expanded && children.size < count && model.branch(c.id) == null) {
                            scope.launch { model.more(c.id) }
                        }
                    }) { Text(if (expanded) "Скрыть ответы" else "Ответы ($count)") }
                }
            }
        }
    }
    if (expanded && depth < 24) {
        for (child in children) thread(child, tree, model, scope, depth + 1)
        val cursor = model.branch(c.id)
        if (cursor != null) item(key = "branch-" + c.id) {
            More(cursor, children.size) { scope.launch { model.more(c.id) } }
        }
    }
}

@Composable
private fun More(cursor: CommentCursor, children: Int?, load: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        when {
            cursor.loading -> CircularProgressIndicator(Modifier.size(28.dp))
            cursor.error != null -> {
                Text(cursor.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = load) {
                    Text(when {
                        children != null -> "Повторить загрузку ответов"
                        cursor.page > 1 -> "Повторить загрузку продолжения"
                        else -> "Повторить"
                    })
                }
            }
            !cursor.finished -> TextButton(onClick = load) { Text(if (children == null) "Ещё комментарии" else "Ещё ответы") }
            children == 0 -> Text("Ответов пока нет")
        }
    }
}
