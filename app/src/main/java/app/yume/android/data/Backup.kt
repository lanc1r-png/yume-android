package app.yume.android.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.AtomicFile
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal suspend fun applyWithRollback(apply: suspend () -> Unit, rollback: suspend () -> Unit) {
    try {
        apply()
    } catch (failure: Throwable) {
        try { rollback() } catch (recovery: Throwable) { failure.addSuppressed(recovery) }
        throw failure
    }
}

object Backup {
    const val FILE_NAME = "Yume-backup.plist"
    private const val FOLDER = "backup.folder.uri"
    private const val DATE = "backup.folder.date"
    private const val LOCAL_FAILED = "backup.local.failed"
    private const val LAST_FILE = "backup.folder.last"
    private const val FAILED = "backup.folder.failed"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val scheduled = mutableMapOf<String, Job>()

    fun folderUri(): Uri? = KV.getString(FOLDER, null)?.let(Uri::parse)
    fun folderName(ctx: Context): String? = folderUri()?.let {
        runCatching { DocumentFile.fromTreeUri(ctx, it)?.name }.getOrNull() ?: "Нет доступа"
    }
    fun lastFolderWrite() = KV.getString(DATE, null)?.toLongOrNull()
    fun localFailed() = KV.getBool(LOCAL_FAILED, false)
    fun lastFolderFailed() = KV.getBool(FAILED, false)
    fun clearFolder() { KV.sp.edit().remove(FOLDER).remove(LAST_FILE).remove(DATE).remove(FAILED).apply() }

    private fun atomic(file: File, bytes: ByteArray) {
        val target = AtomicFile(file)
        val out = target.startWrite()
        try {
            out.write(bytes)
            out.fd.sync()
        } catch (e: Throwable) {
            target.failWrite(out)
            throw e
        }
        target.finishWrite(out)
        check(target.readFully().contentEquals(bytes))
    }

    private class Source(val ctx: Context, val session: Session, val prefs: SharedPreferences) {
        val owner = session.owner
        val dir = File(ctx.filesDir, "ProfileLook/$owner")
        val local = File(ctx.filesDir, "backups/$owner").also { it.mkdirs() }
        fun encode(values: Map<String, *> = prefs.all): ByteArray {
            check(owner != "pending") { "Сначала подтвердите вход" }
            return BackupFormat.encode(owner, values) { File(dir, it).inputStream().use(Plist::read) }
                .also { BackupFormat.inspect(it, owner) }
        }

        fun external(): ByteArray {
            session.checkCurrent()
            val values = prefs.all
            val bytes = encode(externalSnapshot(values))
            session.checkCurrent()
            check(values[Visibility.KEY] == prefs.all[Visibility.KEY]) { "Настройки приватности изменились. Повторите экспорт." }
            return bytes
        }

        fun save(): Boolean {
            try {
                atomic(File(local, FILE_NAME), encode())
            } catch (e: Exception) {
                prefs.edit().putBoolean(LOCAL_FAILED, true).apply()
                throw e
            }
            prefs.edit().putBoolean(LOCAL_FAILED, false).apply()
            val path = prefs.getString(FOLDER, null) ?: return true
            val saved = runCatching {
                val bytes = external()
                val previous = prefs.getString(LAST_FILE, null)
                if (previous != null) {
                    val same = runCatching {
                        val input = requireNotNull(ctx.contentResolver.openInputStream(Uri.parse(previous)))
                        val old = input.use(Plist::read)
                        BackupFormat.sameSnapshot(old, bytes)
                    }.getOrDefault(false)
                    if (same) return@runCatching previous
                }
                val tree = requireNotNull(DocumentFile.fromTreeUri(ctx, Uri.parse(path)))
                val device = prefs.getString("backup.device", null) ?: UUID.randomUUID().toString().also {
                    check(prefs.edit().putString("backup.device", it).commit())
                }
                // SAF has no portable atomic replace. Never truncate an existing document.
                val name = "Yume-Android-$device-${UUID.randomUUID()}.plist"
                val file = requireNotNull(tree.createFile("application/octet-stream", name))
                checkedWrite(ctx, file.uri, bytes)
                file.uri.toString()
            }.getOrNull()
            val ok = saved != null
            if (prefs.getString(FOLDER, null) == path) {
                val editor = prefs.edit().putBoolean(FAILED, !ok)
                if (ok && saved != prefs.getString(LAST_FILE, null)) {
                    editor.putString(LAST_FILE, saved).putString(DATE, System.currentTimeMillis().toString())
                }
                editor.apply()
            }
            return ok
        }
    }

