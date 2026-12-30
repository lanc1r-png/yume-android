package app.yume.android.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.yume.android.data.*
import kotlinx.coroutines.*

@Composable
internal fun MyFilesScreen(close: () -> Unit) {
    val ctx=LocalContext.current.applicationContext
    val session=remember { Sessions.current }
    val shelf=remember(session) { MyFiles(ctx,session) }
    var books by remember { mutableStateOf<List<ImportedBook>>(emptyList()) }
    var selected by remember { mutableStateOf<ImportedBook?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Boolean?>(null) }
    var message by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    val scope=rememberCoroutineScope()
    LaunchedEffect(revision) {
        try { books=withContext(Dispatchers.IO) { shelf.list() } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { message="Не удалось открыть полку" }
    }
    fun receive(uris: List<Uri>,tree: Boolean) {
        if (Sessions.current !== session || pending!=tree) return
        pending=null
        if (uris.isEmpty()) return
        busy=true
        message=""
        scope.launch {
            try {
                val result=withContext(Dispatchers.IO) {
                    session.checkCurrent()
                    shelf.ingest(localSelection(ctx.contentResolver,uris,tree))
                }
                session.checkCurrent()
                message="Добавлено книг · ${result.books}   Пропущено · ${result.rejected}"
                if (result.rejected>0) message+="\nПроверьте формат, доступ и свободное место."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message="Не удалось завершить импорт. Исходники сохранены." }
            catch (_: OutOfMemoryError) { message="Недостаточно памяти для открытия файла" }
            finally { busy=false; revision++ }
        }
    }
    val files=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { receive(it,false) }
    val folder=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { receive(listOfNotNull(it),true) }
    fun launch(tree: Boolean) {
        pending=tree
        try {
            if (tree) folder.launch(null) else files.launch(arrayOf("*/*"))
        } catch (_: Exception) { pending=null; message="Системный выбор файлов недоступен" }
    }
    val book=selected
    if (book!=null) {
        fun leave() { selected=null; revision++ }
        if (book.isText) {
            LocalTextReader(shelf,book,::leave)
            return
        }
        BackHandler { leave() }
        LocalPages(shelf,book,{ selected=it; books=books.map { old -> if (old.id==it.id) it else old } },::leave)
        return
    }
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        OneHeader("Мои файлы",close,subtitle="На этом устройстве · ${books.size}")
        LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            item {
                Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Button({ launch(false) },Modifier.weight(1f),enabled=!busy && pending==null) { Text("Файлы") }
                    FilledTonalButton({ launch(true) },Modifier.weight(1f),enabled=!busy && pending==null) { Text("Папка") }
                }
                Text("TXT, HTML, XHTML, PDF, CBZ, ZIP и изображения. Выбранные изображения станут одной книгой. Оригиналы останутся на месте.",
                    Modifier.padding(vertical=10.dp),style=MaterialTheme.typography.bodyMedium)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message.isNotBlank()) Text(message,style=MaterialTheme.typography.bodyMedium)
            }
            items(books,key={ it.id }) { entry ->
                Surface(onClick={ selected=entry },enabled=!busy,shape=RoundedCornerShape(22.dp),
                    color=MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Text(entry.name,style=MaterialTheme.typography.titleMedium,maxLines=2)
                        Text(entry.kind+" · "+(if (entry.isText) "Блок" else "Страница")+" ${entry.page+1} из ${entry.count}",
                            style=MaterialTheme.typography.bodyMedium)
                        if (entry.notes.isNotEmpty()) Text("Заметки · ${entry.notes.size}")
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalPages(shelf: MyFiles, book: ImportedBook, updated: (ImportedBook)->Unit, close: ()->Unit) {
    var index by remember { mutableIntStateOf(book.page) }
    var zoom by remember(index) { mutableStateOf(false) }
    var image by remember(index) { mutableStateOf<Bitmap?>(null) }
    var error by remember(index) { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var draft by remember(index) { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    fun save(next: ImportedBook) {
        if (saving) return
        saving=true
        scope.launch {
            try {
                withContext(NonCancellable+Dispatchers.IO) { shelf.save(next) }
                ensureActive()
                updated(next)
                draft=null
                failed=false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed=true }
            finally { saving=false }
        }
    }
    LaunchedEffect(index,zoom,attempt) {
        val page=index
        val sharp=zoom
        if (!sharp && image!=null) return@LaunchedEffect
        try {
            val bitmap=withContext(Dispatchers.IO) { shelf.render(book,page,sharp) }
            image=bitmap
            error=false
            if (book.page!=page) save(book.copy(page=page))
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error=true }
        catch (_: OutOfMemoryError) { error=true }
    }
    fun go(n: Int) { if (!saving && n in 0 until book.count) index=n }
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        OneHeader(book.name,close,subtitle="Страница ${index+1} из ${book.count}")
        Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black),contentAlignment=Alignment.Center) {
            val bitmap=image
            if (bitmap!=null) key(index) {
                ZoomSurface({ zoom=it },{ x ->
                    if (x<0.3f) go(index-1) else if (x>0.7f) go(index+1)
                }) {
                    Image(bitmap.asImageBitmap(),"Локальная страница ${index+1}",Modifier.fillMaxSize(),
                        contentScale=ContentScale.Fit)
                }
            } else if (!error) CircularProgressIndicator()
            if (error) Button({ error=false; attempt++ }) { Text("Не удалось открыть · Повторить") }
        }
        if (failed) Text("Не удалось сохранить. Проверьте свободное место.")
        book.notes[index]?.let { Text(it,Modifier.padding(horizontal=16.dp),maxLines=2) }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
            TextButton({ go(index-1) },enabled=!saving && index>0) { Text("Назад") }
            TextButton({ draft=book.notes[index].orEmpty() },enabled=!saving && image!=null) { Text("Заметка") }
            TextButton({ go(index+1) },enabled=!saving && index+1<book.count) { Text("Далее") }
        }
    }
    draft?.let { text ->
        AlertDialog(onDismissRequest={ if (!saving) draft=null },title={ Text("Заметка · ${index+1}") },
            text={
                Column {
                    OutlinedTextField(text,{ if (it.length<=2000) draft=it },enabled=!saving,maxLines=6)
                    if (failed) Text("Не удалось сохранить")
                }
            },confirmButton={
                TextButton({
                    val notes=if (text.isBlank()) book.notes-index else book.notes+(index to text)
                    save(book.copy(page=index,notes=notes))
                },enabled=!saving) { Text("Сохранить") }
            },dismissButton={ TextButton({ draft=null },enabled=!saving) { Text("Отмена") } })
    }
}