    private fun checkedWrite(ctx: Context, uri: Uri, bytes: ByteArray) {
        requireNotNull(ctx.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        check(requireNotNull(ctx.contentResolver.openInputStream(uri)).use(Plist::read).contentEquals(bytes))
    }

    fun schedule(ctx: Context) {
        val session = Sessions.current
        val prefs = KV.sp
        synchronized(scheduled) {
            scheduled[session.owner]?.cancel()
            scheduled[session.owner] = scope.launch {
                delay(600)
                mutex.withLock {
                    runCatching { Source(ctx, session, prefs).save() }.onFailure {
                        prefs.edit().putBoolean(FAILED, true).apply()
                    }
                }
            }
        }
    }

    private suspend fun <T> io(ctx: Context, block: suspend (Source) -> T): T {
        val session = Sessions.current
        val prefs = KV.sp
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                session.checkCurrent()
                block(Source(ctx.applicationContext, session, prefs))
            }
        }
    }

    suspend fun setFolder(ctx: Context, uri: Uri): Boolean = io(ctx) {
        it.prefs.edit().putString(FOLDER, uri.toString()).remove(LAST_FILE).remove(DATE).apply()
        it.save()
    }

    suspend fun export(ctx: Context, uri: Uri) = io(ctx) { checkedWrite(ctx, uri, it.external()) }
    suspend fun share(ctx: Context): File = io(ctx) {
        val dir = File(ctx.cacheDir, "share").also { it.mkdirs() }
        File(dir, "Yume-${UUID.randomUUID()}.plist").also { file -> atomic(file, it.external()) }
    }

    internal class Preview(val session: Session, val plan: BackupFormat.Plan)
    internal suspend fun preview(ctx: Context, uri: Uri): Preview = io(ctx) { source ->
        val bytes = requireNotNull(ctx.contentResolver.openInputStream(uri)).use(Plist::read)
        Preview(source.session, BackupFormat.inspect(bytes, source.owner))
    }

    internal suspend fun localPreview(ctx: Context, checkpoint: Boolean): Preview = io(ctx) { source ->
        val file = if (checkpoint) {
            source.local.listFiles()?.filter { it.name.startsWith("Before-") && it.extension == "plist" }
                ?.maxByOrNull { it.lastModified() } ?: error("Контрольной точки пока нет")
        } else File(source.local, FILE_NAME)
        val bytes = AtomicFile(file).openRead().use(Plist::read)
        Preview(source.session, BackupFormat.inspect(bytes, source.owner))
    }

    private fun commit(prefs: SharedPreferences, updates: Map<String, *>) {
        val edit = prefs.edit()
        for ((key, v) in updates) when (v) {
            null -> edit.remove(key)
            is String -> edit.putString(key, v)
            is Boolean -> edit.putBoolean(key, v)
            is Float -> edit.putFloat(key, v)
            else -> error("Неизвестный тип")
        }
        check(edit.commit()) { "Не удалось сохранить изменения" }
    }

    internal suspend fun restore(ctx: Context, preview: Preview) = io(ctx) { source ->
        preview.session.checkCurrent()
        val plan = preview.plan
        require(plan.values.isNotEmpty())
        val before = source.prefs.all
        val checkpoint = File(source.local, "Before-${UUID.randomUUID()}.plist")
        atomic(checkpoint, source.encode(before))
        val updates = plan.values.toMutableMap()
        // Stage new media under fresh names. Existing files remain valid through rollback.
        for (key in BackupFormat.media) {
            val obj = JSONObject(updates[key] as String? ?: continue)
            val old = obj.getString("file")
            val name = "import-${UUID.randomUUID()}." + old.substringAfterLast('.', "bin").take(8)
            atomic(File(source.dir, name), plan.files.getValue(old))
            updates[key] = obj.put("file", name).toString()
        }
        withContext(NonCancellable) {
            preview.session.checkCurrent()
            val current = source.prefs.all
            require(updates.keys.all { before[it] == current[it] }) { "Данные изменились. Повторите импорт" }
            val rollback = updates.keys.associateWith { before[it] }
            applyWithRollback({
                commit(source.prefs, updates)
                withContext(Dispatchers.Main) {
                    preview.session.checkCurrent()
                    Sessions.switch()
                }
            }) {
                commit(source.prefs, rollback)
                withContext(Dispatchers.Main) {
                    if (Sessions.current.owner == source.owner) Sessions.switch()
                }
            }
        }
    }
}