@Composable
private fun LocalTextReader(shelf: MyFiles, initial: ImportedBook, leave: ()->Unit) {
    val session=remember { Sessions.current }
    val scope=rememberCoroutineScope()
    var current by remember { mutableStateOf(initial) }
    var stored by remember { mutableStateOf(initial) }
    var blocks by remember { mutableStateOf<List<Block>>(emptyList()) }
    var font by remember { mutableFloatStateOf(KV.getFloat("reader.font",18f).coerceIn(12f,36f)) }
    var error by remember { mutableStateOf(false) }
    var writeError by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<Int?>(null) }
    var draft by remember { mutableStateOf("") }
    LaunchedEffect(initial.id) {
        try {
            val content=withContext(Dispatchers.IO) { shelf.text(initial) }
            val at=requireNotNull(NovelPosition(initial.page,initial.offset).validFor(content))
            current=initial.copy(page=at.block,offset=at.offset)
            blocks=content
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error=true }
    }
    suspend fun persist(value: ImportedBook): Boolean {
        return try {
            withContext(Dispatchers.IO) { shelf.save(value) }
            stored=value
            writeError=false
            true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { writeError=true; false }
    }
    LaunchedEffect(current,saving) {
        if (!saving && current!=stored) {
            delay(300)
            persist(current)
        }
    }
    DisposableEffect(initial.id) {
        onDispose {
            val last=current
            if (last!=stored) session.background.launch { runCatching { shelf.save(last) } }
        }
    }
    fun finish() {
        if (saving) return
        saving=true
        scope.launch {
            if (current==stored || persist(current)) leave()
            else saving=false
        }
    }
    fun edit(i: Int) {
        if (saving) return
        draft=current.notes[i].orEmpty()
        target=i
    }
    BackHandler { finish() }
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        OneHeader(initial.name,::finish,subtitle="Блок ${current.page+1} из ${initial.count}")
        Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center) {
            if (error) Text("Не удалось прочитать копию. Позиция сохранена.")
            else if (blocks.isEmpty()) CircularProgressIndicator()
            else ImportedTextBody(initial.name,blocks,NovelPosition(current.page,current.offset),font,
                { at -> if (!saving && target==null) current=current.copy(page=at.block,offset=at.offset) },::edit)
        }
        if (writeError) TextButton({ leave() }) { Text("Выйти без сохранения") }
        current.notes[current.page]?.let { Text(it,Modifier.padding(horizontal=16.dp),maxLines=2) }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
            TextButton({ font=(font-2).coerceAtLeast(12f) }) { Text("А−") }
            TextButton({ edit(current.page) },enabled=blocks.isNotEmpty() && !saving) { Text("Заметка") }
            TextButton({ font=(font+2).coerceAtMost(36f) }) { Text("А+") }
        }
    }
    target?.let { i ->
        AlertDialog(onDismissRequest={ if (!saving) target=null },title={ Text("Заметка к блоку ${i+1}") },
            text={
                Column {
                    OutlinedTextField(draft,{ if (it.length<=2000) draft=it },enabled=!saving,maxLines=6)
                    if (writeError) Text("Не удалось сохранить")
                }
            },confirmButton={
                TextButton({
                    val notes=if (draft.isBlank()) current.notes-i else current.notes+(i to draft)
                    val next=current.copy(notes=notes)
                    saving=true
                    scope.launch {
                        if (persist(next)) { current=next; target=null }
                        saving=false
                    }
                },enabled=!saving) { Text("Сохранить") }
            },dismissButton={ TextButton({ target=null },enabled=!saving) { Text("Отмена") } })
    }
}
